package app.lockmein

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.lockmein.core.BuildMode
import app.lockmein.core.EventKind
import app.lockmein.core.Inventory
import app.lockmein.core.LockConfig
import app.lockmein.core.PolicyPlan
import app.lockmein.core.PolicyPlanner
import java.time.Duration
import java.time.Instant

data class RunResult(val report: ApplyReport, val nextRunAt: Instant)

/**
 * One full pass: read the phone, work out the phase, apply the plan, and set the alarm for the next pass.
 * Runs on boot, on every phase change, and at least every [CHECK_EVERY] as a watchdog that repairs anything that was undone.
 */
class PolicyRunner(private val context: Context) {
    private val events = EventLog(context)

    /** The pass the alarms and the boot receiver call: does nothing unless protection was started. */
    fun runIfActive(now: Instant = TrustedClock(context).now()): RunResult? {
        val store = ConfigStore(context)
        val config = store.load()
        if (!store.protectionActive || config == null) return null
        return run(config, now)
    }

    fun run(config: LockConfig, now: Instant = TrustedClock(context).now()): RunResult {
        // The preview build only shows the screens: it is never the device owner and applies nothing.
        if (BuildConfig.PREVIEW) return RunResult(ApplyReport(emptyList()), now.plus(CHECK_EVERY))
        // One pass at a time: the alarm, a filter block and a screen can each start one, and two halves must never interleave.
        synchronized(LOCK) { return runLocked(config, now) }
    }

    private fun runLocked(config: LockConfig, now: Instant): RunResult {

        // Every pass makes sure the filter watcher runs (it may have been stopped by Android).
        FilterWatcher.start(context)
        val state = LockState(context)
        val schedule = Rules.schedule(config)
        state.noteInstalled(DeviceInventory(context).read().installed).forEach { events.add(EventKind.APP_QUARANTINED, it, now) }

        // The night bank first, so a bank that ran out or reached its hard end is closed by this very pass.
        runCatching { NightBanks.tick(context, now, fromPass = true) }
        val plan = planFor(config, now)
        val bankApps = config.nightBank.apps.toSet()
        if (plan.suspended.intersect(bankApps).isNotEmpty() && FilterService.foregroundNow in bankApps) sendHomeIfForeground(bankApps)

        // Before suspending window apps outside the daily window, send the user home if one is in foreground
        val willSuspendWindowApps = plan.suspended.intersect(config.windowApps)
        if (willSuspendWindowApps.isNotEmpty()) {
            sendHomeIfForeground(willSuspendWindowApps)
        }

        val report = PolicyApplier(context).apply(plan)
        report.dnsRefused?.let { keepWorkingDns(it, now) }
        state.noteUnsuspendable(report.unsuspendable)
        // HyperOS hides the Themes app on a phone with a device owner: shown and enabled again where Android lets us.
        runCatching { Personalize(context).restore() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { events.add(EventKind.PASS_OK, "Personalization: ${it.joinToString()}", now) }
        events.add(if (report.ok) EventKind.PASS_OK else EventKind.PASS_FAILED, report.failed.joinToString("; "), now)

        val candidates = buildList {
            schedule.nextTransition(now)?.let(::add)
            add(now.plus(CHECK_EVERY))
            addAll(state.unblocks(now).values.filter { it.isAfter(now) })
            addAll(state.filterBlocked(now).values.filter { it.isAfter(now) })
            addAll(NightBanks.alarms(context, config, now))
        }
        val next = candidates.min()
        scheduleAt(next, now)
        state.nextPassAt = next.toEpochMilli()
        return RunResult(report, next)
    }

    /**
     * Android would not take the DNS host in the settings and still holds the one it last accepted: the settings go back to that
     * host, so nothing keeps retrying a host that fails and nothing claims a DNS the phone does not use.
     */
    private fun keepWorkingDns(refusal: DnsRefusal, now: Instant) {
        val store = ConfigStore(context)
        val current = store.load() ?: return
        if (!store.protectionActive || current.dnsHost != refusal.host) return
        store.save(current.copy(dnsHost = refusal.kept))
        LockState(context).noteDnsChangeFailed(refusal.host, refusal.reason, refusal.kept, now)
        events.add(EventKind.DNS_CHANGE_FAILED, "${refusal.host}: ${refusal.reason} (code ${refusal.code}); kept ${refusal.kept}", now)
    }

    private fun sendHomeIfForeground(packages: Set<String>) {
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val isForeground = runCatching {
            val procs = am.runningAppProcesses ?: emptyList()
            procs.any { proc ->
                proc.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
                    proc.pkgList?.any { it in packages } == true
            }
        }.getOrDefault(false)

        if (isForeground) {
            val home = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(home)
        }
    }

    /** The policy that should be in force right now. The health check compares the phone against it. */
    fun planFor(
        config: LockConfig,
        now: Instant = TrustedClock(context).now(),
        filterServiceEnabled: Boolean = FilterService.isWorking(context),
        /** Planned as if these were installed too: the apps whose sites close with them (FEATURES 3.18), installed or not. */
        asIfInstalled: Set<String> = emptySet(),
    ): PolicyPlan {
        val snapshot = DeviceInventory(context).read().let { it.copy(installed = it.installed + asIfInstalled) }
        val state = LockState(context)
        val mode = if (BuildConfig.TEST_BUILD) BuildMode.TEST else BuildMode.SEALED
        val schedule = Rules.schedule(config)
        val dailyWindowOpen = schedule.inDailyWindow(now)
        return PolicyPlanner(Rules.forDevice(snapshot, context.packageName, config, state.unsuspendable), config.dnsHost.takeUnless { state.dnsFailover.isFallback }).plan(
            schedule.phaseAt(now),
            mode,
            Inventory(
                installed = snapshot.installed,
                approvedBrowsers = state.approvedBrowsers,
                quarantined = state.quarantined,
                temporarilyAllowed = state.unblocks(now).keys,
                filterBlocked = state.filterBlocked(now).keys,
                filterServiceEnabled = filterServiceEnabled,
                nightBankOpen = NightBanks.openNow(context, config, now),
            ),
            dailyWindowOpen = dailyWindowOpen,
        )
    }

    /** Set on the time-since-boot clock, which can't be changed by hand, as a delay from the trusted [now]. */
    private fun scheduleAt(at: Instant, now: Instant) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, ReapplyReceiver::class.java).setAction(ReapplyReceiver.ACTION_RUN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val millis = android.os.SystemClock.elapsedRealtime() + Duration.between(now, at).toMillis().coerceAtLeast(1_000)
        if (alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, millis, intent)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, millis, intent)
        }
    }

    /**
     * A pass that is due and has not run: Android can hold the alarm back (it did at fajr, by over 15 minutes, with the apps of
     * the night still closed). The filter watcher's beat calls this while the phone is in use and runs the pass itself.
     */
    fun overdue(now: Instant = TrustedClock(context).now()): Boolean {
        val due = LockState(context).nextPassAt
        return ConfigStore(context).protectionActive && due > 0 && now.toEpochMilli() >= due + OVERDUE_GRACE_MS
    }

    /** Stops the alarm chain, when the protection is removed. */
    fun cancelAlarm() {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.cancel(
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, ReapplyReceiver::class.java).setAction(ReapplyReceiver.ACTION_RUN),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
    }

    companion object {
        val CHECK_EVERY: Duration = Duration.ofMinutes(15)
        private val LOCK = Any()
        const val OVERDUE_GRACE_MS = 5_000L
    }
}
