package app.lockmein.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NightTest {
    private fun t(s: String) = Instant.parse("2026-11-28T$s:00Z")
    private fun n(s: String) = Instant.parse("2026-11-29T$s:00Z")
    private val from = t("21:00")
    private val to = n("04:00")

    @Test
    fun theNightStartsAtTheScreenOffBeforeAnHourDarkAndListsEachWake() {
        val spans = listOf(
            ScreenSpan(t("21:40"), t("21:50"), true, "chat"),
            ScreenSpan(t("21:58"), t("22:03"), true, "chat"),
            ScreenSpan(n("02:30"), n("02:31"), false, "clock"),
            ScreenSpan(n("02:31"), n("02:32"), true, "chat"),
            ScreenSpan(n("03:10"), n("03:11"), true, "video"),
        )
        val v = Night.of(spans, from, to)
        assertEquals(t("22:03"), v.lastScreenOff)
        assertEquals(n("02:31"), v.firstUnlockAfter)
        assertEquals(listOf(NightWake(n("02:30"), 120_000, listOf("clock", "chat")), NightWake(n("03:10"), 60_000, listOf("video"))), v.wakes)
    }

    @Test
    fun noScreenAtAllInTheWindowStartsTheNightAtTheEveningsLastScreenOff() {
        val v = Night.of(listOf(ScreenSpan(t("20:10"), t("20:30"), true, "chat")), from, to)
        assertEquals(t("20:30"), v.lastScreenOff)
        assertNull(v.firstUnlockAfter)
        assertEquals(emptyList(), v.wakes)
    }

    @Test
    fun aScreenThatNeverRestsForAnHourHasNoWakes() {
        val spans = (0 until 14).map { i -> ScreenSpan(t("21:00").plusSeconds(i * 1800L), t("21:00").plusSeconds(i * 1800L + 600), true, "chat") }
        val v = Night.of(spans, from, to)
        assertEquals(n("03:40"), v.lastScreenOff)
        assertEquals(emptyList(), v.wakes)
    }
}
