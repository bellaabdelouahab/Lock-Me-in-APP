package app.lockmein

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import app.lockmein.core.EventKind
import app.lockmein.core.FilterWatch
import java.util.concurrent.Executors

/**
 * Keeps the screen filter honest. Runs on its own, apart from the filter (an accessibility service Android can switch off),
 * and closes the watched apps within seconds when the filter is switched off in Accessibility (Android tells this service at
 * once) or stops answering (no heartbeat for 15 seconds). It opens them again only when the filter is back on and has answered
 * twice. Started on boot, after an update, by every policy pass and when the app starts, while protection is on.
 *
 * Only ever closes or reopens the watched apps, the way the plan says; the 15-minute watchdog pass still repairs everything else.
 */
class FilterWatcher : Service() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var watch: FilterWatch
    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = evaluate()
    }
    private val tick = object : Runnable {
        override fun run() {
            evaluate()
            // The DNS fallback (FEATURES 3.17): on its own thread, since a probe can take seconds; it paces itself.
            if (dnsBusy.compareAndSet(false, true)) dnsWorker.execute {
                try { DnsWatch.tick(this@FilterWatcher) } catch (e: Throwable) { Log.w("DnsWatch", "tick failed", e) } finally { dnsBusy.set(false) }
            }
            // Training uploads (FEATURES 3.20): their own thread too; once a day from 09:00 on an unmetered network.
            if (trainBusy.compareAndSet(false, true)) trainWorker.execute {
                try { TrainingUpload.tick(this@FilterWatcher); RemoteLink.autoPair(this@FilterWatcher); MoodAsk.tick(this@FilterWatcher) } catch (e: Throwable) { Log.w("TrainingUpload", "tick failed", e) } finally { trainBusy.set(false) }
            }
            // The task prompt (spec of 2026-12-06): reads the tasks every 15 minutes, asks in a prompted task's window.
            TaskPrompter.tick(this@FilterWatcher)
            // The day's tasks for the task screens and their rings: every 10 minutes.
            if (System.currentTimeMillis() - TaskRepo.sync.value.fetchedAt > 10 * 60_000L && !TaskRepo.sync.value.busy) TaskRepo.refresh(this@FilterWatcher)
            passWorker.execute { runCatching { Updater.checkIfDue() } } // throttled to every 30 min; keeps the icon right overnight
            // Spec D1: an automatic bank pause ends when the bank app leaves or after 10 minutes.
            if (LockState(this@FilterWatcher).bankPause != null) passWorker.execute { runCatching { BankPauses.tick(this@FilterWatcher) } }
            else if (LockState(this@FilterWatcher).devOffForBank) passWorker.execute { runCatching { BankPauses.restoreDevOptions(this@FilterWatcher) } }
            // Other apps' accessibility services a bank pause switched off come back once no pause is running.
            if (AccessSwitch.waitingToComeBack(this@FilterWatcher).isNotEmpty())
                passWorker.execute { runCatching { AccessSwitch.restoreIfIdle(this@FilterWatcher) } }
            // A pass Android's alarm has not run yet (it can be held back): run it now, so fajr or a window opens on time.
            if (passBusy.compareAndSet(false, true)) passWorker.execute {
                try {
                    val runner = PolicyRunner(this@FilterWatcher)
                    if (runner.overdue()) runner.runIfActive()
                } catch (e: Throwable) { Log.w(TAG, "overdue pass failed", e) } finally { passBusy.set(false) }
            }
            // On the uptime clock, which pauses while the phone sleeps: no wake-ups, and waking does not look like silence.
            main.postDelayed(this, FilterWatch.BEAT_EVERY_MS)
        }
    }

    /** During a bank pause, every second (the 5 s beat made leaving it slow): ends it as soon as the bank app is left. */
    private val pauseTick = object : Runnable {
        override fun run() {
            if (LockState(this@FilterWatcher).bankPause != null) passWorker.execute { runCatching { BankPauses.tick(this@FilterWatcher) } }
            // The Saturday night bank counts to the second while a night runs (spec of 2026-12-19).
            if (NightBanks.running(this@FilterWatcher)) passWorker.execute { runCatching { NightBanks.tick(this@FilterWatcher) } }
            main.postDelayed(this, 1_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        watch = FilterWatch(startedAt = SystemClock.uptimeMillis(), wasDown = LockState(this).filterDown)
        current = watch
        running = this
        main.post(pauseTick)
        for (key in listOf(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, Settings.Secure.ACCESSIBILITY_ENABLED)) {
            contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer)
        }
        main.post(tick)
        // The MCP relay link, when the phone is paired: kept open by this always-running service.
        RemoteLink.start(this)
        TaskPrompter.start(this)
        // The phone-use log: screen on and off, unlocks (only a running receiver can hear these, not one in the manifest).
        registerReceiver(screen, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    private val screen = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val kind = when (intent.action) {
                Intent.ACTION_SCREEN_ON -> app.lockmein.core.UseKind.SCREEN_ON
                Intent.ACTION_SCREEN_OFF -> app.lockmein.core.UseKind.SCREEN_OFF
                Intent.ACTION_USER_PRESENT -> app.lockmein.core.UseKind.UNLOCK
                else -> return
            }
            PhoneUseLog(context).add(kind)
            if (kind == app.lockmein.core.UseKind.SCREEN_OFF && LockState(context).bankPause != null) {
                passWorker.execute { runCatching { BankPauses.tick(context, screenOff = true) } }
            }
            if (kind == app.lockmein.core.UseKind.UNLOCK) { CenterPrompt.onUnlock(context); TaskPrompter.onUnlock(context) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        contentResolver.unregisterContentObserver(observer)
        runCatching { unregisterReceiver(screen) }
        if (current === watch) current = null
        if (running === this) running = null
        super.onDestroy()
    }

    /** On the main thread. */
    internal fun evaluate() {
        if (!shouldRun(this)) {
            stopSelf()
            return
        }
        val state = LockState(this)
        watch.quickRecovery = state.downForBank
        val working = watch.check(SystemClock.uptimeMillis(), FilterService.isListed(this))
        if (working == !state.filterDown) return
        state.filterDown = !working
        if (!working) state.filterDownSince = System.currentTimeMillis()
        val why = if (FilterService.isListed(this)) "not answering" else "switched off in Accessibility"
        worker.execute { if (working) reopen() else close(why) }
    }

    /** Closes the watched apps the plan closes while the filter is off. A block always completes: no network, no waiting. */
    private fun close(why: String) {
        try {
            val config = ConfigStore(this).load() ?: return
            val now = TrustedClock(this).now()
            val watched = PolicyRunner(this).planFor(config, now, filterServiceEnabled = false).suspended.intersect(config.watchedNow())
            val refused = dpm().setPackagesSuspended(admin(), watched.toTypedArray(), true).toList()
            val state = LockState(this)
            // A bank pause (logged when it started), even one already over by the time the watcher saw the filter off (spec B2).
            if (state.bankPause != null || (state.downForBank && System.currentTimeMillis() - state.lastBankPauseStart in 0..BANK_OFF_WINDOW_MS)) {
                if (refused.isNotEmpty()) EventLog(this).add(EventKind.PASS_FAILED, "bank pause: closing the watched apps refused: ${refused.joinToString()}", now)
                return
            }
            LockState(this).downForBank = false
            EventLog(this).add(
                EventKind.FILTER_SERVICE_OFF,
                "screen filter $why: ${watched.size} watched apps closed${if (refused.isNotEmpty()) ", refused: ${refused.joinToString()}" else ""}",
                now,
            )
        } catch (e: Exception) {
            Log.w(TAG, "closing the watched apps failed", e)
            EventLog(this).add(EventKind.PASS_FAILED, "screen filter off, closing the watched apps failed: $e")
        }
    }

    /** Reopens only the watched apps nothing else keeps closed (the plan, with the filter working, decides). */
    private fun reopen() {
        try {
            val config = ConfigStore(this).load() ?: return
            val now = TrustedClock(this).now()
            val closed = PolicyRunner(this).planFor(config, now, filterServiceEnabled = true).suspended
            val open = config.watchedNow() - closed
            dpm().setPackagesSuspended(admin(), open.toTypedArray(), false)
            val state = LockState(this)
            if (state.downForBank) {
                // Back from a bank pause: ended by the pause itself, or by hand when it could not switch the filter on.
                state.downForBank = false
                state.bankPause?.let { BankPauses.end(this, it, app.lockmein.core.BankPause.BY_HAND) }
                EventLog(this).add(EventKind.FILTER_CLEARED, "bank pause over, screen filter answering: watched apps open again", now)
                return
            }
            val since = LockState(this).filterDownSince
            val off = if (since > 0) ", off for ${app.lockmein.core.Reports.hoursMinutes(java.time.Duration.ofMillis((now.toEpochMilli() - since).coerceAtLeast(0)))}" else ""
            EventLog(this).add(EventKind.FILTER_SERVICE_BACK, "screen filter back on and answering: watched apps open again$off", now)
        } catch (e: Exception) {
            Log.w(TAG, "reopening the watched apps failed", e)
        }
    }

    private fun dpm() = getSystemService(DevicePolicyManager::class.java)
    private fun admin() = ComponentName(this, AdminReceiver::class.java)

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen filter watch", NotificationManager.IMPORTANCE_MIN))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Lock Me In is watching the screen filter")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val TAG = "LockMeIn"
        private const val CHANNEL = "filter_watch"
        /** The filter found off this soon after a bank pause started is that pause. */
        private const val BANK_OFF_WINDOW_MS = 2 * 60_000L
        private const val NOTIFICATION_ID = 7
        private val worker = Executors.newSingleThreadExecutor()
        private val dnsWorker = Executors.newSingleThreadExecutor()
        private val dnsBusy = java.util.concurrent.atomic.AtomicBoolean(false)
        private val trainWorker = Executors.newSingleThreadExecutor()
        private val trainBusy = java.util.concurrent.atomic.AtomicBoolean(false)
        private val passWorker = Executors.newSingleThreadExecutor()
        private val passBusy = java.util.concurrent.atomic.AtomicBoolean(false)

        @Volatile
        private var current: FilterWatch? = null

        @Volatile
        private var running: FilterWatcher? = null

        /** For the emulator tests: whether the running watcher counts the filter as off (null when it is not running). */
        @androidx.annotation.VisibleForTesting
        val filterDownNow: Boolean? get() = current?.down

        /** The filter service is alive (called every 5 seconds by it). */
        fun beat() {
            val at = SystemClock.uptimeMillis()
            // Evaluated at once when the filter is counted off, so the watched apps reopen as soon as it answers (not at the next tick).
            Handler(Looper.getMainLooper()).post { current?.beat(at); if (current?.down == true) running?.evaluate() }
        }

        private fun shouldRun(context: Context): Boolean =
            !BuildConfig.PREVIEW && ConfigStore(context).protectionActive &&
                context.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(context.packageName)

        /** Starts the watcher if protection is on and it is not running yet (a second start is a no-op). */
        fun start(context: Context) {
            if (!shouldRun(context)) return
            runCatching { context.startForegroundService(Intent(context, FilterWatcher::class.java)) }
                .onFailure { Log.w(TAG, "could not start the filter watcher", it) }
        }
    }
}
