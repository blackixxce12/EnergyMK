package ua.mk.energy.app.export

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ua.mk.energy.app.analytics.WeekAnalytics
import ua.mk.energy.app.analytics.timeLabel
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.history.ScheduleVersion

// ---------------------------------------------------------------------------
// Export DTOs (stable snake_case JSON contract, pure kotlinx.serialization).
// ---------------------------------------------------------------------------

@Serializable
data class ExportSelectedQueue(
    val id: Long,
    val name: String,
    @SerialName("profile_name") val profileName: String,
)

@Serializable
data class ExportLongestRun(
    @SerialName("start_date") val startDate: String,
    @SerialName("start_slot") val startSlot: Int,
    @SerialName("end_date") val endDate: String,
    @SerialName("end_slot_exclusive") val endSlotExclusive: Int,
    val minutes: Int,
)

@Serializable
data class ExportDayStatistics(
    val date: String,
    val weekday: Int,
    @SerialName("on_minutes") val onMinutes: Int,
    @SerialName("off_minutes") val offMinutes: Int,
    @SerialName("probably_minutes") val probablyMinutes: Int,
    @SerialName("longest_on_minutes") val longestOnMinutes: Int,
    @SerialName("longest_on_start_slot") val longestOnStartSlot: Int? = null,
    @SerialName("longest_on_end_slot_exclusive") val longestOnEndSlotExclusive: Int? = null,
    @SerialName("on_windows") val onWindows: Int,
    @SerialName("outage_windows") val outageWindows: Int,
    @SerialName("non_on_windows") val nonOnWindows: Int,
    @SerialName("short_on_windows") val shortOnWindows: Int,
    val transitions: Int,
    @SerialName("morning_on_minutes") val morningOnMinutes: Int,
    @SerialName("evening_on_minutes") val eveningOnMinutes: Int,
)

@Serializable
data class ExportStatistics(
    @SerialName("queue_id") val queueId: Long,
    @SerialName("queue_name") val queueName: String,
    @SerialName("total_days") val totalDays: Int,
    @SerialName("on_minutes") val onMinutes: Int,
    @SerialName("off_minutes") val offMinutes: Int,
    @SerialName("probably_minutes") val probablyMinutes: Int,
    @SerialName("longest_on_minutes") val longestOnMinutes: Int,
    @SerialName("longest_on") val longestOn: ExportLongestRun? = null,
    @SerialName("best_day") val bestDay: String? = null,
    @SerialName("total_outage_windows") val totalOutageWindows: Int,
    val days: List<ExportDayStatistics> = emptyList(),
) {
    companion object {
        fun from(analytics: WeekAnalytics, queueId: Long, queueName: String): ExportStatistics =
            ExportStatistics(
                queueId = queueId,
                queueName = queueName,
                totalDays = analytics.totalDays,
                onMinutes = analytics.onMinutes,
                offMinutes = analytics.offMinutes,
                probablyMinutes = analytics.probablyMinutes,
                longestOnMinutes = analytics.longestOn?.minutes ?: 0,
                longestOn = analytics.longestOn?.let { run ->
                    ExportLongestRun(
                        startDate = run.startDate,
                        startSlot = run.startSlot,
                        endDate = run.endDate,
                        endSlotExclusive = run.endSlotExclusive,
                        minutes = run.minutes,
                    )
                },
                bestDay = analytics.bestDay?.date,
                totalOutageWindows = analytics.totalOutageWindows,
                days = analytics.days.sortedBy { it.date }.map { day ->
                    ExportDayStatistics(
                        date = day.date,
                        weekday = day.weekday,
                        onMinutes = day.onMinutes,
                        offMinutes = day.offMinutes,
                        probablyMinutes = day.probablyMinutes,
                        longestOnMinutes = day.longestOnMinutes,
                        longestOnStartSlot = day.longestOnStartSlot,
                        longestOnEndSlotExclusive = day.longestOnEndSlotExclusive,
                        onWindows = day.onWindows,
                        outageWindows = day.outageWindows,
                        nonOnWindows = day.nonOnWindows,
                        shortOnWindows = day.shortOnWindows,
                        transitions = day.transitions,
                        morningOnMinutes = day.morningOnMinutes,
                        eveningOnMinutes = day.eveningOnMinutes,
                    )
                },
            )
    }
}

@Serializable
data class ExportHistoryVersion(
    val id: Long,
    @SerialName("queue_id") val queueId: Long,
    @SerialName("queue_name") val queueName: String,
    val date: String,
    @SerialName("captured_at_ms") val capturedAtMs: Long,
    @SerialName("fetched_at") val fetchedAt: String,
    val statuses: List<String> = emptyList(),
    val transport: String = "direct",
    @SerialName("revision_at") val revisionAt: String? = null,
    val fingerprint: String = "",
) {
    companion object {
        fun from(version: ScheduleVersion): ExportHistoryVersion = ExportHistoryVersion(
            id = version.id,
            queueId = version.queueId,
            queueName = version.queueName,
            date = version.date,
            capturedAtMs = version.capturedAtMs,
            fetchedAt = version.fetchedAt,
            statuses = version.statuses,
            transport = version.transport,
            revisionAt = version.revisionAt,
            fingerprint = version.fingerprint,
        )
    }
}

@Serializable
data class ScheduleExport(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("app_version") val appVersion: String,
    @SerialName("exported_at_ms") val exportedAtMs: Long,
    val source: String = "",
    @SerialName("fetched_at") val fetchedAt: String = "",
    @SerialName("revision_at") val revisionAt: String? = null,
    val transport: String = "direct",
    @SerialName("active_profile_id") val activeProfileId: String = AddressProfile.DEFAULT_ID,
    val profiles: List<AddressProfile> = emptyList(),
    @SerialName("selected_queue") val selectedQueue: ExportSelectedQueue,
    @SerialName("compare_queues") val compareQueues: List<String> = emptyList(),
    @SerialName("time_series") val timeSeries: List<TimeSlot> = emptyList(),
    val days: List<DayData> = emptyList(),
    val statistics: ExportStatistics? = null,
    val history: List<ExportHistoryVersion> = emptyList(),
    val warnings: List<String> = emptyList(),
)

// ---------------------------------------------------------------------------
// Pure-JVM export manager (no Android imports).
// ---------------------------------------------------------------------------

object ExportManager {
    const val MIME_CSV = "text/csv"
    const val MIME_JSON = "application/json"
    const val MIME_ICS = "text/calendar"
    const val MIME_BACKUP = "application/json"

    const val EXPORT_SCHEMA_VERSION = 1

    private const val UTF8_BOM = "\uFEFF"
    private const val CRLF = "\r\n"
    private const val CSV_HEADER =
        "record_type,date,weekday,slot,start,end,status,category,queue_id,queue_name,profile,metric,value"
    private const val RECORD_SCHEDULE = "SCHEDULE"
    private const val RECORD_STATISTICS = "STATISTICS"
    private val CSV_FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    private val fileStampFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)

    /** Schedule times (and file stamps) are Kyiv local wall-clock times. */
    private val exportZone: ZoneId = runCatching { ZoneId.of("Europe/Kyiv") }
        .getOrElse { runCatching { ZoneId.of("Europe/Kiev") }.getOrDefault(ZoneOffset.ofHours(2)) }

    private val exportJson: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    // -----------------------------------------------------------------------
    // File names
    // -----------------------------------------------------------------------

    private fun fileStamp(nowMs: Long): String =
        fileStampFormat.format(Instant.ofEpochMilli(nowMs).atZone(exportZone))

    /** `energymk-schedule-YYYYMMDD-HHmm.csv` (Kyiv local time). */
    fun csvFileName(nowMs: Long): String = "energymk-schedule-${fileStamp(nowMs)}.csv"

    /** `energymk-schedule-YYYYMMDD-HHmm.json` (Kyiv local time). */
    fun jsonFileName(nowMs: Long): String = "energymk-schedule-${fileStamp(nowMs)}.json"

    /** `energymk-calendar-YYYYMMDD-HHmm.ics` (Kyiv local time). */
    fun icsFileName(nowMs: Long): String = "energymk-calendar-${fileStamp(nowMs)}.ics"

    /** `energymk-backup-YYYYMMDD-HHmm.json` (Kyiv local time). */
    fun backupFileName(nowMs: Long): String = "energymk-backup-${fileStamp(nowMs)}.json"

    // -----------------------------------------------------------------------
    // CSV
    // -----------------------------------------------------------------------

    /**
     * Builds a UTF-8 (with BOM) CSV with the fixed 13-column header:
     * `record_type,date,weekday,slot,start,end,status,category,queue_id,queue_name,profile,metric,value`.
     *
     * - `SCHEDULE` rows: 48 half-hour slots for every published day
     *   (`has_schedule == true`), weekday as ISO number 1..7, raw status code
     *   and category (`ON`/`OFF`/`PROBABLY`).
     * - `STATISTICS` rows: overall week metrics (empty date) and per-day
     *   metrics when [analytics] is provided; skipped entirely when `null`.
     */
    fun buildScheduleCsv(
        data: AppData,
        queueId: Long,
        queueName: String,
        profileName: String,
        analytics: WeekAnalytics? = null,
        timeSeries: List<TimeSlot> = data.timeSeries,
    ): String {
        val sb = StringBuilder()
        sb.append(UTF8_BOM).append(CSV_HEADER).append(CRLF)
        val queueIdText = queueId.toString()

        val days = data.days.filter { it.hasSchedule }.sortedBy { it.date }
        for (day in days) {
            val weekday = isoWeekday(day.date)
            val statuses = day.statusesFor(queueId)
            for (slot in 0 until Statuses.SLOT_COUNT) {
                val code = statuses.getOrElse(slot) { Statuses.ON }
                val category = statusCategory(code).name
                appendCsvRow(
                    sb,
                    listOf(
                        RECORD_SCHEDULE,
                        neutralizeCsvFormula(day.date),
                        weekday.toString(),
                        slot.toString(),
                        neutralizeCsvFormula(timeLabel(slot, timeSeries)),
                        neutralizeCsvFormula(timeLabel(slot + 1, timeSeries)),
                        neutralizeCsvFormula(code),
                        neutralizeCsvFormula(category),
                        queueIdText,
                        neutralizeCsvFormula(queueName),
                        neutralizeCsvFormula(profileName),
                        "",
                        "",
                    ),
                )
            }
        }

        if (analytics != null) {
            appendStatRow(sb, "", "", queueIdText, queueName, profileName, "guaranteed_light_minutes", analytics.onMinutes.toString())
            appendStatRow(sb, "", "", queueIdText, queueName, profileName, "outage_minutes", analytics.offMinutes.toString())
            appendStatRow(sb, "", "", queueIdText, queueName, profileName, "uncertainty_minutes", analytics.probablyMinutes.toString())
            appendStatRow(
                sb, "", "", queueIdText, queueName, profileName,
                "longest_continuous_light_minutes", (analytics.longestOn?.minutes ?: 0).toString(),
            )
            appendStatRow(sb, "", "", queueIdText, queueName, profileName, "published_days", analytics.totalDays.toString())
            appendStatRow(sb, "", "", queueIdText, queueName, profileName, "total_outage_windows", analytics.totalOutageWindows.toString())
            for (day in analytics.days.sortedBy { it.date }) {
                val weekday = day.weekday.toString()
                appendStatRow(sb, day.date, weekday, queueIdText, queueName, profileName, "day_on_minutes", day.onMinutes.toString())
                appendStatRow(sb, day.date, weekday, queueIdText, queueName, profileName, "day_off_minutes", day.offMinutes.toString())
                appendStatRow(sb, day.date, weekday, queueIdText, queueName, profileName, "day_probably_minutes", day.probablyMinutes.toString())
                appendStatRow(sb, day.date, weekday, queueIdText, queueName, profileName, "day_outage_windows", day.outageWindows.toString())
            }
        }
        return sb.toString()
    }

    private fun appendStatRow(
        sb: StringBuilder,
        date: String,
        weekday: String,
        queueId: String,
        queueName: String,
        profileName: String,
        metric: String,
        value: String,
    ) {
        appendCsvRow(
            sb,
            listOf(
                RECORD_STATISTICS,
                neutralizeCsvFormula(date),
                weekday,
                "",
                "",
                "",
                "",
                "",
                queueId,
                neutralizeCsvFormula(queueName),
                neutralizeCsvFormula(profileName),
                neutralizeCsvFormula(metric),
                value,
            ),
        )
    }

    private fun appendCsvRow(sb: StringBuilder, fields: List<String>) {
        for (index in fields.indices) {
            if (index > 0) sb.append(',')
            sb.append(csvEscape(fields[index]))
        }
        sb.append(CRLF)
    }

    /**
     * Neutralizes spreadsheet formula injection by prefixing `'` when a text
     * field starts with a formula trigger (`=`, `+`, `-`, `@`, `\t`, `\r`),
     * including after leading ASCII spaces or line feeds.
     */
    fun neutralizeCsvFormula(field: String): String {
        if (field.isEmpty()) return field
        if (field[0] in CSV_FORMULA_TRIGGERS) return "'$field"
        val firstNonPadding = field.firstOrNull { it != ' ' && it != '\n' } ?: return field
        return if (firstNonPadding in CSV_FORMULA_TRIGGERS) "'$field" else field
    }

    /** RFC 4180 field escaping: quotes fields containing separators/quotes/newlines. */
    fun csvEscape(field: String): String {
        val needsQuoting = field.any { it == ',' || it == '"' || it == '\n' || it == '\r' } ||
            field.firstOrNull()?.isWhitespace() == true ||
            field.lastOrNull()?.isWhitespace() == true
        if (!needsQuoting) return field
        val sb = StringBuilder(field.length + 2)
        sb.append('"')
        for (ch in field) {
            if (ch == '"') sb.append('"')
            sb.append(ch)
        }
        sb.append('"')
        return sb.toString()
    }

    private fun isoWeekday(date: String): Int =
        runCatching { LocalDate.parse(date).dayOfWeek.value }.getOrDefault(0)

    // -----------------------------------------------------------------------
    // JSON
    // -----------------------------------------------------------------------

    /**
     * Builds a pretty-printed JSON export (schema version 1) with source
     * metadata, profiles, selected queue, time series, all days of [data],
     * optional [analytics] summary and the supplied [history] versions.
     * `null` fields (for example `statistics` when [analytics] is `null`) are
     * omitted.
     */
    fun buildJsonExport(
        appVersion: String,
        exportedAtMs: Long,
        prefs: UserPrefs,
        data: AppData,
        queueId: Long,
        queueName: String,
        profileName: String,
        analytics: WeekAnalytics?,
        history: List<ScheduleVersion>,
    ): String {
        val dto = ScheduleExport(
            schemaVersion = EXPORT_SCHEMA_VERSION,
            appVersion = appVersion,
            exportedAtMs = exportedAtMs,
            source = data.source,
            fetchedAt = data.fetchedAt,
            revisionAt = data.revisionAt,
            transport = data.transport,
            activeProfileId = prefs.activeProfile().id,
            profiles = prefs.profiles,
            selectedQueue = ExportSelectedQueue(id = queueId, name = queueName, profileName = profileName),
            compareQueues = prefs.compareQueues,
            timeSeries = data.timeSeries.mapIndexed { index, slot ->
                slot.copy(end = normalizedSlotEnd(index, slot.end))
            },
            days = data.days,
            statistics = analytics?.let { ExportStatistics.from(it, queueId, queueName) },
            history = history.map { ExportHistoryVersion.from(it) },
            warnings = data.warnings,
        )
        return exportJson.encodeToString(ScheduleExport.serializer(), dto)
    }
}
