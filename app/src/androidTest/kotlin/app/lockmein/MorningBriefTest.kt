package app.lockmein

import androidx.test.platform.app.InstrumentationRegistry
import app.lockmein.core.EventKind
import app.lockmein.core.LockConfig
import app.lockmein.core.UseKind
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec N5: the morning brief answers in one call with every section, and stays under 8 KB on a heavy day. */
class MorningBriefTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun oneCallEverySectionAndNeverMoreThan8Kb() {
        ConfigStore(context).save(LockConfig(dnsHost = "dns.google"))
        val zone = ZoneId.systemDefault()
        val day = LocalDate.now(zone).minusDays(1)
        val log = PhoneUseLog(context)
        val events = EventLog(context)
        events.clear()
        // A heavy day: 300 tries on closed apps, a night wake at 02:30.
        val base = day.atTime(20, 0).atZone(zone).toInstant()
        log.add(UseKind.UNLOCK, "", base)
        repeat(300) { i -> log.add(UseKind.BLOCKED, "com.example.app$i", base.plusSeconds(i * 5L)) }
        log.add(UseKind.SCREEN_OFF, "", base.plusSeconds(1_600))
        val wake = day.plusDays(1).atTime(2, 30).atZone(zone).toInstant()
        log.add(UseKind.UNLOCK, "", wake); log.add(UseKind.APP, "com.whatsapp", wake.plusSeconds(5)); log.add(UseKind.SCREEN_OFF, "", wake.plusSeconds(120))
        // The log writes on its own thread: wait until every line is there.
        val start = System.currentTimeMillis()
        while ((log.read(day).count { it.kind == UseKind.BLOCKED } < 300 || log.read(day.plusDays(1)).none { it.at == wake.plusSeconds(120) }) &&
            System.currentTimeMillis() - start < 10_000) Thread.sleep(100)
        events.add(EventKind.BANK_PAUSE_STARTED, "Simple: screen filter paused", base.plusSeconds(60))
        events.add(EventKind.BANK_PAUSE_ENDED, "Simple, 0 min, left the app (to Launcher)", base.plusSeconds(90))
        events.add(EventKind.APP_QUARANTINED, "Immediate suspend on install: com.pinterest", base.plusSeconds(100))

        val out = RemoteCommands(context).run("morning_brief", buildJsonObject { put("day", day.toString()) }).getOrThrow() as JsonObject
        for (k in listOf("day", "bed", "today_so_far", "screen", "tries", "filter_blocks", "filter_service", "released", "new_installs", "rules", "notifications", "moods", "checks_not_ok", "version")) {
            assertTrue("has $k: $out", out.containsKey(k))
        }
        assertTrue("at most 8 KB, was ${out.toString().length}", out.toString().length <= 8_000)
        val tries = out["tries"]!!.jsonObject
        assertEquals(300, tries["count"]!!.jsonPrimitive.content.toInt())
        assertTrue("the rest counted: $tries", tries.containsKey("items_more"))
        val wakes = out["bed"]!!.jsonObject["night_wakes"]!!.jsonArray
        assertEquals("02:30", wakes.single().jsonObject["at"]!!.jsonPrimitive.content)
        val pause = out["filter_service"]!!.jsonObject["bank_pauses"]!!.jsonArray.single().jsonObject
        assertEquals("left the app (to Launcher)", pause["how"]!!.jsonPrimitive.content)
        assertEquals("com.pinterest", out["new_installs"]!!.jsonArray.single().jsonObject["app"]!!.jsonPrimitive.content)
        events.clear()
    }
}
