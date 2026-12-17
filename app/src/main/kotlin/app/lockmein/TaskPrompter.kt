package app.lockmein

import android.app.KeyguardManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.VisibleForTesting
import app.lockmein.core.EventKind
import app.lockmein.core.PlannedTask
import app.lockmein.core.TaskAnswer
import app.lockmein.core.TaskPromptCodec
import app.lockmein.core.TaskPromptRecord
import app.lockmein.core.TaskPromptRules
import app.lockmein.core.TaskReason
import app.lockmein.core.TaskWindow
import app.lockmein.core.TaskWindows
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The task prompt's engine (spec of 2026-12-06). Reads today's tasks from the relay every 15 minutes and at each unlock; on the
 * watcher's beat, asks about a prompted task in its window through the screen filter's [TaskOverlay]: at the start, then every
 * 15 minutes until answered. Never during a call, with Maps or Waze, a bank app, Salaat First or the camera in front, or with
 * the camera in use; never over the lock screen; after 21:30 only bedtime; at most 6 an hour. At each window's end its record
 * goes to [TaskPromptLog] once, with its answer or as never answered.
 */
object TaskPrompter {
    const val FETCH_EVERY_MS = 15 * 60_000L
    private const val RETRY_FETCH_MS = 60_000L
    private val NAVIGATION = setOf("com.google.android.apps.maps", "com.waze")
    const val SALAAT_FIRST = "org.hicham.salaat"
    private val CAMERAS = setOf("com.android.camera", "com.google.android.GoogleCamera", "com.sec.android.app.camera", "org.codeaurora.snapcam")

    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())
    private val camerasInUse = Collections.synchronizedSet(mutableSetOf<String>())
    private var cameraWatch = false

    /** Emulator tests: skip the relay and the protection checks, and the beat (the test steps by hand). */
    @VisibleForTesting @Volatile var testMode = false

    /** Emulator tests: the time. */
    @VisibleForTesting @Volatile var clockForTesting: (() -> Long)? = null

    /** Emulator tests: one step on the prompt's own thread, waited for. */
    @VisibleForTesting
    fun stepForTesting(context: Context) { worker.submit { step(context.applicationContext, false) }.get() }

    /** Started with the filter watcher: the camera's in-use state comes from Android's callback. */
    fun start(context: Context) {
        if (cameraWatch) return
        cameraWatch = true
        runCatching {
            context.getSystemService(CameraManager::class.java).registerAvailabilityCallback(object : CameraManager.AvailabilityCallback() {
                override fun onCameraUnavailable(cameraId: String) { camerasInUse.add(cameraId) }
                override fun onCameraAvailable(cameraId: String) { camerasInUse.remove(cameraId) }
            }, main)
        }
    }

    /** On every watcher beat (5 s). [fetch] forces a read of the tasks (each unlock). */
    fun tick(context: Context, fetch: Boolean = false) {
        if (testMode) return
        if (!busy.compareAndSet(false, true)) return
        val app = context.applicationContext
        worker.execute {
            try { runCatching { step(app, fetch) } } finally { busy.set(false) }
        }
    }

    /** Each unlock: the prompt waits about 3 s, so it never meets him the instant the phone opens (2026-12-17). */
    fun onUnlock(context: Context) {
        unlockedAtMs = android.os.SystemClock.elapsedRealtime()
        main.postDelayed({ tick(context, fetch = true) }, UNLOCK_DELAY_MS + 200)
    }

    @Volatile private var unlockedAtMs = 0L
    private const val UNLOCK_DELAY_MS = 3_000L

    /** From the filter at each app change: a window app opened while "Doing it now" stands owes one more prompt. */
    fun onForeground(context: Context, pkg: String) {
        val app = context.applicationContext
        worker.execute {
            runCatching {
                val config = ConfigStore(app).load() ?: return@runCatching
                if (pkg !in config.windowApps) return@runCatching
                val store = Store(app)
                val now = now(app)
                store.saveRecords(store.records().map { TaskPromptRules.windowAppOpened(it, now) })
            }
        }
    }

    private fun now(context: Context): Long = clockForTesting?.invoke() ?: TrustedClock(context).now().toEpochMilli()

    private fun active(context: Context): Boolean {
        if (testMode) return true
        if (BuildConfig.PREVIEW || !ConfigStore(context).protectionActive) return false
        return context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName)
    }

    @VisibleForTesting
    fun step(context: Context, fetch: Boolean) {
        if (!active(context)) return
        val store = Store(context)
        val now = now(context)
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()

        if (!testMode && RemoteLink.isPaired(context) && (fetch || now - store.lastTry >= FETCH_EVERY_MS || (store.fetchFailed && now - store.lastTry >= RETRY_FETCH_MS))) {
            store.lastTry = now
            runCatching { TaskPromptCodec.fromRelay(RemoteLink.fetchTasks(context)) }
                .onSuccess { store.saveTasks(it); store.fetchFailed = false }
                .onFailure { store.fetchFailed = true }
        }
        store.pendingDone().forEach { id -> if (testMode || RemoteLink.taskDone(context, id)) store.removePendingDone(id) }

        val windows = TaskWindows.of(store.tasks(), today, zone)
        var records = store.records()
        // A record for each window that has opened, so one never prompted is still logged at its end.
        windows.filter { now >= it.startMs && records.none { r -> r.taskId == it.taskId && r.startMs == it.startMs } }
            .forEach { records = records + TaskPromptRecord.of(it, today) }
        records = records.map { r ->
            TaskPromptRules.ended(r, now)?.also { TaskPromptLog(context).add(it) } ?: r
        }.filter { !it.logged || it.day == today.toString() }
        store.saveRecords(records)

        val overlay = FilterService.instance?.taskOverlay
        // A prompt left on screen goes when its window ends: it never stays as a lock.
        overlay?.showing?.let { w -> if (now >= w.endMs) main.post { if (overlay.showing == w) overlay.dismiss() } }
        if (overlay == null || overlay.isShowing || TaskReasonActivity.isOpen) return
        if (blocked(context)) return
        val local = Instant.ofEpochMilli(now).atZone(zone).toLocalTime()
        val due = TaskPromptRules.due(now, local, windows, records, store.promptTimes(), store.pausedUntil) ?: return
        val shown = TaskPromptRules.shown(records.first { it.taskId == due.taskId && it.startMs == due.startMs }, now)
        store.saveRecords(records.map { if (it.taskId == shown.taskId && it.startMs == shown.startMs) shown else it })
        store.addPromptTime(now)
        main.post { draw(context, due, shown) }
    }

    /** Draws the prompt for [w] (on the main thread), or puts it back after the reason screen was left. */
    private fun draw(context: Context, w: TaskWindow, r: TaskPromptRecord) {
        val service = FilterService.instance ?: return
        val overlay = service.taskOverlay ?: return
        val store = Store(context)
        val at = now(context)
        val left = ((w.endMs - at) / 60_000).coerceAtLeast(1)
        val day = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
        overlay.show(w, left, r.snoozes, TaskPromptRules.canPause(store.pausesOn(day)), object : TaskOverlay.Answers {
            override fun doing() = answer(context, w, TaskAnswer.DOING)
            override fun done(floorOnly: Boolean) = answer(context, w, if (floorOnly) TaskAnswer.FLOOR_DONE else TaskAnswer.DONE)
            override fun later(minutes: Int) {
                overlay.dismiss()
                worker.execute { runCatching { update(context, w) { TaskPromptRules.snoozed(it, now(context), minutes) } } }
            }
            override fun hide() {
                overlay.dismiss()
                worker.execute { runCatching { update(context, w) { TaskPromptRules.hidden(it, now(context)) } } }
            }
            override fun notNow(reason: String) = answer(context, w, TaskAnswer.NOT_NOW, reason)
            override fun other() { overlay.dismiss(); TaskReasonActivity.open(context, w, TaskReasonActivity.MODE_OTHER) }
            override fun pause() { overlay.dismiss(); TaskReasonActivity.open(context, w, TaskReasonActivity.MODE_PAUSE) }
        })
    }

    /** The reason screen was left without saving: the prompt comes back at once (it is not a way out). */
    fun reshow(context: Context, taskId: Long, startMs: Long) {
        val app = context.applicationContext
        worker.execute {
            val store = Store(app)
            val r = store.records().firstOrNull { it.taskId == taskId && it.startMs == startMs } ?: return@execute
            if (r.closed || now(app) >= r.endMs || now(app) < store.pausedUntil) return@execute
            val w = TaskWindows.of(store.tasks(), LocalDate.parse(r.day), ZoneId.systemDefault()).firstOrNull { it.taskId == taskId && it.startMs == startMs } ?: return@execute
            main.post { draw(app, w, r) }
        }
    }

    fun answer(context: Context, w: TaskWindow, answer: String, reason: String? = null, text: String? = null) {
        FilterService.instance?.taskOverlay?.dismiss()
        val app = context.applicationContext
        val inFront = FilterService.foregroundNow
        worker.execute {
            runCatching {
                update(app, w) { TaskPromptRules.answered(it, answer, now(app), inFront, reason, text) }
                if (!testMode) {
                    // One set of answers and one log with the Today screen (decision O1): the relay applies Done to the task.
                    TaskRepo.load(app)
                    val action = when (answer) { TaskAnswer.DOING -> "start"; else -> answer }
                    val why = when (reason) {
                        TaskReason.NOT_TODAY -> "not_today"; TaskReason.NO_TIME -> "no_time"; TaskReason.BLOCKED -> "blocked"
                        TaskReason.DONT_WANT -> "dont_want"; null -> null; else -> "other"
                    }
                    // From the prompt, "Not today" is a skip for today: the item leaves Today (a one-off moves to tomorrow).
                    TaskRepo.act(app, w.taskId, action, reason = why, words = text, source = "prompt", tomorrow = answer == TaskAnswer.NOT_NOW)
                } else if (TaskPromptRules.isDone(answer)) {
                    val store = Store(app)
                    store.addPendingDone(w.taskId)
                    if (testMode || RemoteLink.taskDone(app, w.taskId)) store.removePendingDone(w.taskId)
                }
            }
        }
    }

    /** "Pause 2 h": once a day, with a reason, logged. */
    fun pause(context: Context, reason: String): Boolean {
        val app = context.applicationContext
        val store = Store(app)
        val now = now(app)
        val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
        if (!TaskPromptRules.canPause(store.pausesOn(day)) || reason.isBlank()) return false
        store.pause(day, now + TaskPromptRules.PAUSE_MS)
        val until = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(now + TaskPromptRules.PAUSE_MS).atZone(ZoneId.systemDefault()))
        EventLog(app).add(EventKind.TASK_PROMPT_PAUSED, "Task prompts paused for 2 h, until $until: ${reason.trim().take(300)}")
        return true
    }

    private fun update(context: Context, w: TaskWindow, change: (TaskPromptRecord) -> TaskPromptRecord) {
        val store = Store(context)
        val today = Instant.ofEpochMilli(w.startMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val rs = store.records()
        val r = rs.firstOrNull { it.taskId == w.taskId && it.startMs == w.startMs } ?: TaskPromptRecord.of(w, today)
        store.saveRecords(rs.filterNot { it.taskId == w.taskId && it.startMs == w.startMs } + change(r))
    }

    /** Not over a call, navigation, a bank app, Salaat First or the camera; not over the lock screen; only with the screen on. */
    private fun blocked(context: Context): Boolean {
        if (!context.getSystemService(PowerManager::class.java).isInteractive) return true
        if (context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return true
        if (unlockedAtMs != 0L && android.os.SystemClock.elapsedRealtime() - unlockedAtMs < UNLOCK_DELAY_MS) return true
        // Casting, mirroring or a presentation screen: never shown on another screen (screen recording is not always visible to apps).
        val displays = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        if (displays.displays.size > 1 || displays.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION).isNotEmpty()) return true
        val mode = context.getSystemService(AudioManager::class.java).mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE) return true
        if (camerasInUse.isNotEmpty() || LockState(context).bankPause != null) return true
        val front = FilterService.foregroundNow ?: return false
        val bank = ConfigStore(context).load()?.filterPauseApps ?: app.lockmein.core.FILTER_PAUSE_APPS_DEFAULT
        return front in NAVIGATION || front == SALAAT_FIRST || front in CAMERAS || front in bank
    }

    /** Today's records with what is still open, and the logged days (for the MCP). */
    fun records(context: Context): List<TaskPromptRecord> = Store(context).records()

    @VisibleForTesting
    fun setTasksForTesting(context: Context, tasks: List<PlannedTask>) = Store(context).saveTasks(tasks)

    @VisibleForTesting
    fun clearForTesting(context: Context) {
        context.getSharedPreferences(Store.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        TaskPromptLog(context).clear()
    }

    /** The day's tasks, records, prompt times, the pause and the ticks waiting to reach the task app, in private preferences. */
    private class Store(context: Context) {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun tasks(): List<PlannedTask> = TaskPromptCodec.decodeTasks(prefs.getString("tasks", null))
        fun saveTasks(ts: List<PlannedTask>) = prefs.edit().putString("tasks", TaskPromptCodec.encodeTasks(ts)).commit()

        var lastTry: Long
            get() = prefs.getLong("last_try", 0)
            set(v) { prefs.edit().putLong("last_try", v).commit() }
        var fetchFailed: Boolean
            get() = prefs.getBoolean("fetch_failed", false)
            set(v) { prefs.edit().putBoolean("fetch_failed", v).commit() }

        fun records(): List<TaskPromptRecord> = TaskPromptCodec.decodeRecords(prefs.getString("records", null))
        fun saveRecords(rs: List<TaskPromptRecord>) = prefs.edit().putString("records", TaskPromptCodec.encodeRecords(rs)).commit()

        fun promptTimes(): List<Long> = prefs.getString("prompt_times", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
        fun addPromptTime(t: Long) {
            val keep = promptTimes().filter { t - it < TaskPromptRules.HOUR_MS } + t
            prefs.edit().putString("prompt_times", keep.joinToString(",")).commit()
        }

        val pausedUntil: Long get() = prefs.getLong("paused_until", 0)
        fun pausesOn(day: LocalDate): Int = if (prefs.getString("pause_day", null) == day.toString()) 1 else 0
        fun pause(day: LocalDate, until: Long) = prefs.edit().putString("pause_day", day.toString()).putLong("paused_until", until).commit()

        fun pendingDone(): Set<Long> = prefs.getStringSet("pending_done", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
        fun addPendingDone(id: Long) = prefs.edit().putStringSet("pending_done", (pendingDone() + id).map { it.toString() }.toSet()).commit()
        fun removePendingDone(id: Long) = prefs.edit().putStringSet("pending_done", (pendingDone() - id).map { it.toString() }.toSet()).commit()

        companion object { const val PREFS = "lock_task_prompt" }
    }
}

/** Every task window once it ended, one JSON line each: prompts, laters, the answer or never answered, reason, time, app in front. */
class TaskPromptLog(context: Context) {
    private val file = File(context.noBackupFilesDir, "task_prompts.log")

    @Synchronized fun add(r: TaskPromptRecord) {
        runCatching { file.parentFile?.mkdirs(); file.appendText(TaskPromptCodec.encode(r) + "\n") }
    }

    fun read(): List<TaskPromptRecord> = if (!file.exists()) emptyList() else runCatching { file.readLines().mapNotNull(TaskPromptCodec::decode) }.getOrDefault(emptyList())

    fun clear() { file.delete() }
}

/** All records, logged and still open, for one day or a range (the MCP and the reports). */
object TaskPromptHistory {
    fun all(context: Context): List<TaskPromptRecord> {
        val logged = TaskPromptLog(context).read()
        val open = TaskPrompter.records(context).filter { r -> !r.logged && logged.none { it.taskId == r.taskId && it.startMs == r.startMs } }
        return logged + open
    }

    fun on(context: Context, day: LocalDate): List<TaskPromptRecord> = all(context).filter { it.day == day.toString() }.sortedBy { it.startMs }
}
