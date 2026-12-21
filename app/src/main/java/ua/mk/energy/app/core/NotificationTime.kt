package ua.mk.energy.app.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Resolves a nominal Kyiv slot boundary (0..48) to an instant. On
 * spring-forward gap times (e.g. 03:00/03:30 on the last Sunday of March)
 * snaps to the transition instant instead of shifting forward by the gap
 * length, matching the calendar/ICS builder.
 */
fun kyivSlotBoundaryInstant(
    dateIso: String,
    slotIndex: Int,
    zone: ZoneId = KyivTime.zone,
): Instant {
    require(slotIndex in 0..Statuses.SLOT_COUNT) { "slotIndex out of range: $slotIndex" }
    val localDate = LocalDate.parse(dateIso)
    val ldt: LocalDateTime = localDate.atStartOfDay()
        .plusMinutes(slotIndex.toLong() * Statuses.SLOT_MINUTES)
    val rules = zone.rules
    if (rules.getValidOffsets(ldt).isEmpty()) {
        val transition = rules.getTransition(ldt)
        if (transition != null) return transition.instant
    }
    return ldt.atZone(zone).toInstant()
}

/**
 * Epoch millis of the start of [slotIndex] (0..47) on [dateIso] interpreted
 * as a Kyiv local wall-clock time in [zone].
 *
 * Resolving the wall time directly in the zone (instead of adding minutes to
 * local midnight) keeps later slots aligned across DST transitions in spring
 * and autumn; gap times snap to the transition instant (see
 * [kyivSlotBoundaryInstant]).
 */
fun kyivSlotInstantMs(
    dateIso: String,
    slotIndex: Int,
    zone: ZoneId = KyivTime.zone,
): Long = kyivSlotBoundaryInstant(dateIso, slotIndex, zone).toEpochMilli()

/**
 * Milliseconds from [nowEpochMs] until the start of [slotIndex] on [dateIso].
 *
 * During the autumn DST overlap the same wall-clock time occurs twice; if the
 * default (earlier) resolution is already in the past, the later occurrence is
 * selected so a countdown is never truncated to zero during the repeated hour.
 */
fun kyivSlotDelayMs(
    dateIso: String,
    slotIndex: Int,
    nowEpochMs: Long,
    zone: ZoneId = KyivTime.zone,
): Long {
    val nominal = kyivSlotInstantMs(dateIso, slotIndex, zone)
    val target = if (nominal < nowEpochMs) {
        val ldt = LocalDate.parse(dateIso).atStartOfDay()
            .plusMinutes(slotIndex.toLong() * Statuses.SLOT_MINUTES)
        val zoneRules = zone.rules
        if (zoneRules.getValidOffsets(ldt).size > 1) {
            ldt.atZone(zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        } else {
            nominal
        }
    } else {
        nominal
    }
    return (target - nowEpochMs).coerceAtLeast(0L)
}

/** True when a half-open slot range collapses to zero/negative length (DST gap). */
fun isZeroLengthKyivSlotRange(
    startDate: String,
    startSlot: Int,
    endDate: String,
    endSlot: Int,
    zone: ZoneId = KyivTime.zone,
): Boolean = try {
    !kyivSlotBoundaryInstant(endDate, endSlot, zone)
        .isAfter(kyivSlotBoundaryInstant(startDate, startSlot, zone))
} catch (_: Throwable) {
    true
}

/**
 * Exact five-state codes of all slots in the half-open run
 * `[startDate startSlot, endDate endSlot)`, preserving first-seen order.
 */
fun kyivSlotRangeStatusCodes(
    startDate: String,
    startSlot: Int,
    endDate: String,
    endSlot: Int,
    statusesByDate: Map<String, List<String>>,
): List<String> {
    val start = runCatching { LocalDate.parse(startDate) }.getOrNull() ?: return emptyList()
    val end = runCatching { LocalDate.parse(endDate) }.getOrNull() ?: return emptyList()
    if (end.isBefore(start)) return emptyList()
    val codes = LinkedHashSet<String>()
    var date = start
    var guard = 0
    while (!date.isAfter(end) && guard++ < 366) {
        val statuses = statusesByDate[date.toString()] ?: break
        val from = if (date == start) startSlot.coerceIn(0, Statuses.SLOT_COUNT) else 0
        val to = if (date == end) endSlot.coerceIn(0, Statuses.SLOT_COUNT) else Statuses.SLOT_COUNT
        for (index in from until to) {
            codes.add(statusKey(statuses.getOrElse(index) { Statuses.ON }))
        }
        date = date.plusDays(1)
    }
    return codes.toList()
}

/**
 * One maximal confirmed-OFF run merged across consecutive published calendar
 * days. [endSlot] is exclusive on [endDate] (0..[Statuses.SLOT_COUNT]).
 */
data class MergedOffRun(
    val startDate: String,
    val startSlot: Int,
    val endDate: String,
    val endSlot: Int,
)

/**
 * Finds maximal confirmed-OFF runs (`statusCategory == OFF`) in per-day slot
 * statuses and merges runs that cross midnight: a run reaching slot 47 extends
 * into the next consecutive published calendar date's leading OFF slots (and
 * through fully-OFF following dates). A missing/unpublished date or a non-OFF
 * first slot breaks the run.
 *
 * [daysByDate] maps ISO dates to per-slot status codes for one queue; entries
 * with unparseable dates are ignored. The result is ordered by start date,
 * then start slot.
 */
fun mergedOffRuns(daysByDate: Map<String, List<String>>): List<MergedOffRun> {
    val statusesByDate = HashMap<String, List<String>>()
    for ((rawDate, statuses) in daysByDate) {
        val parsed = runCatching { LocalDate.parse(rawDate) }.getOrNull() ?: continue
        statusesByDate.putIfAbsent(parsed.toString(), statuses)
    }
    if (statusesByDate.isEmpty()) return emptyList()
    val orderedDates = statusesByDate.keys.sorted()

    fun isOff(statuses: List<String>, index: Int): Boolean =
        statusCategory(statuses.getOrElse(index) { Statuses.ON }) == StatusCategory.OFF

    fun adjacentDate(dateIso: String, days: Long): String? =
        runCatching { LocalDate.parse(dateIso).plusDays(days).toString() }.getOrNull()

    val result = ArrayList<MergedOffRun>()
    for (dateIso in orderedDates) {
        val statuses = statusesByDate.getValue(dateIso)
        var i = 0
        while (i < Statuses.SLOT_COUNT) {
            if (!isOff(statuses, i)) {
                i++
                continue
            }
            if (i == 0) {
                // Leading OFF slots of a day whose immediately preceding calendar
                // date is published and ends OFF belong to that earlier run.
                val previousStatuses = adjacentDate(dateIso, -1)?.let { statusesByDate[it] }
                if (previousStatuses != null && isOff(previousStatuses, Statuses.SLOT_COUNT - 1)) {
                    while (i < Statuses.SLOT_COUNT && isOff(statuses, i)) i++
                    continue
                }
            }
            val runStart = i
            var j = i + 1
            while (j < Statuses.SLOT_COUNT && isOff(statuses, j)) j++

            var endDate = dateIso
            var endSlot = j
            if (j >= Statuses.SLOT_COUNT) {
                var nextDate = adjacentDate(dateIso, 1)
                while (nextDate != null) {
                    val nextStatuses = statusesByDate[nextDate] ?: break
                    var k = 0
                    while (k < Statuses.SLOT_COUNT && isOff(nextStatuses, k)) k++
                    if (k == 0) break
                    endDate = nextDate
                    endSlot = k
                    if (k < Statuses.SLOT_COUNT) break
                    nextDate = adjacentDate(nextDate, 1)
                }
            }
            result.add(
                MergedOffRun(
                    startDate = dateIso,
                    startSlot = runStart,
                    endDate = endDate,
                    endSlot = endSlot,
                ),
            )
            i = j
        }
    }
    return result
}
