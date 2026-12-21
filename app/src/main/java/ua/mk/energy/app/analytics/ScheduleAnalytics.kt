package ua.mk.energy.app.analytics

import java.time.LocalDate
import java.util.Locale
import kotlin.math.min
import kotlin.math.round
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusesFor

// ---------------------------------------------------------------------------
// Pure-JVM schedule analytics (no Android imports, no localized strings).
//
// Every day is a list of 48 half-hour slots (00:00–24:00). Statuses are
// collapsed into the three core categories via [statusCategory]:
//   ON       -> "ON"
//   OFF      -> "OFF" or "SURE_OFF" (confirmed outage)
//   PROBABLY -> "PROBABLY_OFF" (uncertain)
// Missing trailing statuses are ON, mirroring [statusesFor].
// ---------------------------------------------------------------------------

private const val SLOT_COUNT = Statuses.SLOT_COUNT // 48
private const val SLOT_MINUTES = Statuses.SLOT_MINUTES // 30
private const val MINUTES_PER_DAY = 1440

// 06:00–12:00 = slots 12..23.
private const val MORNING_START_SLOT = 12
private const val MORNING_END_SLOT_EXCLUSIVE = 24

// 17:00–22:00 = slots 34..43.
private const val EVENING_START_SLOT = 34
private const val EVENING_END_SLOT_EXCLUSIVE = 44

// Preferred daytime window for appliances: 09:00–21:00 = slots 18..<42.
private const val PREFERRED_START_SLOT = 18
private const val PREFERRED_END_SLOT_EXCLUSIVE = 42

// ON runs of at most two slots (60 minutes) count as short.
private const val SHORT_ON_MAX_MINUTES = 60

/**
 * Per-day schedule statistics for one queue on a published day.
 *
 * All durations are in minutes (one slot = 30 minutes). Windows are counted as
 * maximal runs of adjacent slots inside this single day; runs never wrap across
 * midnight here (use [WeekAnalytics.longestOn] for that).
 *
 * @property date ISO local date (`yyyy-MM-dd`).
 * @property weekday 1 = Monday .. 7 = Sunday (from `LocalDate.parse(date)`);
 *   0 only if [date] cannot be parsed as an ISO date.
 * @property onMinutes total guaranteed-ON minutes.
 * @property offMinutes total confirmed-OFF minutes (`OFF` + `SURE_OFF`).
 * @property probablyMinutes total `PROBABLY_OFF` minutes.
 * @property longestOnStartSlot first slot (0..47, inclusive) of the longest ON run,
 *   or null when the day has no ON slots. Ties choose the earliest run.
 * @property longestOnEndSlotExclusive slot after the longest ON run (1..48),
 *   or null when the day has no ON slots.
 * @property longestOnMinutes duration of the longest ON run, 0 when there is none.
 * @property onWindows number of contiguous guaranteed-ON runs (guaranteed light windows).
 * @property outageWindows number of contiguous confirmed-OFF runs (`OFF` or `SURE_OFF`);
 *   `PROBABLY_OFF` slots break (do not join) these runs.
 * @property nonOnWindows number of contiguous runs of non-ON slots (`OFF` or `PROBABLY_OFF`).
 * @property shortOnWindows number of ON runs whose duration is <= 60 minutes.
 * @property transitions number of category changes between adjacent slots (0..47).
 * @property morningOnMinutes guaranteed-ON minutes inside 06:00–12:00 (slots 12..23).
 * @property eveningOnMinutes guaranteed-ON minutes inside 17:00–22:00 (slots 34..43).
 */
data class DayScheduleAnalytics(
    val date: String,
    val weekday: Int,
    val onMinutes: Int,
    val offMinutes: Int,
    val probablyMinutes: Int,
    val longestOnStartSlot: Int?,
    val longestOnEndSlotExclusive: Int?,
    val longestOnMinutes: Int,
    val onWindows: Int,
    val outageWindows: Int,
    val nonOnWindows: Int,
    val shortOnWindows: Int,
    val transitions: Int,
    val morningOnMinutes: Int,
    val eveningOnMinutes: Int,
)

/**
 * Longest contiguous guaranteed-ON run inside a published week.
 *
 * The run is expressed as `[startSlot, endSlotExclusive)` between [startDate]
 * and [endDate]. When the run spans midnight, [endDate] is the next calendar
 * day and [endSlotExclusive] is small (or 48 when the run covers the whole end
 * day as well).
 *
 * @property startDate ISO date of the first day of the run.
 * @property startSlot inclusive slot index 0..47 on [startDate].
 * @property endDate ISO date of the last day of the run.
 * @property endSlotExclusive exclusive slot index 1..48 on [endDate].
 * @property minutes 30 * total slots, including every night crossed.
 */
data class LongestRun(
    val startDate: String,
    val startSlot: Int,
    val endDate: String,
    val endSlotExclusive: Int,
    val minutes: Int,
)

/**
 * Aggregated analytics for one queue over all published days of a week.
 *
 * @property days per-day analytics, sorted by date ascending, published days only.
 * @property totalDays number of published days ([days] size).
 * @property onMinutes sum of guaranteed-ON minutes over [days].
 * @property offMinutes sum of confirmed-OFF minutes over [days].
 * @property probablyMinutes sum of `PROBABLY_OFF` minutes over [days].
 * @property longestOn longest guaranteed-ON run in the whole week, merged across
 *   midnight only between calendar-adjacent published days; null if no ON slots.
 * @property bestDay day with the most guaranteed ON minutes; ties break by the
 *   longer single-day ON run, then by the earliest date; null for an empty week.
 * @property totalOutageWindows sum of [DayScheduleAnalytics.outageWindows].
 */
data class WeekAnalytics(
    val days: List<DayScheduleAnalytics>,
    val totalDays: Int,
    val onMinutes: Int,
    val offMinutes: Int,
    val probablyMinutes: Int,
    val longestOn: LongestRun?,
    val bestDay: DayScheduleAnalytics?,
    val totalOutageWindows: Int,
) {
    val totalMinutes: Int get() = totalDays * MINUTES_PER_DAY
    val isEmpty: Boolean get() = totalDays == 0
}

/**
 * Recommended slot to start an appliance cycle on a given day.
 *
 * @property date ISO date of the day the window belongs to.
 * @property startSlot recommended cycle start slot (0..47).
 * @property cycleMinutes requested cycle length in minutes, exactly as passed to
 *   [bestApplianceWindow] (the occupied slot count is `ceil(cycleMinutes / 30)`,
 *   at least one slot).
 * @property runStartSlot first slot of the enclosing contiguous ON run (inclusive).
 * @property runEndSlotExclusive slot after the enclosing ON run (1..48).
 * @property runMinutes total duration of the enclosing ON run (30 * its slots).
 */
data class ApplianceWindow(
    val date: String,
    val startSlot: Int,
    val cycleMinutes: Int,
    val runStartSlot: Int,
    val runEndSlotExclusive: Int,
    val runMinutes: Int,
)

/**
 * Comfort metrics for one queue on a single day.
 *
 * @property queueId queue identifier from [QueueInfo.id].
 * @property queueName display name (the [QueueInfo] name, falling back to the
 *   day-entry name when the former is blank).
 * @property rank 1-based position in the list returned by [analyzeComfort].
 * @property onMinutes guaranteed-ON minutes.
 * @property offMinutes confirmed-OFF minutes (`OFF` + `SURE_OFF`).
 * @property probablyMinutes `PROBABLY_OFF` minutes.
 * @property longestOnMinutes longest contiguous guaranteed-ON run.
 * @property longestOffMinutes longest contiguous **confirmed** OFF run
 *   (`OFF` or `SURE_OFF` only). `PROBABLY_OFF` slots are not counted and break
 *   such runs.
 * @property onWindows number of contiguous ON runs.
 * @property offWindows number of non-ON runs (`OFF` or `PROBABLY_OFF`).
 * @property shortOnWindows number of ON runs of at most 60 minutes.
 * @property transitions number of category changes between adjacent slots (0..47).
 * @property morningOnMinutes ON minutes inside 06:00–12:00.
 * @property eveningOnMinutes ON minutes inside 17:00–22:00.
 * @property comfortScore integer score 0..100; see [analyzeComfort] for the formula.
 */
data class ComfortMetrics(
    val queueId: Long,
    val queueName: String,
    val rank: Int,
    val onMinutes: Int,
    val offMinutes: Int,
    val probablyMinutes: Int,
    val longestOnMinutes: Int,
    val longestOffMinutes: Int,
    val onWindows: Int,
    val offWindows: Int,
    val shortOnWindows: Int,
    val transitions: Int,
    val morningOnMinutes: Int,
    val eveningOnMinutes: Int,
    val comfortScore: Int,
)

// ---------------------------------------------------------------------------
// Public API
// ---------------------------------------------------------------------------

/**
 * Analyzes all published days in [days] for [queueId].
 *
 * - Days with `hasSchedule == false` are ignored completely.
 * - Statuses come from [statusesFor]: always 48 slots, missing trailing slots
 *   are ON, and a day that has no entry for [queueId] is treated as all ON.
 * - Result days are sorted by [DayData.date] ascending; totals are summed over
 *   those published days only.
 * - [WeekAnalytics.longestOn] merges ON runs across midnight when two published
 *   days are adjacent ISO calendar dates (e.g. `2026-12-17` -> `2026-12-18`,
 *   including month/year boundaries). Non-adjacent dates never merge. On equal
 *   lengths the earliest starting run wins.
 * - [WeekAnalytics.bestDay] maximizes guaranteed ON minutes, then the longest
 *   single-day ON run, then the earliest date.
 *
 * [timeSeries] is accepted for API symmetry with label helpers; the returned
 * numbers do not depend on it.
 */
@Suppress("UNUSED_PARAMETER")
fun analyzeWeek(
    days: List<DayData>,
    queueId: Long,
    timeSeries: List<TimeSlot> = emptyList(),
): WeekAnalytics {
    val published = days.filter { it.hasSchedule }.distinctBy { it.date }.sortedBy { it.date }
    val aggregates = published.map { DayAggregate(normalizeStatuses(it.statusesFor(queueId))) }
    val dayStats = published.mapIndexed { index, day ->
        dayAnalytics(day.date, weekdayOf(day.date), aggregates[index])
    }
    val longestOn = findLongestOnAcrossDays(published, aggregates)
    val bestDay = dayStats.fold<DayScheduleAnalytics, DayScheduleAnalytics?>(null) { best, candidate ->
        when {
            best == null -> candidate
            candidate.onMinutes > best.onMinutes -> candidate
            candidate.onMinutes == best.onMinutes &&
                candidate.longestOnMinutes > best.longestOnMinutes -> candidate
            else -> best
        }
    }
    return WeekAnalytics(
        days = dayStats,
        totalDays = dayStats.size,
        onMinutes = dayStats.sumOf { it.onMinutes },
        offMinutes = dayStats.sumOf { it.offMinutes },
        probablyMinutes = dayStats.sumOf { it.probablyMinutes },
        longestOn = longestOn,
        bestDay = bestDay,
        totalOutageWindows = dayStats.sumOf { it.outageWindows },
    )
}

/**
 * Computes [DayScheduleAnalytics] for a single published day.
 *
 * Requires `day.hasSchedule == true`. For an unpublished day (`hasSchedule == false`)
 * this returns an all-zero record that keeps [date] and [weekday] but has zero
 * minutes/counters and null longest-run slots, so callers never mistake an
 * unpublished day for an all-night light window. [analyzeWeek] filters such days
 * out entirely; prefer it when building week-level statistics.
 *
 * Statuses are read via [statusesFor] (48 slots, missing = ON, absent queue =
 * all ON). [timeSeries] does not affect the numeric result.
 */
@Suppress("UNUSED_PARAMETER")
fun analyzeDay(
    day: DayData,
    queueId: Long,
    timeSeries: List<TimeSlot> = emptyList(),
): DayScheduleAnalytics {
    val weekday = weekdayOf(day.date)
    if (!day.hasSchedule) {
        return DayScheduleAnalytics(
            date = day.date,
            weekday = weekday,
            onMinutes = 0,
            offMinutes = 0,
            probablyMinutes = 0,
            longestOnStartSlot = null,
            longestOnEndSlotExclusive = null,
            longestOnMinutes = 0,
            onWindows = 0,
            outageWindows = 0,
            nonOnWindows = 0,
            shortOnWindows = 0,
            transitions = 0,
            morningOnMinutes = 0,
            eveningOnMinutes = 0,
        )
    }
    val aggregate = DayAggregate(normalizeStatuses(day.statusesFor(queueId)))
    return dayAnalytics(day.date, weekday, aggregate)
}

/**
 * Finds the best start slot for an appliance cycle of [cycleMinutes] on [day].
 *
 * The cycle must fit completely inside one contiguous guaranteed-ON run of the
 * queue's schedule for that day. The occupied length is
 * `cycleSlots = ceil(cycleMinutes / 30)` (at least 1), so non-multiples of 30
 * round up and runs shorter than `cycleSlots` are rejected. [ApplianceWindow.cycleMinutes]
 * still reports the requested [cycleMinutes].
 *
 * Every candidate start `s` in `runStart..(runEndExclusive - cycleSlots)` is
 * scored by its overlap in slots with the preferred daytime window 09:00–21:00
 * (slot indices 18..<42):
 *
 * 1. Higher overlap wins.
 * 2. On equal overlap, a candidate whose whole cycle lies inside 09:00–21:00
 *    beats one that does not.
 * 3. On a remaining tie, the earliest slot wins.
 *
 * The first enclosing run (chronologically) that yields the best candidate is
 * returned. Example: an ON run 12:00–17:00 with a 120-minute cycle yields the
 * 12:00–14:00 window: every daytime candidate ties on full overlap and the
 * earliest start is 12:00. A run in the late evening (e.g. 22:00–24:00) has
 * zero overlap everywhere, so its earliest start 22:00 is recommended.
 *
 * Returns null when `day.hasSchedule == false`, when there is no run at least
 * [cycleMinutes] (rounded up to slots) long, or when [day] has no ON slots.
 * [timeSeries] does not affect the numeric result.
 */
@Suppress("UNUSED_PARAMETER")
fun bestApplianceWindow(
    day: DayData,
    queueId: Long,
    cycleMinutes: Int = 120,
    timeSeries: List<TimeSlot> = emptyList(),
): ApplianceWindow? {
    if (!day.hasSchedule) return null
    val cycleSlots = ((cycleMinutes.coerceAtLeast(1).toLong() + SLOT_MINUTES - 1) / SLOT_MINUTES)
        .toInt()
        .coerceAtLeast(1)
    val aggregate = DayAggregate(normalizeStatuses(day.statusesFor(queueId)))

    var best: Candidate? = null
    for (run in aggregate.onRuns) {
        if (run.slots < cycleSlots) continue
        val lastStart = run.endExclusive - cycleSlots
        for (start in run.start..lastStart) {
            val candidate = Candidate(
                startSlot = start,
                overlapSlots = overlapWithPreferredWindow(start, cycleSlots),
                insidePreferred = start >= PREFERRED_START_SLOT &&
                    start + cycleSlots <= PREFERRED_END_SLOT_EXCLUSIVE,
                runStartSlot = run.start,
                runEndSlotExclusive = run.endExclusive,
                runMinutes = run.minutes,
            )
            if (best == null || isBetterCandidate(candidate, best)) best = candidate
        }
    }
    val winner = best ?: return null
    return ApplianceWindow(
        date = day.date,
        startSlot = winner.startSlot,
        cycleMinutes = cycleMinutes,
        runStartSlot = winner.runStartSlot,
        runEndSlotExclusive = winner.runEndSlotExclusive,
        runMinutes = winner.runMinutes,
    )
}

/**
 * Computes comfort metrics for every queue in [queues] that has actual data on [day].
 *
 * Only queues with a matching `DayQueue` entry (`queueId == QueueInfo.id`) whose
 * `statuses` list is non-empty are included. Statuses are normalized manually
 * (trailing slots padded with ON up to 48) so the lookup fallback of
 * [statusesFor] does not pull in all-ON days for queues that have no entry.
 * Metrics for a day without entries are empty; `hasSchedule` is not consulted.
 *
 * Score formula (0..100):
 * ```
 * onShare          = onMinutes / 1440.0
 * continuity       = min(longestOnMinutes / 360.0, 1.0)             // 6 h cap
 * lowFragmentation = if (onWindows == 0) 0.0
 *                    else 1.0 - min(onWindows - 1, 5) / 5.0         // 1 window = 1.0, 6+ = 0.0
 * morning          = morningOnMinutes / 360.0                       // 06:00–12:00
 * evening          = eveningOnMinutes / 300.0                       // 17:00–22:00
 * shortOk          = 1.0 - min(shortOnWindows * 0.20, 1.0)          // each short ON run -20 %
 * score            = round(100 * (0.35*onShare + 0.25*continuity + 0.15*lowFragmentation
 *                                 + 0.10*morning + 0.10*evening + 0.05*shortOk))
 * ```
 * The rounded score is coerced into 0..100.
 *
 * Results are sorted by [ComfortMetrics.comfortScore] descending, then
 * [ComfortMetrics.onMinutes] descending, then [ComfortMetrics.longestOnMinutes]
 * descending, then [ComfortMetrics.queueId] ascending. Ranks 1..N are assigned
 * in that order. `longestOffMinutes` is the longest contiguous confirmed-OFF
 * run (`OFF`/`SURE_OFF`); `PROBABLY_OFF` slots break it and are not counted.
 */
fun analyzeComfort(day: DayData, queues: List<QueueInfo>): List<ComfortMetrics> {
    val rows = ArrayList<ComfortMetrics>()
    for (info in queues.distinctBy { it.id }) {
        val entry = day.queues.firstOrNull { it.queueId == info.id } ?: continue
        if (entry.statuses.isEmpty()) continue
        val aggregate = DayAggregate(normalizeStatuses(entry.statuses))
        rows.add(
            ComfortMetrics(
                queueId = info.id,
                queueName = info.name.ifBlank { entry.queueName },
                rank = 0,
                onMinutes = aggregate.onMinutes,
                offMinutes = aggregate.offMinutes,
                probablyMinutes = aggregate.probablyMinutes,
                longestOnMinutes = aggregate.longestOnMinutes,
                longestOffMinutes = aggregate.longestConfirmedOffMinutes,
                onWindows = aggregate.onWindows,
                offWindows = aggregate.nonOnWindows,
                shortOnWindows = aggregate.shortOnWindows,
                transitions = aggregate.transitions,
                morningOnMinutes = aggregate.morningOnMinutes,
                eveningOnMinutes = aggregate.eveningOnMinutes,
                comfortScore = comfortScore(aggregate),
            ),
        )
    }
    return rows
        .sortedWith(
            compareByDescending<ComfortMetrics> { it.comfortScore }
                .thenByDescending { it.onMinutes }
                .thenByDescending { it.longestOnMinutes }
                .thenBy { it.queueId },
        )
        .mapIndexed { index, metrics -> metrics.copy(rank = index + 1) }
}

/**
 * Formats a slot boundary as `"HH:mm"` using ASCII digits only (`Locale.ROOT`).
 *
 * - For slots 0..47: returns `timeSeries[slotIndex].start` (trimmed) when that
 *   entry exists and its start is non-blank; otherwise `slotIndex * 30` minutes
 *   modulo 24 h.
 * - For slot 48: returns `timeSeries[47].end` (trimmed) when present and
 *   non-blank; otherwise `"24:00"`.
 * - Any other index (negative or > 48) wraps around midnight via
 *   `slotIndex * 30 mod 1440`.
 */
fun timeLabel(slotIndex: Int, timeSeries: List<TimeSlot> = emptyList()): String {
    if (slotIndex == SLOT_COUNT) {
        val end = timeSeries.getOrNull(SLOT_COUNT - 1)?.end
        // The live API returns "00:00" for the end of slot 47 (24:00).
        return normalizedSlotEnd(SLOT_COUNT - 1, end)
    }
    if (slotIndex in 0 until SLOT_COUNT) {
        val start = timeSeries.getOrNull(slotIndex)?.start
        if (!start.isNullOrBlank()) return start.trim()
    }
    val wrapped = (((slotIndex.toLong() * SLOT_MINUTES) % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
    val minutes = wrapped.toInt()
    return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
}

/**
 * Formats the half-open slot range `[startSlot, endSlotExclusive)` as
 * `"HH:mm–HH:mm"` (en dash U+2013) using [timeLabel] for both ends, e.g.
 * `slotRangesLabel(28, 34) == "14:00–17:00"` and
 * `slotRangesLabel(40, 48) == "20:00–24:00"` with an empty [timeSeries].
 */
fun slotRangesLabel(
    startSlot: Int,
    endSlotExclusive: Int,
    timeSeries: List<TimeSlot> = emptyList(),
): String = "${timeLabel(startSlot, timeSeries)}–${timeLabel(endSlotExclusive, timeSeries)}"

// ---------------------------------------------------------------------------
// Internals
// ---------------------------------------------------------------------------

/** Half-open slot range `[start, endExclusive)` within one day. */
private data class SlotRun(val start: Int, val endExclusive: Int) {
    val slots: Int get() = endExclusive - start
    val minutes: Int get() = slots * SLOT_MINUTES
}

/** Candidate appliance start; [runStartSlot]/[runEndSlotExclusive]/[runMinutes] describe its enclosing run. */
private data class Candidate(
    val startSlot: Int,
    val overlapSlots: Int,
    val insidePreferred: Boolean,
    val runStartSlot: Int,
    val runEndSlotExclusive: Int,
    val runMinutes: Int,
)

/** Mutable holder for an ON run that can still grow into the next day. */
private class OpenRun(
    val startDate: String,
    val startSlot: Int,
    var endDate: String,
    var endSlotExclusive: Int,
    var slots: Int,
) {
    fun toLongestRun(): LongestRun = LongestRun(
        startDate = startDate,
        startSlot = startSlot,
        endDate = endDate,
        endSlotExclusive = endSlotExclusive,
        minutes = slots * SLOT_MINUTES,
    )
}

/**
 * All derived numbers for one day's normalized category list. Every property is
 * computed once and reused by day, week and comfort analytics so the definitions
 * stay identical everywhere.
 */
private class DayAggregate(cats: List<StatusCategory>) {
    val onRuns: List<SlotRun> = runsOf(cats) { it == StatusCategory.ON }
    val confirmedOffRuns: List<SlotRun> = runsOf(cats) { it == StatusCategory.OFF }
    val nonOnRuns: List<SlotRun> = runsOf(cats) { it != StatusCategory.ON }

    val onMinutes: Int = cats.count { it == StatusCategory.ON } * SLOT_MINUTES
    val offMinutes: Int = cats.count { it == StatusCategory.OFF } * SLOT_MINUTES
    val probablyMinutes: Int = cats.count { it == StatusCategory.PROBABLY } * SLOT_MINUTES

    /** Longest ON run; `maxByOrNull` keeps the first maximum, i.e. the earliest start. */
    val longestOnRun: SlotRun? = onRuns.maxByOrNull { it.slots }
    val longestOnMinutes: Int = longestOnRun?.minutes ?: 0
    val longestConfirmedOffMinutes: Int = confirmedOffRuns.maxOfOrNull { it.minutes } ?: 0

    val onWindows: Int = onRuns.size
    val outageWindows: Int = confirmedOffRuns.size
    val nonOnWindows: Int = nonOnRuns.size
    val shortOnWindows: Int = onRuns.count { it.minutes <= SHORT_ON_MAX_MINUTES }

    val transitions: Int = (1 until cats.size).count { cats[it] != cats[it - 1] }
    val morningOnMinutes: Int = countOn(cats, MORNING_START_SLOT, MORNING_END_SLOT_EXCLUSIVE) * SLOT_MINUTES
    val eveningOnMinutes: Int = countOn(cats, EVENING_START_SLOT, EVENING_END_SLOT_EXCLUSIVE) * SLOT_MINUTES
}

/** Maps raw status codes to exactly 48 categories; missing slots default to ON. */
private fun normalizeStatuses(raw: List<String>): List<StatusCategory> =
    List(SLOT_COUNT) { index -> statusCategory(raw.getOrElse(index) { Statuses.ON }) }

private fun runsOf(cats: List<StatusCategory>, predicate: (StatusCategory) -> Boolean): List<SlotRun> {
    val runs = ArrayList<SlotRun>()
    var start = -1
    for (index in cats.indices) {
        if (predicate(cats[index])) {
            if (start < 0) start = index
        } else if (start >= 0) {
            runs.add(SlotRun(start, index))
            start = -1
        }
    }
    if (start >= 0) runs.add(SlotRun(start, cats.size))
    return runs
}

private fun countOn(cats: List<StatusCategory>, fromIndex: Int, toIndexExclusive: Int): Int {
    var count = 0
    for (index in fromIndex until min(toIndexExclusive, cats.size)) {
        if (cats[index] == StatusCategory.ON) count++
    }
    return count
}

private fun parseIsoDate(date: String): LocalDate? =
    runCatching { LocalDate.parse(date) }.getOrNull()

/** 1 = Monday .. 7 = Sunday; 0 when the date string is not a valid ISO local date. */
private fun weekdayOf(date: String): Int = parseIsoDate(date)?.dayOfWeek?.value ?: 0

private fun dayAnalytics(date: String, weekday: Int, aggregate: DayAggregate): DayScheduleAnalytics =
    DayScheduleAnalytics(
        date = date,
        weekday = weekday,
        onMinutes = aggregate.onMinutes,
        offMinutes = aggregate.offMinutes,
        probablyMinutes = aggregate.probablyMinutes,
        longestOnStartSlot = aggregate.longestOnRun?.start,
        longestOnEndSlotExclusive = aggregate.longestOnRun?.endExclusive,
        longestOnMinutes = aggregate.longestOnMinutes,
        onWindows = aggregate.onWindows,
        outageWindows = aggregate.outageWindows,
        nonOnWindows = aggregate.nonOnWindows,
        shortOnWindows = aggregate.shortOnWindows,
        transitions = aggregate.transitions,
        morningOnMinutes = aggregate.morningOnMinutes,
        eveningOnMinutes = aggregate.eveningOnMinutes,
    )

private fun isBetterLongestRun(candidate: LongestRun, current: LongestRun): Boolean {
    if (candidate.minutes != current.minutes) return candidate.minutes > current.minutes
    val byDate = candidate.startDate.compareTo(current.startDate)
    if (byDate != 0) return byDate < 0
    return candidate.startSlot < current.startSlot
}

/**
 * Finds the longest ON run across [days] (already filtered to published days and
 * sorted by date ascending), merging a trailing run into the next day's leading
 * run only when the two dates are consecutive calendar days.
 */
private fun findLongestOnAcrossDays(days: List<DayData>, aggregates: List<DayAggregate>): LongestRun? {
    var best: LongestRun? = null
    var open: OpenRun? = null
    var previousDate: LocalDate? = null

    fun consider(run: OpenRun) {
        val candidate = run.toLongestRun()
        val current = best
        if (current == null || isBetterLongestRun(candidate, current)) best = candidate
    }

    for (dayIndex in days.indices) {
        val day = days[dayIndex]
        val runs = aggregates[dayIndex].onRuns
        val date = parseIsoDate(day.date)
        val adjacent = date != null && previousDate != null && date == previousDate.plusDays(1)

        var nextRunIndex = 0
        val active = open
        val leading = runs.firstOrNull()
        if (active != null) {
            if (adjacent && leading != null && leading.start == 0) {
                // The run that reached slot 48 of the previous day continues into this day.
                active.endDate = day.date
                active.endSlotExclusive = leading.endExclusive
                active.slots += leading.slots
                nextRunIndex = 1
                if (leading.endExclusive < SLOT_COUNT) {
                    // It stops inside this day, so it can no longer grow.
                    consider(active)
                    open = null
                }
            } else {
                // Not continued into this day: finalize the run held from before.
                consider(active)
                open = null
            }
        }

        for (runIndex in nextRunIndex until runs.size) {
            val slotRun = runs[runIndex]
            val run = OpenRun(
                startDate = day.date,
                startSlot = slotRun.start,
                endDate = day.date,
                endSlotExclusive = slotRun.endExclusive,
                slots = slotRun.slots,
            )
            if (slotRun.endExclusive == SLOT_COUNT) {
                open = run // may continue into the next calendar day
            } else {
                consider(run)
            }
        }

        previousDate = date
    }

    open?.let { consider(it) }
    return best
}

private fun overlapWithPreferredWindow(startSlot: Int, cycleSlots: Int): Int {
    val from = maxOf(startSlot, PREFERRED_START_SLOT)
    val until = minOf(startSlot + cycleSlots, PREFERRED_END_SLOT_EXCLUSIVE)
    return (until - from).coerceAtLeast(0)
}

private fun isBetterCandidate(candidate: Candidate, current: Candidate): Boolean {
    if (candidate.overlapSlots != current.overlapSlots) {
        return candidate.overlapSlots > current.overlapSlots
    }
    if (candidate.insidePreferred != current.insidePreferred) {
        return candidate.insidePreferred
    }
    return candidate.startSlot < current.startSlot
}

private fun comfortScore(aggregate: DayAggregate): Int {
    val onShare = aggregate.onMinutes / 1440.0
    val continuity = min(aggregate.longestOnMinutes / 360.0, 1.0)
    val lowFragmentation = if (aggregate.onWindows == 0) {
        0.0
    } else {
        1.0 - min(aggregate.onWindows - 1, 5) / 5.0
    }
    val morning = aggregate.morningOnMinutes / 360.0
    val evening = aggregate.eveningOnMinutes / 300.0
    val shortPenalty = min(aggregate.shortOnWindows * 0.20, 1.0)
    val shortOk = 1.0 - shortPenalty
    val raw = 100.0 * (
        0.35 * onShare +
            0.25 * continuity +
            0.15 * lowFragmentation +
            0.10 * morning +
            0.10 * evening +
            0.05 * shortOk
        )
    return round(raw).toInt().coerceIn(0, 100)
}
