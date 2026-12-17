package app.lockmein.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The phone's task screens (docs/PLAN-TASKS.md, docs/MERGE-DECISIONS.md): what the relay's /phone/day answers, and the rules of
 * the Today screen, ported from My Day's 28 Nov redesign (now.ts) with the merge decisions:
 * - D1: a daily item (a repeating daily task) is never a decision; missed ones close themselves at night (server).
 * - O5: evening from 21:30 to fajr (one clock with the rest of Lock Me In), not My Day's fixed 21:00 to 05:00.
 * - O6: prayer times and work hours as grey rows in the day line.
 */
@Serializable
data class DayTask(
    val id: Long,
    val title: String,
    val notes: String = "",
    val due: String? = null,
    val done: Boolean = false,
    val priority: Int = 0,
    val list: Int = 1,
    val labels: List<String> = emptyList(),
    @SerialName("repeat_days") val repeatDays: Double? = null,
    val reminders: Int = 0,
    val kind: String = "task",
    val short: String = "",
    val place: String = "",
    val floor: String = "",
    val insist: Boolean = false,
    val why: String? = null,
    val weight: String? = null,
    val locked: Boolean = false,
    val bedtime: Boolean = false,
    @SerialName("done_at") val doneAt: String? = null,
) {
    val isDaily get() = kind == "daily"
    val isObjective get() = kind == "objective"
    val isMilestone get() = kind == "milestone"
    val isAnchor get() = priority >= 5
}

@Serializable
data class RoutineToday(val date: String? = null, val kind: String? = null, val done: Boolean = false)

@Serializable
data class RoutineWeek(val score: Int? = null, val target: Int? = null)

@Serializable
data class RoutineDay(val date: String? = null, val state: String? = null)

@Serializable
data class RoutineInfo(
    val id: String,
    val name: String,
    val kind: String = "do",
    val streak: Int? = null,
    val best: Int? = null,
    val day: Int? = null,
    @SerialName("floor_note") val floorNote: String? = null,
    @SerialName("level_today") val levelToday: String? = null,
    val today: RoutineToday? = null,
    val week: RoutineWeek? = null,
    val history: List<RoutineDay> = emptyList(),
    val breaks: List<String> = emptyList(),
) {
    val isBreakOnly get() = kind == "abstain"
}

@Serializable
data class DailyEntry(@SerialName("task_id") val taskId: Long, val day: String, val state: String)

@Serializable
data class WeekInfo(val days: List<String> = emptyList(), val bed: Map<String, Boolean> = emptyMap(), val anchor: Map<String, Boolean> = emptyMap())

@Serializable
data class DayAnswer(
    @SerialName("task_id") val taskId: Long,
    val action: String,
    val reason: String? = null,
    val words: String? = null,
    @SerialName("new_time") val newTime: String? = null,
    val at: String? = null,
    val source: String? = null,
)

@Serializable
data class DayData(
    val date: String,
    val time: String = "",
    val zone: String = "Africa/Casablanca",
    val mode: String = "normal",
    val tasks: List<DayTask> = emptyList(),
    @SerialName("done_today") val doneToday: List<DayTask> = emptyList(),
    val suggested: List<Long> = emptyList(),
    val routines: List<RoutineInfo> = emptyList(),
    @SerialName("daily_log") val dailyLog: List<DailyEntry> = emptyList(),
    val week: WeekInfo = WeekInfo(),
    @SerialName("answers_today") val answersToday: List<DayAnswer> = emptyList(),
) {
    companion object {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = true }
        fun parse(text: String): DayData = json.decodeFromString(serializer(), text)
    }

    fun encode(): String = json.encodeToString(serializer(), this)
}

/** A grey, not tappable row of the day line: a prayer, work hours. */
data class ContextRow(val at: LocalTime, val label: String)

object Today {
    const val NOW_AHEAD_MIN = 90L
    /** A task whose time came stays NOW until the next one's time, or this long at most. */
    const val FIRED_HOLD_MIN = 180L
    const val MAX_DECISIONS = 3
    val EVENING_FROM: LocalTime = LocalTime.of(21, 30)
    val WORK_FROM: LocalTime = LocalTime.of(9, 0)
    val WORK_TO: LocalTime = LocalTime.of(18, 0)
    val PLACES = listOf("home", "out", "office", "parents")
    val REASONS = listOf(
        "not_today" to "Not today, still want it",
        "no_time" to "No time today",
        "blocked" to "Blocked",
        "dont_want" to "Don't want it any more",
        "other" to "Other",
    )

    fun due(t: DayTask, zone: ZoneId): ZonedDateTime? {
        val raw = t.due ?: return null
        val d = runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(zone) }
            .recoverCatching { java.time.LocalDateTime.parse(raw).atZone(zone) }
            .recoverCatching { LocalDate.parse(raw.take(10)).atTime(23, 59).atZone(zone) }
            .getOrNull() ?: return null
        return if (d.year < 1900) null else d
    }

    /** A real clock time, not the 23:59 "some time that day" marker. */
    fun hasTime(d: ZonedDateTime?): Boolean = d != null && !(d.hour == 23 && d.minute == 59)

    /** At most [words] words: the set short title, else the title without brackets, cut at an early colon or a comma. */
    fun shortTitle(t: DayTask, words: Int = 6): String {
        if (t.short.isNotBlank()) return t.short.take(30)
        var s = t.title.replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").trim()
        val colon = s.indexOf(':')
        if (colon in 1..24) s = s.substring(0, colon)
        s = s.split(Regex("""[,;]|\s[-–—]\s""")).first().trim()
        val w = s.split(Regex("""\s+"""))
        return if (w.size > words) w.take(words).joinToString(" ") else s.ifEmpty { t.title.take(30) }
    }

    enum class NowKind { FIRED, TIMED, ANCHOR }

    data class NowItem(val task: DayTask, val at: ZonedDateTime?, val kind: NowKind)

    data class Evening(val tonight: List<Pair<DayTask, ZonedDateTime>>, val firstMove: Pair<DayTask, ZonedDateTime>?)

    data class Plan(
        val day: LocalDate,
        val now: NowItem?,
        val next: Pair<DayTask, ZonedDateTime>?,
        /** Open timed items of the day in time order (objectives out). Daily items whose time passed stay here, marked late. */
        val line: List<Pair<DayTask, ZonedDateTime>>,
        /** Anchors of the day with no clock time. */
        val untimedAnchors: List<DayTask>,
        val anchors: List<DayTask>,
        /** One-off tasks left from earlier days, and today's that rang before the current one: each asks Done, New time or Drop. */
        val decisions: List<Pair<DayTask, ZonedDateTime>>,
        val evening: Evening?,
        val suggested: List<DayTask>,
        val objectives: List<DayTask>,
    )

    /** The day the screen is about: after midnight and before [morning] (fajr) it is still the evening of the day before. */
    fun dayOf(now: ZonedDateTime, morning: LocalTime): LocalDate =
        if (now.toLocalTime().isBefore(morning)) now.toLocalDate().minusDays(1) else now.toLocalDate()

    fun isEvening(now: ZonedDateTime, morning: LocalTime): Boolean =
        !now.toLocalTime().isBefore(EVENING_FROM) || now.toLocalTime().isBefore(morning)

    fun plan(data: DayData, now: ZonedDateTime, morning: LocalTime = LocalTime.of(5, 0)): Plan {
        val zone = now.zone
        val day = dayOf(now, morning)
        val from = day.atStartOfDay(zone)
        val to = from.plusDays(1)
        // Off today: done, floor done, dropped or put to tomorrow here, and daily items logged done, floor or skipped for the day.
        val doneHere = data.answersToday.filter {
            it.action == "done" || it.action == "floor_done" || it.action == "drop" || (it.action == "not_now" && it.reason == "not_today")
        }.map { it.taskId }.toSet() +
            data.dailyLog.filter { it.day == day.toString() && it.state in setOf("done", "floor", "skipped") }.map { it.taskId }
        val open = data.tasks.filter { !it.done && it.id !in doneHere && !it.isObjective && !it.isMilestone }
        // A daily item still dated on an earlier day (the night roll has not run yet) is today's at its own clock time.
        val dated = open.mapNotNull { t ->
            val d = due(t, zone) ?: return@mapNotNull null
            if (t.isDaily && d.isBefore(from)) t to d.toLocalTime().atDate(day).atZone(zone) else t to d
        }
        val todays = dated.filter { (_, d) -> !d.isBefore(from) && d.isBefore(to) }
        val line = todays.filter { (_, d) -> hasTime(d) }.sortedWith(compareBy({ it.second }, { it.first.id }))
        val anchors = todays.map { it.first }.filter { it.isAnchor }
        val fired = line.filter { (_, d) -> !d.isAfter(now) }
        val ahead = line.filter { (_, d) -> d.isAfter(now) }
        val last = fired.lastOrNull()?.takeIf { (_, d) ->
            val nextAt = ahead.firstOrNull()?.second
            Duration.between(d, now).toMinutes() < FIRED_HOLD_MIN && (nextAt == null || now.isBefore(nextAt))
        }
        val earlier = dated.filter { (t, d) -> !t.isDaily && d.isBefore(from) }
        val firedBefore = fired.filter { (t, _) -> !t.isDaily && t.id != last?.first?.id }
        val decisions = (earlier + firedBefore).sortedWith(compareBy({ it.second }, { it.first.id }))
        val decisionIds = decisions.map { it.first.id }.toSet()
        val nowItem = when {
            last != null -> NowItem(last.first, last.second, NowKind.FIRED)
            ahead.firstOrNull()?.let { Duration.between(now, it.second).toMinutes() <= NOW_AHEAD_MIN } == true ->
                NowItem(ahead.first().first, ahead.first().second, NowKind.TIMED)
            anchors.isNotEmpty() -> {
                val a = anchors.firstOrNull { a -> line.none { it.first.id == a.id && it.second.isBefore(now) } } ?: anchors.first()
                NowItem(a, line.firstOrNull { it.first.id == a.id }?.second, NowKind.ANCHOR)
            }
            else -> null
        }
        val next = ahead.firstOrNull { it.first.id != nowItem?.task?.id }
        val evening = if (isEvening(now, morning)) {
            val tonight = line.filter { (t, d) -> !d.isBefore(now) || (!d.toLocalTime().isBefore(EVENING_FROM) && t.id !in decisionIds) }.take(3)
            val firstMove = dated.filter { (_, d) -> hasTime(d) && !d.isBefore(to) && d.isBefore(to.plusDays(1)) && d.isAfter(now) }
                .minByOrNull { it.second }
            Evening(tonight, firstMove)
        } else null
        val byId = data.tasks.associateBy { it.id }
        val suggested = if (data.mode == "reset") emptyList() else data.suggested.mapNotNull { byId[it] }
            .filter { !it.done && it.id !in doneHere && it.id !in todays.map { p -> p.first.id } }.take(3)
        return Plan(
            day = day,
            now = nowItem,
            next = next,
            line = line.filter { it.first.id !in decisionIds },
            untimedAnchors = todays.filter { (t, d) -> t.isAnchor && !hasTime(d) && t.id != nowItem?.task?.id }.map { it.first },
            anchors = anchors,
            decisions = decisions,
            evening = evening,
            suggested = suggested,
            objectives = data.tasks.filter { it.isObjective && !it.done },
        )
    }

    /** Grey rows: the five prayers, and work hours on Monday to Friday. */
    fun contextRows(day: LocalDate, prayers: PrayerTimes.Day?): List<ContextRow> = buildList {
        prayers?.let {
            add(ContextRow(it.fajr, "Fajr")); add(ContextRow(it.dhuhr, "Dhuhr")); add(ContextRow(it.asr, "Asr"))
            add(ContextRow(it.maghrib, "Maghrib")); add(ContextRow(it.isha, "Isha"))
        }
        if (day.dayOfWeek != DayOfWeek.SATURDAY && day.dayOfWeek != DayOfWeek.SUNDAY) {
            add(ContextRow(WORK_FROM, "Work")); add(ContextRow(WORK_TO, "Work ends"))
        }
    }.sortedBy { it.at }

    /** Free start times for "New time": every half hour from 30 minutes on, up to 21:30, at least 45 minutes from anything timed. */
    fun freeSlots(line: List<ZonedDateTime>, now: ZonedDateTime, max: Int = 6): List<LocalTime> {
        val out = mutableListOf<LocalTime>()
        var t = now.plusMinutes(30).withSecond(0).withNano(0)
        t = if (t.minute < 30) t.withMinute(30) else t.plusHours(1).withMinute(0)
        val end = now.toLocalDate().atTime(EVENING_FROM).atZone(now.zone)
        while (!t.isAfter(end) && out.size < max) {
            if (line.none { kotlin.math.abs(Duration.between(it, t).toMinutes()) < 45 }) out += t.toLocalTime()
            t = t.plusMinutes(30)
        }
        return out
    }

    /** A daily item's state on a day: done, floor, missed, skipped, or null (open, or not logged). */
    fun dailyState(data: DayData, taskId: Long, day: String): String? = data.dailyLog.lastOrNull { it.taskId == taskId && it.day == day }?.state

    /** The day's line for the greeting: how many of today's own items are done. */
    fun doneCount(data: DayData): Int = data.doneToday.count { !it.isObjective } +
        data.answersToday.filter { it.action == "done" || it.action == "floor_done" }.map { it.taskId }.toSet()
            .count { id -> data.doneToday.none { it.id == id } }
}
