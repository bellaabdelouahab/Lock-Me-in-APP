package app.lockmein

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityManager
import app.lockmein.core.EventKind

/**
 * Other apps' accessibility services, off while chosen apps are open (2026-12-17, his ask: some apps, banks among them, refuse
 * to work while another app's accessibility service is on). On the Accessibility switch page he picks the services to track and
 * the apps that switch them off. The filter sees every app change: entering a chosen app switches the tracked services that are
 * on off; leaving it for an app not chosen switches them back on. A bank pause does the same for the bank apps. If anything is
 * cut short (the app killed, the phone restarted), the watcher's beat gives them back once no chosen app and no pause is
 * running, as for developer options. Needs the WRITE_SECURE_SETTINGS grant the filter's own return uses; without it nothing is
 * touched. The filter's own service is never listed: it keeps its own rules.
 */
object AccessSwitch {
    private const val TAG = "AccessSwitch"
    private const val PREFS = "lock_access_switch"
    private const val TRACKED = "tracked"
    private const val APPS = "apps"
    private const val ACTIVE = "active_app"
    private const val OFF = "off_now"

    data class Service(val component: String, val app: String, val pkg: String, val on: Boolean, val tracked: Boolean)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(c: String) = ComponentName.unflattenFromString(c)?.flattenToString() ?: c
    private fun enabled(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').filter { it.isNotBlank() }

    fun tracked(context: Context): Set<String> = prefs(context).getStringSet(TRACKED, emptySet()).orEmpty()
    fun waitingToComeBack(context: Context): Set<String> = prefs(context).getStringSet(OFF, emptySet()).orEmpty()

    /** Every accessibility service installed, but the filter's own, with whether it is on and tracked. */
    fun services(context: Context): List<Service> {
        val me = ComponentName(context, FilterService::class.java).flattenToString()
        val on = enabled(context).map(::key).toSet()
        val tracked = tracked(context)
        val pm = context.packageManager
        return context.getSystemService(AccessibilityManager::class.java).installedAccessibilityServiceList.mapNotNull { info ->
            val si = info.resolveInfo?.serviceInfo ?: return@mapNotNull null
            val c = ComponentName(si.packageName, si.name).flattenToString()
            if (c == me) return@mapNotNull null
            val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(si.packageName, 0)).toString() }.getOrDefault(si.packageName)
            Service(c, app, si.packageName, c in on || c in waitingToComeBack(context), c in tracked)
        }.sortedWith(compareBy({ !it.on }, { it.app.lowercase() }))
    }

    /** The apps that switch the tracked services off while they are in front. */
    fun apps(context: Context): Set<String> = prefs(context).getStringSet(APPS, emptySet()).orEmpty()
    fun setApp(context: Context, pkg: String, on: Boolean) {
        prefs(context).edit().putStringSet(APPS, apps(context).let { if (on) it + pkg else it - pkg }).commit()
    }
    fun activeApp(context: Context): String? = prefs(context).getString(ACTIVE, null)

    /** From the filter at each app change. */
    fun onForeground(context: Context, pkg: String) {
        val active = activeApp(context)
        if (pkg in apps(context)) {
            if (active == null) {
                prefs(context).edit().putString(ACTIVE, pkg).commit()
                val off = switchOff(context)
                if (off.isNotEmpty()) EventLog(context).add(EventKind.ACCESS_SWITCH,
                    "${label(context, pkg)} opened: accessibility off for ${off.joinToString(", ")}")
            }
        } else if (active != null) {
            prefs(context).edit().remove(ACTIVE).commit()
            val back = restore(context)
            if (back.isNotEmpty()) EventLog(context).add(EventKind.ACCESS_SWITCH, "${label(context, active)} left: accessibility back on for ${back.joinToString(", ")}")
        }
    }

    fun setTracked(context: Context, component: String, on: Boolean) {
        val now = tracked(context).let { if (on) it + key(component) else it - key(component) }
        prefs(context).edit().putStringSet(TRACKED, now).commit()
    }

    /** At the start of a bank pause. */
    fun offForBank(context: Context): List<String> = switchOff(context)

    /** The tracked services that are on go off, remembered to come back. Returns their app names. */
    private fun switchOff(context: Context): List<String> {
        if (!BankPauses.canSwitchBackOn(context)) return emptyList()
        val tracked = tracked(context)
        if (tracked.isEmpty()) return emptyList()
        return runCatching {
            val list = enabled(context)
            val off = list.filter { key(it) in tracked }
            if (off.isEmpty()) return emptyList()
            // Remembered before the change, so a crash right after still brings them back.
            prefs(context).edit().putStringSet(OFF, waitingToComeBack(context) + off.map(::key)).commit()
            Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                list.filterNot { key(it) in tracked }.joinToString(":"))
            off.map { label(context, it) }
        }.onFailure { Log.w(TAG, "switching tracked services off failed", it) }.getOrDefault(emptyList())
    }

    /** Every beat: back on when nothing holds them off any more (a pause or a chosen app cut short). */
    fun restoreIfIdle(context: Context) {
        if (LockState(context).bankPause != null || activeApp(context) != null) return
        restore(context)
    }

    /** The services switched off, back on. Returns their app names. */
    fun restore(context: Context): List<String> {
        val off = waitingToComeBack(context)
        if (off.isEmpty() || LockState(context).bankPause != null) return emptyList()
        return runCatching {
            // All of them, installed or not: Android skips a service that is gone, and comes back to it if it is reinstalled.
            val list = enabled(context)
            val back = off.filter { list.none { e -> key(e) == it } }
            if (back.isNotEmpty()) {
                Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + back).joinToString(":"))
                Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }
            prefs(context).edit().remove(OFF).commit()
            back.map { label(context, it) }
        }.onFailure { Log.w(TAG, "switching tracked services back on failed", it) }.getOrDefault(emptyList())
    }

    private fun label(context: Context, component: String): String {
        val pkg = ComponentName.unflattenFromString(component)?.packageName ?: return component
        return DeviceInventory(context).label(pkg).ifBlank { pkg }
    }
}
