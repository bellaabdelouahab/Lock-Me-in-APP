package app.lockmein.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The Saturday night bank (spec of 2026-12-19, D-2026-12-19-2): on a bank night, from the night start to [hardEnd], [minutes] of
 * [apps], spent only while one of them is on screen. Off until a request turns it on (turning it on opens the phone up).
 */
@Serializable
data class NightBankConfig(
    val enabled: Boolean = false,
    /** The nights it runs, by the evening they start: MON..SUN. "SAT" is Saturday night into Sunday. */
    val days: List<String> = listOf("SAT"),
    val minutes: Int = 90,
    val apps: List<String> = listOf("com.whatsapp"),
    /** "HH:mm": after the night start the same evening, or up to 03:00 the next morning. */
    val hardEnd: String = "00:00",
    val warnAtMinutesLeft: Int = 10,
)

/** One bank night: the evening it starts on and its bounds. */
data class BankNight(val date: LocalDate, val start: Instant, val end: Instant)

/** What happened to a bank night so far. Kept by the app between runs; [night] is the evening's date. */
@Serializable
data class NightBankState(
    val night: String,
    val startedAtMs: Long,
    val usedMs: Long = 0,
    /** A bank app was on screen at the last step. */
    val inFront: Boolean = false,
    val endedAtMs: Long? = null,
    /** [NightBank.EXHAUSTED] or [NightBank.HARD_END]. */
    val endReason: String? = null,
    val warnedLow: Boolean = false,
    val warnedEnd: Boolean = false,
) {
    val ended: Boolean get() = endedAtMs != null
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun decode(text: String?): NightBankState? = text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/** What a step asks the app to do: log, warn, close the bank apps. */
sealed interface BankEffect {
    data class Log(val kind: EventKind, val at: Instant) : BankEffect
    /** [minutesLeft] of the bank left: the low warning. */
    data class WarnLow(val minutesLeft: Long) : BankEffect
    /** The hard end comes in 5 minutes with minutes still left. */
    data class WarnEnd(val minutesLeft: Long) : BankEffect
    /** The bank is over: close the bank apps now. */
    data class Close(val reason: String) : BankEffect
}

object NightBank {
    const val EXHAUSTED = "exhausted"
    const val HARD_END = "hard end"
    const val END_WARN_MINUTES = 5L
    /** The latest a hard end may be, the next morning. */
    val LATEST_END: LocalTime = LocalTime.of(3, 0)
    val DAYS = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

    /**
     * Apps that can never be bank apps, whatever the settings say (spec rule 7): Claude, Telegram, YouTube and its variants,
     * Instagram, Facebook, TikTok, video players and galleries. Browsers, window apps and blocked apps are refused too.
     */
    val NEVER: Set<String> = setOf(
        "com.anthropic.claude",
        "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram", "org.telegram.plus",
        "com.google.android.youtube", "com.google.android.apps.youtube.music", "com.google.android.apps.youtube.kids",
        "com.google.android.apps.youtube.creator", "app.revanced.android.youtube", "com.vanced.android.youtube",
        "com.instagram.android", "com.instagram.lite", "com.instagram.barcelona",
        "com.facebook.katana", "com.facebook.lite", "com.facebook.orca", "com.facebook.mlite",
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.zhiliaoapp.musically.go", "com.ss.android.ugc.aweme",
        "com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro", "com.miui.videoplayer", "org.videolan.vlc",
        "com.miui.gallery", "com.google.android.apps.photos", "com.sec.android.gallery3d", "com.android.gallery3d",
    )
    private val NEVER_WORDS = listOf("anthropic", "telegram", "youtube", "instagram", "facebook", "tiktok", "musically", "ugc.trill",
        "gallery", "videoplayer", "video", "mxtech", "vlc", "player", "browser", "chrome", "firefox", "opera")

    /** Why [pkg] can't be a bank app, or null when it can. [extra] adds what the phone knows (its browsers, video and photo apps). */
    fun refused(pkg: String, config: LockConfig, extra: Set<String> = emptySet()): String? {
        val p = pkg.lowercase()
        return when {
            pkg in NEVER || NEVER_WORDS.any { it in p } -> "$pkg can never be a bank app."
            pkg in KnownBrowsers.ALL || pkg in config.openBrowsers() -> "$pkg is a browser: never a bank app."
            pkg in config.windowApps -> "$pkg is a window app: never a bank app."
            pkg in config.alwaysBlocked -> "$pkg is blocked for good: never a bank app."
            pkg in extra -> "$pkg is a browser, video or photo app: never a bank app."
            else -> null
        }
    }

    /** Minutes from the night start to the hard end (1 to the minutes until 03:00), or null when the hard end is not in the night. */
    fun endOffsetMinutes(nightStart: String, hardEnd: String): Int? {
        val s = runCatching { LocalTime.parse(nightStart) }.getOrNull() ?: return null
        val e = runCatching { LocalTime.parse(hardEnd) }.getOrNull() ?: return null
        val off = Math.floorMod(e.toSecondOfDay() / 60 - s.toSecondOfDay() / 60, 1440)
        val latest = Math.floorMod(LATEST_END.toSecondOfDay() / 60 - s.toSecondOfDay() / 60, 1440)
        return off.takeIf { it in 1..latest }
    }

    fun problems(config: LockConfig, extra: Set<String> = emptySet()): List<String> = buildList {
        val b = config.nightBank
        if (b.minutes !in 1..240) add("The night bank's minutes must be 1 to 240.")
        if (b.warnAtMinutesLeft !in 1..60) add("The night bank's warning must be 1 to 60 minutes before it runs out.")
        if (b.days.isEmpty() || b.days.any { it !in DAYS }) add("The night bank's days must be from ${DAYS.joinToString()}.")
        if (runCatching { LocalTime.parse(b.hardEnd) }.isFailure) add("The night bank's hard end is not a time like 00:00.")
        else if (endOffsetMinutes(config.nightStart, b.hardEnd) == null) add("The night bank's hard end must come after the night start and no later than 03:00.")
        if (b.enabled && b.apps.isEmpty()) add("The night bank needs at least one app.")
        b.apps.firstNotNullOfOrNull { refused(it, config, extra) }?.let(::add)
    }

    /** The bank night [now] falls in, or null (not enabled, not a bank day, outside its hours). */
    fun nightAt(config: LockConfig, zone: ZoneId, now: Instant): BankNight? {
        val b = config.nightBank
        if (!b.enabled) return null
        val off = endOffsetMinutes(config.nightStart, b.hardEnd) ?: return null
        val start = LocalTime.parse(config.nightStart)
        val today = now.atZone(zone).toLocalDate()
        for (date in listOf(today, today.minusDays(1))) {
            if (DAYS[date.dayOfWeek.value - 1] !in b.days) continue
            val from = ZonedDateTime.of(date, start, zone)
            val night = BankNight(date, from.toInstant(), from.plusMinutes(off.toLong()).toInstant())
            if (now >= night.start && now < night.end) return night
        }
        return null
    }

    /** The bank night of [state], even after its end (for its bounds), or null when the settings no longer give one that evening. */
    fun nightOf(config: LockConfig, zone: ZoneId, state: NightBankState): BankNight? {
        val off = endOffsetMinutes(config.nightStart, config.nightBank.hardEnd) ?: return null
        val date = runCatching { LocalDate.parse(state.night) }.getOrNull() ?: return null
        val from = ZonedDateTime.of(date, LocalTime.parse(config.nightStart), zone)
        return BankNight(date, from.toInstant(), from.plusMinutes(off.toLong()).toInstant())
    }

    private fun bankMs(config: LockConfig) = config.nightBank.minutes * 60_000L

    /** Whether the "Use bank" button shows: a bank night, and this night's bank not started yet. */
    fun canStart(config: LockConfig, zone: ZoneId, state: NightBankState?, now: Instant): Boolean {
        val night = nightAt(config, zone, now) ?: return false
        return state?.night != night.date.toString()
    }

    /** The bank apps open now: started this night, not ended, minutes left, before the hard end. */
    fun openNow(config: LockConfig, zone: ZoneId, state: NightBankState?, now: Instant): Set<String> {
        state ?: return emptySet()
        val night = nightAt(config, zone, now) ?: return emptySet()
        if (state.night != night.date.toString() || state.ended || state.usedMs >= bankMs(config)) return emptySet()
        return config.nightBank.apps.toSet()
    }

    fun start(config: LockConfig, zone: ZoneId, state: NightBankState?, now: Instant): NightBankState? {
        if (!canStart(config, zone, state, now)) return null
        return NightBankState(nightAt(config, zone, now)!!.date.toString(), now.toEpochMilli())
    }

    fun minutesLeft(config: LockConfig, state: NightBankState): Long =
        ((bankMs(config) - state.usedMs).coerceAtLeast(0) + 59_999) / 60_000

    /**
     * One step of the count: [elapsedMs] since the last step (on a clock nobody can set), whether a bank app is on screen now,
     * [now] on the network clock. Returns the new state and what to do. Pure, so the rules are tested here.
     */
    fun step(config: LockConfig, zone: ZoneId, state: NightBankState, now: Instant, elapsedMs: Long, bankInFront: Boolean): Pair<NightBankState, List<BankEffect>> {
        if (state.ended) return state to emptyList()
        val night = nightOf(config, zone, state) ?: return state.copy(endedAtMs = now.toEpochMilli(), endReason = HARD_END, inFront = false) to
            listOf(BankEffect.Log(EventKind.BANK_HARD_END, now), BankEffect.Close(HARD_END))
        val effects = ArrayList<BankEffect>()
        var s = state
        // Time on screen since the last step counts only if a bank app was in front for it.
        if (s.inFront) s = s.copy(usedMs = (s.usedMs + elapsedMs.coerceAtLeast(0)).coerceAtMost(bankMs(config)))
        val total = bankMs(config)
        val left = total - s.usedMs
        if (!config.nightBank.enabled || now >= night.end) {
            val at = if (now >= night.end) night.end else now
            return s.copy(endedAtMs = at.toEpochMilli(), endReason = HARD_END, inFront = false) to
                (effects + BankEffect.Log(EventKind.BANK_HARD_END, at) + BankEffect.Close(HARD_END))
        }
        if (left <= 0) {
            return s.copy(endedAtMs = now.toEpochMilli(), endReason = EXHAUSTED, inFront = false) to
                (effects + BankEffect.Log(EventKind.BANK_EXHAUSTED, now) + BankEffect.Close(EXHAUSTED))
        }
        if (bankInFront != s.inFront) {
            effects += BankEffect.Log(if (bankInFront) EventKind.BANK_RESUMED else EventKind.BANK_PAUSED, now)
            s = s.copy(inFront = bankInFront)
        }
        if (!s.warnedLow && left <= config.nightBank.warnAtMinutesLeft * 60_000L) {
            s = s.copy(warnedLow = true)
            effects += BankEffect.WarnLow(minutesLeft(config, s))
        }
        if (!s.warnedEnd && now >= night.end.minusSeconds(END_WARN_MINUTES * 60)) {
            s = s.copy(warnedEnd = true)
            effects += BankEffect.WarnEnd(minutesLeft(config, s))
        }
        return s to effects
    }

    /** The next moments a pass must run for the bank: 5 minutes before the hard end and the hard end. */
    fun alarms(config: LockConfig, zone: ZoneId, state: NightBankState?, now: Instant): List<Instant> {
        if (state == null || state.ended) return emptyList()
        val night = nightOf(config, zone, state) ?: return emptyList()
        return listOf(night.end.minusSeconds(END_WARN_MINUTES * 60), night.end).filter { it.isAfter(now) }
    }

    /** "used 30 min, 60 min left": the detail of every bank event, read back by [Summary]. */
    fun detail(config: LockConfig, state: NightBankState): String =
        "used ${state.usedMs / 60_000} min, ${minutesLeft(config, state)} min left"

    /**
     * Whether going from [old] to [new] only makes the bank stricter (or changes nothing that opens the phone): off, fewer
     * minutes, an earlier hard end, fewer days, fewer apps. The warning is free both ways.
     */
    fun tightensOrSame(old: NightBankConfig, new: NightBankConfig, nightStart: String): Boolean {
        if (!new.enabled) return true
        if (!old.enabled) return false
        val oldEnd = endOffsetMinutes(nightStart, old.hardEnd) ?: return false
        val newEnd = endOffsetMinutes(nightStart, new.hardEnd) ?: return false
        return new.minutes <= old.minutes && newEnd <= oldEnd && old.days.containsAll(new.days) && old.apps.containsAll(new.apps)
    }

    /** One bank night read from the event log, for day_scores, the morning brief and the weekly report. */
    data class Summary(val startedAt: Instant, val endedAt: Instant?, val endReason: String?, val usedMinutes: Long)

    private val USED = Regex("used (\\d+) min")

    /** The bank night that started on [day] (its evening), from the events, or null when the bank was not used. */
    fun summary(events: List<LockEvent>, day: LocalDate, zone: ZoneId): Summary? {
        val from = day.atStartOfDay(zone).toInstant()
        val to = day.plusDays(1).atTime(12, 0).atZone(zone).toInstant()
        val mine = events.filter { it.at >= from && it.at < to && it.kind.name.startsWith("BANK_") && !it.kind.name.startsWith("BANK_PAUSE_") }.sortedBy { it.at }
        val started = mine.firstOrNull { it.kind == EventKind.BANK_STARTED } ?: return null
        if (started.at.atZone(zone).toLocalDate() != day) return null
        val after = mine.filter { it.at >= started.at }
        val end = after.firstOrNull { it.kind == EventKind.BANK_EXHAUSTED || it.kind == EventKind.BANK_HARD_END }
        val used = (end ?: after.last()).detail.let { USED.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0
        return Summary(started.at, end?.at, end?.let { if (it.kind == EventKind.BANK_EXHAUSTED) EXHAUSTED else HARD_END }, used)
    }
}

/** Whether a settings change only makes the phone stricter (instant): the screen filter and the night bank. */
object Tighten {
    fun onlyTightens(old: LockConfig, new: LockConfig): Boolean {
        if (old == new) return false
        if (!NightBank.tightensOrSame(old.nightBank, new.nightBank, old.nightStart)) return false
        val rest = new.copy(nightBank = old.nightBank)
        return rest == old || FilterTighten.onlyTightens(old, rest)
    }
}
