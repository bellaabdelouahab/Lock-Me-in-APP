package app.lockmein

import android.content.Context
import app.lockmein.core.DailyEntry
import app.lockmein.core.DayData
import app.lockmein.core.DayTask
import app.lockmein.core.RoutineDay
import app.lockmein.core.RoutineInfo
import app.lockmein.core.RoutineToday
import app.lockmein.core.RoutineWeek
import app.lockmein.core.WeekInfo
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A day of sample tasks for the preview build's screenshots and the emulator tests (never live data): shaped like his real
 * Thursday of 2026-12-17, with titles changed where they were personal.
 */
object TaskDemo {
    val zone: ZoneId = ZoneId.of("Africa/Casablanca")

    fun day(today: LocalDate = LocalDate.now(zone)): DayData {
        fun at(h: Int, m: Int, plus: Long = 0) = today.plusDays(plus).atTime(h, m).atZone(zone).toOffsetDateTime().toString()
        val week0 = today.minusDays(((today.dayOfWeek.value % 7)).toLong())
        val days = (0..6).map { week0.plusDays(it.toLong()).toString() }
        fun hist(vararg s: String) = s.mapIndexed { i, st -> RoutineDay(today.minusDays((s.size - 1 - i).toLong()).toString(), st) }
        return DayData(
            date = today.toString(),
            time = "18:13",
            zone = zone.id,
            mode = "normal",
            tasks = listOf(
                DayTask(158, "Testers: once approved, send the opt-in link one by one", due = at(19, 45), priority = 5, insist = true,
                    floor = "link sent to 3 people", why = "W1: 12 opted in by Sunday", weight = "high", labels = listOf("outward")),
                DayTask(233, "Cook loubia in the kocotte (2 dinners)", due = at(19, 30), priority = 2, place = "home",
                    floor = "beans in the pot", labels = listOf("home")),
                DayTask(149, "Bedtime: in bed, audio only, screen away", due = at(22, 0, -1), kind = "daily", insist = true, bedtime = true),
                DayTask(159, "Good night to everyone: close every chat", due = at(21, 30, -1), kind = "daily"),
                DayTask(208, "Brush teeth after isha", due = at(21, 55, -1), kind = "daily", place = "home", floor = "2 minutes"),
                DayTask(225, "Memorize the quarter hizb, 10 min", due = at(6, 50, -1), kind = "daily", place = "home", floor = "3 verses"),
                DayTask(224, "Walk after work, phone at home, until maghrib", due = at(17, 15, -1), kind = "daily", place = "out",
                    floor = "10 minutes outside"),
                DayTask(232, "Cook l3des in the kocotte (2 dinners)", due = at(19, 30, -1), place = "home"),
                DayTask(231, "Yousef: the week's shop (on the walk)", due = at(17, 15, -1), place = "out", priority = 3),
                DayTask(226, "Top up CIH before the payment on the 21st", due = at(13, 0, 1), priority = 3, floor = "the transfer sent"),
                DayTask(204, "Money app: read the forecast fix spec", due = at(9, 45, 2), priority = 3, place = "home", floor = "read part 0 only"),
                DayTask(220, "W1: money app in review by Mon, 12 testers opted in", due = at(8, 0, 2), kind = "objective", priority = 4),
                DayTask(221, "W2: asleep by 23:00 on the band, 5 of 7", due = at(8, 0, 2), kind = "objective", priority = 4),
                DayTask(222, "W3: gym 4 of 4, meal plan set", due = at(8, 0, 2), kind = "objective", priority = 4),
                DayTask(7, "90 day review: tell a serious friend", due = at(8, 30, 8), kind = "milestone", priority = 4),
                DayTask(26, "Buy the travel neck pillow for jadda", priority = 2),
                DayTask(140, "Pick two French tutors to message", priority = 1, place = "home"),
                DayTask(179, "Data Science final exam: pay one month and take it", priority = 4, place = "home"),
                DayTask(194, "Move Self Discovery to the personal account", priority = 2),
            ),
            suggested = listOf(226, 204),
            routines = listOf(
                RoutineInfo("gym", "Gym", streak = 1, best = 20, floorNote = "20 squats + 10 push-ups",
                    today = RoutineToday(today.toString(), "scheduled", false), week = RoutineWeek(1, 4),
                    history = hist("off", "off", "missed", "full", "open", "open", "open")),
                RoutineInfo("clean", "Clean days", kind = "abstain", best = 61, day = 3, breaks = listOf(today.minusDays(3).toString())),
                RoutineInfo("no-watching", "No watching", kind = "abstain", best = 11, day = 8),
            ),
            dailyLog = listOf(149L, 159L, 208L, 225L, 224L).flatMap { id ->
                (1..6).map { back ->
                    val state = when ((id + back) % 5) { 0L -> "missed"; 1L -> "floor"; else -> "done" }
                    DailyEntry(id, today.minusDays(back.toLong()).toString(), state)
                }
            },
            week = WeekInfo(days, bed = days.filter { it < today.toString() }.associateWith { it.hashCode() % 3 != 0 },
                anchor = days.filter { it < today.toString() }.associateWith { it.hashCode() % 2 == 0 }),
        )
    }

    /** The preview build draws its task screens from this day at 18:13. */
    fun seed(context: Context, clock: String? = null) {
        val today = LocalDate.now(zone)
        val time = clock?.let { LocalTime.parse(it) } ?: LocalTime.of(18, 13)
        TaskRepo.clockForTesting = { ZonedDateTime.of(today, time, zone) }
        TaskRepo.setForTesting(context, day(today))
    }
}
