package app.lockmein.core

import java.time.Instant

/** A time the screen came on during the night, after he had gone to bed: from [at], [millis] on screen, the apps on it. */
data class NightWake(val at: Instant, val millis: Long, val apps: List<String>)

/** The night from the morning brief's point of view (spec N5): when the screen went dark, and what woke it after. */
data class NightView(val lastScreenOff: Instant?, val firstUnlockAfter: Instant?, val wakes: List<NightWake>)

object Night {
    /** The screen off that starts the night: the first one followed by at least this long off. */
    const val ASLEEP_GAP_MS = 60 * 60_000L

    /** Screen-on stretches closer than this are one wake. */
    const val SAME_WAKE_MS = 5 * 60_000L

    /**
     * From [from] (21:00) to [to] (04:00 the next morning): the last screen off before the first gap of [ASLEEP_GAP_MS] (to
     * [to] at the latest), then each wake after it. With no such gap, the last screen off before [to] and no wakes.
     */
    fun of(spans: List<ScreenSpan>, from: Instant, to: Instant, ignore: Set<String> = emptySet()): NightView {
        val all = spans.sortedBy { it.from }
        val inside = all.filter { it.to > from && it.from < to }
        val before = all.lastOrNull { it.to <= from }?.to
        var asleepAt: Instant? = null
        var cursor = before ?: from
        var idx = 0
        while (idx <= inside.size) {
            val nextStart = inside.getOrNull(idx)?.from ?: to
            if (nextStart.toEpochMilli() - maxOf(cursor, from).toEpochMilli() >= ASLEEP_GAP_MS) {
                asleepAt = cursor
                break
            }
            if (idx == inside.size) break
            cursor = maxOf(cursor, inside[idx].to)
            idx++
        }
        if (asleepAt == null) return NightView(inside.lastOrNull()?.to?.let { minOf(it, to) } ?: before, null, emptyList())
        val after = inside.drop(idx)
        val wakes = ArrayList<NightWake>()
        var group = ArrayList<ScreenSpan>()
        fun flush() {
            if (group.isEmpty()) return
            wakes += NightWake(group.first().from, group.sumOf { it.within(from, to) }, group.mapNotNull { it.app }.filter { it !in ignore }.distinct())
            group = ArrayList()
        }
        for (s in after) {
            val last = group.lastOrNull()
            if (last != null && s.from.toEpochMilli() - last.to.toEpochMilli() > SAME_WAKE_MS) flush()
            group += s
        }
        flush()
        return NightView(asleepAt, after.firstOrNull { it.unlocked }?.from, wakes)
    }
}
