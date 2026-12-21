package ua.mk.energy.app.history

import java.util.Locale
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.normalizedSlotStart
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusKey

/**
 * One captured schedule state for a single queue and calendar day.
 * [statuses] holds 48 half-hour codes (see [Statuses]) in time order.
 */
data class ScheduleVersion(
    val id: Long,
    val queueId: Long,
    val queueName: String,
    val date: String,
    val capturedAtMs: Long,
    val fetchedAt: String,
    val statuses: List<String>,
    val transport: String = "direct",
    val revisionAt: String? = null,
    val fingerprint: String = "",
    /**
     * True for history rows captured before 1.3.0:
     * - 1.2.0 stored both `POSSIBLE_OUTAGE` and `PROBABLY_OFF` as `PROBABLY_OFF`;
     * - 1.1.0 did not know `POSSIBLE_OUTAGE` and mapped it to `OFF`.
     * Such rows are not persisted in this field; [ScheduleHistoryStore] derives
     * it from its `legacy_versions` table (without changing DB_VERSION or the
     * exported/JSON shape).
     */
    val legacyCollapsed: Boolean = false,
)

enum class SlotDiffKind {
    SAME,
    ADDED_OUTAGE,
    REMOVED_OUTAGE,
    ADDED_UNCERTAINTY,
    REMOVED_UNCERTAINTY,
    UNCERTAINTY_TO_OUTAGE,
    OUTAGE_TO_UNCERTAINTY,
    DETAIL_CHANGED,
}

data class SlotDiff(
    val index: Int,
    val start: String,
    val end: String,
    val before: String,
    val after: String,
    val kind: SlotDiffKind,
) {
    val changed: Boolean get() = kind != SlotDiffKind.SAME
}

data class VersionDiff(
    val before: ScheduleVersion,
    val after: ScheduleVersion,
    val slots: List<SlotDiff>,
    // summary counts in slots (each = 30 min)
    val addedOutageSlots: Int,
    val removedOutageSlots: Int,
    val addedUncertaintySlots: Int,
    val removedUncertaintySlots: Int,
    val uncertaintyToOutageSlots: Int,
    val outageToUncertaintySlots: Int,
    val detailChangedSlots: Int,
) {
    val changedIndices: List<Int> get() = slots.filter { it.changed }.map { it.index }
    val changedCount: Int get() = changedIndices.size
    val hasChanges: Boolean get() = changedCount > 0
    val addedOutageMinutes: Int get() = addedOutageSlots * Statuses.SLOT_MINUTES
    val removedOutageMinutes: Int get() = removedOutageSlots * Statuses.SLOT_MINUTES

    /**
     * Net planned-outage change in minutes: added outages (including
     * uncertainty -> outage transitions) minus removed outages (including
     * outage -> uncertainty transitions). Uncertainty-only and detail changes
     * do not affect it.
     */
    val netOffMinutes: Int
        get() = (
            addedOutageSlots + uncertaintyToOutageSlots -
                removedOutageSlots - outageToUncertaintySlots
            ) * Statuses.SLOT_MINUTES
}

data class NewHistoryVersion(
    val version: ScheduleVersion,
    val previous: ScheduleVersion?,
    val isInitial: Boolean,
)

/** Stable textual fingerprint of a status list: raw codes joined with commas. */
fun statusFingerprint(statuses: List<String>): String = statuses.joinToString(",")

/**
 * True when [exactStatuses] differs from a legacy pre-1.3 fingerprint only by
 * POSSIBLE_OUTAGE refinement: 1.2.0 stored it as PROBABLY_OFF, while 1.1.0
 * mapped it to OFF. The source version is not stored per history row, so both
 * legacy representations are accepted for the one-time upgrade baseline.
 */
fun isLegacyRefinement(legacyFingerprint: String, exactStatuses: List<String>): Boolean {
    val legacy = legacyFingerprint.split(',')
    if (legacy.size != exactStatuses.size) return false
    for (index in exactStatuses.indices) {
        val legacyRaw = legacy[index]
        val exactKey = statusKey(exactStatuses[index])
        if (exactKey == Statuses.POSSIBLE_OUTAGE) {
            if (legacyRaw != Statuses.PROBABLY_OFF && legacyRaw != Statuses.OFF) return false
        } else if (legacyRaw != exactStatuses[index]) {
            return false
        }
    }
    return true
}

/**
 * Slot-by-slot comparison of two versions of the same queue/day.
 * Always returns exactly [Statuses.SLOT_COUNT] (48) slot entries; missing
 * statuses in either version are padded with [Statuses.ON].
 */
fun diffVersions(
    before: ScheduleVersion,
    after: ScheduleVersion,
    timeSeries: List<TimeSlot> = emptyList(),
): VersionDiff {
    val slots = ArrayList<SlotDiff>(Statuses.SLOT_COUNT)
    var addedOutage = 0
    var removedOutage = 0
    var addedUncertainty = 0
    var removedUncertainty = 0
    var uncertaintyToOutage = 0
    var outageToUncertainty = 0
    var detailChanged = 0

    for (index in 0 until Statuses.SLOT_COUNT) {
        val beforeCode = before.statuses.getOrElse(index) { Statuses.ON }
        val afterCode = after.statuses.getOrElse(index) { Statuses.ON }
        val kind = if (
            before.legacyCollapsed &&
            statusKey(afterCode) == Statuses.POSSIBLE_OUTAGE &&
            (statusKey(beforeCode) == Statuses.PROBABLY_OFF || statusKey(beforeCode) == Statuses.OFF)
        ) {
            // Pre-1.3 rows stored the unknown POSSIBLE_OUTAGE either as
            // PROBABLY_OFF (1.2.0) or as OFF (1.1.0); the first exact refresh
            // after upgrading is a representation refinement, not a published
            // schedule change. This may hide a real OFF -> POSSIBLE_OUTAGE
            // change on that single upgrade refresh; later changes are exact.
            SlotDiffKind.SAME
        } else {
            slotDiffKind(beforeCode, afterCode)
        }
        when (kind) {
            SlotDiffKind.SAME -> Unit
            SlotDiffKind.ADDED_OUTAGE -> addedOutage++
            SlotDiffKind.REMOVED_OUTAGE -> removedOutage++
            SlotDiffKind.ADDED_UNCERTAINTY -> addedUncertainty++
            SlotDiffKind.REMOVED_UNCERTAINTY -> removedUncertainty++
            SlotDiffKind.UNCERTAINTY_TO_OUTAGE -> uncertaintyToOutage++
            SlotDiffKind.OUTAGE_TO_UNCERTAINTY -> outageToUncertainty++
            SlotDiffKind.DETAIL_CHANGED -> detailChanged++
        }
        val seriesSlot = timeSeries.getOrNull(index)
        val start = normalizedSlotStart(index, seriesSlot?.start)
        val end = normalizedSlotEnd(index, seriesSlot?.end)
        slots += SlotDiff(
            index = index,
            start = start,
            end = end,
            before = beforeCode,
            after = afterCode,
            kind = kind,
        )
    }

    return VersionDiff(
        before = before,
        after = after,
        slots = slots,
        addedOutageSlots = addedOutage,
        removedOutageSlots = removedOutage,
        addedUncertaintySlots = addedUncertainty,
        removedUncertaintySlots = removedUncertainty,
        uncertaintyToOutageSlots = uncertaintyToOutage,
        outageToUncertaintySlots = outageToUncertainty,
        detailChangedSlots = detailChanged,
    )
}

/**
 * Classifies one slot transition. Identical raw codes are always [SlotDiffKind.SAME];
 * different raw codes are compared by [statusCategory], with same-category
 * differences (for example OFF vs SURE_OFF) reported as [SlotDiffKind.DETAIL_CHANGED].
 */
private fun slotDiffKind(before: String, after: String): SlotDiffKind {
    if (before == after) return SlotDiffKind.SAME
    val beforeKey = statusKey(before)
    val afterKey = statusKey(after)
    // Legacy API aliases (ENABLE -> ON) are the same canonical state. Unknown
    // raw codes still differ from each other inside the OFF category.
    if (beforeKey == afterKey && isOfficialStatusCode(before) && isOfficialStatusCode(after)) {
        return SlotDiffKind.SAME
    }
    val beforeCategory = statusCategory(before)
    val afterCategory = statusCategory(after)
    if (beforeCategory == afterCategory) return SlotDiffKind.DETAIL_CHANGED
    return when (beforeCategory) {
        StatusCategory.ON -> when (afterCategory) {
            StatusCategory.OFF -> SlotDiffKind.ADDED_OUTAGE
            StatusCategory.PROBABLY -> SlotDiffKind.ADDED_UNCERTAINTY
            StatusCategory.ON -> SlotDiffKind.DETAIL_CHANGED
        }
        StatusCategory.OFF -> when (afterCategory) {
            StatusCategory.ON -> SlotDiffKind.REMOVED_OUTAGE
            StatusCategory.PROBABLY -> SlotDiffKind.OUTAGE_TO_UNCERTAINTY
            StatusCategory.OFF -> SlotDiffKind.DETAIL_CHANGED
        }
        StatusCategory.PROBABLY -> when (afterCategory) {
            StatusCategory.ON -> SlotDiffKind.REMOVED_UNCERTAINTY
            StatusCategory.OFF -> SlotDiffKind.UNCERTAINTY_TO_OUTAGE
            StatusCategory.PROBABLY -> SlotDiffKind.DETAIL_CHANGED
        }
    }
}

private fun isOfficialStatusCode(code: String): Boolean = when (code.trim().uppercase(Locale.ROOT)) {
    Statuses.ON, "ENABLE", Statuses.POSSIBLE_OUTAGE, Statuses.PROBABLY_OFF, Statuses.OFF, Statuses.SURE_OFF -> true
    else -> false
}

/** One contiguous change range used by notification/summary formatters. */
data class ChangeSummaryRange(
    val kind: SlotDiffKind,
    val start: String,
    val end: String,
    val before: String = "",
    val after: String = "",
)

/**
 * Groups contiguous changed slots by kind in a fixed display order. For
 * DETAIL_CHANGED, adjacent slots are merged only when both raw codes match, so
 * different five-state transitions never collapse into one line.
 */
fun changeSummaryRanges(diff: VersionDiff): List<ChangeSummaryRange> {
    val orderedKinds = listOf(
        SlotDiffKind.ADDED_OUTAGE,
        SlotDiffKind.REMOVED_OUTAGE,
        SlotDiffKind.ADDED_UNCERTAINTY,
        SlotDiffKind.REMOVED_UNCERTAINTY,
        SlotDiffKind.UNCERTAINTY_TO_OUTAGE,
        SlotDiffKind.OUTAGE_TO_UNCERTAINTY,
        SlotDiffKind.DETAIL_CHANGED,
    )
    val result = ArrayList<ChangeSummaryRange>()
    for (kind in orderedKinds) {
        val slots = diff.slots.filter { it.kind == kind }
        if (slots.isEmpty()) continue
        var rangeStart = slots.first()
        var rangeEnd = slots.first()
        fun flushRange() {
            result += ChangeSummaryRange(
                kind = kind,
                start = rangeStart.start,
                end = rangeEnd.end,
                before = rangeStart.before,
                after = rangeStart.after,
            )
        }
        for (slot in slots.drop(1)) {
            val samePair = kind != SlotDiffKind.DETAIL_CHANGED ||
                (slot.before == rangeStart.before && slot.after == rangeStart.after)
            if (slot.index == rangeEnd.index + 1 && samePair) {
                rangeEnd = slot
            } else {
                flushRange()
                rangeStart = slot
                rangeEnd = slot
            }
        }
        flushRange()
    }
    return result
}
