package app.lockmein.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The task prompt (spec of 2026-12-06): Lock Me In reads the day's tasks from the task app (through the relay and the tasks
 * MCP) and, in each prompted task's window, asks what is happening with it. This file holds the rules; the phone draws the
 * overlay and keeps the records.
 */

/** One open task as the task app gives it: due time, priority (5 = the day's anchor), labels and description. */
@Serializable
data class PlannedTask(
    val id: Long,
    val title: String,
    val dueMs: Long,
    val priority: Int = 0,
    val labels: List<String> = emptyList(),
    val description: String = "",
    val done: Boolean = false,
)

/** When one prompted task asks: from its due time to [endMs]. [floor] is the "Floor" line of its description, if any. */
@Serializable
data class TaskWindow(
    val taskId: Long,
    val title: String,
    val floor: String?,
    val startMs: Long,
    val endMs: Long,
    val anchor: Boolean,
    val bedtime: Boolean,
    /** Labelled `private`: the title is never drawn on the prompt, only inside the app (2026-12-17). */
    val private: Boolean = false,
)

object TaskWindows {
    const val DEFAULT_MINUTES = 30L

    /** A due time of 23:59 is a bare date in the task app (it never rings): not a time, so never a window. */
    val NO_TIME: LocalTime = LocalTime.of(23, 59)

    private val MINUTES_LABEL = Regex("""^(\d{1,3})\s*(min|m)$""", RegexOption.IGNORE_CASE)
    private val MINUTES_LINE = Regex("""^\s*minutes\s*[:=]\s*(\d{1,3})\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    private val STEP_NUMBER = Regex("""^\s*(\d+[.)]|[-*•])\s*""")

    /** The window's length: a label like "45min", else a "Minutes: 45" line in the description, else 30. 5 to 240. */
    fun minutes(t: PlannedTask): Long {
        val fromLabel = t.labels.firstNotNullOfOrNull { MINUTES_LABEL.find(it.trim())?.groupValues?.get(1)?.toLongOrNull() }
        val fromLine = MINUTES_LINE.find(t.description)?.groupValues?.get(1)?.toLongOrNull()
        return (fromLabel ?: fromLine ?: DEFAULT_MINUTES).coerceIn(5, 240)
    }

    /** The first description line that names the floor ("1. Floor, 10 min: ..."), without its step number. At most 300 characters. */
    fun floor(description: String): String? = description.lineSequence()
        .firstOrNull { it.contains("floor", ignoreCase = true) }
        ?.replace(STEP_NUMBER, "")?.trim()?.take(300)?.ifEmpty { null }

    fun isBedtime(t: PlannedTask): Boolean = t.title.trim().startsWith("bedtime", ignoreCase = true) || t.labels.any { it.equals("bedtime", true) }

    fun isAnchor(t: PlannedTask): Boolean = t.priority >= 5

    /** Only the anchor (priority 5), tasks labelled `prompt`, and the bedtime task ask. */
    fun prompted(t: PlannedTask): Boolean = isAnchor(t) || isBedtime(t) || t.labels.any { it.equals("prompt", true) }

    /**
     * Today's windows: each prompted task due on [day] at a real time, not done, from its due time for its length, cut short
     * by the next task's due time (any open task due later that day at a real time).
     */
    fun of(tasks: List<PlannedTask>, day: LocalDate, zone: ZoneId): List<TaskWindow> {
        val timed = tasks.filter { t ->
            val at = Instant.ofEpochMilli(t.dueMs).atZone(zone)
            !t.done && at.toLocalDate() == day && at.toLocalTime().withSecond(0).withNano(0) != NO_TIME
        }.sortedBy { it.dueMs }
        return timed.filter(::prompted).map { t ->
            val next = timed.firstOrNull { it.dueMs > t.dueMs }?.dueMs
            val end = minOf(t.dueMs + minutes(t) * 60_000, next ?: Long.MAX_VALUE)
            TaskWindow(t.id, t.title.take(200), floor(t.description), t.dueMs, end, isAnchor(t), isBedtime(t),
                private = t.labels.any { it.equals("private", true) })
        }
    }
}

/** What happened to one task's window on one day. Kept until the window ends, then logged once. */
@Serializable
data class TaskPromptRecord(
    val day: String,
    val taskId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val anchor: Boolean = false,
    val bedtime: Boolean = false,
    val prompts: Int = 0,
    val snoozes: Int = 0,
    val lastPromptMs: Long = 0,
    val snoozedUntilMs: Long = 0,
    val answer: String? = null,
    val reason: String? = null,
    val reasonText: String? = null,
    val answeredAtMs: Long = 0,
    val appInFront: String? = null,
    /** "Doing it now", then a window app was opened: one more prompt is owed. */
    val doingExtraDue: Boolean = false,
    val doingExtraUsed: Boolean = false,
    val logged: Boolean = false,
    /** Discreet "Not now" taps (hidden for 30 min, not a skip and not a later), for the review. */
    val hides: Int = 0,
) {
    val closed: Boolean get() = answer in TaskPromptRules.FINAL

    companion object {
        fun of(w: TaskWindow, day: LocalDate) = TaskPromptRecord(day.toString(), w.taskId, w.title, w.startMs, w.endMs, w.anchor, w.bedtime)
    }
}

object TaskAnswer {
    const val DOING = "doing"
    const val DONE = "done"
    const val FLOOR_DONE = "floor_done"
    const val NOT_NOW = "not_now"
    const val NEVER_ANSWERED = "never_answered"
}

/** The reasons offered with "Not now" (the last one takes his own words, typed or spoken). */
object TaskReason {
    const val NOT_TODAY = "not today"
    const val NO_TIME = "no time"
    const val BLOCKED = "blocked"
    const val DONT_WANT = "don't want"
    const val OTHER = "other"
    val ALL = listOf(NOT_TODAY, NO_TIME, BLOCKED, DONT_WANT, OTHER)
}

object TaskPromptRules {
    const val REPEAT_MS = 15 * 60_000L
    const val MAX_SNOOZES = 2
    const val MAX_PER_HOUR = 6
    const val HOUR_MS = 60 * 60_000L
    const val PAUSE_MS = 2 * HOUR_MS

    /** The discreet "Not now": hidden this long, then it asks again (the window is stretched to reach that). */
    const val HIDE_MS = 30 * 60_000L

    /** How long a hidden prompt's window stays open after it comes back. */
    const val AFTER_HIDE_MS = 15 * 60_000L

    /** After this only the bedtime task asks. */
    val LATE: LocalTime = LocalTime.of(21, 30)

    /** Answers that end the prompts for the window ("Doing it now" can owe one more; see [TaskPromptRecord.doingExtraDue]). */
    val FINAL = setOf(TaskAnswer.DONE, TaskAnswer.FLOOR_DONE, TaskAnswer.NOT_NOW)

    /** "Floor done" counts as done. */
    fun isDone(answer: String?): Boolean = answer == TaskAnswer.DONE || answer == TaskAnswer.FLOOR_DONE

    fun canSnooze(r: TaskPromptRecord): Boolean = r.snoozes < MAX_SNOOZES

    /**
     * The window to ask about at [nowMs] ([nowLocal] the local time), or null. Only while a window is open; at the start, then
     * every 15 minutes until answered (a "Later" moves the next one to its end instead); after "Doing it now" only the one owed
     * when a window app was opened. Never in a 2-hour pause, never more than [MAX_PER_HOUR] in the last hour, and after 21:30
     * only bedtime. The anchor goes first when two windows are open.
     */
    fun due(
        nowMs: Long,
        nowLocal: LocalTime,
        windows: List<TaskWindow>,
        records: List<TaskPromptRecord>,
        promptTimesMs: List<Long>,
        pausedUntilMs: Long,
    ): TaskWindow? {
        if (nowMs < pausedUntilMs) return null
        if (promptTimesMs.count { nowMs - it in 0 until HOUR_MS } >= MAX_PER_HOUR) return null
        val late = !nowLocal.isBefore(LATE)
        return windows
            .filter { w ->
                // A hidden prompt stretched its window (record endMs) so it can ask again after 30 minutes.
                val end = maxOf(w.endMs, records.firstOrNull { it.taskId == w.taskId && it.startMs == w.startMs }?.endMs ?: 0L)
                nowMs >= w.startMs && nowMs < end && (!late || w.bedtime)
            }
            .sortedWith(compareByDescending<TaskWindow> { it.anchor }.thenBy { it.startMs })
            .firstOrNull { w ->
                val r = records.firstOrNull { it.taskId == w.taskId && it.startMs == w.startMs } ?: return@firstOrNull true
                when {
                    r.closed -> false
                    r.answer == TaskAnswer.DOING -> r.doingExtraDue && !r.doingExtraUsed
                    nowMs < r.snoozedUntilMs -> false
                    r.snoozedUntilMs > 0 && r.lastPromptMs < r.snoozedUntilMs -> true
                    else -> nowMs - r.lastPromptMs >= REPEAT_MS
                }
            }
    }

    /** The record after a prompt was shown at [nowMs]. */
    fun shown(r: TaskPromptRecord, nowMs: Long): TaskPromptRecord =
        r.copy(prompts = r.prompts + 1, lastPromptMs = nowMs, doingExtraUsed = r.doingExtraUsed || (r.answer == TaskAnswer.DOING && r.doingExtraDue))

    fun snoozed(r: TaskPromptRecord, nowMs: Long, minutes: Int): TaskPromptRecord {
        require(canSnooze(r)) { "both snoozes are used: only a reason closes it" }
        require(minutes == 5 || minutes == 15 || minutes == 30) { "later is 5, 15 or 30 minutes" }
        return r.copy(snoozes = r.snoozes + 1, snoozedUntilMs = nowMs + minutes * 60_000L)
    }

    fun answered(r: TaskPromptRecord, answer: String, nowMs: Long, app: String?, reason: String? = null, text: String? = null): TaskPromptRecord {
        require(answer in setOf(TaskAnswer.DOING, TaskAnswer.DONE, TaskAnswer.FLOOR_DONE, TaskAnswer.NOT_NOW)) { "unknown answer $answer" }
        if (answer == TaskAnswer.NOT_NOW) {
            require(reason in TaskReason.ALL) { "not now needs a reason" }
            require(reason != TaskReason.OTHER || !text.isNullOrBlank()) { "other needs your words" }
        }
        return r.copy(
            answer = answer, answeredAtMs = nowMs, appInFront = app,
            reason = if (answer == TaskAnswer.NOT_NOW) reason else null,
            reasonText = if (answer == TaskAnswer.NOT_NOW) text?.trim()?.take(500)?.ifEmpty { null } else null,
            doingExtraDue = false,
        )
    }

    /**
     * The discreet "Not now" (2026-12-17): the prompt goes at once and asks again in 30 minutes. Not a skip and not one of the
     * two laters; counted in [TaskPromptRecord.hides] for the review. The window stretches so the prompt can come back.
     */
    fun hidden(r: TaskPromptRecord, nowMs: Long): TaskPromptRecord =
        r.copy(hides = r.hides + 1, snoozedUntilMs = nowMs + HIDE_MS, endMs = maxOf(r.endMs, nowMs + HIDE_MS + AFTER_HIDE_MS))

    /** A window app was opened at a time "Doing it now" stands: one more prompt is owed (once per window). */
    fun windowAppOpened(r: TaskPromptRecord, nowMs: Long): TaskPromptRecord =
        if (r.answer == TaskAnswer.DOING && !r.doingExtraUsed && nowMs < r.endMs) r.copy(doingExtraDue = true) else r

    /** At the window's end: the record to log (never answered when nothing was chosen), or null while it is still open. */
    fun ended(r: TaskPromptRecord, nowMs: Long): TaskPromptRecord? =
        if (r.logged || nowMs < r.endMs) null else r.copy(answer = r.answer ?: TaskAnswer.NEVER_ANSWERED, logged = true)

    /** The 2-hour pause from the overlay: once a day, with a reason. */
    fun canPause(pausesToday: Int): Boolean = pausesToday == 0
}

/** A day's prompts in a few numbers (MCP task_prompt_summary, the weekly report). */
data class TaskPromptDay(
    val day: LocalDate,
    val windows: Int,
    val prompts: Int,
    val snoozes: Int,
    val done: Int,
    val doing: Int,
    val notNow: Int,
    val neverAnswered: Int,
    val reasons: Map<String, Int>,
    val anchorAnswered: Boolean?,
    val anchorAnswer: String?,
) {
    companion object {
        fun of(day: LocalDate, records: List<TaskPromptRecord>): TaskPromptDay {
            val rs = records.filter { it.day == day.toString() }
            val anchor = rs.filter { it.anchor }.minByOrNull { it.startMs }
            return TaskPromptDay(
                day, rs.size, rs.sumOf { it.prompts }, rs.sumOf { it.snoozes },
                rs.count { TaskPromptRules.isDone(it.answer) }, rs.count { it.answer == TaskAnswer.DOING },
                rs.count { it.answer == TaskAnswer.NOT_NOW }, rs.count { it.answer == TaskAnswer.NEVER_ANSWERED },
                rs.mapNotNull { it.reason }.groupingBy { it }.eachCount(),
                anchor?.let { it.answer != null && it.answer != TaskAnswer.NEVER_ANSWERED },
                anchor?.answer,
            )
        }

        /** The weekly report's block: one line a day with windows, then the totals and the reasons. */
        fun text(days: List<TaskPromptDay>): String = buildString {
            append("Task prompts (anchor and prompt-labelled tasks):")
            days.forEach { d ->
                append("\n${d.day}: ")
                if (d.windows == 0) append("none") else {
                    append("${d.windows} window(s), ${d.prompts} prompt(s), ${d.snoozes} later; done ${d.done}, doing ${d.doing}, not now ${d.notNow}, never answered ${d.neverAnswered}")
                    d.anchorAnswer?.let { append("; anchor: ${it.replace('_', ' ')}") }
                }
            }
            val reasons = days.flatMap { it.reasons.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
            if (reasons.isNotEmpty()) append("\nReasons given: " + reasons.entries.sortedByDescending { it.value }.joinToString("; ") { "${it.key} ${it.value}" })
        }
    }
}

object TaskPromptCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun encode(r: TaskPromptRecord): String = json.encodeToString(r)
    fun decode(s: String): TaskPromptRecord? = runCatching { json.decodeFromString<TaskPromptRecord>(s) }.getOrNull()
    fun encodeRecords(rs: List<TaskPromptRecord>): String = json.encodeToString(rs)
    fun decodeRecords(s: String?): List<TaskPromptRecord> = s?.let { runCatching { json.decodeFromString<List<TaskPromptRecord>>(it) }.getOrNull() }.orEmpty()
    fun encodeTasks(ts: List<PlannedTask>): String = json.encodeToString(ts)
    fun decodeTasks(s: String?): List<PlannedTask> = s?.let { runCatching { json.decodeFromString<List<PlannedTask>>(it) }.getOrNull() }.orEmpty()

    /** The relay's /phone/tasks answer: the task app's own fields (due as ISO), turned into [PlannedTask]s; bad rows are skipped. */
    fun fromRelay(text: String): List<PlannedTask> {
        val root = Json.parseToJsonElement(text)
        val arr = (root as? kotlinx.serialization.json.JsonObject)?.get("tasks") as? kotlinx.serialization.json.JsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            runCatching {
                val o = e as kotlinx.serialization.json.JsonObject
                fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
                PlannedTask(
                    id = (o["id"] as kotlinx.serialization.json.JsonPrimitive).content.toLong(),
                    title = s("title").orEmpty(),
                    dueMs = java.time.OffsetDateTime.parse(requireNotNull(s("due"))).toInstant().toEpochMilli(),
                    priority = (o["priority"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                    labels = (o["labels"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.orEmpty(),
                    description = s("description").orEmpty(),
                    done = (o["done"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true",
                )
            }.getOrNull()
        }
    }
}
