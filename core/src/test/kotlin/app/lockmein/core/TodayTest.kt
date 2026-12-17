package app.lockmein.core

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TodayTest {
    private val zone = ZoneId.of("Africa/Casablanca")
    private val day = LocalDate.of(2026, 12, 17) // a Thursday
    private fun at(h: Int, m: Int, plusDays: Long = 0) = day.plusDays(plusDays).atTime(h, m).atZone(zone)
    private fun iso(z: ZonedDateTime) = z.toOffsetDateTime().toString()

    private fun task(id: Long, title: String, due: ZonedDateTime?, kind: String = "task", priority: Int = 2) =
        DayTask(id = id, title = title, due = due?.let(::iso), kind = kind, priority = priority)

    private val data = DayData(
        date = day.toString(),
        tasks = listOf(
            task(158, "Testers: send the opt-in link one by one", at(19, 45), priority = 5),
            task(233, "Cook loubia in the kocotte (2 dinners)", at(19, 30)),
            task(149, "Bedtime: in bed, audio only", at(22, 0, -1), kind = "daily"),
            task(225, "Memorize the quarter hizb, 10 min", at(6, 50, -1), kind = "daily"),
            task(232, "Cook l3des in the kocotte", at(19, 30, -1)),
            task(220, "W1: money app in review", at(8, 0, 2), kind = "objective", priority = 4),
            task(226, "Top up CIH", at(13, 0, 1), priority = 3),
        ),
        suggested = listOf(226),
    )

    @Test
    fun dailyItemsFromYesterdayAreTodaysNotDecisions() {
        val p = Today.plan(data, at(18, 13))
        assertEquals(listOf(232L), p.decisions.map { it.first.id }, "only the one-off from yesterday asks for a decision")
        val line = p.line.associate { it.first.id to it.second }
        assertEquals(at(22, 0), line[149], "bedtime is tonight's at its own time")
        assertEquals(at(6, 50), line[225], "a daily item whose time passed stays in the line, late")
        assertFalse(p.line.any { it.first.isObjective }, "objectives are not items of the day")
    }

    @Test
    fun nowIsTheNextItemWithin90MinutesThenTheOneThatRang() {
        val p = Today.plan(data, at(18, 13))
        assertEquals(233L, p.now?.task?.id)
        assertEquals(Today.NowKind.TIMED, p.now?.kind)
        assertEquals(158L, p.next?.first?.id)
        val rang = Today.plan(data, at(19, 50))
        assertEquals(158L, rang.now?.task?.id, "the last item that rang stays NOW")
        assertEquals(Today.NowKind.FIRED, rang.now?.kind)
        assertTrue(rang.decisions.any { it.first.id == 233L }, "the one before it becomes a decision")
    }

    @Test
    fun anchorIsNowWhenNothingIsClose() {
        val p = Today.plan(data, at(11, 0))
        assertEquals(158L, p.now?.task?.id)
        assertEquals(Today.NowKind.ANCHOR, p.now?.kind)
    }

    @Test
    fun aFiredItemLetsGoAfterThreeHours() {
        val solo = data.copy(tasks = listOf(task(1, "Call the bank", at(10, 0))))
        assertEquals(1L, Today.plan(solo, at(12, 0)).now?.task?.id)
        val later = Today.plan(solo, at(13, 30))
        assertNull(later.now)
        assertEquals(listOf(1L), later.decisions.map { it.first.id })
    }

    @Test
    fun eveningShowsTonightAndTomorrowsFirstMove() {
        val p = Today.plan(data, at(21, 40))
        val e = assertNotNull(p.evening)
        assertEquals(listOf(149L), e.tonight.map { it.first.id })
        assertEquals(226L, e.firstMove?.first?.id)
        val afterMidnight = Today.plan(data, at(1, 0, 1), morning = LocalTime.of(6, 30))
        assertEquals(day, afterMidnight.day, "before fajr it is still the evening of the day before")
        assertNotNull(afterMidnight.evening)
        assertNull(Today.plan(data, at(21, 0)).evening, "evening starts at 21:30")
    }

    @Test
    fun answeredItemsLeaveTheDayAndResetHidesSuggestions() {
        val answered = data.copy(answersToday = listOf(DayAnswer(233, "floor_done")))
        val p = Today.plan(answered, at(18, 13))
        assertFalse(p.line.any { it.first.id == 233L })
        assertEquals(158L, p.now?.task?.id)
        assertEquals(listOf(226L), p.suggested.map { it.id })
        assertTrue(Today.plan(data.copy(mode = "reset"), at(18, 13)).suggested.isEmpty())
    }

    @Test
    fun shortTitlesKeepToSixWords() {
        assertEquals("Testers", Today.shortTitle(task(1, "Testers: once approved, send the opt-in link one by one", null)))
        assertEquals("Cook loubia in the kocotte", Today.shortTitle(task(2, "Cook loubia in the kocotte (2 dinners)", null)))
        assertEquals("Walk after work", Today.shortTitle(task(3, "Walk after work, phone at home, until maghrib", null)))
        assertEquals("Money review", Today.shortTitle(DayTask(4, "Monthly money review with the bank sheets", short = "Money review")))
    }

    @Test
    fun freeSlotsKeepAwayFromTimedItems() {
        val slots = Today.freeSlots(listOf(at(19, 30), at(19, 45)), at(17, 10))
        assertEquals(LocalTime.of(18, 0), slots.first())
        assertFalse(slots.any { it == LocalTime.of(19, 30) || it == LocalTime.of(20, 0) })
        assertTrue(slots.all { !it.isAfter(Today.EVENING_FROM) })
    }

    @Test
    fun contextRowsHavePrayersAndWorkOnWeekdays() {
        val prayers = PrayerTimes(FajrConfig(), zone).on(day)
        val rows = Today.contextRows(day, prayers)
        assertEquals(listOf("Fajr", "Work", "Dhuhr", "Asr", "Maghrib", "Work ends", "Isha").sorted(), rows.map { it.label }.sorted())
        assertFalse(Today.contextRows(LocalDate.of(2026, 12, 19), prayers).any { it.label.startsWith("Work") }, "no work on Saturday")
    }

    @Test
    fun theRelayAnswerParses() {
        val text = """{"date":"2026-12-17","time":"18:21","mode":"normal","tasks":[{"id":158,"title":"Testers","due":"2026-12-17T19:45:00Z",
            "priority":5,"kind":"task","insist":true,"floor":"link sent to 3 people","why":"W1","weight":"high","extra":1}],
            "routines":[{"id":"gym","name":"Gym","kind":"do","week":{"score":1,"target":4},"history":[{"date":"2026-12-15","state":"full"}],
            "floor_note":"20 squats"}],"daily_log":[{"task_id":149,"day":"2026-12-16","state":"missed"}],
            "week":{"days":["2026-12-13"],"bed":{"2026-12-16":true}},"answers_today":[{"task_id":1,"action":"start","reason":null}]}"""
        val d = DayData.parse(text)
        assertEquals("link sent to 3 people", d.tasks.single().floor)
        assertEquals(4, d.routines.single().week?.target)
        assertEquals("missed", Today.dailyState(d, 149, "2026-12-16"))
        assertEquals(true, d.week.bed["2026-12-16"])
        assertEquals(d, DayData.parse(d.encode()))
    }
}
