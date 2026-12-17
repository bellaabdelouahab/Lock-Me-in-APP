package app.lockmein

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import app.lockmein.core.BankPause
import app.lockmein.core.EventKind
import app.lockmein.core.Reports
import java.time.Duration

/**
 * The screen filter's pause for a bank app (spec D1). Simple, Assafa and Cih refuse to open while any accessibility service is
 * on, so while one of them is in front the filter switches itself off (disableSelf). Every watched app stays closed meanwhile:
 * FilterWatcher sees the filter off and closes them, as for any time it is off.
 *
 * Coming back on needs WRITE_SECURE_SETTINGS (Android lets no app, device owner included, switch an accessibility service on
 * otherwise; granted once by adb). With it, the filter is switched back on when the bank app leaves (seen with usage access,
 * also granted by adb) for [BankPause.LEAVE_GRACE_MS] (longer when it went at once: it refused, and the next open must find the
 * filter off), when the screen goes off, or after [BankPause.CAP_MS], whichever comes first. Without it, he switches it
 * back on by hand in Accessibility, and the watched apps stay closed until he does.
 *
 * Cih also refuses while developer options are on. With the same grant, a pause switches developer options off when they were
 * on and back on when it ends, however it ends; never on when they were off. Without the grant they are left as they are.
 */
object BankPauses {
    private const val TAG = "BankPause"

    /** Windows that come up over an app without leaving it: Android's dialogs, permission prompts, the system bars. */
    private val NOT_LEAVING = setOf("android", "com.android.systemui", "com.google.android.permissioncontroller", "com.android.permissioncontroller")

    /** Emulator tests shorten the cap. */
    @Volatile
    var capMsForTesting: Long? = null

    /** Emulator tests: behave as without the adb grant (revoking it would kill the app's process). */
    @Volatile
    var noGrantForTesting = false

    fun canSwitchBackOn(context: Context): Boolean = !noGrantForTesting &&
        context.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    /** From the filter, when [pkg] came to the front. True when the filter is pausing itself (it must stop at once). */
    fun shouldPause(context: Context, pkg: String): Boolean {
        val state = LockState(context)
        val config = ConfigStore(context).load() ?: return false
        if (pkg != state.bankCapped) state.bankCapped = null
        if (BuildConfig.PREVIEW || !ConfigStore(context).protectionActive) return false
        if (pkg !in config.filterPauseApps || pkg == state.bankCapped || state.bankPause != null) return false
        val pause = BankPause(pkg, System.currentTimeMillis(), canSwitchBackOn(context))
        state.bankPause = pause
        state.downForBank = true
        state.lastBankPauseStart = pause.startMs
        devOptionsOff(context)
        val othersOff = AccessSwitch.offForBank(context)
        // Logged here, once per pause: the watcher may not see the filter off at all when a pause follows another (spec B2).
        EventLog(context).add(
            EventKind.BANK_PAUSE_STARTED,
            "${DeviceInventory(context).label(pkg).ifBlank { pkg }}: screen filter paused, watched apps closed, " +
                (if (pause.auto) "back on when it leaves, the screen goes off or after 10 min" else "switch it back on by hand in Accessibility") +
                (if (othersOff.isNotEmpty()) "; accessibility off for ${othersOff.joinToString(", ")} until it ends" else ""),
        )
        return true
    }

    /** From the watcher's beat and the screen-off broadcast: ends an automatic pause when its time has come. */
    fun tick(context: Context, screenOff: Boolean = false) {
        val state = LockState(context)
        val pause = state.bankPause ?: return
        if (!pause.auto) return
        val seen = foreground(context, pause.startMs)
        val front = seen?.first
        val reason = BankPause.endReason(pause, System.currentTimeMillis(), front, screenOff, capMsForTesting ?: BankPause.CAP_MS, seen?.second) ?: return
        end(context, pause, if (reason == BankPause.LEFT && front != null) "$reason (to ${DeviceInventory(context).label(front).ifBlank { front }})" else reason)
        if (reason == BankPause.CAP) state.bankCapped = pause.pkg
        if (!switchFilterOn(context)) {
            EventLog(context).add(EventKind.PASS_FAILED, "bank pause: could not switch the screen filter back on; the watched apps stay closed")
        }
    }

    /** Logs the end of [pause] and clears it. */
    fun end(context: Context, pause: BankPause, reason: String) {
        LockState(context).bankPause = null
        restoreDevOptions(context)
        AccessSwitch.restore(context)
        val took = Reports.hoursMinutes(Duration.ofMillis((System.currentTimeMillis() - pause.startMs).coerceAtLeast(0)))
        EventLog(context).add(EventKind.BANK_PAUSE_ENDED, "${DeviceInventory(context).label(pause.pkg).ifBlank { pause.pkg }}, $took, $reason")
    }

    /** Developer options as Android has them now (Settings.Global.DEVELOPMENT_SETTINGS_ENABLED). */
    fun devOptionsOn(context: Context): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** At the start of a pause: developer options off when they are on and the grant allows it, remembered to switch back on. */
    private fun devOptionsOff(context: Context) {
        if (!canSwitchBackOn(context) || !devOptionsOn(context)) return
        val state = LockState(context)
        runCatching {
            state.devOffForBank = true
            Settings.Global.putInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
        }.onFailure {
            Log.w(TAG, "switching developer options off failed", it)
            state.devOffForBank = false
        }
    }

    /**
     * Developer options back on when a pause switched them off. Called when a pause ends, and on every watcher beat with no
     * pause running, so a pause cut short (the app killed, the phone restarted) still gives them back.
     */
    fun restoreDevOptions(context: Context) {
        val state = LockState(context)
        if (!state.devOffForBank || state.bankPause != null) return
        runCatching {
            Settings.Global.putInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 1)
            state.devOffForBank = false
        }.onFailure { Log.w(TAG, "switching developer options back on failed", it) }
    }

    /** Adds the filter back to Android's enabled accessibility services. Needs WRITE_SECURE_SETTINGS. */
    private fun switchFilterOn(context: Context): Boolean = runCatching {
        val me = ComponentName(context, FilterService::class.java).flattenToString()
        val r = context.contentResolver
        val list = Settings.Secure.getString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty().split(':').filter { it.isNotBlank() }
        if (list.none { ComponentName.unflattenFromString(it) == ComponentName.unflattenFromString(me) }) {
            Settings.Secure.putString(r, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + me).joinToString(":"))
        }
        Settings.Secure.putInt(r, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        true
    }.onFailure { Log.w(TAG, "switching the filter back on failed", it) }.getOrDefault(false)

    /** The app last brought to the front since [sinceMs] and when, from usage access when it was granted (null when unknown). */
    private fun foreground(context: Context, sinceMs: Long): Pair<String, Long>? {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = runCatching { ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), context.packageName) }.getOrNull()
        if (mode != AppOpsManager.MODE_ALLOWED) return null
        // Only what came to the front after the pause began: the bank app itself came just before it.
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(sinceMs, System.currentTimeMillis())
        val e = UsageEvents.Event()
        var last: Pair<String, Long>? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED && e.packageName != context.packageName && e.packageName !in NOT_LEAVING) {
                if (last?.first != e.packageName) last = e.packageName to e.timeStamp
            }
        }
        return last
    }
}
