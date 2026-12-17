package app.lockmein.core

/**
 * A pause of the screen filter for a bank app (spec D1): the bank apps refuse to open while any accessibility service is on.
 * [auto] is true when the app can switch the filter back on itself (WRITE_SECURE_SETTINGS, granted once by adb); otherwise
 * the owner switches it back on by hand, and the watched apps stay closed until then.
 */
data class BankPause(val pkg: String, val startMs: Long, val auto: Boolean) {
    fun encode() = "$pkg|$startMs|$auto"

    companion object {
        /** The longest a pause lasts before the filter is switched back on, bank app in front or not. */
        const val CAP_MS = 10 * 60_000L

        const val LEFT = "left the app"
        const val SCREEN_OFF = "screen off"
        const val CAP = "10-minute cap"
        const val BY_HAND = "switched back on by hand"

        fun decode(s: String?): BankPause? {
            val p = s?.split('|') ?: return null
            return runCatching { BankPause(p[0], p[1].toLong(), p[2].toBoolean()) }.getOrNull()
        }

        /** Out of the bank app this long before the pause ends: a dialog or a crash screen is not leaving (was 5 s to 2026-12-17). */
        const val LEAVE_GRACE_MS = 1_500L

        /**
         * A bank app gone within [QUICK_EXIT_MS] of the pause starting most likely refused to start (its check ran before the
         * filter was off): the pause waits [RETRY_GRACE_MS] so the next open finds the filter already off (spec B1).
         */
        const val QUICK_EXIT_MS = 5_000L // a refusal comes within a second or two; was 20 s, which made a quick trip home wait 30 s
        const val RETRY_GRACE_MS = 30_000L

        /**
         * Why the pause should end now, or null to keep it. [foreground] is the app in front when it is known (null otherwise),
         * and [leftAtMs] when it came to the front (null: just now); [capMs] is [CAP_MS] except in the emulator tests.
         */
        fun endReason(pause: BankPause, nowMs: Long, foreground: String?, screenOff: Boolean, capMs: Long = CAP_MS, leftAtMs: Long? = null): String? {
            if (screenOff) return SCREEN_OFF
            if (foreground != null && foreground != pause.pkg) {
                val left = leftAtMs ?: nowMs
                val grace = if (left - pause.startMs < QUICK_EXIT_MS) RETRY_GRACE_MS else LEAVE_GRACE_MS
                if (nowMs - left >= grace) return LEFT
            }
            return if (nowMs - pause.startMs >= capMs) CAP else null
        }
    }
}
