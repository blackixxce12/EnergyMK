package ua.mk.energy.app.export

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import ua.mk.energy.app.BuildConfig
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.history.ScheduleHistoryStore
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.history.statusFingerprint
import ua.mk.energy.app.i18n.AppStrings

// ---------------------------------------------------------------------------
// Pure change-marker logic (no Android dependencies, unit-testable on JVM)
// ---------------------------------------------------------------------------

/**
 * A schedule change detected between two Android calendar syncs. Persisted in
 * [CalendarSyncStore] for up to 21 days and mirrored into the device calendar
 * as a short free "change" event.
 */
@Serializable
data class CalendarChangeMarker(
    val key: String,
    val profileId: String,
    val profileName: String,
    val queueId: Long,
    val queueName: String,
    val date: String,
    val occurredAtMs: Long,
    val description: String,
    val sequence: Int = 1,
)

const val CALENDAR_CHANGE_PREFIX = "change"
const val CALENDAR_MARKER_MAX = 60

/**
 * Snapshot statuses are exact only when they came from a network refresh (or a
 * restored 1.3.0 cache) rather than the offline/cache-first snapshot, which on
 * the first launch after upgrading from 1.1.0/1.2.0 may still hold pre-1.3
 * collapsed codes.
 */
fun statusFormatIsExact(fromCache: Boolean, transport: String, dataTransport: String): Boolean =
    !fromCache && transport != "cache" && dataTransport != "cache"
const val CALENDAR_MARKER_TTL_DAYS = 21L
private const val DAY_MS = 24L * 60L * 60L * 1000L

/** Storage key for a queue/day status fingerprint: `"queueId|date"`. */
fun calendarStatusKey(queueId: Long, date: String): String = "$queueId|$date"

/** Normalizes a stored comma-joined status list to exactly 48 slots (missing = ON). */
fun normalizeStoredStatuses(raw: String): List<String> {
    val parts = if (raw.isEmpty()) emptyList() else raw.split(',')
    return List(Statuses.SLOT_COUNT) { index ->
        parts.getOrNull(index)?.takeIf { it.isNotBlank() } ?: Statuses.ON
    }
}

/** Lowercase hex SHA-256 of the UTF-8 bytes of [value]. */
fun sha256Hex(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(digest.size * 2)
    for (byte in digest) {
        sb.append(String.format(Locale.ROOT, "%02x", byte.toInt() and 0xFF))
    }
    return sb.toString()
}

/**
 * Snapshot of the currently published statuses for [queueIds]: one entry per
 * published day and queue, keyed by [calendarStatusKey], valued by the
 * comma-joined 48-slot fingerprint.
 */
fun currentStatusesMap(data: AppData, queueIds: Collection<Long>): Map<String, String> {
    val days = data.days.filter { it.hasSchedule }.sortedBy { it.date }
    val result = LinkedHashMap<String, String>()
    for (queueId in queueIds.distinct().sorted()) {
        for (day in days) {
            result[calendarStatusKey(queueId, day.date)] = statusFingerprint(day.statusesFor(queueId))
        }
    }
    return result
}

/** Active profile first, then the remaining profiles in stored order, distinct by id. */
fun orderedProfiles(prefs: UserPrefs): List<AddressProfile> {
    val active = prefs.activeProfile()
    val rest = prefs.profiles.filter { it.id != active.id }
    return (listOf(active) + rest).distinctBy { it.id }
}

/**
 * Compares [previousStatuses] (from the previous successful sync) with the
 * currently published days in [data] and returns a new marker for every queue/
 * day whose normalized statuses changed.
 *
 * - No previous entry (initial sync) or equal statuses produce no marker.
 * - The marker key embeds the first 12 hex characters of SHA-256 of the new
 *   fingerprint: `change|{profileId}|{queueId}|{date}|{hash}`.
 * - [CalendarChangeMarker.sequence] is the count of existing markers (plus
 *   markers generated earlier in this pass) for the same queue/day, plus one.
 * - The description reuses [formatDiffDescription] (header + diff lines).
 */
fun computeChangeMarkers(
    previousStatuses: Map<String, String>,
    data: AppData,
    timeSeries: List<TimeSlot>,
    strings: CalendarStrings,
    profiles: List<AddressProfile>,
    nowMs: Long,
    existingMarkers: List<CalendarChangeMarker> = emptyList(),
    historyCoveredDates: Set<String> = emptySet(),
    previousStatusesLegacy: Boolean = false,
): List<CalendarChangeMarker> {
    if (previousStatuses.isEmpty()) return emptyList()
    val result = ArrayList<CalendarChangeMarker>()
    val targets = resolveProfileQueues(profiles, data, strings)
    val days = data.days.filter { it.hasSchedule }.sortedBy { it.date }
    for (target in targets) {
        for (day in days) {
            val statusKey = calendarStatusKey(target.queueId, day.date)
            if (statusKey in historyCoveredDates) continue
            val previousRaw = previousStatuses[statusKey] ?: continue
            val previousStatusesList = normalizeStoredStatuses(previousRaw)
            val previousFingerprint = statusFingerprint(previousStatusesList)
            val currentStatuses = day.statusesFor(target.queueId)
            val currentFingerprint = statusFingerprint(currentStatuses)
            if (previousFingerprint == currentFingerprint) continue

            val before = ScheduleVersion(
                id = 0L,
                queueId = target.queueId,
                queueName = target.queueName,
                date = day.date,
                capturedAtMs = 0L,
                fetchedAt = data.fetchedAt,
                statuses = previousStatusesList,
                transport = data.transport,
                revisionAt = data.revisionAt,
                fingerprint = previousFingerprint,
                legacyCollapsed = previousStatusesLegacy,
            )
            val after = ScheduleVersion(
                id = 0L,
                queueId = target.queueId,
                queueName = target.queueName,
                date = day.date,
                capturedAtMs = nowMs,
                fetchedAt = data.fetchedAt,
                statuses = currentStatuses,
                transport = data.transport,
                revisionAt = data.revisionAt,
                fingerprint = currentFingerprint,
            )
            val diff = diffVersions(before, after, timeSeries)
            if (!diff.hasChanges) continue

            val hash = sha256Hex(currentFingerprint).take(12)
            val key = "$CALENDAR_CHANGE_PREFIX|${target.profileId}|${target.queueId}|${day.date}|$hash"
            val priorForDay = existingMarkers.count { it.queueId == target.queueId && it.date == day.date } +
                result.count { it.queueId == target.queueId && it.date == day.date }
            result += CalendarChangeMarker(
                key = key,
                profileId = target.profileId,
                profileName = target.displayName,
                queueId = target.queueId,
                queueName = target.queueName,
                date = day.date,
                occurredAtMs = nowMs,
                description = formatDiffDescription(diff, strings, DEFAULT_CHANGE_DESCRIPTION_LINES),
                sequence = priorForDay + 1,
            )
        }
    }
    return result
}

/**
 * Merges persisted [existing] markers with newly detected [added] ones:
 * newer entries with the same key win, markers older than [ttlDays] are
 * dropped, the result is sorted newest first and bounded to [maxMarkers].
 */
fun mergeCalendarMarkers(
    existing: List<CalendarChangeMarker>,
    added: List<CalendarChangeMarker>,
    nowMs: Long,
    maxMarkers: Int = CALENDAR_MARKER_MAX,
    ttlDays: Long = CALENDAR_MARKER_TTL_DAYS,
): List<CalendarChangeMarker> {
    val cutoff = nowMs - ttlDays.coerceAtLeast(0L) * DAY_MS
    val merged = LinkedHashMap<String, CalendarChangeMarker>()
    for (marker in existing) merged[marker.key] = marker
    for (marker in added) merged[marker.key] = marker
    return merged.values
        .filter { it.occurredAtMs >= cutoff }
        .sortedWith(compareByDescending<CalendarChangeMarker> { it.occurredAtMs }.thenBy { it.key })
        .take(maxMarkers.coerceAtLeast(0))
}

/** Maps stored change markers to free 15-minute calendar events at occurrence time (Kyiv local). */
fun calendarEventsForMarkers(
    markers: List<CalendarChangeMarker>,
    strings: CalendarStrings,
): List<CalendarEvent> = markers.map { marker ->
    val startMs = marker.occurredAtMs
    val endMs = startMs + CalendarEventBuilder.CHANGE_DURATION_MINUTES * 60_000L
    CalendarEvent(
        key = marker.key,
        uid = eventUid(marker.key),
        profileId = marker.profileId,
        profileName = marker.profileName,
        queueId = marker.queueId,
        queueName = marker.queueName,
        date = marker.date,
        title = "${strings.changePrefix}: ${marker.profileName} (${marker.queueName})",
        description = marker.description,
        startLocalDateTime = epochMsToKyivLocal(startMs),
        endLocalDateTime = epochMsToKyivLocal(endMs),
        sequence = marker.sequence,
        lastModifiedMs = marker.occurredAtMs,
        availability = AVAILABILITY_FREE,
        kind = KIND_CHANGE,
        startInstantMs = startMs,
        endInstantMs = endMs,
    )
}

/**
 * Desired event list for a sync: [CalendarEventBuilder.build] plus marker
 * events for queue/days not already covered by history change events,
 * deduplicated by key (builder events win) and sorted by start time.
 */
fun buildDesiredCalendarEvents(
    nowMs: Long,
    strings: CalendarStrings,
    profiles: List<AddressProfile>,
    data: AppData,
    historyByQueue: Map<Long, List<ScheduleVersion>> = emptyMap(),
    markers: List<CalendarChangeMarker> = emptyList(),
): List<CalendarEvent> {
    val byKey = LinkedHashMap<String, CalendarEvent>()
    val historyChangeCovered = HashSet<String>()
    for (event in CalendarEventBuilder.build(
        nowMs = nowMs,
        strings = strings,
        profiles = profiles,
        data = data,
        timeSeries = data.timeSeries,
        historyByQueue = historyByQueue,
    )) {
        byKey[event.key] = event
        if (event.kind == KIND_CHANGE) {
            historyChangeCovered += calendarStatusKey(event.queueId, event.date)
        }
    }
    for (event in calendarEventsForMarkers(markers, strings)) {
        if (calendarStatusKey(event.queueId, event.date) in historyChangeCovered) continue
        if (event.key !in byKey) byKey[event.key] = event
    }
    return byKey.values.sortedWith(compareBy<CalendarEvent> { it.startLocalDateTime }.thenBy { it.key })
}

// ---------------------------------------------------------------------------
// Persistent sync state
// ---------------------------------------------------------------------------

/** Last sync outcome exposed to the UI. */
data class CalendarSyncUiState(
    val syncing: Boolean = false,
    val lastSyncedAtMs: Long = 0L,
    val lastEventCount: Int = 0,
    val calendarName: String = "",
    val errorCode: String? = null,
)

/** Result of one [CalendarSyncManager.sync] pass. */
data class CalendarSyncResult(
    val ok: Boolean,
    val inserted: Int = 0,
    val updated: Int = 0,
    val deleted: Int = 0,
    val totalEvents: Int = 0,
    val calendarName: String = "",
    val errorCode: String? = null,
    val detail: String? = null,
)

/**
 * SharedPreferences-backed storage for Android calendar sync
 * (`energy_calendar_sync`): last sync metadata, per-queue/day status
 * fingerprints and bounded change markers.
 */
object CalendarSyncStore {
    const val PREFS_NAME = "energy_calendar_sync"

    private const val KEY_LAST_SYNCED_AT = "last_synced_at_ms"
    private const val KEY_LAST_EVENT_COUNT = "last_event_count"
    private const val KEY_LAST_CALENDAR_NAME = "last_calendar_name"
    private const val KEY_LAST_ERROR_CODE = "last_error_code"
    private const val KEY_LAST_STATUSES = "last_statuses"
    private const val KEY_LAST_STATUSES_FORMAT = "last_statuses_format"
    private const val KEY_CHANGE_MARKERS = "last_change_markers"
    private const val KEY_LEGACY_MIGRATED = "legacy_null_package_migrated"

    /**
     * True once a successful sync has claimed/updated/deleted legacy 1.1.0
     * events (`CUSTOM_APP_PACKAGE = NULL`). After this point null-package rows
     * are treated as foreign even if their `CUSTOM_APP_URI` shares our prefix.
     */
    fun isLegacyMigrationDone(context: Context): Boolean = try {
        prefs(context).getBoolean(KEY_LEGACY_MIGRATED, false)
    } catch (_: Throwable) {
        false
    }

    fun markLegacyMigrationDone(context: Context) {
        try {
            prefs(context).edit(commit = true) { putBoolean(KEY_LEGACY_MIGRATED, true) }
        } catch (_: Throwable) {
            // A failed marker write only means the migration window stays open.
        }
    }

    @Volatile
    private var syncingFlag: Boolean = false

    private val statusesSerializer = MapSerializer(String.serializer(), String.serializer())
    private val markersSerializer = ListSerializer(CalendarChangeMarker.serializer())

    private fun prefs(context: Context) = (context.applicationContext ?: context)
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadState(context: Context): CalendarSyncUiState = try {
        val p = prefs(context)
        CalendarSyncUiState(
            syncing = syncingFlag,
            lastSyncedAtMs = p.getLong(KEY_LAST_SYNCED_AT, 0L),
            lastEventCount = p.getInt(KEY_LAST_EVENT_COUNT, 0),
            calendarName = p.getString(KEY_LAST_CALENDAR_NAME, "").orEmpty(),
            errorCode = p.getString(KEY_LAST_ERROR_CODE, null)?.takeIf { it.isNotBlank() },
        )
    } catch (_: Throwable) {
        CalendarSyncUiState(syncing = syncingFlag)
    }

    fun setSyncing(syncing: Boolean) {
        syncingFlag = syncing
    }

    fun loadLastStatuses(context: Context): Map<String, String> = try {
        val raw = prefs(context).getString(KEY_LAST_STATUSES, null)
        if (raw.isNullOrBlank()) emptyMap() else AppJson.decodeFromString(statusesSerializer, raw)
    } catch (_: Throwable) {
        emptyMap()
    }

    /**
     * True when the stored fingerprints were written before 1.3.0 (no format
     * marker), where POSSIBLE_OUTAGE and PROBABLY_OFF were both stored as
     * PROBABLY_OFF. A successful 1.3.0 sync persists exact statuses and sets
     * the marker.
     */
    fun loadLastStatusesLegacy(context: Context): Boolean = try {
        prefs(context).getInt(KEY_LAST_STATUSES_FORMAT, 0) == 0
    } catch (_: Throwable) {
        false
    }

    fun loadMarkers(context: Context): List<CalendarChangeMarker> = try {
        val raw = prefs(context).getString(KEY_CHANGE_MARKERS, null)
        if (raw.isNullOrBlank()) emptyList() else AppJson.decodeFromString(markersSerializer, raw)
    } catch (_: Throwable) {
        emptyList()
    }

    /** Persists a successful sync atomically: metadata, statuses and markers. */
    fun saveSuccess(
        context: Context,
        syncedAtMs: Long,
        eventCount: Int,
        calendarName: String,
        statuses: Map<String, String>,
        markers: List<CalendarChangeMarker>,
        /** False when [statuses] came from a pre-1.3 legacy cache; keeps upgrade suppression active. */
        exactFormat: Boolean = true,
    ) {
        prefs(context).edit(commit = true) {
            putLong(KEY_LAST_SYNCED_AT, syncedAtMs)
            putInt(KEY_LAST_EVENT_COUNT, eventCount)
            putString(KEY_LAST_CALENDAR_NAME, calendarName)
            remove(KEY_LAST_ERROR_CODE)
            putString(KEY_LAST_STATUSES, AppJson.encodeToString(statusesSerializer, statuses))
            putInt(KEY_LAST_STATUSES_FORMAT, if (exactFormat) 1 else 0)
            putString(KEY_CHANGE_MARKERS, AppJson.encodeToString(markersSerializer, markers))
        }
    }

    fun saveError(context: Context, errorCode: String) {
        try {
            prefs(context).edit(commit = true) { putString(KEY_LAST_ERROR_CODE, errorCode) }
        } catch (_: Throwable) {
            // State persistence must never mask the original error.
        }
    }

    /**
     * Drops stored status fingerprints and change markers while keeping the
     * last-sync metadata. Used after a backup restore so the next sync
     * re-baselines change detection instead of emitting markers against
     * pre-restore schedule data.
     */
    fun resetAfterRestore(context: Context) {
        try {
            prefs(context).edit(commit = true) {
                remove(KEY_LAST_STATUSES)
                remove(KEY_LAST_STATUSES_FORMAT)
                remove(KEY_CHANGE_MARKERS)
            }
        } catch (_: Throwable) {
            // Ignore cleanup failures.
        }
    }

    /**
     * Clears stored sync state. When [calendarName] is given, the state is
     * only cleared if it belongs to that calendar (or no calendar is stored).
     */
    fun clearState(context: Context, calendarName: String? = null) {
        try {
            val p = prefs(context)
            if (calendarName != null) {
                val stored = p.getString(KEY_LAST_CALENDAR_NAME, "").orEmpty()
                if (stored.isNotEmpty() && stored != calendarName) return
            }
            p.edit(commit = true) {
                remove(KEY_LAST_SYNCED_AT)
                remove(KEY_LAST_EVENT_COUNT)
                remove(KEY_LAST_CALENDAR_NAME)
                remove(KEY_LAST_ERROR_CODE)
                remove(KEY_LAST_STATUSES)
                remove(KEY_LAST_STATUSES_FORMAT)
                remove(KEY_CHANGE_MARKERS)
            }
        } catch (_: Throwable) {
            // Ignore cleanup failures.
        }
    }
}

// ---------------------------------------------------------------------------
// Android Calendar sync
// ---------------------------------------------------------------------------

object CalendarSyncManager {
    const val ERROR_PERMISSION = "permission"
    const val ERROR_NO_CALENDAR = "no_calendar"
    const val ERROR_FAILED = "failed"

    private const val LEGACY_EVENT_URI_PREFIX = "energymk://event/"

    val EVENT_URI_PREFIX: String =
        if (BuildConfig.DEBUG) "energymk-debug://event/" else LEGACY_EVENT_URI_PREFIX

    private val ISO_DATE_KEY = Regex("^\\d{4}-\\d{2}-\\d{2}$")

    /**
     * Structural validation for legacy 1.1.0 event keys before a null-package
     * row is treated as ours during the one-time migration window.
     */
    internal fun isValidEventKey(key: String): Boolean {
        val parts = key.split('|')
        fun validDate(part: String): Boolean =
            ISO_DATE_KEY.matches(part) && runCatching { LocalDate.parse(part) }.isSuccess
        fun validSlot(part: String, range: IntRange): Boolean =
            part.toIntOrNull()?.let { it in range } == true
        return when {
            parts.size == 5 && parts[0] == KIND_OUTAGE -> {
                val start = parts[3].toIntOrNull()
                val end = parts[4].toIntOrNull()
                parts[1].isNotBlank() && validDate(parts[2]) &&
                    start != null && start in 0 until Statuses.SLOT_COUNT &&
                    end != null && end in 1..Statuses.SLOT_COUNT && end > start
            }
            parts.size == 4 && parts[0] == KIND_RESTORE ->
                parts[1].isNotBlank() && validDate(parts[2]) &&
                    validSlot(parts[3], 1..Statuses.SLOT_COUNT)
            parts.size == 5 && parts[0] == KIND_CHANGE ->
                parts[1].isNotBlank() && parts[2].toLongOrNull() != null &&
                    validDate(parts[3]) && isValidChangeToken(parts[4])
            else -> false
        }
    }

    private fun isValidChangeToken(token: String): Boolean =
        token.toLongOrNull() != null ||
            (token.length == 12 && token.all { it in '0'..'9' || it in 'a'..'f' })

    private fun keyForOwnedUri(uri: String, legacyMigration: Boolean): String? = when {
        uri.startsWith(EVENT_URI_PREFIX) -> uri.substring(EVENT_URI_PREFIX.length)
        legacyMigration && uri.startsWith(LEGACY_EVENT_URI_PREFIX) ->
            uri.substring(LEGACY_EVENT_URI_PREFIX.length)
        else -> null
    }

    /** Serializes every calendar sync pass (manual, auto and legacy callers). */
    private val syncMutex = Mutex()

    fun loadState(context: Context): CalendarSyncUiState = CalendarSyncStore.loadState(context)

    /** Marks a sync as in progress so [loadState] can show a spinner immediately. */
    fun markSyncing(context: Context) {
        CalendarSyncStore.setSyncing(true)
    }

    fun clearState(context: Context, calendarName: String? = null) {
        CalendarSyncStore.clearState(context, calendarName)
    }

    /**
     * Re-baselines calendar change tracking after a backup restore: stored
     * status fingerprints and change markers are cleared while the last-sync
     * metadata (and therefore automatic resync) is kept.
     */
    fun resetAfterRestore(context: Context) {
        CalendarSyncStore.resetAfterRestore(context)
    }

    /**
     * Two-way reconciliation of the desired Energy MK events with the one
     * writable visible calendar (primary / highest access first).
     *
     * Events are identified by `CUSTOM_APP_URI = <EVENT_URI_PREFIX><key>` and
     * scoped by `CUSTOM_APP_PACKAGE`:
     * changed events are updated, new ones inserted, stale or duplicate ones
     * deleted. On success the new status fingerprints and merged change
     * markers are persisted; change markers are only produced when a previous
     * successful sync exists, no history change versions cover the queue/day,
     * and the published statuses for a queue/day differ.
     */
    suspend fun sync(
        context: Context,
        prefs: UserPrefs,
        data: AppData,
        historyByQueue: Map<Long, List<ScheduleVersion>> = emptyMap(),
        statusesExact: Boolean = true,
    ): CalendarSyncResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext ?: context
        syncMutex.withLock {
            syncInternal(appContext, prefs, data, historyByQueue, statusesExact)
        }
    }

    private fun syncInternal(
        context: Context,
        prefs: UserPrefs,
        data: AppData,
        historyByQueue: Map<Long, List<ScheduleVersion>>,
        statusesExact: Boolean,
    ): CalendarSyncResult {
        CalendarSyncStore.setSyncing(true)
        try {
            if (!hasCalendarPermissions(context)) {
                CalendarSyncStore.saveError(context, ERROR_PERMISSION)
                return CalendarSyncResult(ok = false, errorCode = ERROR_PERMISSION)
            }
            val resolver = context.contentResolver
            val calendar = findWritableCalendar(resolver)
            if (calendar == null) {
                CalendarSyncStore.saveError(context, ERROR_NO_CALENDAR)
                return CalendarSyncResult(ok = false, errorCode = ERROR_NO_CALENDAR)
            }

            val strings = calendarStrings(AppStrings.forLanguage(context, prefs.language))
            val profiles = orderedProfiles(prefs)
            val nowMs = System.currentTimeMillis()
            val storedStatuses = CalendarSyncStore.loadLastStatuses(context)
            val storedStatusesLegacy = CalendarSyncStore.loadLastStatusesLegacy(context)
            val storedMarkers = CalendarSyncStore.loadMarkers(context)
            val historyCoveredDates = historyByQueue.entries.flatMap { (queueId, versions) ->
                versions.groupBy { it.date }
                    .filterValues { list -> list.size >= 2 && list.any { it.statuses != list.first().statuses } }
                    .keys
                    .map { date -> calendarStatusKey(queueId, date) }
            }.toSet()
            val newMarkers = computeChangeMarkers(
                previousStatuses = storedStatuses,
                data = data,
                timeSeries = data.timeSeries,
                strings = strings,
                profiles = profiles,
                nowMs = nowMs,
                existingMarkers = storedMarkers,
                historyCoveredDates = historyCoveredDates,
                previousStatusesLegacy = storedStatusesLegacy,
            )
            val mergedMarkers = mergeCalendarMarkers(storedMarkers, newMarkers, nowMs)
            val desired = buildDesiredCalendarEvents(
                nowMs = nowMs,
                strings = strings,
                profiles = profiles,
                data = data,
                historyByQueue = historyByQueue,
                markers = mergedMarkers,
            )
            val legacyMigration = !CalendarSyncStore.isLegacyMigrationDone(context)
            val plan = reconcile(
                resolver = resolver,
                calendarId = calendar.id,
                desired = desired,
                packageName = context.packageName,
                legacyMigration = legacyMigration,
            )
            if (plan.failedWrites > 0) {
                CalendarSyncStore.saveError(context, ERROR_FAILED)
                return CalendarSyncResult(
                    ok = false,
                    inserted = plan.inserted,
                    updated = plan.updated,
                    deleted = plan.deleted,
                    totalEvents = desired.size,
                    calendarName = calendar.name,
                    errorCode = ERROR_FAILED,
                    detail = "failed_writes=${plan.failedWrites}",
                )
            }
            val queueIds = resolveProfileQueues(profiles, data, strings).map { it.queueId }
            val statuses = currentStatusesMap(data, queueIds)
            val syncedAtMs = System.currentTimeMillis()
            CalendarSyncStore.saveSuccess(
                context = context,
                syncedAtMs = syncedAtMs,
                eventCount = desired.size,
                calendarName = calendar.name,
                statuses = statuses,
                markers = mergedMarkers,
                exactFormat = statusesExact,
            )
            if (legacyMigration) {
                CalendarSyncStore.markLegacyMigrationDone(context)
            }
            return CalendarSyncResult(
                ok = true,
                inserted = plan.inserted,
                updated = plan.updated,
                deleted = plan.deleted,
                totalEvents = desired.size,
                calendarName = calendar.name,
            )
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            try {
                CalendarSyncStore.saveError(context, ERROR_FAILED)
            } catch (_: Throwable) {
                // Ignore state write failures while reporting the sync failure.
            }
            return CalendarSyncResult(ok = false, errorCode = ERROR_FAILED, detail = detail)
        } finally {
            CalendarSyncStore.setSyncing(false)
        }
    }

    /**
     * Re-syncs the device calendar after a fresh republish changed the schedule,
     * but only when the user has already synced at least once
     * ([CalendarSyncUiState.lastSyncedAtMs] > 0) and calendar permissions are
     * still granted. Returns null when no sync was attempted (or it failed
     * unexpectedly); never throws except for coroutine cancellation.
     */
    suspend fun autoSyncIfNeeded(
        context: Context,
        prefs: UserPrefs,
        data: AppData,
        statusesExact: Boolean = true,
    ): CalendarSyncResult? {
        val appContext = context.applicationContext ?: context
        val state = loadState(appContext)
        if (state.lastSyncedAtMs <= 0L) return null
        if (!hasCalendarPermissions(appContext)) return null
        return try {
            val strings = calendarStrings(AppStrings.forLanguage(appContext, prefs.language))
            val profiles = orderedProfiles(prefs)
            val queueIds = resolveProfileQueues(profiles, data, strings).map { it.queueId }.distinct()
            val store = ScheduleHistoryStore(appContext)
            val historyByQueue = try {
                queueIds.associateWith { qid ->
                    store.availableDates(qid, limit = 30).flatMap { d -> store.versions(qid, d) }
                        .sortedBy { it.id }
                }.filterValues { it.isNotEmpty() }
            } finally {
                try {
                    store.close()
                } catch (_: Throwable) {
                    // Closing the helper is best effort.
                }
            }
            sync(appContext, prefs, data, historyByQueue, statusesExact)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    // -----------------------------------------------------------------------
    // Internals
    // -----------------------------------------------------------------------

    private data class WritableCalendar(val id: Long, val name: String)

    private data class ExistingEventRow(
        val id: Long,
        val title: String,
        val description: String,
        val dtstart: Long,
        val dtend: Long,
        val availability: Int,
        val customAppUri: String,
        val customAppPackage: String?,
    )

    private data class ReconcilePlan(
        val inserted: Int,
        val updated: Int,
        val deleted: Int,
        val failedWrites: Int,
    )

    private fun hasCalendarPermissions(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    private fun findWritableCalendar(resolver: ContentResolver): WritableCalendar? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val selection = "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ? AND " +
            "${CalendarContract.Calendars.VISIBLE} = 1 AND " +
            "${CalendarContract.Calendars.DELETED} = 0"
        val selectionArgs = arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString())
        val sortOrder = "${CalendarContract.Calendars.IS_PRIMARY} DESC, " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} DESC, " +
            "${CalendarContract.Calendars._ID} ASC"
        resolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            sortOrder,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1)?.trim().orEmpty()
                val access = cursor.getInt(2)
                if (id > 0L && access >= CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    return WritableCalendar(id, name.ifEmpty { "Energy MK" })
                }
            }
        }
        return null
    }

    private fun ownershipFilter(
        packageName: String,
        legacyMigration: Boolean,
    ): Pair<String, Array<String>> =
        if (legacyMigration) {
            "(${CalendarContract.Events.CUSTOM_APP_PACKAGE} = ? OR " +
                "${CalendarContract.Events.CUSTOM_APP_PACKAGE} IS NULL)" to arrayOf(packageName)
        } else {
            "${CalendarContract.Events.CUSTOM_APP_PACKAGE} = ?" to arrayOf(packageName)
        }

    private fun eventValues(calendarId: Long, event: CalendarEvent, packageName: String): ContentValues {
        val startMs = event.startInstantMs
            ?: event.startLocalDateTime.atZone(KYIV_CALENDAR_ZONE).toInstant().toEpochMilli()
        val endMs = event.endInstantMs
            ?: event.endLocalDateTime.atZone(KYIV_CALENDAR_ZONE).toInstant().toEpochMilli()
        val availability = if (event.availability == AVAILABILITY_BUSY) {
            CalendarContract.Events.AVAILABILITY_BUSY
        } else {
            CalendarContract.Events.AVAILABILITY_FREE
        }
        return ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.TITLE, event.title)
            put(CalendarContract.Events.DESCRIPTION, event.description)
            put(CalendarContract.Events.DTSTART, startMs)
            put(CalendarContract.Events.DTEND, endMs)
            put(CalendarContract.Events.EVENT_TIMEZONE, CALENDAR_TIMEZONE)
            put(CalendarContract.Events.AVAILABILITY, availability)
            put(CalendarContract.Events.CUSTOM_APP_URI, EVENT_URI_PREFIX + event.key)
            put(CalendarContract.Events.CUSTOM_APP_PACKAGE, packageName)
            put(CalendarContract.Events.HAS_ALARM, 0)
        }
    }

    private fun needsUpdate(row: ExistingEventRow, values: ContentValues): Boolean {
        val title = values.getAsString(CalendarContract.Events.TITLE).orEmpty()
        val description = values.getAsString(CalendarContract.Events.DESCRIPTION).orEmpty()
        val dtstart = values.getAsLong(CalendarContract.Events.DTSTART) ?: 0L
        val dtend = values.getAsLong(CalendarContract.Events.DTEND) ?: 0L
        val availability = values.getAsInteger(CalendarContract.Events.AVAILABILITY) ?: 0
        val uri = values.getAsString(CalendarContract.Events.CUSTOM_APP_URI).orEmpty()
        val pkg = values.getAsString(CalendarContract.Events.CUSTOM_APP_PACKAGE)
        return row.title != title ||
            row.description != description ||
            row.dtstart != dtstart ||
            row.dtend != dtend ||
            row.availability != availability ||
            row.customAppUri != uri ||
            row.customAppPackage != pkg
    }

    /**
     * Deletes app-owned events (`CUSTOM_APP_URI` matching the current prefix,
     * or the legacy 1.1.0 prefix during the one-time migration) that live in
     * any calendar other than [calendarId], e.g. leftovers after the chosen
     * writable calendar changed. Null-package legacy rows are only claimed when
     * their key has Energy MK's canonical structure. Returns rows deleted.
     * Never throws: cleanup failures are skipped row by row.
     */
    private fun deleteForeignAppEvents(
        resolver: ContentResolver,
        calendarId: Long,
        packageName: String,
        legacyMigration: Boolean,
    ): Int {
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.CALENDAR_ID,
            CalendarContract.Events.CUSTOM_APP_URI,
            CalendarContract.Events.CUSTOM_APP_PACKAGE,
        )
        val (ownershipClause, ownershipArgs) = ownershipFilter(packageName, legacyMigration)
        val includeLegacyPrefix = legacyMigration && EVENT_URI_PREFIX != LEGACY_EVENT_URI_PREFIX
        val uriClause: String
        val uriArgs: Array<String>
        if (includeLegacyPrefix) {
            uriClause = "(${CalendarContract.Events.CUSTOM_APP_URI} LIKE ? OR " +
                "${CalendarContract.Events.CUSTOM_APP_URI} LIKE ?)"
            uriArgs = arrayOf("$EVENT_URI_PREFIX%", "$LEGACY_EVENT_URI_PREFIX%")
        } else {
            uriClause = "${CalendarContract.Events.CUSTOM_APP_URI} LIKE ?"
            uriArgs = arrayOf("$EVENT_URI_PREFIX%")
        }
        val selection = "$uriClause AND ${CalendarContract.Events.DELETED} = 0 AND $ownershipClause"
        val selectionArgs = arrayOf(*uriArgs, *ownershipArgs)
        val ids = ArrayList<Long>()
        try {
            resolver.query(
                CalendarContract.Events.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events._ID)
                val calendarIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.CALENDAR_ID)
                val uriIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.CUSTOM_APP_URI)
                val pkgIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.CUSTOM_APP_PACKAGE)
                while (cursor.moveToNext()) {
                    if (cursor.isNull(uriIdx)) continue
                    val uri = cursor.getString(uriIdx) ?: continue
                    val key = keyForOwnedUri(uri, legacyMigration) ?: continue
                    if (key.isEmpty()) continue
                    val pkg = if (cursor.isNull(pkgIdx)) null else cursor.getString(pkgIdx)
                    if (pkg == null && !isValidEventKey(key)) continue
                    val ownerCalendarId = if (cursor.isNull(calendarIdx)) -1L else cursor.getLong(calendarIdx)
                    if (ownerCalendarId != calendarId) {
                        ids += cursor.getLong(idIdx)
                    }
                }
            }
        } catch (_: Throwable) {
            return 0
        }
        var deleted = 0
        for (id in ids.distinct()) {
            try {
                val rows = resolver.delete(
                    ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
                    null,
                    null,
                )
                if (rows > 0) deleted++
            } catch (_: Throwable) {
                // Keep cleaning up the remaining foreign rows.
            }
        }
        return deleted
    }

    private fun reconcile(
        resolver: ContentResolver,
        calendarId: Long,
        desired: List<CalendarEvent>,
        packageName: String,
        legacyMigration: Boolean,
    ): ReconcilePlan {
        val projection = arrayOf(
            CalendarContract.Events._ID,
            CalendarContract.Events.TITLE,
            CalendarContract.Events.DESCRIPTION,
            CalendarContract.Events.DTSTART,
            CalendarContract.Events.DTEND,
            CalendarContract.Events.AVAILABILITY,
            CalendarContract.Events.CUSTOM_APP_URI,
            CalendarContract.Events.CUSTOM_APP_PACKAGE,
        )
        val (ownershipClause, ownershipArgs) = ownershipFilter(packageName, legacyMigration)
        val selection = "${CalendarContract.Events.CALENDAR_ID} = ? AND " +
            "${CalendarContract.Events.DELETED} = 0 AND $ownershipClause"
        val existing = HashMap<String, ExistingEventRow>()
        val duplicateIds = ArrayList<Long>()
        resolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            selection,
            arrayOf(calendarId.toString(), *ownershipArgs),
            null,
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events._ID)
            val titleIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.TITLE)
            val descIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DESCRIPTION)
            val startIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTSTART)
            val endIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.DTEND)
            val availIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.AVAILABILITY)
            val uriIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.CUSTOM_APP_URI)
            val pkgIdx = cursor.getColumnIndexOrThrow(CalendarContract.Events.CUSTOM_APP_PACKAGE)
            while (cursor.moveToNext()) {
                val uri = if (cursor.isNull(uriIdx)) null else cursor.getString(uriIdx)
                if (uri == null) continue
                val key = keyForOwnedUri(uri, legacyMigration) ?: continue
                if (key.isEmpty()) continue
                val pkg = if (cursor.isNull(pkgIdx)) null else cursor.getString(pkgIdx)
                // During the migration window the ownership clause also matches
                // null-package rows; only claim those with a canonical Energy MK key.
                if (pkg == null && !isValidEventKey(key)) continue
                val row = ExistingEventRow(
                    id = cursor.getLong(idIdx),
                    title = cursor.getString(titleIdx).orEmpty(),
                    description = if (cursor.isNull(descIdx)) "" else cursor.getString(descIdx).orEmpty(),
                    dtstart = if (cursor.isNull(startIdx)) 0L else cursor.getLong(startIdx),
                    dtend = if (cursor.isNull(endIdx)) 0L else cursor.getLong(endIdx),
                    availability = if (cursor.isNull(availIdx)) {
                        CalendarContract.Events.AVAILABILITY_BUSY
                    } else {
                        cursor.getInt(availIdx)
                    },
                    customAppUri = uri,
                    customAppPackage = pkg,
                )
                if (key in existing) duplicateIds += row.id else existing[key] = row
            }
        }

        var inserted = 0
        var updated = 0
        var deleted = 0
        var failedWrites = 0
        val desiredKeys = HashSet<String>()
        for (event in desired) {
            if (!desiredKeys.add(event.key)) continue
            val values = eventValues(calendarId, event, packageName)
            val current = existing[event.key]
            if (current != null) {
                if (needsUpdate(current, values)) {
                    val rows = resolver.update(
                        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, current.id),
                        values,
                        null,
                        null,
                    )
                    if (rows > 0) updated++ else failedWrites++
                }
            } else {
                val uri = resolver.insert(CalendarContract.Events.CONTENT_URI, values)
                if (uri != null) inserted++ else failedWrites++
            }
        }

        var foreignDeleted = 0
        if (failedWrites == 0) {
            val deleteIds = ArrayList<Long>(duplicateIds)
            for ((key, row) in existing) {
                if (key !in desiredKeys) deleteIds += row.id
            }
            for (id in deleteIds.distinct()) {
                try {
                    val rows = resolver.delete(
                        ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id),
                        null,
                        null,
                    )
                    if (rows > 0) deleted++ else failedWrites++
                } catch (_: Throwable) {
                    failedWrites++
                }
            }
            if (failedWrites == 0) {
                foreignDeleted = deleteForeignAppEvents(
                    resolver = resolver,
                    calendarId = calendarId,
                    packageName = packageName,
                    legacyMigration = legacyMigration,
                )
            }
        }
        return ReconcilePlan(
            inserted = inserted,
            updated = updated,
            deleted = deleted + foreignDeleted,
            failedWrites = failedWrites,
        )
    }
}
