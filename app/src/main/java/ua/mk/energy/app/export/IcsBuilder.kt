package ua.mk.energy.app.export

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import ua.mk.energy.app.R
import ua.mk.energy.app.analytics.timeLabel
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.kyivSlotBoundaryInstant
import ua.mk.energy.app.core.queueById
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.history.SlotDiff
import ua.mk.energy.app.history.SlotDiffKind
import ua.mk.energy.app.history.VersionDiff
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.i18n.AppStrings

// ---------------------------------------------------------------------------
// Calendar zone & shared constants
// ---------------------------------------------------------------------------

/** IANA id written into ICS files and Android calendar events. */
const val CALENDAR_TIMEZONE = "Europe/Kyiv"

/**
 * Resolves Europe/Kyiv with the same fallback chain as the UI: legacy
 * Europe/Kiev on older Android tzdata, then a fixed UTC+2 offset.
 */
val KYIV_CALENDAR_ZONE: ZoneId = runCatching { ZoneId.of("Europe/Kyiv") }
    .getOrElse { runCatching { ZoneId.of("Europe/Kiev") }.getOrDefault(ZoneOffset.ofHours(2)) }

/** Converts an epoch timestamp to Kyiv local wall-clock time. */
fun epochMsToKyivLocal(ms: Long): LocalDateTime =
    Instant.ofEpochMilli(ms).atZone(KYIV_CALENDAR_ZONE).toLocalDateTime()

const val AVAILABILITY_BUSY = "busy"
const val AVAILABILITY_FREE = "free"

const val KIND_OUTAGE = "outage"
const val KIND_RESTORE = "restore"
const val KIND_CHANGE = "change"

/** How many diff category lines are shown before the "more changes" line. */
const val DEFAULT_CHANGE_DESCRIPTION_LINES = 5

// ---------------------------------------------------------------------------
// Localized templates
// ---------------------------------------------------------------------------

/**
 * Localized strings used to build calendar events. Produced by
 * [calendarStrings] from the `expdata_*` resources; tests and pure callers can
 * construct it directly without Android resources.
 */
data class CalendarStrings(
    val calendarName: String,
    val defaultProfileName: String,
    val outagePrefix: String,
    val restorePrefix: String,
    val changePrefix: String,
    /** `%1$s` window start, `%2$s` window end, `%3$s` queue name, `%4$s` profile name. */
    val outageDescription: String,
    /** `%1$s` window start, `%2$s` window end, `%3$s` queue name, `%4$s` profile name. */
    val restoreDescription: String,
    /** `%1$s` ISO date of the changed schedule day. */
    val changeDescriptionHeader: String,
    /** `%1$s` slot ranges, e.g. `02:00–03:30, 05:00–05:30`. */
    val addedOutageLabel: String,
    /** `%1$s` slot ranges. */
    val removedOutageLabel: String,
    /** `%1$s` slot ranges. */
    val addedUncertaintyLabel: String,
    /** `%1$s` slot ranges. */
    val removedUncertaintyLabel: String,
    /** `%1$s` slot ranges. */
    val uncertaintyToOutageLabel: String,
    /** `%1$s` slot ranges. */
    val outageToUncertaintyLabel: String,
    /** `%1$s` slot ranges. */
    val detailChangedLabel: String,
    /** `%1$d` number of hidden lines. */
    val moreChangesLabel: String,
    /** Optional suffix for probable slots (reserved, currently unused). */
    val probableSuffix: String = "",
    /** `%1$s` official five-state label(s) of the outage window. */
    val statusLineLabel: String = "Статус: %1\$s",
    /** Official five-state labels keyed by canonical code; defaults to the code itself. */
    val statusLabels: Map<String, String> = emptyMap(),
)

private fun CalendarStrings.statusLabel(code: String): String {
    val key = statusKey(code)
    return statusLabels[key] ?: key
}

private fun CalendarStrings.withStatusLine(base: String, codes: List<String>): String {
    if (codes.isEmpty()) return base
    val labels = codes.map { statusLabel(it) }.joinToString(" / ")
    return base + "\n" + formatTemplate(statusLineLabel, labels)
}

/** Reads all `expdata_*` calendar templates from the active locale. */
fun calendarStrings(s: AppStrings): CalendarStrings = CalendarStrings(
    calendarName = s.raw(R.string.expdata_calendar_name),
    defaultProfileName = s.raw(R.string.expdata_default_profile),
    outagePrefix = s.raw(R.string.expdata_event_outage),
    restorePrefix = s.raw(R.string.expdata_event_restore),
    changePrefix = s.raw(R.string.expdata_event_change),
    outageDescription = s.raw(R.string.expdata_desc_outage),
    restoreDescription = s.raw(R.string.expdata_desc_restore),
    changeDescriptionHeader = s.raw(R.string.expdata_desc_change_header),
    addedOutageLabel = s.raw(R.string.expdata_diff_added_outage),
    removedOutageLabel = s.raw(R.string.expdata_diff_removed_outage),
    addedUncertaintyLabel = s.raw(R.string.expdata_diff_added_uncertainty),
    removedUncertaintyLabel = s.raw(R.string.expdata_diff_removed_uncertainty),
    uncertaintyToOutageLabel = s.raw(R.string.expdata_diff_uncertainty_to_outage),
    outageToUncertaintyLabel = s.raw(R.string.expdata_diff_outage_to_uncertainty),
    detailChangedLabel = s.raw(R.string.expdata_diff_detail_changed),
    moreChangesLabel = s.raw(R.string.expdata_diff_more),
    probableSuffix = s.raw(R.string.expdata_probable_suffix),
    statusLineLabel = s.raw(R.string.expdata_status_line),
    statusLabels = mapOf(
        Statuses.ON to s.statusFullOn,
        Statuses.POSSIBLE_OUTAGE to s.statusFullPossible,
        Statuses.PROBABLY_OFF to s.statusFullProbably,
        Statuses.OFF to s.statusFullOff,
        Statuses.SURE_OFF to s.statusFullSureOff,
    ),
)

// ---------------------------------------------------------------------------
// Profile → queue resolution
// ---------------------------------------------------------------------------

/** A profile resolved to a concrete queue target for calendar events. */
data class ResolvedProfileQueue(
    val profileId: String,
    val displayName: String,
    val queueId: Long,
    val queueName: String,
)

/**
 * Resolves each profile to its sub-queue: direct lookup by `queueId` among
 * sub-queues first, then fallback by `queueName` among sub-queues. Profiles
 * that only match a non-sub queue are skipped so aggregate/group queues are
 * never exported as outage schedules.
 *
 * Profiles are processed in the given order; the first profile per resolved
 * `queueId` (and the first occurrence of each profile id) wins, so callers
 * should put the active profile first.
 */
fun resolveProfileQueues(
    profiles: List<AddressProfile>,
    data: AppData,
    strings: CalendarStrings,
): List<ResolvedProfileQueue> {
    val result = ArrayList<ResolvedProfileQueue>()
    val seenProfileIds = HashSet<String>()
    val seenQueueIds = HashSet<Long>()
    val subQueues = data.subQueues()
    for (raw in profiles) {
        val profile = raw.sanitized()
        if (!seenProfileIds.add(profile.id)) continue
        val direct = subQueues.firstOrNull { it.id == profile.queueId }
        val fallback = subQueues.firstOrNull { it.name == profile.queueName }
        val resolved = direct ?: fallback
        if (resolved == null &&
            (data.queueById(profile.queueId) != null || data.queues.any { it.name == profile.queueName })
        ) {
            continue
        }
        val queueId = resolved?.id ?: profile.queueId
        if (!seenQueueIds.add(queueId)) continue
        val queueName = resolved?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: profile.queueName.trim().ifEmpty { "ID $queueId" }
        val displayName = profile.name.trim().ifEmpty { strings.defaultProfileName }
        result += ResolvedProfileQueue(
            profileId = profile.id,
            displayName = displayName,
            queueId = queueId,
            queueName = queueName,
        )
    }
    return result
}

// ---------------------------------------------------------------------------
// Calendar events (pure, shared by ICS export and Android calendar sync)
// ---------------------------------------------------------------------------

data class CalendarEvent(
    /** Stable ASCII key, e.g. `outage|profileId|date|startSlot|endSlot`. */
    val key: String,
    /** `energymk-` + sanitized key + `@energymk.local`. */
    val uid: String,
    val profileId: String,
    val profileName: String,
    val queueId: Long,
    val queueName: String,
    val date: String,
    val title: String,
    val description: String,
    /** Kyiv local wall time, nominal slot boundary. */
    val startLocalDateTime: LocalDateTime,
    val endLocalDateTime: LocalDateTime,
    /** Version index for that queue/day (number of prior changes). */
    val sequence: Int,
    val lastModifiedMs: Long,
    /** `"busy"` or `"free"`. */
    val availability: String,
    /** `"outage"`, `"restore"` or `"change"`. */
    val kind: String,
    /** Exact UTC epoch start/end when known (e.g. instant-based `change` events across DST). */
    val startInstantMs: Long? = null,
    val endInstantMs: Long? = null,
    /** Raw official five-state codes involved (OFF/SURE_OFF/etc.) for ICS metadata. */
    val statusCodes: List<String> = emptyList(),
)

private const val MAX_UID_CLEANED_LENGTH = 180
private val ISO_DATE_TOKEN = Regex("^\\d{4}-\\d{2}-\\d{2}$")

private fun isUidSafeChar(ch: Char): Boolean =
    (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') ||
        ch == '.' || ch == '_' || ch == '-'

/**
 * A canonical part contains only ASCII word characters plus single, non-edge
 * hyphens. This keeps 1.1.0-compatible UIDs for UUID profile ids (hyphenated)
 * while still rejecting keys that the legacy separator collapse would make
 * ambiguous (`a--b` vs `a-b`, punctuation, non-ASCII, pipes, ...).
 */
private fun isCanonicalUidPart(part: String): Boolean {
    if (part.isEmpty()) return false
    var previousDash = false
    for ((index, ch) in part.withIndex()) {
        if (ch == '-') {
            if (index == 0 || index == part.lastIndex || previousDash) return false
            previousDash = true
        } else {
            if (!isUidSafeChar(ch)) return false
            previousDash = false
        }
    }
    return true
}

private fun isSimpleReadableKey(key: String): Boolean {
    if (key.isEmpty()) return false
    val parts = key.split('|')
    val dateIndex = when {
        parts.size == 5 && parts[0] == KIND_OUTAGE -> 2
        parts.size == 4 && parts[0] == KIND_RESTORE -> 2
        parts.size == 5 && parts[0] == KIND_CHANGE -> 3
        else -> return false
    }
    for (index in parts.indices) {
        val part = parts[index]
        if (part.isEmpty()) return false
        if (index == dateIndex && ISO_DATE_TOKEN.matches(part)) continue
        if (!isCanonicalUidPart(part)) return false
    }
    return true
}

/**
 * Builds a stable, ASCII-only UID from an event key. Keeps the legacy 1.1.0
 * readable format for canonical ASCII keys (including UUID profile ids) and
 * appends a SHA-256 suffix whenever [key] contains non-safe characters,
 * consecutive/edge separators, or exceeds the length cap.
 */
fun eventUid(key: String): String {
    val sb = StringBuilder(key.length)
    var lastDash = false
    for (ch in key) {
        if (isUidSafeChar(ch)) {
            sb.append(ch)
            lastDash = false
        } else if (!lastDash) {
            sb.append('-')
            lastDash = true
        }
    }
    val rawCleaned = sb.toString().trim('-').ifEmpty { "event" }
    val needsHash = !isSimpleReadableKey(key) || rawCleaned.length > MAX_UID_CLEANED_LENGTH
    val cleaned = if (needsHash) {
        val base = rawCleaned.take(MAX_UID_CLEANED_LENGTH).trimEnd('-').ifEmpty { "event" }
        "$base-${sha256Hex(key).take(12)}"
    } else {
        rawCleaned
    }
    return "energymk-$cleaned@energymk.local"
}

fun outageEventKey(profileId: String, date: String, startSlot: Int, endSlotExclusive: Int): String =
    "$KIND_OUTAGE|$profileId|$date|$startSlot|$endSlotExclusive"

fun restoreEventKey(profileId: String, date: String, endSlotExclusive: Int): String =
    "$KIND_RESTORE|$profileId|$date|$endSlotExclusive"

fun changeEventKey(profileId: String, queueId: Long, date: String, versionId: Long): String =
    "$KIND_CHANGE|$profileId|$queueId|$date|$versionId"

object CalendarEventBuilder {
    const val RESTORE_DURATION_MINUTES = 15L
    const val CHANGE_DURATION_MINUTES = 15L

    /**
     * Builds the desired calendar event list for [profiles] and [data].
     *
     * Profile order matters: the first profile resolving to a queue id is used
     * for that queue (callers put the active profile first). For every
     * published day of a resolved queue:
     * - each maximal run of confirmed OFF slots (`OFF` / `SURE_OFF` via
     *   [statusCategory]; `PROBABLY_OFF` and `ON` break runs) yields a busy
     *   `outage` event and a free 15-minute `restore` event at the window end;
     * - each changed consecutive pair of [historyByQueue] versions yields a
     *   free 15-minute `change` event at the capture time (Kyiv local).
     *
     * Events are returned sorted by start local time, then key.
     */
    fun build(
        nowMs: Long,
        strings: CalendarStrings,
        profiles: List<AddressProfile>,
        data: AppData,
        timeSeries: List<TimeSlot> = data.timeSeries,
        historyByQueue: Map<Long, List<ScheduleVersion>> = emptyMap(),
    ): List<CalendarEvent> {
        val events = LinkedHashMap<String, CalendarEvent>()
        val targets = resolveProfileQueues(profiles, data, strings)
        val publishedDays = data.days.filter { it.hasSchedule }.sortedBy { it.date }
        val publishedByDate = publishedDays.associateBy { it.date }

        for (target in targets) {
            val versionsByDate = historyByQueue[target.queueId].orEmpty()
                .groupBy { it.date }
                .mapValues { (_, list) ->
                    list.sortedBy { it.id }
                }

            for (day in publishedDays) {
                val localDate = parseIsoDate(day.date) ?: continue
                val versions = versionsByDate[day.date].orEmpty()
                val sequence = (versions.size - 1).coerceAtLeast(0)
                val lastModifiedMs = versions.lastOrNull()?.capturedAtMs ?: nowMs
                val statuses = day.statusesFor(target.queueId)
                val runs = confirmedOffRuns(statuses)
                if (runs.isEmpty()) continue

                for (run in runs) {
                    val startSlot = run.first
                    val endSlot = run.last + 1
                    val windowStart = timeLabel(startSlot, timeSeries)
                    val windowEnd = timeLabel(endSlot, timeSeries)
                    val runStatusCodes = (startSlot until endSlot)
                        .map { statusKey(statuses.getOrElse(it) { Statuses.ON }) }
                        .distinct()

                    val outageKey = outageEventKey(target.profileId, day.date, startSlot, endSlot)
                    if (outageKey !in events) {
                        val startZdt = kyivSlotBoundaryInstant(day.date, startSlot)
                            .atZone(KYIV_CALENDAR_ZONE)
                        val endZdt = kyivSlotBoundaryInstant(day.date, endSlot)
                            .atZone(KYIV_CALENDAR_ZONE)
                        // Skip runs whose resolved Kyiv interval collapses to zero
                        // length across the spring-forward DST gap (e.g. 03:00–04:00).
                        if (endZdt.toInstant().isAfter(startZdt.toInstant())) {
                            events[outageKey] = CalendarEvent(
                                key = outageKey,
                                uid = eventUid(outageKey),
                                profileId = target.profileId,
                                profileName = target.displayName,
                                queueId = target.queueId,
                                queueName = target.queueName,
                                date = day.date,
                                title = "${strings.outagePrefix}: ${target.displayName} (${target.queueName})",
                                description = strings.withStatusLine(
                                    formatTemplate(
                                        strings.outageDescription,
                                        windowStart, windowEnd, target.queueName, target.displayName,
                                    ),
                                    runStatusCodes,
                                ),
                                startLocalDateTime = startZdt.toLocalDateTime(),
                                endLocalDateTime = endZdt.toLocalDateTime(),
                                sequence = sequence,
                                lastModifiedMs = lastModifiedMs,
                                availability = AVAILABILITY_BUSY,
                                kind = KIND_OUTAGE,
                                statusCodes = runStatusCodes,
                            )
                        }
                    }

                    val continuesOffNextDay = endSlot == Statuses.SLOT_COUNT &&
                        publishedByDate[localDate.plusDays(1).toString()]
                            ?.statusesFor(target.queueId)
                            ?.getOrNull(0)
                            ?.let { statusCategory(it) == StatusCategory.OFF } == true
                    val restoreKey = restoreEventKey(target.profileId, day.date, endSlot)
                    if (!continuesOffNextDay && restoreKey !in events) {
                        val startZdt = kyivSlotBoundaryInstant(day.date, endSlot)
                            .atZone(KYIV_CALENDAR_ZONE)
                        val endZdt = startZdt.plusMinutes(RESTORE_DURATION_MINUTES)
                        if (endZdt.toInstant().isAfter(startZdt.toInstant())) {
                            events[restoreKey] = CalendarEvent(
                                key = restoreKey,
                                uid = eventUid(restoreKey),
                                profileId = target.profileId,
                                profileName = target.displayName,
                                queueId = target.queueId,
                                queueName = target.queueName,
                                date = day.date,
                                title = "${strings.restorePrefix}: ${target.displayName} (${target.queueName})",
                                description = strings.withStatusLine(
                                    formatTemplate(
                                        strings.restoreDescription,
                                        windowStart, windowEnd, target.queueName, target.displayName,
                                    ),
                                    runStatusCodes,
                                ),
                                startLocalDateTime = startZdt.toLocalDateTime(),
                                endLocalDateTime = endZdt.toLocalDateTime(),
                                sequence = sequence,
                                lastModifiedMs = lastModifiedMs,
                                availability = AVAILABILITY_FREE,
                                kind = KIND_RESTORE,
                                statusCodes = runStatusCodes,
                            )
                        }
                    }
                }
            }

            // Change events derived from consecutive history versions.
            for ((_, versions) in versionsByDate) {
                if (versions.size < 2) continue
                for (index in 1 until versions.size) {
                    val previous = versions[index - 1]
                    val current = versions[index]
                    val diff = diffVersions(previous, current, timeSeries)
                    if (!diff.hasChanges) continue
                    val changedStatusCodes = diff.slots
                        .filter { it.changed }
                        .flatMap { listOf(statusKey(it.before), statusKey(it.after)) }
                        .distinct()
                    val key = changeEventKey(target.profileId, current.queueId, current.date, current.id)
                    if (key in events) continue
                    val startInstantMs = current.capturedAtMs
                    val endInstantMs = startInstantMs + CHANGE_DURATION_MINUTES * 60_000L
                    events[key] = CalendarEvent(
                        key = key,
                        uid = eventUid(key),
                        profileId = target.profileId,
                        profileName = target.displayName,
                        queueId = target.queueId,
                        queueName = target.queueName,
                        date = current.date,
                        title = "${strings.changePrefix}: ${target.displayName} (${target.queueName})",
                        description = formatDiffDescription(diff, strings, DEFAULT_CHANGE_DESCRIPTION_LINES),
                        startLocalDateTime = epochMsToKyivLocal(startInstantMs),
                        endLocalDateTime = epochMsToKyivLocal(endInstantMs),
                        sequence = index,
                        lastModifiedMs = current.capturedAtMs,
                        availability = AVAILABILITY_FREE,
                        kind = KIND_CHANGE,
                        startInstantMs = startInstantMs,
                        endInstantMs = endInstantMs,
                        statusCodes = changedStatusCodes,
                    )
                }
            }
        }

        return events.values.sortedWith(
            compareBy<CalendarEvent> { it.startLocalDateTime }.thenBy { it.key },
        )
    }
}

/** Maximal runs `[start..endInclusive]` of confirmed OFF slots within one day. */
internal fun confirmedOffRuns(statuses: List<String>): List<IntRange> {
    val runs = ArrayList<IntRange>()
    var start = -1
    for (index in 0 until Statuses.SLOT_COUNT) {
        val code = statuses.getOrElse(index) { Statuses.ON }
        val isConfirmedOff = statusCategory(code) == StatusCategory.OFF
        if (isConfirmedOff) {
            if (start < 0) start = index
        } else if (start >= 0) {
            runs += start..(index - 1)
            start = -1
        }
    }
    if (start >= 0) runs += start..(Statuses.SLOT_COUNT - 1)
    return runs
}

// ---------------------------------------------------------------------------
// Diff summary formatting (shared by ICS change events, Android sync markers)
// ---------------------------------------------------------------------------

/**
 * One line per non-empty change category, in a fixed order:
 * added outage, removed outage, added uncertainty, removed uncertainty,
 * uncertainty→outage, outage→uncertainty, detail change. Consecutive slots of
 * the same category are merged into a single `HH:mm–HH:mm` range.
 */
fun buildDiffSummary(diff: VersionDiff, strings: CalendarStrings): List<String> {
    val lines = ArrayList<String>(7)
    if (diff.addedOutageSlots > 0) {
        lines += formatTemplate(strings.addedOutageLabel, rangesForKind(diff, SlotDiffKind.ADDED_OUTAGE))
    }
    if (diff.removedOutageSlots > 0) {
        lines += formatTemplate(strings.removedOutageLabel, rangesForKind(diff, SlotDiffKind.REMOVED_OUTAGE))
    }
    if (diff.addedUncertaintySlots > 0) {
        lines += formatTemplate(strings.addedUncertaintyLabel, rangesForKind(diff, SlotDiffKind.ADDED_UNCERTAINTY))
    }
    if (diff.removedUncertaintySlots > 0) {
        lines += formatTemplate(strings.removedUncertaintyLabel, rangesForKind(diff, SlotDiffKind.REMOVED_UNCERTAINTY))
    }
    if (diff.uncertaintyToOutageSlots > 0) {
        lines += formatTemplate(strings.uncertaintyToOutageLabel, rangesForKind(diff, SlotDiffKind.UNCERTAINTY_TO_OUTAGE))
    }
    if (diff.outageToUncertaintySlots > 0) {
        lines += formatTemplate(strings.outageToUncertaintyLabel, rangesForKind(diff, SlotDiffKind.OUTAGE_TO_UNCERTAINTY))
    }
    if (diff.detailChangedSlots > 0) {
        val groups = LinkedHashMap<Pair<String, String>, MutableList<SlotDiff>>()
        for (slot in diff.slots) {
            if (slot.kind != SlotDiffKind.DETAIL_CHANGED) continue
            groups.getOrPut(slot.before to slot.after) { ArrayList() }.add(slot)
        }
        for ((pair, slots) in groups) {
            lines += formatTemplate(
                strings.detailChangedLabel,
                rangesForSlots(slots),
                strings.statusLabel(pair.first),
                strings.statusLabel(pair.second),
            )
        }
    }
    return lines
}

/**
 * Header (`changeDescriptionHeader` formatted with the changed date) followed
 * by one line per change category. When there are more than [maxLines]
 * category lines, only the first [maxLines] are shown and a final
 * `moreChangesLabel` line reports the hidden count.
 */
fun formatDiffDescription(
    diff: VersionDiff,
    strings: CalendarStrings,
    maxLines: Int = DEFAULT_CHANGE_DESCRIPTION_LINES,
): String {
    val header = formatTemplate(strings.changeDescriptionHeader, diff.after.date)
    val summary = buildDiffSummary(diff, strings)
    if (summary.isEmpty()) return header
    val limit = maxLines.coerceAtLeast(0)
    val shown = if (summary.size <= limit) summary else summary.take(limit)
    val hidden = summary.size - shown.size
    val sb = StringBuilder(header)
    for (line in shown) {
        sb.append('\n').append(line)
    }
    if (hidden > 0) {
        sb.append('\n').append(formatTemplate(strings.moreChangesLabel, hidden))
    }
    return sb.toString()
}

private fun rangesForKind(diff: VersionDiff, kind: SlotDiffKind): String =
    rangesForSlots(diff.slots.filter { it.kind == kind })

private fun rangesForSlots(slots: List<SlotDiff>): String {
    val parts = ArrayList<String>()
    var runFirst: SlotDiff? = null
    var runLast: SlotDiff? = null
    for (slot in slots) {
        if (runLast != null && slot.index == runLast.index + 1) {
            runLast = slot
        } else {
            if (runFirst != null && runLast != null) parts += "${runFirst.start}–${runLast.end}"
            runFirst = slot
            runLast = slot
        }
    }
    if (runFirst != null && runLast != null) parts += "${runFirst.start}–${runLast.end}"
    return parts.joinToString(", ")
}

// ---------------------------------------------------------------------------
// ICS output
// ---------------------------------------------------------------------------

data class IcsBuildInput(
    val appVersion: String,
    val generatedAtMs: Long,
    val strings: CalendarStrings,
    val profiles: List<AddressProfile>,
    val data: AppData,
    val historyByQueue: Map<Long, List<ScheduleVersion>> = emptyMap(),
)

object IcsBuilder {
    private const val CRLF = "\r\n"
    const val FOLD_OCTETS = 75

    private val utcStampFormat =
        DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val localStampFormat = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.ROOT)

    /**
     * Builds a complete RFC 5545 VCALENDAR document (CRLF line endings, UTF-8,
     * lines folded at 75 octets) for the events from [CalendarEventBuilder.build].
     * Events are sorted by start local time, then key.
     */
    fun build(input: IcsBuildInput): String {
        val events = CalendarEventBuilder.build(
            nowMs = input.generatedAtMs,
            strings = input.strings,
            profiles = input.profiles,
            data = input.data,
            timeSeries = input.data.timeSeries,
            historyByQueue = input.historyByQueue,
        ).sortedWith(compareBy<CalendarEvent> { it.startLocalDateTime }.thenBy { it.key })

        val lines = ArrayList<String>()
        lines += "BEGIN:VCALENDAR"
        lines += "VERSION:2.0"
        val safeVersion = input.appVersion
            .filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }
            .trim()
        val versionSuffix = if (safeVersion.isEmpty()) "" else " $safeVersion"
        lines += "PRODID:-//Energy MK//Outage Calendar$versionSuffix//EN"
        lines += "CALSCALE:GREGORIAN"
        lines += "METHOD:PUBLISH"
        lines += "X-WR-CALNAME:${escapeIcsText(input.strings.calendarName)}"
        lines += "X-WR-TIMEZONE:$CALENDAR_TIMEZONE"
        lines += vtimezoneLines()

        val dtstamp = utcStampFormat.format(Instant.ofEpochMilli(input.generatedAtMs))
        for (event in events) {
            lines += "BEGIN:VEVENT"
            lines += "UID:${event.uid}"
            lines += "DTSTAMP:$dtstamp"
            lines += "LAST-MODIFIED:${utcStampFormat.format(Instant.ofEpochMilli(event.lastModifiedMs))}"
            lines += "SEQUENCE:${event.sequence}"
            if (event.startInstantMs != null && event.endInstantMs != null) {
                lines += "DTSTART:${utcStampFormat.format(Instant.ofEpochMilli(event.startInstantMs))}"
                lines += "DTEND:${utcStampFormat.format(Instant.ofEpochMilli(event.endInstantMs))}"
            } else {
                lines += "DTSTART;TZID=$CALENDAR_TIMEZONE:${localStampFormat.format(event.startLocalDateTime)}"
                lines += "DTEND;TZID=$CALENDAR_TIMEZONE:${localStampFormat.format(event.endLocalDateTime)}"
            }
            lines += "SUMMARY:${escapeIcsText(event.title)}"
            lines += "DESCRIPTION:${escapeIcsText(event.description)}"
            lines += "TRANSP:${if (event.availability == AVAILABILITY_BUSY) "OPAQUE" else "TRANSPARENT"}"
            val rawCodes = event.statusCodes.filter { it.isNotBlank() }.distinct()
            lines += if (rawCodes.isEmpty()) {
                "CATEGORIES:ENERGYMK"
            } else {
                "CATEGORIES:ENERGYMK,${rawCodes.joinToString(",")}"
            }
            if (rawCodes.isNotEmpty()) {
                lines += "X-ENERGYMK-STATUS:${rawCodes.joinToString(",")}"
            }
            lines += "STATUS:CONFIRMED"
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"

        val sb = StringBuilder()
        for (line in lines) {
            sb.append(foldIcsLine(line, FOLD_OCTETS)).append(CRLF)
        }
        return sb.toString()
    }

    private fun vtimezoneLines(): List<String> = listOf(
        "BEGIN:VTIMEZONE",
        "TZID:$CALENDAR_TIMEZONE",
        "X-LIC-LOCATION:$CALENDAR_TIMEZONE",
        "BEGIN:DAYLIGHT",
        "TZOFFSETFROM:+0200",
        "TZOFFSETTO:+0300",
        "TZNAME:EEST",
        "DTSTART:19700329T030000",
        "RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU",
        "END:DAYLIGHT",
        "BEGIN:STANDARD",
        "TZOFFSETFROM:+0300",
        "TZOFFSETTO:+0200",
        "TZNAME:EET",
        "DTSTART:19701025T040000",
        "RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU",
        "END:STANDARD",
        "END:VTIMEZONE",
    )

    /**
     * Folds one logical content line so no physical line exceeds [limit] UTF-8
     * octets (default 75). Continuation lines start with a single space, which
     * counts toward the limit. Never splits a multi-byte UTF-8 sequence or a
     * surrogate pair. Returns the folded text with CRLF + space separators.
     */
    fun foldIcsLine(line: String, limit: Int = FOLD_OCTETS): String {
        val maxOctets = limit.coerceAtLeast(2)
        if (line.toByteArray(Charsets.UTF_8).size <= maxOctets) return line
        val sb = StringBuilder(line.length + 16)
        var used = 0
        var currentLimit = maxOctets
        var index = 0
        while (index < line.length) {
            val codePoint = line.codePointAt(index)
            val chunk = String(Character.toChars(codePoint))
            val size = chunk.toByteArray(Charsets.UTF_8).size
            if (used > 0 && used + size > currentLimit) {
                sb.append(CRLF).append(' ')
                used = 0
                currentLimit = maxOctets - 1 // leading space counts as one octet
            }
            sb.append(chunk)
            used += size
            index += Character.charCount(codePoint)
        }
        return sb.toString()
    }

    /**
     * Escapes an ICS TEXT value: backslash, newlines (CRLF/LF/CR -> literal
     * `\n`), semicolon and comma. Backslash escaping is applied first.
     */
    fun escapeIcsText(value: String): String {
        val sb = StringBuilder(value.length + 8)
        var index = 0
        while (index < value.length) {
            val ch = value[index]
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> {
                    if (index + 1 < value.length && value[index + 1] == '\n') index++
                    sb.append("\\n")
                }
                ';' -> sb.append("\\;")
                ',' -> sb.append("\\,")
                else -> if (!isForbiddenIcsControl(ch)) sb.append(ch)
            }
            index++
        }
        return sb.toString()
    }

    private fun isForbiddenIcsControl(ch: Char): Boolean {
        val code = ch.code
        return code in 0x00..0x08 || code == 0x0B || code == 0x0C || code in 0x0E..0x1F || code == 0x7F
    }
}

// ---------------------------------------------------------------------------
// Small shared helpers
// ---------------------------------------------------------------------------

internal fun parseIsoDate(date: String): LocalDate? =
    runCatching { LocalDate.parse(date) }.getOrNull()

/** Formats a positional template (`%1$s`, `%2$d`, …) with Locale.ROOT; returns the template on mismatch. */
internal fun formatTemplate(template: String, vararg args: Any): String = try {
    String.format(Locale.ROOT, template, *args)
} catch (_: Throwable) {
    template
}
