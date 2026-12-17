package ua.mk.energy.app.history

import java.util.Locale
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.statusCategory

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
        val kind = slotDiffKind(beforeCode, afterCode)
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
        val start = seriesSlot?.start?.takeIf { it.isNotBlank() }
            ?: formatSlotTime(index * Statuses.SLOT_MINUTES)
        val end = seriesSlot?.end?.takeIf { it.isNotBlank() }
            ?: formatSlotTime((index + 1) * Statuses.SLOT_MINUTES)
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

/** Formats minutes from midnight as "HH:mm" (1410 -> "23:30", 1440 -> "24:00"). */
private fun formatSlotTime(minutesFromMidnight: Int): String {
    val hours = minutesFromMidnight / 60
    val minutes = minutesFromMidnight % 60
    return String.format(Locale.ROOT, "%02d:%02d", hours, minutes)
}
