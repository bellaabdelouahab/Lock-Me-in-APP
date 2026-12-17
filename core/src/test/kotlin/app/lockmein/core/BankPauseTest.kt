package app.lockmein.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BankPauseTest {
    private val pause = BankPause("bank", 1_000, auto = true)

    @Test
    fun itEndsWhenTheBankAppLeavesTheScreenGoesOffOrAfterTenMinutes() {
        assertNull(BankPause.endReason(pause, 2_000, "bank", screenOff = false))
        assertNull(BankPause.endReason(pause, 2_000, null, screenOff = false), "not knowing what is in front keeps it until the cap")
        assertNull(BankPause.endReason(pause, 2_000, "chat", screenOff = false), "just left: not yet")
        assertEquals(BankPause.LEFT, BankPause.endReason(pause, 1_000 + BankPause.QUICK_EXIT_MS + 5_000, "chat", screenOff = false, leftAtMs = 1_000 + BankPause.QUICK_EXIT_MS))
        assertEquals(BankPause.SCREEN_OFF, BankPause.endReason(pause, 2_000, "bank", screenOff = true))
        assertEquals(BankPause.CAP, BankPause.endReason(pause, 1_000 + BankPause.CAP_MS, "bank", screenOff = false))
        assertEquals(pause, BankPause.decode(pause.encode()))
        assertNull(BankPause.decode("garbage"))
    }

    @Test
    fun leavingCountsAfterOneAndAHalfSecondsOutOfTheBankApp() {
        val left = 1_000 + 60_000L // after a minute in the bank app
        assertNull(BankPause.endReason(pause, left + 1_499, "launcher", false, leftAtMs = left))
        assertEquals(BankPause.LEFT, BankPause.endReason(pause, left + 1_500, "launcher", false, leftAtMs = left))
    }

    @Test
    fun goingHomeAfterAFewSecondsInTheBankAppIsLeavingNotARefusal() {
        val left = 1_000 + 8_000L // 17 Dec: home 8 s in waited 30 s before
        assertEquals(BankPause.LEFT, BankPause.endReason(pause, left + 1_500, "com.mi.android.globallauncher", false, leftAtMs = left))
    }

    @Test
    fun aBankAppGoneAtOnceIsARefusalAndThePauseWaitsForTheNextOpen() {
        val left = 1_000 + 3_000L // crashed back to the launcher three seconds in
        assertNull(BankPause.endReason(pause, left + 5_000, "launcher", false, leftAtMs = left))
        assertNull(BankPause.endReason(pause, left + 29_999, "launcher", false, leftAtMs = left))
        assertEquals(BankPause.LEFT, BankPause.endReason(pause, left + 30_000, "launcher", false, leftAtMs = left))
        assertEquals(BankPause.CAP, BankPause.endReason(pause, 1_000 + 8_000, "launcher", false, capMs = 8_000, leftAtMs = left), "the cap still holds")
    }

    @Test
    fun theThreeBankAppsAreTheDefaultAndOnlyRemovingOneIsInstant() {
        val old = LockConfig(dnsHost = "x")
        assertEquals(setOf("com.attijariwafabank.lbankalik", "com.bankassafaa.main", "com.b3g.cih.online"), old.filterPauseApps)
        assertTrue(FilterTighten.onlyTightens(old, old.copy(filterPauseApps = old.filterPauseApps - "com.bankassafaa.main")))
        assertFalse(FilterTighten.onlyTightens(old, old.copy(filterPauseApps = old.filterPauseApps + "com.whatsapp")))
    }

    @Test
    fun theWeeklyReportListsEachPause() {
        val now = java.time.Instant.parse("2026-11-29T12:00:00Z")
        val events = listOf(
            LockEvent(now.minusSeconds(3600), EventKind.BANK_PAUSE_STARTED, "Simple"),
            LockEvent(now.minusSeconds(3400), EventKind.BANK_PAUSE_ENDED, "Simple, 3 min, left the app"),
        )
        val text = Reports.week(events, now).toText(java.time.ZoneId.of("UTC"))
        assertTrue(text.contains("Screen filter paused for a bank app: 1 times") && text.contains("Simple, 3 min, left the app"), text)
    }
}
