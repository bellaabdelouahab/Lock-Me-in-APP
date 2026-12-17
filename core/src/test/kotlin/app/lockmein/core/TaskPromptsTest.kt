package app.lockmein.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TaskPromptsTest {
    private val zone = ZoneId.of("Africa/Casablanca")
    private val day = LocalDate.parse("2026-12-06")
    private fun ms(hhmm: String) = LocalDateTime.of(day, LocalTime.parse(hhmm)).atZone(zone).toInstant().toEpochMilli()
    private fun local(m: Long) = java.time.Instant.ofEpochMilli(m).atZone(zone).toLocalTime()
    private val min = 60_000L

    private val anchor = PlannedTask(202, "Tester list: 15 names", ms("18:30"), 5, listOf("home"), "W2.\n\nSteps:\n1. Floor, 10 min: read the help page.\n2. 15 min: more")
    private val bedtime = PlannedTask(149, "Bedtime: in bed, audio only", ms("22:00"), 2, emptyList(), "")
    private val goodNight = PlannedTask(159, "Good night to everyone", ms("21:30"), 2)
    private val plain = PlannedTask(193, "Morning check-in", ms("07:15"), 2)

    private fun windows(vararg ts: PlannedTask) = TaskWindows.of(ts.toList(), day, zone)

    @Test
    fun onlyAnchorsPromptLabelledAndBedtimeAsk() {
        val labelled = PlannedTask(5, "Call", ms("10:00"), 3, listOf("prompt"))
        val ws = windows(anchor, bedtime, goodNight, plain, labelled)
        assertEquals(listOf(5L, 202L, 149L), ws.map { it.taskId })
        assertEquals("Floor, 10 min: read the help page.", ws.single { it.taskId == 202L }.floor)
    }

    @Test
    fun windowIsThirtyMinutesOrItsOwnLengthCutByTheNextTask() {
        assertEquals(ms("19:00"), windows(anchor).single().endMs)
        assertEquals(ms("19:15"), windows(anchor.copy(labels = listOf("45min"))).single().endMs)
        assertEquals(ms("19:30"), windows(anchor.copy(description = "Minutes: 60")).single().endMs)
        val next = PlannedTask(9, "Next thing", ms("18:45"), 2)
        assertEquals(ms("18:45"), windows(anchor, next).single().endMs)
    }

    @Test
    fun doneOtherDaysAndBareDatesAreNotWindows() {
        assertTrue(windows(anchor.copy(done = true)).isEmpty())
        assertTrue(windows(anchor.copy(dueMs = ms("18:30") + 86_400_000)).isEmpty())
        assertTrue(windows(anchor.copy(dueMs = ms("23:59"))).isEmpty())
    }

    @Test
    fun asksAtTheStartThenEveryFifteenMinutes() {
        val w = windows(anchor)
        assertNull(TaskPromptRules.due(ms("18:29"), local(ms("18:29")), w, emptyList(), emptyList(), 0))
        val first = TaskPromptRules.due(ms("18:30"), local(ms("18:30")), w, emptyList(), emptyList(), 0)
        assertEquals(202L, first?.taskId)
        val r = TaskPromptRules.shown(TaskPromptRecord.of(w.single(), day), ms("18:30"))
        assertNull(TaskPromptRules.due(ms("18:40"), local(ms("18:40")), w, listOf(r), listOf(ms("18:30")), 0))
        assertEquals(202L, TaskPromptRules.due(ms("18:45"), local(ms("18:45")), w, listOf(r), listOf(ms("18:30")), 0)?.taskId)
        assertNull(TaskPromptRules.due(ms("19:00"), local(ms("19:00")), w, listOf(r), listOf(ms("18:30")), 0), "the window is over")
    }

    @Test
    fun twoLatersThenOnlyAReason() {
        val w = windows(anchor)
        var r = TaskPromptRules.shown(TaskPromptRecord.of(w.single(), day), ms("18:30"))
        r = TaskPromptRules.snoozed(r, ms("18:30"), 5)
        assertNull(TaskPromptRules.due(ms("18:34"), local(ms("18:34")), w, listOf(r), emptyList(), 0))
        assertEquals(202L, TaskPromptRules.due(ms("18:35"), local(ms("18:35")), w, listOf(r), emptyList(), 0)?.taskId, "a later of 5 asks again after 5")
        r = TaskPromptRules.shown(r, ms("18:35"))
        r = TaskPromptRules.snoozed(r, ms("18:35"), 15)
        assertFalse(TaskPromptRules.canSnooze(r))
        assertFailsWith<IllegalArgumentException> { TaskPromptRules.snoozed(r, ms("18:50"), 5) }
        assertFailsWith<IllegalArgumentException> { TaskPromptRules.answered(r, TaskAnswer.NOT_NOW, ms("18:50"), null) }
        assertFailsWith<IllegalArgumentException> { TaskPromptRules.answered(r, TaskAnswer.NOT_NOW, ms("18:50"), null, TaskReason.OTHER, " ") }
        val closed = TaskPromptRules.answered(r, TaskAnswer.NOT_NOW, ms("18:50"), "com.instagram.android", TaskReason.OTHER, "visiting family")
        assertEquals("visiting family", closed.reasonText)
        assertNull(TaskPromptRules.due(ms("18:55"), local(ms("18:55")), w, listOf(closed), emptyList(), 0))
    }

    @Test
    fun doingItNowOwesOneMoreOnlyAfterAWindowApp() {
        val w = windows(anchor)
        var r = TaskPromptRules.answered(TaskPromptRules.shown(TaskPromptRecord.of(w.single(), day), ms("18:30")), TaskAnswer.DOING, ms("18:30"), null)
        assertNull(TaskPromptRules.due(ms("18:50"), local(ms("18:50")), w, listOf(r), emptyList(), 0))
        r = TaskPromptRules.windowAppOpened(r, ms("18:51"))
        assertEquals(202L, TaskPromptRules.due(ms("18:51"), local(ms("18:51")), w, listOf(r), emptyList(), 0)?.taskId)
        r = TaskPromptRules.shown(r, ms("18:51"))
        assertNull(TaskPromptRules.due(ms("18:52"), local(ms("18:52")), w, listOf(r), emptyList(), 0))
        r = TaskPromptRules.windowAppOpened(r, ms("18:55"))
        assertNull(TaskPromptRules.due(ms("18:56"), local(ms("18:56")), w, listOf(r), emptyList(), 0), "only one more")
    }

    @Test
    fun pauseHourCapAndLateHoursHoldItBack() {
        val w = windows(anchor)
        assertNull(TaskPromptRules.due(ms("18:30"), local(ms("18:30")), w, emptyList(), emptyList(), ms("18:30") + TaskPromptRules.PAUSE_MS))
        val six = (0 until 6).map { ms("18:00") + it * 5 * min }
        assertNull(TaskPromptRules.due(ms("18:30"), local(ms("18:30")), w, emptyList(), six, 0))
        val late = windows(anchor.copy(dueMs = ms("21:35")), bedtime)
        assertNull(TaskPromptRules.due(ms("21:40"), local(ms("21:40")), late, emptyList(), emptyList(), 0))
        assertEquals(149L, TaskPromptRules.due(ms("22:00"), local(ms("22:00")), late, emptyList(), emptyList(), 0)?.taskId)
        assertTrue(TaskPromptRules.canPause(0))
        assertFalse(TaskPromptRules.canPause(1))
    }

    @Test
    fun anUnansweredWindowIsLoggedAsNeverAnswered() {
        val r = TaskPromptRules.snoozed(TaskPromptRules.shown(TaskPromptRecord.of(windows(anchor).single(), day), ms("18:30")), ms("18:30"), 15)
        assertNull(TaskPromptRules.ended(r, ms("18:59")))
        val logged = TaskPromptRules.ended(r, ms("19:00"))!!
        assertEquals(TaskAnswer.NEVER_ANSWERED, logged.answer)
        assertEquals(1, logged.prompts)
        assertEquals(1, logged.snoozes)
        assertNull(TaskPromptRules.ended(logged, ms("19:05")), "logged once")
        val d = TaskPromptDay.of(day, listOf(logged))
        assertEquals(false, d.anchorAnswered)
        assertTrue(TaskPromptDay.text(listOf(d)).contains("never answered 1"))
    }

    @Test
    fun relayRowsBecomeTasksAndRecordsRoundTrip() {
        val text = """{"tasks":[{"id":202,"title":"Tester list","due":"2026-12-06T18:30:00Z","priority":5,"labels":["home"],"description":"1. Floor, 10 min: x"},
            {"id":3,"title":"no due"},{"id":4,"title":"offset","due":"2026-12-06T19:30:00+01:00"}]}"""
        val ts = TaskPromptCodec.fromRelay(text)
        assertEquals(listOf(202L, 4L), ts.map { it.id })
        assertEquals(ts[0].dueMs, ts[1].dueMs)
        val r = TaskPromptRecord.of(TaskWindows.of(ts, day, ZoneId.of("UTC")).first(), day)
        assertEquals(listOf(r), TaskPromptCodec.decodeRecords(TaskPromptCodec.encodeRecords(listOf(r))))
    }

    @Test
    fun notNowHidesForThirtyMinutesWithoutASkipAndComesBackPastTheWindow() {
        val ws = windows(anchor)
        val w = ws.single()
        val r = TaskPromptRules.shown(TaskPromptRecord.of(w, day), ms("18:30"))
        val hidden = TaskPromptRules.hidden(r, ms("18:40"))
        assertEquals(1, hidden.hides)
        assertEquals(0, hidden.snoozes)
        assertNull(hidden.answer)
        assertNull(TaskPromptRules.due(ms("18:55"), local(ms("18:55")), ws, listOf(hidden), emptyList(), 0))
        // The window ended at 19:00; the hidden prompt still asks at 19:10, then the stretched window closes at 19:25.
        assertEquals(w, TaskPromptRules.due(ms("19:10"), local(ms("19:10")), ws, listOf(hidden), emptyList(), 0))
        assertNull(TaskPromptRules.ended(hidden, ms("19:20")))
        assertEquals(TaskAnswer.NEVER_ANSWERED, TaskPromptRules.ended(hidden, ms("19:25"))!!.answer)
    }

    @Test
    fun laterTakesThirtyMinutesTooAndAPrivateLabelHidesTheTitle() {
        val r = TaskPromptRecord.of(windows(anchor).single(), day)
        assertEquals(ms("19:00"), TaskPromptRules.snoozed(r, ms("18:30"), 30).snoozedUntilMs)
        assertTrue(windows(anchor.copy(labels = listOf("private"))).single().private)
        assertFalse(windows(anchor).single().private)
    }
}
