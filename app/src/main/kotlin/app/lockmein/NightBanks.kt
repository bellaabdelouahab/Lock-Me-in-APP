package app.lockmein

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import app.lockmein.core.BankEffect
import app.lockmein.core.EventKind
import app.lockmein.core.LockConfig
import app.lockmein.core.NightBank
import app.lockmein.core.NightBankState
import java.time.Instant
import java.time.ZoneId

/**
 * The Saturday night bank on the phone (spec of 2026-12-19). [NightBank] holds the rules; this keeps the night's state, counts
 * while a bank app is on screen (every second from the filter watcher, and on every policy pass), warns, and closes the bank
 * apps at 0 minutes or at the hard end. Time on screen is counted on the elapsed clock (nobody can set it) and the hard end goes
 * by the network clock, so changing the phone's clock changes neither.
 */
object NightBanks {
    private const val CHANNEL = "night_bank"
    private const val NOTIFY_ID = 47_100

    /** Windows that come up over an app without leaving it: they keep the count as it was. */
    private val NOT_LEAVING = setOf("android", "com.android.systemui", "com.google.android.permissioncontroller", "com.android.permissioncontroller")

    private val zone: ZoneId get() = ZoneId.systemDefault()

    @Volatile private var lastElapsed = 0L
    private val LOCK = Any()

    fun state(context: Context): NightBankState? = LockState(context).nightBank

    /** The bank apps open now, for the policy plan. */
    fun openNow(context: Context, config: LockConfig, now: Instant): Set<String> =
        NightBank.openNow(config, zone, state(context), now)

    /** A night is started and not over: the watcher ticks every second. */
    fun running(context: Context): Boolean = state(context)?.ended == false

    fun canStart(context: Context, config: LockConfig, now: Instant): Boolean =
        ConfigStore(context).protectionActive && NightBank.canStart(config, zone, state(context), now)

    /** "Use Saturday bank": opens the bank apps for the night. No code, no friend, no wait. Returns what to tell him. */
    fun start(context: Context, now: Instant = TrustedClock(context).now()): String {
        val config = ConfigStore(context).load() ?: return "No settings yet."
        synchronized(LOCK) {
            val s = NightBank.start(config, zone, state(context), now) ?: return "The bank is not open now."
            LockState(context).nightBank = s
            lastElapsed = SystemClock.elapsedRealtime()
            EventLog(context).add(EventKind.BANK_STARTED, line(context, config, s), now)
        }
        PolicyRunner(context).runIfActive(now)
        // Straight into the (first) bank app, as the button says.
        config.nightBank.apps.firstNotNullOfOrNull { context.packageManager.getLaunchIntentForPackage(it) }?.let {
            runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        return "Bank started: ${config.nightBank.minutes} min, counted only while it is open."
    }

    private fun line(context: Context, config: LockConfig, s: NightBankState) =
        config.nightBank.apps.joinToString(", ") { DeviceInventory(context).label(it).ifBlank { it } } + ": " + NightBank.detail(config, s)

    /** Whether a bank app is on screen now: the screen on and unlocked, and one in front. Null: keep what it was (a dialog over it). */
    private fun bankInFront(context: Context, config: LockConfig): Boolean? {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (power?.isInteractive != true || keyguard?.isKeyguardLocked == true) return false
        val front = FilterService.foregroundNow ?: return false
        if (front in NOT_LEAVING) return null
        return front in config.nightBank.apps
    }

    /**
     * One step of the count. From the watcher every second while a night runs, and from every policy pass ([fromPass]: the pass
     * itself then closes the apps, so no second pass is started).
     */
    fun tick(context: Context, now: Instant = TrustedClock(context).now(), fromPass: Boolean = false) {
        val config = ConfigStore(context).load() ?: return
        var close: String? = null
        synchronized(LOCK) {
            val state = state(context) ?: return
            if (state.ended) return
            val elapsedNow = SystemClock.elapsedRealtime()
            // The first step after a restart has no last time: it counts nothing. A long gap (the phone asleep) is capped.
            val elapsed = if (lastElapsed == 0L || elapsedNow < lastElapsed) 0L else (elapsedNow - lastElapsed).coerceAtMost(MAX_STEP_MS)
            lastElapsed = elapsedNow
            val front = bankInFront(context, config) ?: state.inFront
            val (next, effects) = NightBank.step(config, zone, state, now, elapsed, front)
            if (next != state) LockState(context).nightBank = next
            for (e in effects) when (e) {
                is BankEffect.Log -> EventLog(context).add(e.kind, line(context, config, next), e.at)
                is BankEffect.WarnLow -> notify(context, "Saturday bank: ${e.minutesLeft} min left", "It closes at 0, or at ${config.nightBank.hardEnd}.")
                is BankEffect.WarnEnd -> notify(context, "Saturday bank ends at ${config.nightBank.hardEnd}", "In ${NightBank.END_WARN_MINUTES} minutes, with ${e.minutesLeft} min left.")
                is BankEffect.Close -> close = e.reason
            }
        }
        val reason = close ?: return
        notify(context, if (reason == NightBank.EXHAUSTED) "Saturday bank used" else "Saturday bank ended at ${config.nightBank.hardEnd}", "Closed for the night.")
        if (FilterService.foregroundNow in config.nightBank.apps) {
            runCatching { context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        if (!fromPass) PolicyRunner(context).runIfActive(now)
    }

    /** The moments a pass must run for the bank (the warning before the hard end, the hard end). */
    fun alarms(context: Context, config: LockConfig, now: Instant): List<Instant> = NightBank.alarms(config, zone, state(context), now)

    /** The phone's own browsers (anything that opens web links) and its video and photo apps: never bank apps either. */
    fun deviceRefused(context: Context): Set<String> {
        val pm = context.packageManager
        val browsers = runCatching {
            pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")), PackageManager.MATCH_ALL).map { it.activityInfo.packageName }
        }.getOrDefault(emptyList())
        val media = runCatching {
            pm.getInstalledApplications(0).filter { it.category == ApplicationInfo.CATEGORY_VIDEO || it.category == ApplicationInfo.CATEGORY_IMAGE }.map { it.packageName }
        }.getOrDefault(emptyList())
        return (browsers + media).toSet()
    }

    @android.annotation.SuppressLint("MissingPermission") // checked first
    private fun notify(context: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Saturday bank", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(
            context, NOTIFY_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = Notification.Builder(context, CHANNEL).setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(text)
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { nm.notify(NOTIFY_ID, n) }
    }

    private const val MAX_STEP_MS = 10_000L
}
