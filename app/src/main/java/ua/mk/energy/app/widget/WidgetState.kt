package ua.mk.energy.app.widget

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.Envelope
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusCategoryLabel
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.util.KyivTime

/** High-level visual state of a widget instance. */
internal enum class WidgetUiState { ACTIVE, NO_SCHEDULE_TODAY, NON_SUB, NO_DATA }

/**
 * Everything both widget providers need in order to render, resolved once per
 * update from preferences, the cached envelope and the current Kyiv time.
 */
internal data class WidgetState(
    val s: AppStrings,
    val data: AppData?,
    val queue: QueueInfo?,
    val ui: WidgetUiState,
    /** Text shown in the queue pill, even when no schedule can be shown. */
    val queueName: String,
    val nowMs: Long,
    val now: KyivTime.Now,
    val day: DayData?,
    /** 48 slot codes when [ui] is [WidgetUiState.ACTIVE], otherwise null. */
    val statuses: List<String>?,
    /** Localized "last updated" footer text, or null when there is no cached data. */
    val updatedLabel: String?,
)

/** Immutable snapshot of the 48-slot grid consumed by [ScheduleWidgetService]. */
internal data class ScheduleGridSnapshot(
    val statuses: List<String>,
    /** Index of the half-hour slot that is running now, or -1 when the grid is empty. */
    val nowSlotIndex: Int,
    /** 48 localized accessibility descriptions, one per cell. */
    val descriptions: List<String>,
) {
    companion object {
        val EMPTY = ScheduleGridSnapshot(emptyList(), -1, emptyList())
    }
}

/**
 * Process-wide hand-off between [WidgetUpdater] and the schedule grid factory.
 * The updater stores a fresh snapshot before notifying the grid, so the factory
 * does not have to read preferences and the cache a second time.
 */
internal object WidgetSnapshots {
    @Volatile
    var grid: ScheduleGridSnapshot? = null
}

/**
 * Resolves the selected GPV sub-queue: stored id first, then stored name, then
 * the default "6.2", then the first sub-queue. Returns null only when the data
 * has no sub-queues at all. Mirrors the app/notification resolvers so all three
 * surfaces always show the same queue.
 */
internal fun resolveSelectedSubQueue(prefs: UserPrefs, data: AppData): QueueInfo? {
    val sub = data.subQueues()
    if (sub.isEmpty()) return null
    if (prefs.selectedQueueId > 0L) {
        sub.firstOrNull { it.id == prefs.selectedQueueId }?.let { return it }
    }
    sub.firstOrNull { it.name == prefs.selectedQueue }?.let { return it }
    sub.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE }?.let { return it }
    return sub.firstOrNull()
}

/** Builds the complete render state for one widget update. */
internal fun resolveWidgetState(
    context: Context,
    prefs: UserPrefs,
    envelope: Envelope?,
    nowMs: Long = System.currentTimeMillis(),
): WidgetState {
    val s = AppStrings.forLanguage(context, prefs.language)
    val now = KyivTime.now(nowMs)
    val fallbackName = prefs.selectedQueue.ifBlank { UserPrefs.DEFAULT_QUEUE }
    val data = if (envelope?.ok == true) envelope.data else null

    if (data == null) {
        return WidgetState(
            s = s,
            data = null,
            queue = null,
            ui = WidgetUiState.NO_DATA,
            queueName = fallbackName,
            nowMs = nowMs,
            now = now,
            day = null,
            statuses = null,
            updatedLabel = null,
        )
    }

    val updatedLabel = s.widgetUpdatedAt(KyivTime.formatTimeShort(data.fetchedAt))
    if (data.queues.isEmpty()) {
        return WidgetState(
            s = s,
            data = data,
            queue = null,
            ui = WidgetUiState.NO_DATA,
            queueName = fallbackName,
            nowMs = nowMs,
            now = now,
            day = null,
            statuses = null,
            updatedLabel = null,
        )
    }

    val queue = resolveSelectedSubQueue(prefs, data)
    if (queue == null) {
        val storedName = data.queues.firstOrNull { it.id == prefs.selectedQueueId }?.name
        return WidgetState(
            s = s,
            data = data,
            queue = null,
            ui = WidgetUiState.NON_SUB,
            queueName = storedName?.takeIf { it.isNotBlank() } ?: fallbackName,
            nowMs = nowMs,
            now = now,
            day = null,
            statuses = null,
            updatedLabel = updatedLabel,
        )
    }

    val day = data.days.firstOrNull { it.date == now.date }
    val statuses = if (day?.hasSchedule == true) day.statusesFor(queue.id) else null
    return WidgetState(
        s = s,
        data = data,
        queue = queue,
        ui = if (statuses != null) WidgetUiState.ACTIVE else WidgetUiState.NO_SCHEDULE_TODAY,
        queueName = queue.name,
        nowMs = nowMs,
        now = now,
        day = day,
        statuses = statuses,
        updatedLabel = updatedLabel,
    )
}

/**
 * Reads preferences and the cached envelope and resolves the widget state.
 * Blocking disk/cache work hops to [Dispatchers.IO]; preferences failures fall
 * back to defaults so a widget update can never fail because of DataStore.
 */
internal suspend fun loadWidgetState(app: EnergyApplication): WidgetState {
    val prefs = try {
        app.preferences.flow.first()
    } catch (t: Throwable) {
        UserPrefs()
    }
    val envelope = try {
        withContext(Dispatchers.IO) { app.repository.loadCache() }
    } catch (t: Throwable) {
        null
    }
    return resolveWidgetState(app, prefs, envelope)
}

/** Resolves the state and [buildGridSnapshot] together for standalone callers. */
internal suspend fun loadGridSnapshot(app: EnergyApplication): ScheduleGridSnapshot =
    buildGridSnapshot(loadWidgetState(app))

/** Builds the grid snapshot for [ScheduleWidgetService]; empty unless the day is active. */
internal fun buildGridSnapshot(state: WidgetState): ScheduleGridSnapshot {
    val statuses = state.statuses
    val data = state.data
    if (state.ui != WidgetUiState.ACTIVE || statuses == null || data == null) {
        return ScheduleGridSnapshot.EMPTY
    }
    val s = state.s
    val nowSlot = state.now.slotIndex
    val normalized = List(Statuses.SLOT_COUNT) { i -> statuses.getOrElse(i) { Statuses.ON } }
    val descriptions = ArrayList<String>(Statuses.SLOT_COUNT)
    for (i in 0 until Statuses.SLOT_COUNT) {
        val slot = data.timeSeries.getOrNull(i)
        val start = slot?.start?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatMinutesOfDay(i * Statuses.SLOT_MINUTES)
        val end = slot?.end?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatMinutesOfDay((i + 1) * Statuses.SLOT_MINUTES)
        val nowSuffix = if (i == nowSlot) s.slotA11yNowSuffix else ""
        descriptions.add(s.slotA11y(start, end, statusFullLabel(s, normalized[i]), nowSuffix))
    }
    return ScheduleGridSnapshot(
        statuses = normalized,
        nowSlotIndex = nowSlot,
        descriptions = descriptions,
    )
}

/** Minutes of light / outage / possible outage in a 48-slot day. */
internal fun summaryMinutes(statuses: List<String>): Triple<Int, Int, Int> {
    var on = 0
    var off = 0
    var probably = 0
    for (code in statuses) {
        when (statusCategory(code)) {
            StatusCategory.ON -> on++
            StatusCategory.PROBABLY -> probably++
            StatusCategory.OFF -> off++
        }
    }
    return Triple(on * Statuses.SLOT_MINUTES, off * Statuses.SLOT_MINUTES, probably * Statuses.SLOT_MINUTES)
}

/**
 * Index of the first later slot whose category differs from the current slot's
 * category, or null when nothing changes until the end of the day.
 */
internal fun nextChangeIndex(statuses: List<String>, nowSlotIndex: Int): Int? {
    if (statuses.isEmpty()) return null
    val current = statusCategory(statuses.getOrElse(nowSlotIndex) { Statuses.ON })
    val from = (nowSlotIndex + 1).coerceAtLeast(0)
    for (i in from until statuses.size) {
        if (statusCategory(statuses[i]) != current) return i
    }
    return null
}

/** "Next: 15:00 — Light on schedule" or "No changes until the end of the day". */
internal fun nextChangeText(state: WidgetState, statuses: List<String>): String {
    val s = state.s
    val index = nextChangeIndex(statuses, state.now.slotIndex) ?: return s.widgetNoMoreChanges
    val nextTime = state.data?.timeSeries?.getOrNull(index)?.start?.takeIf { it.isNotBlank() }
        ?: KyivTime.formatMinutesOfDay(index * Statuses.SLOT_MINUTES)
    val nextLabel = statusCategoryLabel(s, statuses.getOrElse(index) { Statuses.ON })
    return s.widgetNext("$nextTime — $nextLabel")
}

/** Localized title for the live Kyiv date, e.g. "Today, 17.12.2026". */
internal fun todayTitle(state: WidgetState): String =
    KyivTime.dayTitle(state.now.date, KyivTime.formatDateLabel(state.now.date), state.s, state.nowMs)
