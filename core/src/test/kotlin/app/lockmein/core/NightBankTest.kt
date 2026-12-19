package app.lockmein.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Saturday night bank, spec of 2026-12-19: its acceptance tests, at the level of the rules. */
class NightBankTest {
    private val zone = ZoneId.of("Africa/Casablanca")
    private val wa = "com.whatsapp"
    private val config = LockConfig(
        dnsHost = "abc123.dns.nextdns.io",
        nightStart = "21:30",
        nightClosed = setOf(wa),
        nightBank = NightBankConfig(enabled = true),
    )
    private val saturday = LocalDate.of(2027, 1, 2)
    private fun at(date: LocalDate, h: Int, m: Int) = LocalDateTime.of(date, java.time.LocalTime.of(h, m)).atZone(zone).toInstant()

    /** Runs the count minute by minute from [from] for [minutes], with a bank app in front or not. */
    private fun run(s0: NightBankState, from: java.time.Instant, minutes: Int, front: Boolean, c: LockConfig = config): Pair<NightBankState, List<BankEffect>> {
        var s = s0
        val all = ArrayList<BankEffect>()
        val (first, e0) = NightBank.step(c, zone, s, from, 0, front)
        s = first; all += e0
        for (i in 1..minutes) {
            val (n, e) = NightBank.step(c, zone, s, from.plusSeconds(60L * i), 60_000, front)
            s = n; all += e
        }
        return s to all
    }

    private val rules = AppRules("app.lockmein", null, emptySet(), nightClosed = setOf(wa), protectedPackages = emptySet(), windowApps = emptySet())
    private fun suspended(open: Set<String>) = PolicyPlanner(rules, null).plan(Phase.NIGHT, BuildMode.TEST, Inventory(setOf(wa), nightBankOpen = open)).suspended

    @Test
    fun `1 Saturday 21-45 before starting, WhatsApp stays closed`() {
        val now = at(saturday, 21, 45)
        assertEquals(emptySet(), NightBank.openNow(config, zone, null, now))
        assertEquals(setOf(wa), suspended(NightBank.openNow(config, zone, null, now)))
        assertTrue(NightBank.canStart(config, zone, null, now))
    }

    @Test
    fun `2 and 3 started at 22-00, 30 min used then away pauses at 60 left, and it reopens without a tap`() {
        val start = at(saturday, 22, 0)
        val s0 = assertNotNull(NightBank.start(config, zone, null, start))
        assertEquals(setOf(wa), NightBank.openNow(config, zone, s0, start))
        assertEquals(emptySet(), suspended(NightBank.openNow(config, zone, s0, start)))
        val (s1, e1) = run(s0, start, 30, front = true)
        assertTrue(e1.any { it is BankEffect.Log && it.kind == EventKind.BANK_RESUMED })
        val (s2, e2) = NightBank.step(config, zone, s1, at(saturday, 22, 30), 0, false)
        assertEquals(60, NightBank.minutesLeft(config, s2))
        assertTrue(e2.any { it is BankEffect.Log && it.kind == EventKind.BANK_PAUSED })
        // Away for half an hour: nothing counted.
        val (s3, _) = run(s2, at(saturday, 22, 31), 29, front = false)
        assertEquals(60, NightBank.minutesLeft(config, s3))
        assertEquals(setOf(wa), NightBank.openNow(config, zone, s3, at(saturday, 23, 0)))
        assertFalse(NightBank.canStart(config, zone, s3, at(saturday, 23, 0)))
    }

    @Test
    fun `4 and 5 a warning at 10 left, then at 0 it closes and cannot start again`() {
        val s0 = NightBank.start(config, zone, null, at(saturday, 22, 20))!!
        val (s, effects) = run(s0, at(saturday, 22, 20), 90, front = true)
        assertEquals(1, effects.count { it is BankEffect.WarnLow })
        assertEquals(10L, (effects.first { it is BankEffect.WarnLow } as BankEffect.WarnLow).minutesLeft)
        assertTrue(effects.any { it is BankEffect.Close && it.reason == NightBank.EXHAUSTED })
        assertTrue(s.ended)
        assertEquals(emptySet(), NightBank.openNow(config, zone, s, at(saturday, 23, 51)))
        assertFalse(NightBank.canStart(config, zone, s, at(saturday, 23, 51)))
    }

    @Test
    fun `6 started at 23-40 with 90 left, everything closes at 00-00`() {
        val s0 = NightBank.start(config, zone, null, at(saturday, 23, 40))!!
        val (s, effects) = run(s0, at(saturday, 23, 40), 25, front = true)
        assertTrue(effects.any { it is BankEffect.WarnEnd })
        val end = effects.filterIsInstance<BankEffect.Log>().single { it.kind == EventKind.BANK_HARD_END }
        assertEquals(at(saturday.plusDays(1), 0, 0), end.at)
        assertEquals(NightBank.HARD_END, s.endReason)
        assertEquals(20, s.usedMs / 60_000)
    }

    @Test
    fun `7 and 8 no button on Sunday 00-30, Friday or Monday night`() {
        assertFalse(NightBank.canStart(config, zone, null, at(saturday.plusDays(1), 0, 30)))
        assertFalse(NightBank.canStart(config, zone, null, at(saturday.minusDays(1), 22, 0)))
        assertFalse(NightBank.canStart(config, zone, null, at(saturday.plusDays(2), 22, 0)))
        assertFalse(NightBank.canStart(config, zone, null, at(saturday, 21, 0)), "before the night start")
        assertFalse(NightBank.canStart(config.copy(nightBank = NightBankConfig(enabled = false)), zone, null, at(saturday, 22, 0)))
    }

    @Test
    fun `9 Claude, Instagram, Brave and MX Player are refused as bank apps`() {
        for (pkg in listOf("com.anthropic.claude", "com.instagram.android", "com.brave.browser", "com.mxtech.videoplayer.ad", "com.google.android.youtube", "org.telegram.messenger", "com.miui.gallery")) {
            val bad = config.copy(nightBank = config.nightBank.copy(apps = listOf(wa, pkg)))
            assertTrue(ConfigRules.problems(bad).isNotEmpty(), pkg)
            assertFailsWith<IllegalArgumentException>(pkg) { RemoteSettings.apply(config, "night_bank_apps", "$wa,$pkg") }
        }
        assertTrue(ConfigRules.problems(config).isEmpty())
        // A window app or a phone-known browser too.
        assertNotNull(NightBank.refused("com.example.x", config.copy(windowApps = setOf("com.example.x"))))
        assertNotNull(NightBank.refused("com.example.y", config, extra = setOf("com.example.y")))
    }

    @Test
    fun `10 more minutes is a request, fewer applies at once`() {
        val more = RemoteSettings.apply(config, "night_bank_minutes", "120")
        assertFalse(Tighten.onlyTightens(config, more))
        val fewer = RemoteSettings.apply(config, "nightBank.minutes", "60")
        assertEquals(60, fewer.nightBank.minutes)
        assertTrue(Tighten.onlyTightens(config, fewer))
        val off = config.copy(nightBank = NightBankConfig(enabled = false))
        assertTrue(Tighten.onlyTightens(config, off))
        assertFalse(Tighten.onlyTightens(off, config), "turning it on opens the phone up")
        assertFalse(Tighten.onlyTightens(config, RemoteSettings.apply(config, "night_bank_hard_end", "00:30")))
        assertTrue(Tighten.onlyTightens(config, RemoteSettings.apply(config, "night_bank_hard_end", "23:30")))
        assertFalse(Tighten.onlyTightens(config, RemoteSettings.apply(config, "night_bank_days", "FRI,SAT")))
        assertFalse(Tighten.onlyTightens(config, RemoteSettings.apply(config, "night_bank_apps", "com.whatsapp,org.thoughtcrime.securesms")))
        // A bank change mixed with something else that loosens is not instant.
        assertFalse(Tighten.onlyTightens(config, fewer.copy(nightStart = "22:00")))
    }

    @Test
    fun `11 the count goes by elapsed time and the hard end by the network clock`() {
        val s0 = NightBank.start(config, zone, null, at(saturday, 22, 0))!!
        // The phone's own clock jumped back an hour: the step only sees the network time and the elapsed time.
        val (s1, _) = NightBank.step(config, zone, s0.copy(inFront = true), at(saturday, 22, 10), 600_000, true)
        assertEquals(10, s1.usedMs / 60_000)
        assertNull(s1.endedAtMs)
    }

    @Test
    fun `the hard end must be in the night`() {
        assertTrue(ConfigRules.problems(config.copy(nightBank = config.nightBank.copy(hardEnd = "04:00"))).isNotEmpty())
        assertTrue(ConfigRules.problems(config.copy(nightBank = config.nightBank.copy(hardEnd = "21:00"))).isNotEmpty())
        assertTrue(ConfigRules.problems(config.copy(nightBank = config.nightBank.copy(hardEnd = "02:30"))).isEmpty())
    }

    @Test
    fun `the summary reads a night back from its events`() {
        val evs = listOf(
            LockEvent(at(saturday, 22, 0), EventKind.BANK_STARTED, "used 0 min, 90 min left"),
            LockEvent(at(saturday, 22, 30), EventKind.BANK_PAUSED, "used 30 min, 60 min left"),
            LockEvent(at(saturday.plusDays(1), 0, 0), EventKind.BANK_HARD_END, "used 75 min, 15 min left"),
        )
        val s = assertNotNull(NightBank.summary(evs, saturday, zone))
        assertEquals(75, s.usedMinutes)
        assertEquals(NightBank.HARD_END, s.endReason)
        assertNull(NightBank.summary(evs, saturday.plusDays(1), zone))
    }

    @Test
    fun `an old settings file without the bank loads with it off`() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(ConfigCodec.encode(config)) as kotlinx.serialization.json.JsonObject
        val text = kotlinx.serialization.json.JsonObject(obj - "nightBank").toString()
        assertFalse(ConfigCodec.decode(text).nightBank.enabled)
    }
}
