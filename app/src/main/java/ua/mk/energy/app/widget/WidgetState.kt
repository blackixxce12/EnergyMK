package ua.mk.energy.app.widget

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.Envelope
import ua.mk.energy.app.core.ProfilePalette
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
 * update from preferences, the cached envelope, the widget configuration and the
 * current Kyiv time.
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
    /** Localized display name of the resolved address profile. */
    val profileName: String = "",
    /** Id of the resolved address profile (pinned profile or active fallback). */
    val resolvedProfileId: String = "",
    /** Compact "profile · queue" label for the header pill (capped for small screens). */
    val headerLabel: String = "",
    val config: WidgetConfig = WidgetConfig(),
    /** Profile palette color used by the "accent" colour scheme. */
    val accentArgb: Int = ProfilePalette.colorArgb(0),
    val isLight: Boolean = false,
)

/** Immutable snapshot of the 48-slot grid consumed by [ScheduleWidgetService]. */
internal data class ScheduleGridSnapshot(
    val statuses: List<String>,
    /** Index of the half-hour slot that is running now, or -1 when the grid is empty. */
    val nowSlotIndex: Int,
    /** 48 localized accessibility descriptions, one per cell. */
    val descriptions: List<String>,
    /** True when the owning widget uses the light colour scheme. */
    val light: Boolean = false,
) {
    companion object {
        val EMPTY = ScheduleGridSnapshot(emptyList(), -1, emptyList())

        fun empty(light: Boolean): ScheduleGridSnapshot =
            ScheduleGridSnapshot(emptyList(), -1, emptyList(), light)
    }
}

/**
 * Process-wide hand-off between [WidgetUpdater] and the schedule grid factory.
 * The updater stores a fresh snapshot per widget id before notifying the grid,
 * so the factory does not have to read preferences and the cache a second time.
 */
internal object WidgetSnapshots {
    @Volatile
    var grids: Map<Int, ScheduleGridSnapshot> = emptyMap()
        private set

    fun put(appWidgetId: Int, snapshot: ScheduleGridSnapshot) {
        synchronized(this) {
            grids = grids + (appWidgetId to snapshot)
        }
    }

    fun putIfAbsent(appWidgetId: Int, snapshot: ScheduleGridSnapshot): ScheduleGridSnapshot {
        synchronized(this) {
            grids[appWidgetId]?.let { return it }
            grids = grids + (appWidgetId to snapshot)
            return snapshot
        }
    }

    fun putGridIfAbsent(snapshot: ScheduleGridSnapshot): ScheduleGridSnapshot {
        synchronized(this) {
            grid?.let { return it }
            grid = snapshot
            return snapshot
        }
    }

    fun get(appWidgetId: Int): ScheduleGridSnapshot? = grids[appWidgetId]

    fun remove(appWidgetId: Int) {
        synchronized(this) {
            if (grids.containsKey(appWidgetId)) grids = grids - appWidgetId
        }
    }

    fun retain(appWidgetIds: Set<Int>) {
        synchronized(this) {
            if (grids.keys.any { it !in appWidgetIds }) {
                grids = grids.filterKeys { it in appWidgetIds }
            }
        }
    }

    /**
     * Legacy single-snapshot slot. Kept for backward compatibility with older
     * call sites; the widget pipeline uses the per-widget [grids] map instead.
     */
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

/**
 * Resolves the sub-queue of an address profile: stored queue id first, then
 * queue name. Returns null when the profile targets a queue that is not a
 * sub-queue in [data]; only uninitialized legacy profiles (`queueId == 0L` and
 * blank `queueName`) fall back to the default "6.2" or first sub-queue.
 */
internal fun resolveProfileSubQueue(profile: AddressProfile, data: AppData): QueueInfo? {
    val sub = data.subQueues()
    if (sub.isEmpty()) return null
    if (profile.queueId > 0L) {
        sub.firstOrNull { it.id == profile.queueId }?.let { return it }
    }
    val targetName = profile.queueName.trim()
    if (targetName.isNotEmpty()) {
        sub.firstOrNull { it.name == targetName }?.let { return it }
    }
    if (profile.queueId > 0L || targetName.isNotEmpty()) {
        return null
    }
    sub.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE }?.let { return it }
    return sub.firstOrNull()
}

private const val MAX_PROFILE_LABEL_CHARS = 20
private const val MAX_QUEUE_LABEL_CHARS = 14

private fun capLabel(raw: String, maxChars: Int): String {
    val text = raw.trim()
    if (text.length <= maxChars) return text
    if (maxChars <= 1) return "…"
    return text.take(maxChars - 1).trimEnd() + "…"
}

/** Capped "profile · queue" header label, e.g. "Дім · 6.2". */
internal fun widgetHeaderLabel(profileName: String, queueName: String): String {
    val name = capLabel(profileName, MAX_PROFILE_LABEL_CHARS)
    val queue = capLabel(queueName, MAX_QUEUE_LABEL_CHARS)
    return when {
        name.isEmpty() -> queue
        queue.isEmpty() -> name
        else -> "$name · $queue"
    }
}

/**
 * Builds the complete render state for one widget update.
 *
 * The target profile is the pinned [WidgetConfig.targetProfileId] when it still
 * exists, otherwise the currently active address profile. Widgets following the
 * active profile therefore update automatically when the user switches address.
 */
internal fun resolveWidgetState(
    context: Context,
    prefs: UserPrefs,
    envelope: Envelope?,
    nowMs: Long = System.currentTimeMillis(),
    config: WidgetConfig = WidgetConfig(),
    strings: AppStrings = AppStrings.forLanguage(context, prefs.language),
): WidgetState {
    val s = strings
    val now = KyivTime.now(nowMs)
    val safeConfig = config.sanitized()
    val profile = safeConfig.targetProfileId?.let { prefs.profileById(it) } ?: prefs.activeProfile()
    val profileName = profile.name.trim().ifBlank {
        s.raw(R.string.widget_cfg_default_profile_name)
    }
    val accentArgb = ProfilePalette.colorArgb(profile.colorIndex)
    val isLight = safeConfig.isLight
    val fallbackQueueName = profile.queueName.trim().ifBlank {
        prefs.selectedQueue.ifBlank { UserPrefs.DEFAULT_QUEUE }
    }
    val data = if (envelope?.ok == true) envelope.data else null

    if (data == null || data.queues.isEmpty()) {
        return WidgetState(
            s = s,
            data = data,
            queue = null,
            ui = WidgetUiState.NO_DATA,
            queueName = fallbackQueueName,
            nowMs = nowMs,
            now = now,
            day = null,
            statuses = null,
            updatedLabel = null,
            profileName = profileName,
            resolvedProfileId = profile.id,
            headerLabel = widgetHeaderLabel(profileName, fallbackQueueName),
            config = safeConfig,
            accentArgb = accentArgb,
            isLight = isLight,
        )
    }

    val updatedLabel = s.widgetUpdatedAt(KyivTime.formatTimeShort(data.fetchedAt))

    val queue = resolveProfileSubQueue(profile, data)
    if (queue == null) {
        val storedName = data.queues.firstOrNull { it.id == profile.queueId }?.name
            ?.takeIf { it.isNotBlank() }
            ?: data.queues.firstOrNull { it.name == profile.queueName }?.name
                ?.takeIf { it.isNotBlank() }
        val queueLabel = storedName ?: fallbackQueueName
        return WidgetState(
            s = s,
            data = data,
            queue = null,
            ui = WidgetUiState.NON_SUB,
            queueName = queueLabel,
            nowMs = nowMs,
            now = now,
            day = null,
            statuses = null,
            updatedLabel = updatedLabel,
            profileName = profileName,
            resolvedProfileId = profile.id,
            headerLabel = widgetHeaderLabel(profileName, queueLabel),
            config = safeConfig,
            accentArgb = accentArgb,
            isLight = isLight,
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
        profileName = profileName,
        resolvedProfileId = profile.id,
        headerLabel = widgetHeaderLabel(profileName, queue.name),
        config = safeConfig,
        accentArgb = accentArgb,
        isLight = isLight,
    )
}

/** Preferences + cached envelope read together so multi-widget updates read disk once. */
internal data class WidgetInputs(
    val prefs: UserPrefs,
    val envelope: Envelope?,
)

/**
 * Reads preferences and the cached envelope. Blocking disk/cache work hops to
 * [Dispatchers.IO]; preferences failures fall back to defaults so a widget
 * update can never fail because of DataStore.
 */
internal suspend fun loadWidgetInputs(app: EnergyApplication): WidgetInputs {
    val prefs = try {
        app.preferences.flow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        UserPrefs()
    }
    val envelope = try {
        withContext(Dispatchers.IO) { app.repository.loadCache() }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        null
    }
    return WidgetInputs(prefs, envelope)
}

/**
 * Reads preferences and the cached envelope and resolves the widget state for
 * [config]. Kept suspend-friendly for background workers and tests.
 */
internal suspend fun loadWidgetState(
    app: EnergyApplication,
    config: WidgetConfig = WidgetConfig(),
): WidgetState {
    val inputs = loadWidgetInputs(app)
    return resolveWidgetState(app, inputs.prefs, inputs.envelope, config = config)
}

/** Resolves the state and [buildGridSnapshot] together for standalone callers. */
internal suspend fun loadGridSnapshot(
    app: EnergyApplication,
    config: WidgetConfig = WidgetConfig(),
): ScheduleGridSnapshot = buildGridSnapshot(loadWidgetState(app, config))

/** Builds the grid snapshot for [ScheduleWidgetService]; empty unless the day is active. */
internal fun buildGridSnapshot(state: WidgetState): ScheduleGridSnapshot {
    val light = state.isLight
    val statuses = state.statuses
    val data = state.data
    if (state.ui != WidgetUiState.ACTIVE || statuses == null || data == null) {
        return ScheduleGridSnapshot.empty(light)
    }
    val s = state.s
    val nowSlot = state.now.slotIndex
    val normalized = List(Statuses.SLOT_COUNT) { i -> statuses.getOrElse(i) { Statuses.ON } }
    val descriptions = ArrayList<String>(Statuses.SLOT_COUNT)
    for (i in 0 until Statuses.SLOT_COUNT) {
        val slot = data.timeSeries.getOrNull(i)
        val start = slot?.start?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatSlotBoundaryMinutes(i * Statuses.SLOT_MINUTES)
        val end = slot?.end?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatSlotBoundaryMinutes((i + 1) * Statuses.SLOT_MINUTES)
        val nowSuffix = if (i == nowSlot) s.slotA11yNowSuffix else ""
        descriptions.add(s.slotA11y(start, end, statusFullLabel(s, normalized[i]), nowSuffix))
    }
    return ScheduleGridSnapshot(
        statuses = normalized,
        nowSlotIndex = nowSlot,
        descriptions = descriptions,
        light = light,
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
