package app.lockmein

import android.content.Context
import app.lockmein.core.DayAnswer
import app.lockmein.core.DayData
import app.lockmein.core.Today
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The phone's copy of the day's tasks (docs/PLAN-TASKS.md step 4), from the relay's /phone/day.
 * - Local first: the last answer is kept on the phone and shown at once, also with no network.
 * - Every change shows at once (an answer is added to the day locally) and waits in an outbox, replayed in order when the relay
 *   answers; the relay applies it to the task app. A change the relay refuses is dropped and noted ([lastRefused]).
 * - The same answers come from the Today screen, the notifications and the full-screen task prompt (decision O1).
 */
object TaskRepo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    /** The last task marked done, floor done or dropped, for the Undo bar (cleared after a few seconds or on undo). */
    data class Finished(val taskId: Long, val label: String, val at: Long = System.nanoTime())

    private val _lastFinished = MutableStateFlow<Finished?>(null)
    val lastFinished: StateFlow<Finished?> = _lastFinished

    fun clearLastFinished(item: Finished) {
        _lastFinished.compareAndSet(item, null)
    }

    private val _day = MutableStateFlow<DayData?>(null)
    val day: StateFlow<DayData?> = _day
    private val _sync = MutableStateFlow(Sync())
    val sync: StateFlow<Sync> = _sync

    data class Sync(val busy: Boolean = false, val offline: Boolean = false, val pending: Int = 0, val fetchedAt: Long = 0, val error: String? = null)

    data class Pending(val path: String, val body: String, val at: Long)

    @Volatile var lastRefused: String? = null
        private set

    /** Tests and the preview build: no network; changes are only recorded here. */
    @Volatile var offlineForTesting = false
    val sentForTesting = mutableListOf<Pair<String, String>>()
    var clockForTesting: (() -> ZonedDateTime)? = null

    fun now(zone: ZoneId = ZoneId.of("Africa/Casablanca")): ZonedDateTime = clockForTesting?.invoke() ?: ZonedDateTime.now(zone)

    private fun cache(context: Context) = File(context.noBackupFilesDir, "day.json")
    private fun outboxFile(context: Context) = File(context.noBackupFilesDir, "task_outbox.json")

    /** The day as last seen: from memory, else from the phone's copy. */
    fun load(context: Context): DayData? {
        _day.value?.let { return it }
        val f = cache(context)
        val d = if (f.exists()) runCatching { DayData.parse(f.readText()) }.getOrNull() else null
        if (d != null) _day.value = d
        _sync.value = _sync.value.copy(pending = outbox(context).size)
        return d
    }

    fun setForTesting(context: Context, data: DayData?) {
        offlineForTesting = true
        _day.value = data
        if (data != null) cache(context).writeText(data.encode()) else cache(context).delete()
    }

    private fun outbox(context: Context): List<Pending> = runCatching {
        val a = org.json.JSONArray(outboxFile(context).readText())
        (0 until a.length()).map { i -> a.getJSONObject(i).let { Pending(it.getString("path"), it.getString("body"), it.getLong("at")) } }
    }.getOrDefault(emptyList())

    private fun saveOutbox(context: Context, list: List<Pending>) {
        val a = org.json.JSONArray()
        list.forEach { a.put(org.json.JSONObject().put("path", it.path).put("body", it.body).put("at", it.at)) }
        outboxFile(context).writeText(a.toString())
        _sync.value = _sync.value.copy(pending = list.size)
    }

    /** Sends what waits, then reads the day again. Safe to call often; one at a time. */
    fun refresh(context: Context, then: (() -> Unit)? = null) {
        val app = context.applicationContext
        scope.launch {
            refreshNow(app)
            then?.invoke()
        }
    }

    suspend fun refreshNow(context: Context): Boolean = lock.withLock {
        if (offlineForTesting || BuildConfig.PREVIEW) return@withLock false
        if (!RemoteLink.isPaired(context)) {
            _sync.value = _sync.value.copy(offline = true, error = "Not connected to the relay")
            return@withLock false
        }
        _sync.value = _sync.value.copy(busy = true)
        try {
            var waiting = outbox(context)
            while (waiting.isNotEmpty()) {
                val p = waiting.first()
                try {
                    RemoteLink.phoneCall(context, p.path, p.body)
                } catch (e: RemoteLink.TaskRefused) {
                    lastRefused = e.message
                    EventLog(context).add(app.lockmein.core.EventKind.REMOTE_CHANGE, "Task change refused by the relay: ${e.message}")
                }
                waiting = waiting.drop(1)
                saveOutbox(context, waiting)
            }
            val text = RemoteLink.phoneCall(context, "/phone/day")
            val d = DayData.parse(text)
            cache(context).writeText(text)
            _day.value = d
            _sync.value = Sync(fetchedAt = System.currentTimeMillis())
            TaskAlarms.schedule(context, d)
            BedScore.sendIfDue(context, d)
            true
        } catch (e: IOException) {
            _sync.value = _sync.value.copy(busy = false, offline = true, error = e.message)
            false
        } catch (e: Exception) {
            _sync.value = _sync.value.copy(busy = false, error = e.message)
            false
        }
    }

    private fun enqueue(context: Context, path: String, body: JsonObject) {
        val text = body.toString()
        if (offlineForTesting || BuildConfig.PREVIEW) {
            synchronized(sentForTesting) { sentForTesting += path to text }
            return
        }
        saveOutbox(context, outbox(context) + Pending(path, text, System.currentTimeMillis()))
        refresh(context)
    }

    /** One answer on a task (O1): start, done, floor_done, later, not_now, drop, retime, undo. Shown at once. */
    fun act(
        context: Context,
        taskId: Long,
        action: String,
        reason: String? = null,
        words: String? = null,
        time: String? = null,
        date: String? = null,
        source: String = "phone",
        tomorrow: Boolean = false,
    ) {
        val d = _day.value
        if (d != null) {
            val zone = ZoneId.of(d.zone)
            val today = Today.dayOf(now(zone), java.time.LocalTime.of(5, 0))
            val answer = DayAnswer(taskId, action, reason, words, newTime = time, at = now().toOffsetDateTime().toString(), source = source)
            val answers = if (action == "undo") d.answersToday.filterNot { it.taskId == taskId && it.action in DONE } else d.answersToday + answer
            var tasks = d.tasks
            var log = d.dailyLog
            val task = d.tasks.firstOrNull { it.id == taskId }
            if (time != null && (action == "retime" || action == "not_now")) {
                // A daily item moves for today only on the server too; shown at the new time here until the next read.
                val day = date?.let(LocalDate::parse) ?: today
                val at = day.atTime(java.time.LocalTime.parse(time)).atZone(zone).toOffsetDateTime().toString()
                tasks = tasks.map { if (it.id == taskId) it.copy(due = at) else it }
            } else if (action == "not_now" && (tomorrow || reason == "not_today") && task != null) {
                if (task.isDaily) log = log + app.lockmein.core.DailyEntry(taskId, today.toString(), "skipped")
                else tasks = tasks.map { t ->
                    if (t.id != taskId) t else {
                        val due = Today.due(t, zone)
                        val clock = due?.toLocalTime() ?: java.time.LocalTime.of(19, 0)
                        t.copy(due = today.plusDays(1).atTime(clock).atZone(zone).toOffsetDateTime().toString())
                    }
                }
            }
            if (task != null && task.isDaily && action in setOf("done", "floor_done", "drop")) {
                log = log + app.lockmein.core.DailyEntry(taskId, today.toString(), if (action == "done") "done" else if (action == "floor_done") "floor" else "skipped")
            }
            if (action == "undo") log = log.filterNot { it.taskId == taskId && it.day == today.toString() }
            _day.value = d.copy(answersToday = answers, tasks = tasks, dailyLog = log)
            if (action in setOf("done", "floor_done", "drop") && task != null) {
                val what = if (action == "drop") "Dropped" else if (action == "floor_done") "Floor done" else "Done"
                _lastFinished.value = Finished(taskId, "$what: ${Today.shortTitle(task)}")
            }
            runCatching { cache(context).writeText(_day.value!!.encode()) }
        }
        enqueue(context, "/phone/act", buildJsonObject {
            put("task_id", taskId); put("action", action); put("source", source)
            reason?.let { put("reason", it) }; words?.let { put("words", it) }; time?.let { put("time", it) }; date?.let { put("date", it) }
            if (tomorrow) put("tomorrow", true)
        })
    }

    fun add(context: Context, title: String, time: String?, inbox: Boolean, place: String? = null) {
        enqueue(context, "/phone/add", buildJsonObject {
            put("title", title)
            if (!inbox && time != null) put("time", time)
            place?.let { put("place", it) }
        })
    }

    fun edit(context: Context, taskId: Long, fields: Map<String, Any?>) {
        val d = _day.value
        if (d != null) {
            _day.value = d.copy(tasks = d.tasks.map { t ->
                if (t.id != taskId) t else t.copy(
                    title = fields["title"] as? String ?: t.title,
                    notes = fields["notes"] as? String ?: t.notes,
                    place = fields["place"] as? String ?: t.place,
                    floor = fields["floor"] as? String ?: t.floor,
                    short = fields["short"] as? String ?: t.short,
                    insist = fields["insist"] as? Boolean ?: t.insist,
                )
            })
        }
        enqueue(context, "/phone/edit", buildJsonObject {
            put("task_id", taskId)
            fields.forEach { (k, v) ->
                when (v) {
                    null -> put(k, kotlinx.serialization.json.JsonNull)
                    is Boolean -> put(k, v)
                    is Number -> put(k, v)
                    else -> put(k, v.toString())
                }
            }
        })
    }

    /** A routine's day: done (full or floor), undone, or a break (break-only routines). */
    fun routine(context: Context, id: String, done: Boolean, level: String = "full", isBreak: Boolean? = null) {
        val d = _day.value
        if (d != null) {
            _day.value = d.copy(routines = d.routines.map { r ->
                if (r.id != id) r else if (isBreak != null) r.copy(day = if (isBreak) 0 else r.day)
                else r.copy(today = (r.today ?: app.lockmein.core.RoutineToday()).copy(done = done), levelToday = if (done) level else null)
            })
        }
        enqueue(context, "/phone/routine", buildJsonObject {
            put("routine", id)
            if (isBreak != null) put("break", isBreak) else { put("done", done); put("level", level) }
        })
    }

    fun setMode(context: Context, mode: String) {
        _day.value?.let { _day.value = it.copy(mode = mode) }
        enqueue(context, "/phone/mode", buildJsonObject { put("mode", mode) })
    }

    fun sendScores(context: Context, day: LocalDate, bed: Boolean?, bedtimeIds: List<Pair<Long, String>>) {
        enqueue(context, "/phone/scores", buildJsonObject {
            put("day", day.toString())
            if (bed != null) put("bed", bed)
            put("bedtime_ids", kotlinx.serialization.json.buildJsonArray {
                bedtimeIds.forEach { (id, title) -> add(kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(id)); add(kotlinx.serialization.json.JsonPrimitive(title)) }) }
            })
        })
    }

    private val DONE = setOf("done", "floor_done", "drop", "start")
}

/** O4: each morning the phone tells the relay whether it saw him in bed by 22:00 the night before; Bedtime then counts as done. */
object BedScore {
    private const val PREFS = "lock_bed_score"

    fun sendIfDue(context: Context, d: DayData) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val zone = ZoneId.of(d.zone)
        val now = ZonedDateTime.now(zone)
        if (now.hour < 6) return // the night is scored up to 04:00; wait until it is over
        val night = now.toLocalDate().minusDays(1)
        if (prefs.getString("sent", null) == night.toString()) return
        val bed = runCatching { RemoteCommands(context).bedScore(night) }.getOrNull()
        val ids = d.tasks.filter { it.bedtime }.map { it.id to it.title }
        TaskRepo.sendScores(context, night, bed, ids)
        prefs.edit().putString("sent", night.toString()).apply()
    }
}
