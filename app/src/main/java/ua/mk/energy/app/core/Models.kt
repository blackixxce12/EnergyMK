package ua.mk.energy.app.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Shared JSON configuration for every payload exchanged with the Rust core. */
val AppJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    isLenient = true
    explicitNulls = false
}

@Serializable
data class Envelope(
    val ok: Boolean = false,
    val data: AppData? = null,
    val transport: String = "none",
    @SerialName("from_cache") val fromCache: Boolean = false,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class AppData(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    val source: String = "",
    @SerialName("fetched_at") val fetchedAt: String = "",
    val transport: String = "direct",
    @SerialName("reference_fetched_at") val referenceFetchedAt: String = "",
    @SerialName("revision_at") val revisionAt: String? = null,
    @SerialName("today_kyiv") val todayKyiv: String = "",
    val timezone: String = "Europe/Kyiv",
    val queues: List<QueueInfo> = emptyList(),
    @SerialName("time_series") val timeSeries: List<TimeSlot> = emptyList(),
    val days: List<DayData> = emptyList(),
    val warnings: List<String> = emptyList(),
)

@Serializable
data class QueueInfo(
    val id: Long,
    val name: String,
    @SerialName("type_id") val typeId: Int = 0,
    val type: String = "other",
    val enabled: Boolean = false,
)

@Serializable
data class TimeSlot(
    val id: Long,
    val start: String,
    val end: String,
)

@Serializable
data class DayData(
    val date: String,
    @SerialName("date_label") val dateLabel: String,
    @SerialName("schedule_ids") val scheduleIds: List<Long> = emptyList(),
    @SerialName("has_schedule") val hasSchedule: Boolean = false,
    val queues: List<DayQueue> = emptyList(),
)

@Serializable
data class DayQueue(
    @SerialName("queue_id") val queueId: Long,
    @SerialName("queue_name") val queueName: String,
    val statuses: List<String> = emptyList(),
)

// ---------------------------------------------------------------------------
// Comparison payloads
// ---------------------------------------------------------------------------

@Serializable
data class CompareEnvelope(
    val ok: Boolean = false,
    val result: CompareResult? = null,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class CompareResult(
    val date: String = "",
    @SerialName("date_label") val dateLabel: String = "",
    val timezone: String = "Europe/Kyiv",
    @SerialName("has_schedule") val hasSchedule: Boolean = false,
    val queues: List<CompareQueue> = emptyList(),
    val stats: List<QueueStats> = emptyList(),
    val leaders: Leaders = Leaders(),
    val slots: List<SlotComparison> = emptyList(),
    val windows: List<CompareWindow> = emptyList(),
    val pairwise: List<PairwiseStats> = emptyList(),
    @SerialName("total_minutes") val totalMinutes: Int = 1440,
)

@Serializable
data class CompareQueue(val id: Long, val name: String)

@Serializable
data class QueueStats(
    @SerialName("queue_id") val queueId: Long,
    @SerialName("queue_name") val queueName: String,
    @SerialName("on_minutes") val onMinutes: Int = 0,
    @SerialName("off_minutes") val offMinutes: Int = 0,
    @SerialName("probably_minutes") val probablyMinutes: Int = 0,
    @SerialName("best_light_minutes") val bestLightMinutes: Int = 0,
    @SerialName("expected_light_minutes") val expectedLightMinutes: Int = 0,
    @SerialName("total_minutes") val totalMinutes: Int = 1440,
)

@Serializable
data class Leaders(
    @SerialName("most_light_ids") val mostLightIds: List<Long> = emptyList(),
    @SerialName("least_light_ids") val leastLightIds: List<Long> = emptyList(),
    @SerialName("most_off_ids") val mostOffIds: List<Long> = emptyList(),
    @SerialName("least_off_ids") val leastOffIds: List<Long> = emptyList(),
    @SerialName("most_uncertain_ids") val mostUncertainIds: List<Long> = emptyList(),
    @SerialName("least_uncertain_ids") val leastUncertainIds: List<Long> = emptyList(),
)

@Serializable
data class SlotStatus(
    @SerialName("queue_id") val queueId: Long,
    val status: String,
)

@Serializable
data class SlotComparison(
    val index: Int = 0,
    val start: String = "",
    val end: String = "",
    val statuses: List<SlotStatus> = emptyList(),
    val kind: String = "all_on",
    @SerialName("on_ids") val onIds: List<Long> = emptyList(),
    @SerialName("off_ids") val offIds: List<Long> = emptyList(),
    @SerialName("probably_ids") val probablyIds: List<Long> = emptyList(),
)

@Serializable
data class CompareWindow(
    @SerialName("start_index") val startIndex: Int = 0,
    @SerialName("end_index") val endIndex: Int = 0,
    val start: String = "",
    val end: String = "",
    @SerialName("slot_count") val slotCount: Int = 0,
    val kind: String = "all_on",
    @SerialName("on_ids") val onIds: List<Long> = emptyList(),
    @SerialName("off_ids") val offIds: List<Long> = emptyList(),
    @SerialName("probably_ids") val probablyIds: List<Long> = emptyList(),
)

@Serializable
data class PairwiseStats(
    @SerialName("a_id") val aId: Long = 0,
    @SerialName("b_id") val bId: Long = 0,
    @SerialName("a_name") val aName: String = "",
    @SerialName("b_name") val bName: String = "",
    @SerialName("common_on_minutes") val commonOnMinutes: Int = 0,
    @SerialName("common_off_minutes") val commonOffMinutes: Int = 0,
    @SerialName("clear_a_minutes") val clearAMinutes: Int = 0,
    @SerialName("clear_b_minutes") val clearBMinutes: Int = 0,
    @SerialName("uncertain_minutes") val uncertainMinutes: Int = 0,
    @SerialName("weak_a_minutes") val weakAMinutes: Int = 0,
    @SerialName("weak_b_minutes") val weakBMinutes: Int = 0,
    @SerialName("common_probably_minutes") val commonProbablyMinutes: Int = 0,
    @SerialName("tie_raw_diff_slots") val tieRawDiffSlots: Int = 0,
    val verdict: String = "equal",
    /** "a" | "b" | "a_weak" | "b_weak" | "equal" | "depends_on_q" */
    val dominance: String = "equal",
    @SerialName("delta_worst_minutes") val deltaWorstMinutes: Int = 0,
    @SerialName("delta_best_minutes") val deltaBestMinutes: Int = 0,
    @SerialName("q_star") val qStar: Double? = null,
    @SerialName("has_uncertainty") val hasUncertainty: Boolean = false,
)

// ---------------------------------------------------------------------------
// Address directory payloads
// ---------------------------------------------------------------------------

@Serializable
data class AddrItem(val id: Long, val name: String)

@Serializable
data class AddrOptionsEnvelope(
    val ok: Boolean = false,
    val level: String = "",
    @SerialName("parent_id") val parentId: Long = 0,
    val items: List<AddrItem> = emptyList(),
    val transport: String = "none",
    @SerialName("from_cache") val fromCache: Boolean = false,
    val warning: String? = null,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class ResolvedQueue(
    @SerialName("queue_id") val queueId: Long,
    @SerialName("queue_name") val queueName: String,
    @SerialName("type_id") val typeId: Int = 0,
    @SerialName("queue_type") val queueType: String = "other",
    val enabled: Boolean = false,
    @SerialName("outage_type") val outageType: String? = null,
)

@Serializable
data class AddrResolveEnvelope(
    val ok: Boolean = false,
    val items: List<ResolvedQueue> = emptyList(),
    val transport: String = "none",
    @SerialName("from_cache") val fromCache: Boolean = false,
    val warning: String? = null,
    val error: String? = null,
    @SerialName("error_code") val errorCode: String? = null,
)

@Serializable
data class RecentAddress(
    val label: String,
    val queueName: String,
    val queueId: Long,
    val savedAt: Long = 0,
)
