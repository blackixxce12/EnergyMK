package ua.mk.energy.app.ui

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.BuildConfig
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.analytics.analyzeWeek
import ua.mk.energy.app.core.AddrItem
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.CompareResult
import ua.mk.energy.app.core.NotificationRules
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.ResolvedQueue
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.data.DiagnosticsStore
import ua.mk.energy.app.data.RefreshAttempt
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.export.BackupManager
import ua.mk.energy.app.export.BackupPayload
import ua.mk.energy.app.export.CalendarSyncManager
import ua.mk.energy.app.export.CalendarSyncStore
import ua.mk.energy.app.export.CalendarSyncUiState
import ua.mk.energy.app.export.ExportManager
import ua.mk.energy.app.export.IcsBuildInput
import ua.mk.energy.app.export.IcsBuilder
import ua.mk.energy.app.export.calendarStrings
import ua.mk.energy.app.export.resolveProfileQueues
import ua.mk.energy.app.export.statusFormatIsExact
import ua.mk.energy.app.history.NewHistoryVersion
import ua.mk.energy.app.history.ScheduleHistoryStore
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.notifications.NotificationHistoryStore
import ua.mk.energy.app.notifications.NotificationRecord
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.widget.WidgetUpdater
import ua.mk.energy.app.work.BackgroundWork
import ua.mk.energy.app.work.RefreshGate

enum class AppTab { SCHEDULE, COMPARE, ANALYTICS, HISTORY, MORE }

/** Secondary screens pushed over the active tab (More hub, profile switcher, etc.). */
enum class AppSubScreen {
    PROFILES,
    ADDRESS_SEARCH,
    NOTIFICATION_SETTINGS,
    NOTIFICATION_HISTORY,
    EXPORT_BACKUP,
    DIAGNOSTICS,
    BACKGROUND_MODE,
}

/** One-off message for the snackbar; an optional action makes retry explicit. */
data class UiMessage(
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

private enum class DeleteProfileOutcome { DELETED, LAST_PROFILE, NOT_FOUND }

data class DataState(
    val data: AppData? = null,
    val initialLoading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
    /** Stable core error code + technical detail, kept so [error] can be re-localized. */
    val errorCode: String? = null,
    val errorRaw: String? = null,
    /** "direct" | "relay" | "cache" | "none" */
    val transport: String = "none",
    val fromCache: Boolean = false,
    val lastAttemptAtMs: Long = 0L,
)

data class CompareUiState(
    val loading: Boolean = false,
    val result: CompareResult? = null,
    val error: String? = null,
    /** "min_two" | "no_published" | "failed"; lets [error] follow a language switch. */
    val errorKind: String? = null,
)

data class AddressState(
    val filii: List<AddrItem> = emptyList(),
    val filiiLoading: Boolean = false,
    val filiiLoaded: Boolean = false,
    val selectedFilii: AddrItem? = null,
    val ns: List<AddrItem> = emptyList(),
    val nsLoading: Boolean = false,
    val selectedNs: AddrItem? = null,
    val streets: List<AddrItem> = emptyList(),
    val streetsLoading: Boolean = false,
    val selectedStreet: AddrItem? = null,
    val doms: List<AddrItem> = emptyList(),
    val domsLoading: Boolean = false,
    val selectedDom: AddrItem? = null,
    val resolving: Boolean = false,
    val result: List<ResolvedQueue>? = null,
    /** Raw diagnostic warning from the core; localized at render time. */
    val warning: String? = null,
    val error: String? = null,
    val errorCode: String? = null,
    val failedStep: String? = null,
) {
    val addressLabel: String
        get() = listOfNotNull(selectedFilii?.name, selectedNs?.name, selectedStreet?.name, selectedDom?.name)
            .joinToString(" • ")
}

data class HistoryUiState(
    val queueId: Long = 0L,
    val queueName: String = "",
    /** Ascending ISO dates that have stored versions and/or published schedules. */
    val dates: List<String> = emptyList(),
    val selectedDate: String? = null,
    val versions: List<ScheduleVersion> = emptyList(),
    val loading: Boolean = false,
)

class EnergyViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as EnergyApplication
    private val repository = app.repository
    private val preferencesStore = app.preferences
    private val historyStore: ScheduleHistoryStore get() = app.historyStore

    val appVersion: String = BuildConfig.VERSION_NAME

    private val _prefs = MutableStateFlow(UserPrefs())
    val prefs: StateFlow<UserPrefs> = _prefs.asStateFlow()

    /** False until the first DataStore emission arrives (prevents one-shot UI prompts racing it). */
    private val _prefsLoaded = MutableStateFlow(false)
    val prefsLoaded: StateFlow<Boolean> = _prefsLoaded.asStateFlow()

    private val _dataState = MutableStateFlow(DataState())
    val dataState: StateFlow<DataState> = _dataState.asStateFlow()

    private val _selectedTab = MutableStateFlow(AppTab.SCHEDULE)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _selectedQueueName = MutableStateFlow(UserPrefs.DEFAULT_QUEUE)
    val selectedQueueName: StateFlow<String> = _selectedQueueName.asStateFlow()

    /** Authoritative queue identity — city and district queues share names ("2"). */
    private val _selectedQueueId = MutableStateFlow(0L)
    val selectedQueueId: StateFlow<Long> = _selectedQueueId.asStateFlow()

    /** True while the schedule follows the live Kyiv "today" (survives midnight). */
    private val _followToday = MutableStateFlow(true)

    private val _scheduleDate = MutableStateFlow<String?>(null)
    val scheduleDate: StateFlow<String?> = _scheduleDate.asStateFlow()

    private val _compareDate = MutableStateFlow<String?>(null)
    val compareDate: StateFlow<String?> = _compareDate.asStateFlow()

    private val _compareQueueNames = MutableStateFlow(UserPrefs.DEFAULT_COMPARE)
    val compareQueueNames: StateFlow<List<String>> = _compareQueueNames.asStateFlow()

    private val _compareState = MutableStateFlow(CompareUiState())
    val compareState: StateFlow<CompareUiState> = _compareState.asStateFlow()

    private val _addressState = MutableStateFlow(AddressState())
    val addressState: StateFlow<AddressState> = _addressState.asStateFlow()

    private val _subScreens = MutableStateFlow<List<AppSubScreen>>(emptyList())
    val subScreens: StateFlow<List<AppSubScreen>> = _subScreens.asStateFlow()

    private val _historyState = MutableStateFlow(HistoryUiState())
    val historyState: StateFlow<HistoryUiState> = _historyState.asStateFlow()

    private val _diagnostics = MutableStateFlow<List<RefreshAttempt>>(emptyList())
    val diagnostics: StateFlow<List<RefreshAttempt>> = _diagnostics.asStateFlow()

    private val _notificationHistory = MutableStateFlow<List<NotificationRecord>>(emptyList())
    val notificationHistory: StateFlow<List<NotificationRecord>> = _notificationHistory.asStateFlow()

    private val _calendarState = MutableStateFlow(CalendarSyncUiState())
    val calendarState: StateFlow<CalendarSyncUiState> = _calendarState.asStateFlow()

    private val _pendingBackup = MutableStateFlow<BackupPayload?>(null)
    val pendingBackup: StateFlow<BackupPayload?> = _pendingBackup.asStateFlow()

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    /** Serialises persistent preference writes so concurrent edits never lose updates. */
    private val prefsWriteMutex = Mutex()
    /** Monotonic generation incremented on every optimistic _prefs / queue selection write. */
    private val selectionVersion = AtomicLong(0L)
    /** Count of in-flight preference writes so stale DataStore echoes never roll back optimistic edits. */
    private val pendingPrefsWrites = AtomicInteger(0)

    private var refreshJob: Job? = null
    private var compareJob: Job? = null
    private var addressJob: Job? = null
    private var historyJob: Job? = null
    private var calendarJob: Job? = null
    private val initialStarted = AtomicBoolean(false)
    private var lastKnownKyivDate: String = KyivTime.today().toString()
    private var lastAttemptElapsedMs: Long = -1L
    private var pendingProfileFromIntent: String? = null

    /** Localisation bound to the language currently stored in preferences. */
    private fun strings(): AppStrings = AppStrings.forLanguage(app, _prefs.value.language)

    init {
        viewModelScope.launch {
            launch {
                var prefsInitialized = false
                try {
                    preferencesStore.flow.collect { p ->
                        val noPending = pendingPrefsWrites.get() == 0
                        if (noPending) {
                            _prefs.value = p
                        }
                        _prefsLoaded.value = true
                        // Selected queue and comparison selection are optimistically
                        // owned by this ViewModel; DataStore emissions after the first
                        // one are only synced when no writes are in flight so echoes
                        // never roll the UI back when the user taps quickly.
                        if (!prefsInitialized) {
                            prefsInitialized = true
                            val data = _dataState.value.data
                            if (noPending) {
                                val (resolvedName, resolvedId) = resolveSelectedQueue(p.selectedQueue, p.selectedQueueId, data)
                                _selectedQueueName.value = resolvedName
                                _selectedQueueId.value = resolvedId
                                _compareQueueNames.value = sanitizeCompareQueues(p.compareQueues, data)
                                if (data != null) {
                                    reconcileActiveProfileQueue(resolvedName, resolvedId, data)
                                    scheduleCompareRefresh()
                                }
                            }
                            val requested = pendingProfileFromIntent
                            pendingProfileFromIntent = null
                            if (requested != null && p.profiles.any { it.id == requested }) {
                                _subScreens.value = emptyList()
                                _selectedTab.value = AppTab.SCHEDULE
                                if (noPending && p.activeProfileId != requested) {
                                    selectProfile(requested)
                                }
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Unreadable preferences must never keep the splash on screen
                    // forever; fall back to defaults and let the user continue.
                    pendingProfileFromIntent = null
                    _prefsLoaded.value = true
                }
            }
            launch {
                reloadDiagnostics()
                reloadNotificationHistory()
                val initialCalendar = withContext(Dispatchers.IO) {
                    runCatching { CalendarSyncStore.loadState(app) }.getOrDefault(CalendarSyncUiState())
                }
                _calendarState.update { current ->
                    initialCalendar.copy(syncing = initialCalendar.syncing || current.syncing)
                }
            }
            if (initialStarted.compareAndSet(false, true)) {
                loadInitial()
            }
        }
    }

    // -----------------------------------------------------------------------
    // Loading / refresh
    // -----------------------------------------------------------------------

    private suspend fun loadInitial() {
        val cached = withContext(Dispatchers.IO) { repository.loadCache() }
        if (cached.ok && cached.data != null) {
            val data = cached.data
            applyData(
                data = data,
                transport = cached.transport.ifBlank { "cache" },
                fromCache = true,
                error = null,
            )
            // Cache-first: show the snapshot immediately and always revalidate in
            // the background on a cold start (a warm refresh costs one relay call).
            refreshInternal(manual = false, trigger = "app_start")
        } else {
            refreshInternal(manual = false, trigger = "app_start")
        }
    }

    fun refresh(manual: Boolean = true) {
        if (manual) {
            val state = _dataState.value
            if (state.refreshing) return
            // Cooldown applies only to successful updates. After an error the
            // "Retry" buttons must work immediately.
            if (state.data != null && state.error == null && lastAttemptElapsedMs >= 0L) {
                val elapsed = SystemClock.elapsedRealtime() - lastAttemptElapsedMs
                if (elapsed in 0L until MANUAL_COOLDOWN_MS) {
                    _messages.tryEmit(UiMessage(strings().msgDataAlreadyUpdated))
                    return
                }
            }
        }
        refreshInternal(manual, trigger = if (manual) "manual" else "auto")
    }

    private fun refreshInternal(manual: Boolean, trigger: String = if (manual) "manual" else "auto") {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            val previousData = _dataState.value.data
            _dataState.update {
                it.copy(
                    refreshing = true,
                    initialLoading = it.data == null && it.error == null,
                )
            }
            val startedAt = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) {
                RefreshGate.mutex.withLock { repository.refresh() }
            }
            val finishedAt = System.currentTimeMillis()
            val durationMs = (finishedAt - startedAt).coerceAtLeast(0L)
            val now = finishedAt
            val data = result.data
            val s = strings()
            if (result.ok && data != null) {
                val transport = result.transport.ifBlank { data.transport }
                val historyChanges: List<NewHistoryVersion> = withContext(Dispatchers.IO) {
                    runCatching { historyStore.recordSnapshot(data, now) }.getOrDefault(emptyList())
                }
                val updatedDiagnostics = withContext(Dispatchers.IO) {
                    try {
                        DiagnosticsStore.record(
                            app,
                            RefreshAttempt(
                                timestampMs = now,
                                trigger = trigger,
                                ok = true,
                                transport = transport,
                                fromCache = false,
                                errorCode = null,
                                errorRaw = null,
                                durationMs = durationMs,
                                fetchedAt = data.fetchedAt,
                                revisionAt = data.revisionAt,
                                warningsCount = data.warnings.size,
                                appVersion = appVersion,
                            ),
                        )
                    } catch (_: Throwable) {
                        // Diagnostics persistence must never break refresh.
                    }
                    runCatching { DiagnosticsStore.list(app) }.getOrNull()
                }
                if (updatedDiagnostics != null) {
                    _diagnostics.value = updatedDiagnostics
                }
                lastAttemptElapsedMs = SystemClock.elapsedRealtime()
                applyData(
                    data = data,
                    transport = transport,
                    fromCache = false,
                    error = null,
                    errorCode = null,
                    errorRaw = null,
                    lastAttemptAtMs = now,
                )
                if (manual) {
                    _messages.tryEmit(
                        UiMessage(s.msgDataUpdated(KyivTime.formatTimeShort(data.fetchedAt))),
                    )
                }
                // Foreground evaluation: schedule changes + due warnings for every
                // enabled address (status transitions stay background-only).
                withContext(Dispatchers.IO) {
                    try {
                        EnergyNotifications.onDataRefreshed(app, previousData, data, historyChanges, now)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Notification evaluation must never break refresh handling.
                    }
                }
                reloadNotificationHistory()
                if (historyChanges.isNotEmpty()) {
                    val calendarResult = withContext(Dispatchers.IO) {
                        try {
                            CalendarSyncManager.autoSyncIfNeeded(app, _prefs.value, data)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    if (calendarResult != null) {
                        val loadedCalendar = withContext(Dispatchers.IO) {
                            runCatching { CalendarSyncStore.loadState(app) }.getOrNull()
                        }
                        if (loadedCalendar != null) {
                            _calendarState.update { current ->
                                loadedCalendar.copy(syncing = loadedCalendar.syncing || current.syncing)
                            }
                        }
                    }
                }
                reloadHistoryIfNeeded()
            } else {
                val old = _dataState.value
                val effective = data ?: old.data
                val errorText = localizeRefreshError(s, result.errorCode, result.error)
                val updatedDiagnostics = withContext(Dispatchers.IO) {
                    try {
                        DiagnosticsStore.record(
                            app,
                            RefreshAttempt(
                                timestampMs = now,
                                trigger = trigger,
                                ok = false,
                                transport = result.transport.ifBlank { "none" },
                                fromCache = result.fromCache,
                                errorCode = result.errorCode,
                                errorRaw = result.error,
                                durationMs = durationMs,
                                fetchedAt = effective?.fetchedAt,
                                revisionAt = effective?.revisionAt,
                                warningsCount = 0,
                                appVersion = appVersion,
                            ),
                        )
                    } catch (_: Throwable) {
                        // Diagnostics persistence must never break refresh.
                    }
                    runCatching { DiagnosticsStore.list(app) }.getOrNull()
                }
                if (updatedDiagnostics != null) {
                    _diagnostics.value = updatedDiagnostics
                }
                if (effective != null && effective !== old.data) {
                    // Any data shown after a failed refresh is served from the
                    // local cache, regardless of how it was originally fetched.
                    applyData(
                        data = effective,
                        transport = "cache",
                        fromCache = true,
                        error = errorText,
                        errorCode = result.errorCode,
                        errorRaw = result.error,
                        lastAttemptAtMs = now,
                    )
                } else {
                    _dataState.update {
                        it.copy(
                            data = effective,
                            refreshing = false,
                            initialLoading = false,
                            lastAttemptAtMs = now,
                            error = errorText,
                            errorCode = result.errorCode,
                            errorRaw = result.error,
                            fromCache = if (effective != null) true else it.fromCache,
                            transport = if (effective != null) "cache" else it.transport,
                        )
                    }
                }
                if (manual && effective != null) {
                    _messages.tryEmit(
                        UiMessage(
                            text = strings().msgRefreshFailedShown(KyivTime.formatTimeShort(effective.fetchedAt)),
                            actionLabel = strings().actionRetry,
                            action = { refresh(manual = true) },
                        ),
                    )
                }
            }
        }
    }

    private fun localizeRefreshError(s: AppStrings, code: String?, raw: String?): String = when {
        !code.isNullOrBlank() -> s.tr(code)
        !raw.isNullOrBlank() -> raw
        else -> s.msgRefreshFailedGeneric
    }

    /** Called when the app returns to the foreground. */
    fun onAppResumed() {
        onClockTick()
        // Reconcile the background mode as well as alert planning: returning to
        // the app is the reliable moment to retry a foreground service whose
        // background start was blocked earlier (e.g. Android 12+ FGS limits).
        BackgroundWork.syncMode(app)
        reloadDiagnostics()
        reloadNotificationHistory()
        reloadHistoryIfNeeded()
        val state = _dataState.value
        if (refreshJob?.isActive == true || state.initialLoading) return
        if (state.data == null && state.error == null) return
        val now = System.currentTimeMillis()
        val lastSuccess = KyivTime.parseIsoMillis(state.data?.fetchedAt) ?: 0L
        val lastActivity = maxOf(lastSuccess, state.lastAttemptAtMs)
        val threshold = if (state.error != null) RETRY_AFTER_ERROR_MS else RESUME_REFRESH_MS
        val elapsed = now - lastActivity
        if (elapsed < 0L || elapsed >= threshold) {
            refreshInternal(manual = false, trigger = "resume")
        }
    }

    /**
     * Keeps "today" in sync with Kyiv midnight while the app stays open.
     * When the schedule was following today, the selected date moves to the new
     * Kyiv day; if that day is not in the loaded snapshot yet, the UI shows an
     * honest "not published / no data" state instead of yesterday's schedule.
     */
    fun onClockTick() {
        val today = KyivTime.today().toString()
        if (today == lastKnownKyivDate) return
        val previousToday = lastKnownKyivDate
        lastKnownKyivDate = today
        val data = _dataState.value.data
        if (_followToday.value) {
            _scheduleDate.value = today
        }
        val published = data?.days?.filter { it.hasSchedule }?.map { it.date } ?: emptyList()
        val compareDate = _compareDate.value
        if (compareDate == null || compareDate !in published) {
            if (data != null) {
                val next = preferredCompareDate(data)
                if (next != compareDate) {
                    _compareDate.value = next
                    scheduleCompareRefresh()
                }
            }
        } else if (data != null && compareDate == previousToday) {
            // Comparison was following the old "today": follow the new day if published.
            val next = preferredCompareDate(data)
            if (next != null && next != compareDate) {
                _compareDate.value = next
                scheduleCompareRefresh()
            }
        }
    }

    /** Called by a periodic ticker while the UI is visible. */
    fun autoRefreshTick() {
        val state = _dataState.value
        if (refreshJob?.isActive == true || state.data == null) return
        val now = System.currentTimeMillis()
        val lastSuccess = KyivTime.parseIsoMillis(state.data.fetchedAt) ?: 0L
        val lastActivity = maxOf(lastSuccess, state.lastAttemptAtMs)
        val elapsed = now - lastActivity
        if (elapsed < 0L || elapsed >= PERIODIC_REFRESH_MS) {
            refreshInternal(manual = false, trigger = "auto")
        }
    }

    private fun applyData(
        data: AppData,
        transport: String,
        fromCache: Boolean,
        error: String?,
        errorCode: String? = null,
        errorRaw: String? = null,
        lastAttemptAtMs: Long? = null,
    ) {
        val dates = data.days.map { it.date }
        val hadDataBefore = _dataState.value.data != null
        val liveToday = KyivTime.today().toString()
        lastKnownKyivDate = liveToday

        if (_followToday.value) {
            // Follow the live Kyiv date even if it is not in the snapshot yet:
            // ScheduleScreen then shows an honest "no data for today" state.
            _scheduleDate.value = liveToday
        } else {
            val current = _scheduleDate.value
            if (current == null || current !in dates) {
                _followToday.value = true
                _scheduleDate.value = if (liveToday in dates) liveToday else preferredDate(data) ?: liveToday
                if (hadDataBefore) {
                    _messages.tryEmit(UiMessage(strings().msgDateUnavailable))
                }
            }
        }

        val compareDates = data.days.filter { it.hasSchedule }.map { it.date }
        val currentCompareDate = _compareDate.value
        if (currentCompareDate == null || currentCompareDate !in compareDates) {
            _compareDate.value = preferredCompareDate(data)
        }

        val (resolvedName, resolvedId) = resolveSelectedQueue(_selectedQueueName.value, _selectedQueueId.value, data)
        _selectedQueueName.value = resolvedName
        _selectedQueueId.value = resolvedId
        val sanitizedCompare = sanitizeCompareQueues(_compareQueueNames.value, data)
        if (sanitizedCompare != _compareQueueNames.value) {
            _compareQueueNames.value = sanitizedCompare
        }
        reconcileActiveProfileQueue(resolvedName, resolvedId, data)

        _dataState.update {
            it.copy(
                data = data,
                transport = transport,
                fromCache = fromCache,
                error = error,
                errorCode = errorCode,
                errorRaw = errorRaw,
                initialLoading = false,
                refreshing = false,
                lastAttemptAtMs = lastAttemptAtMs ?: it.lastAttemptAtMs,
            )
        }
        WidgetUpdater.updateAll(app)
        BackgroundWork.scheduleNextTransitionCheck(app)
        BackgroundWork.scheduleNextAlert(app)
        scheduleCompareRefresh()
    }

    private fun preferredDate(data: AppData): String? {
        val dates = data.days.map { it.date }
        if (dates.isEmpty()) return null
        val today = KyivTime.today().toString()
        return when {
            today in dates -> today
            data.todayKyiv in dates -> data.todayKyiv
            else -> dates.first()
        }
    }

    private fun preferredCompareDate(data: AppData): String? {
        val published = data.days.filter { it.hasSchedule }.map { it.date }
        if (published.isEmpty()) return null
        val today = KyivTime.today().toString()
        return when {
            today in published -> today
            data.todayKyiv in published -> data.todayKyiv
            else -> published.first()
        }
    }

    /**
     * Resolves the selected GPV sub-queue strictly by id first, then by name.
     * City/district queues share names and have no hourly schedule, so they are
     * never accepted as the schedule selection; the default is always 6.2.
     */
    private fun resolveSelectedQueue(name: String, id: Long, data: AppData?): Pair<String, Long> {
        if (data == null) return name.ifBlank { UserPrefs.DEFAULT_QUEUE } to id
        val sub = data.subQueues()
        val byId = if (id > 0) sub.firstOrNull { it.id == id } else null
        val byName = sub.firstOrNull { it.name == name }
        val chosen = byId ?: byName
            ?: sub.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE }
            ?: sub.firstOrNull()
        return (chosen?.name ?: UserPrefs.DEFAULT_QUEUE) to (chosen?.id ?: 0L)
    }

    private fun sanitizeCompareQueues(names: List<String>, data: AppData?): List<String> {
        if (data == null) {
            val distinct = names.distinct().take(4)
            return if (distinct.size >= 2) distinct else UserPrefs.DEFAULT_COMPARE
        }
        val available = data.subQueues().map { it.name }
        val filtered = names.filter { it in available }.distinct().take(4).toMutableList()
        if (filtered.size < 2) {
            for (candidate in UserPrefs.DEFAULT_COMPARE + available) {
                if (filtered.size >= 2) break
                if (candidate in available && candidate !in filtered) filtered.add(candidate)
            }
        }
        return filtered
    }

    /**
     * Reconciles the active profile's stored queue with the queue resolved for
     * the current data snapshot. The UI state is updated optimistically; the
     * persisted update is derived from the latest DataStore state under
     * [prefsWriteMutex] so it cannot clobber a concurrent edit.
     */
    private fun reconcileActiveProfileQueue(resolvedName: String, resolvedId: Long, data: AppData) {
        if (!_prefsLoaded.value) return
        val active = _prefs.value.activeProfile()
        if (active.queueName == resolvedName && active.queueId == resolvedId) return
        selectionVersion.incrementAndGet()
        _prefs.update { prefs ->
            val currentActive = prefs.activeProfile()
            prefs.copy(
                profiles = prefs.profiles.map {
                    if (it.id == currentActive.id) {
                        it.copy(queueName = resolvedName, queueId = resolvedId)
                    } else {
                        it
                    }
                },
                selectedQueue = resolvedName,
                selectedQueueId = resolvedId,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    // Resolve against the snapshot this reconciliation was computed
                    // for; _dataState is updated only after this call returns, so
                    // reading it here would see the previous snapshot.
                    val latestData = data
                    // Re-derive from the latest persisted selection: a resolution
                    // captured before preferences loaded must not overwrite it.
                    val (latestName, latestId) = resolveSelectedQueue(latest.selectedQueue, latest.selectedQueueId, latestData)
                    val latestActive = latest.activeProfile()
                    if (latestActive.queueName == latestName && latestActive.queueId == latestId &&
                        latest.selectedQueue == latestName && latest.selectedQueueId == latestId
                    ) {
                        return@withLock
                    }
                    val updated = latest.profiles.map {
                        if (it.id == latestActive.id) it.copy(queueName = latestName, queueId = latestId) else it
                    }
                    preferencesStore.persistProfiles(updated, latestActive.id, latestName, latestId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    // -----------------------------------------------------------------------
    // Schedule / comparison selection
    // -----------------------------------------------------------------------

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        _subScreens.value = emptyList()
        if (tab == AppTab.HISTORY) reloadHistory()
    }

    fun openSubScreen(screen: AppSubScreen) {
        if (_subScreens.value.lastOrNull() == screen) return
        _subScreens.update { stack ->
            if (stack.lastOrNull() == screen) stack else stack.filterNot { it == screen } + screen
        }
        when (screen) {
            AppSubScreen.ADDRESS_SEARCH -> ensureAddressLoaded()
            AppSubScreen.NOTIFICATION_HISTORY -> reloadNotificationHistory()
            AppSubScreen.DIAGNOSTICS -> {
                reloadDiagnostics()
                reloadNotificationHistory()
            }
            else -> Unit
        }
    }

    fun closeSubScreen() {
        _subScreens.update { it.dropLast(1) }
    }

    /** Handles system back: pops sub-screens first, then returns to the Schedule tab. */
    fun handleBack(): Boolean {
        if (_subScreens.value.isNotEmpty()) {
            closeSubScreen()
            return true
        }
        if (_selectedTab.value != AppTab.SCHEDULE) {
            selectTab(AppTab.SCHEDULE)
            return true
        }
        return false
    }

    /** Selects a GPV sub-queue by its unique id and assigns it to the active profile. */
    fun selectQueueById(id: Long) {
        val data = _dataState.value.data ?: return
        val queue = data.queues.firstOrNull { it.id == id } ?: return
        if (queue.type != "sub") {
            postMessage(strings().msgGavNoSchedule)
            return
        }
        selectionVersion.incrementAndGet()
        _selectedQueueName.value = queue.name
        _selectedQueueId.value = queue.id
        _prefs.update { prefs ->
            val active = prefs.activeProfile()
            prefs.copy(
                profiles = prefs.profiles.map { profile ->
                    if (profile.id == active.id) profile.copy(queueName = queue.name, queueId = queue.id) else profile
                },
                selectedQueue = queue.name,
                selectedQueueId = queue.id,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    val active = latest.activeProfile()
                    val updatedProfiles = latest.profiles.map { profile ->
                        if (profile.id == active.id) profile.copy(queueName = queue.name, queueId = queue.id) else profile
                    }
                    preferencesStore.persistProfiles(updatedProfiles, active.id, queue.name, queue.id)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
            BackgroundWork.syncMode(app)
            reloadHistoryIfNeeded()
        }
    }

    fun selectQueue(name: String) {
        val data = _dataState.value.data ?: return
        val queue = data.subQueues().firstOrNull { it.name == name } ?: return
        selectQueueById(queue.id)
    }

    fun selectScheduleDate(date: String) {
        val data = _dataState.value.data
        // The user may pick the synthetic "today" chip even when today's schedule
        // is missing from a stale cache; other dates must exist in the snapshot.
        val liveToday = KyivTime.today().toString()
        if (date != liveToday && (data == null || data.days.none { it.date == date })) return
        _followToday.value = date == liveToday
        _scheduleDate.value = date
    }

    fun selectCompareDate(date: String) {
        val data = _dataState.value.data ?: return
        if (data.days.none { it.date == date && it.hasSchedule }) return
        _compareDate.value = date
        scheduleCompareRefresh()
    }

    fun retryCompare() {
        scheduleCompareRefresh()
    }

    /** Applies an ordered selection from the comparison picker (2–4 sub-queues). */
    fun setCompareQueues(names: List<String>) {
        val data = _dataState.value.data
        val available = data?.subQueues()?.map { it.name } ?: names
        val cleaned = names.filter { it in available }.distinct().take(4)
        if (cleaned.size < 2) {
            postMessage(strings().msgCompareMinTwo)
            return
        }
        if (cleaned == _compareQueueNames.value) return
        _compareQueueNames.value = cleaned
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(compareQueues = cleaned) }
        scheduleCompareRefresh()
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setCompareQueues(cleaned) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    fun toggleCompareQueue(name: String) {
        val current = _compareQueueNames.value
        val updated = if (name in current) {
            if (current.size <= 2) {
                postMessage(strings().msgCompareMinTwo)
                return
            }
            current - name
        } else {
            if (current.size >= 4) {
                postMessage(strings().msgCompareMaxFour)
                return
            }
            current + name
        }
        // Preserve the user's selection order: removing/adding a chip must not
        // reorder the remaining queues (A/B orientation in pairs stays stable).
        val data = _dataState.value.data
        val available = data?.subQueues()?.map { it.name }
        val ordered = if (available != null) updated.filter { it in available }.distinct() else updated
        if (ordered.size < 2) return
        _compareQueueNames.value = ordered
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(compareQueues = ordered) }
        scheduleCompareRefresh()
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setCompareQueues(ordered) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    private fun scheduleCompareRefresh() {
        compareJob?.cancel()
        val data = _dataState.value.data
        val names = _compareQueueNames.value
        // Restrict name lookup to GPV sub-queues: city/district queues reuse names "1".."3".
        val ids = names.mapNotNull { name -> data?.subQueues()?.firstOrNull { it.name == name }?.id }
        if (data == null) {
            _compareState.value = CompareUiState(loading = false, result = null, error = null)
            return
        }
        if (ids.size < 2) {
            _compareState.value = CompareUiState(
                loading = false,
                result = null,
                error = strings().errorCompareMinTwo,
                errorKind = "min_two",
            )
            return
        }
        val publishedDates = data.days.filter { it.hasSchedule }.map { it.date }
        if (publishedDates.isEmpty()) {
            _compareState.value = CompareUiState(
                loading = false,
                result = null,
                error = strings().errorCompareNoPublished,
                errorKind = "no_published",
            )
            return
        }
        val resolvedDate = _compareDate.value?.takeIf { it in publishedDates }
            ?: preferredCompareDate(data)
            ?: publishedDates.first()
        if (_compareDate.value != resolvedDate) {
            _compareDate.value = resolvedDate
        }
        val requestedDate = resolvedDate
        val previous = _compareState.value
        val keepPrevious = previous.result?.queues?.map { it.id } == ids &&
            (requestedDate.isEmpty() || previous.result.date == requestedDate)
        _compareState.value = CompareUiState(
            loading = true,
            result = if (keepPrevious) previous.result else null,
            error = null,
        )
        compareJob = viewModelScope.launch {
            delay(40)
            val now = System.currentTimeMillis()
            val result = withContext(Dispatchers.IO) {
                repository.compare(ids, requestedDate, now)
            }
            ensureActive()
            if (result.ok && result.result != null) {
                _compareState.value = CompareUiState(
                    loading = false,
                    result = result.result,
                    error = null,
                )
            } else {
                _compareState.value = CompareUiState(
                    loading = false,
                    result = null,
                    error = strings().errorCompareFailed,
                    errorKind = "failed",
                )
            }
        }
    }

    private fun compareErrorText(s: AppStrings, kind: String?): String? = when (kind) {
        "min_two" -> s.errorCompareMinTwo
        "no_published" -> s.errorCompareNoPublished
        "failed" -> s.errorCompareFailed
        else -> null
    }

    // -----------------------------------------------------------------------
    // Address directory
    // -----------------------------------------------------------------------

    fun ensureAddressLoaded() {
        val state = _addressState.value
        if (!state.filiiLoaded && !state.filiiLoading) {
            loadFilii()
        }
    }

    private fun loadFilii() {
        addressJob?.cancel()
        _addressState.update { it.copy(filiiLoading = true, error = null, errorCode = null, failedStep = null) }
        addressJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.addrOptions("filii", 0L) }
            ensureActive()
            val s = strings()
            if (result.ok) {
                _addressState.update {
                    it.copy(
                        filii = result.items,
                        filiiLoading = false,
                        filiiLoaded = true,
                        warning = result.warning,
                        error = null,
                        errorCode = null,
                        failedStep = null,
                    )
                }
            } else {
                _addressState.update {
                    it.copy(
                        filiiLoading = false,
                        filiiLoaded = false,
                        error = localizeAddressError(s, result.errorCode, s.errorLoadAddressFilii),
                        errorCode = result.errorCode,
                        failedStep = "filii",
                    )
                }
            }
        }
    }

    private fun localizeAddressError(s: AppStrings, code: String?, fallback: String): String =
        if (!code.isNullOrBlank()) s.addressError(code) else fallback

    fun selectFilii(item: AddrItem?) {
        if (item == null) {
            resetAddress()
            return
        }
        addressJob?.cancel()
        _addressState.update {
            it.copy(
                selectedFilii = item,
                selectedNs = null,
                ns = emptyList(),
                nsLoading = true,
                selectedStreet = null,
                streets = emptyList(),
                streetsLoading = false,
                selectedDom = null,
                doms = emptyList(),
                domsLoading = false,
                resolving = false,
                result = null,
                warning = null,
                error = null,
                errorCode = null,
                failedStep = null,
            )
        }
        addressJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.addrOptions("ns", item.id) }
            ensureActive()
            val s = strings()
            _addressState.update { state ->
                if (state.selectedFilii?.id != item.id) return@update state
                if (result.ok) {
                    state.copy(
                        ns = result.items,
                        nsLoading = false,
                        warning = result.warning,
                        error = null,
                        errorCode = null,
                        failedStep = null,
                    )
                } else {
                    state.copy(
                        nsLoading = false,
                        error = localizeAddressError(s, result.errorCode, s.errorLoadAddressNs),
                        errorCode = result.errorCode,
                        failedStep = "ns",
                    )
                }
            }
        }
    }

    fun selectNs(item: AddrItem?) {
        if (item == null) {
            _addressState.update {
                it.copy(
                    selectedNs = null, streets = emptyList(), selectedStreet = null,
                    doms = emptyList(), selectedDom = null, result = null, error = null, errorCode = null,
                    failedStep = null,
                )
            }
            return
        }
        addressJob?.cancel()
        _addressState.update {
            it.copy(
                selectedNs = item,
                streets = emptyList(),
                streetsLoading = true,
                selectedStreet = null,
                doms = emptyList(),
                domsLoading = false,
                selectedDom = null,
                resolving = false,
                result = null,
                warning = null,
                error = null,
                errorCode = null,
                failedStep = null,
            )
        }
        addressJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.addrOptions("street", item.id) }
            ensureActive()
            val s = strings()
            _addressState.update { state ->
                if (state.selectedNs?.id != item.id) return@update state
                if (result.ok) {
                    state.copy(
                        streets = result.items,
                        streetsLoading = false,
                        warning = result.warning,
                        error = null,
                        errorCode = null,
                        failedStep = null,
                    )
                } else {
                    state.copy(
                        streetsLoading = false,
                        error = localizeAddressError(s, result.errorCode, s.errorLoadAddressStreets),
                        errorCode = result.errorCode,
                        failedStep = "street",
                    )
                }
            }
        }
    }

    fun selectStreet(item: AddrItem?) {
        if (item == null) {
            _addressState.update {
                it.copy(
                    selectedStreet = null, doms = emptyList(), selectedDom = null,
                    result = null, error = null, errorCode = null, failedStep = null,
                )
            }
            return
        }
        addressJob?.cancel()
        _addressState.update {
            it.copy(
                selectedStreet = item,
                doms = emptyList(),
                domsLoading = true,
                selectedDom = null,
                resolving = false,
                result = null,
                warning = null,
                error = null,
                errorCode = null,
                failedStep = null,
            )
        }
        addressJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.addrOptions("dom", item.id) }
            ensureActive()
            val s = strings()
            _addressState.update { state ->
                if (state.selectedStreet?.id != item.id) return@update state
                if (result.ok) {
                    state.copy(
                        doms = result.items,
                        domsLoading = false,
                        warning = result.warning,
                        error = null,
                        errorCode = null,
                        failedStep = null,
                    )
                } else {
                    state.copy(
                        domsLoading = false,
                        error = localizeAddressError(s, result.errorCode, s.errorLoadAddressDoms),
                        errorCode = result.errorCode,
                        failedStep = "dom",
                    )
                }
            }
        }
    }

    fun selectDom(item: AddrItem?) {
        if (item == null) {
            _addressState.update {
                it.copy(selectedDom = null, resolving = false, result = null, error = null, errorCode = null, failedStep = null)
            }
            return
        }
        addressJob?.cancel()
        _addressState.update {
            it.copy(
                selectedDom = item,
                resolving = true,
                result = null,
                warning = null,
                error = null,
                errorCode = null,
                failedStep = null,
            )
        }
        addressJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { repository.addrResolve(item.id) }
            ensureActive()
            val state = _addressState.value
            if (state.selectedDom?.id != item.id) return@launch
            val s = strings()
            if (result.ok) {
                _addressState.update {
                    it.copy(
                        resolving = false,
                        result = result.items,
                        warning = result.warning,
                        error = null,
                        errorCode = null,
                        failedStep = null,
                    )
                }
                val label = state.addressLabel
                // Only GPV sub-queues have an hourly schedule, so only they are
                // stored as recent shortcuts (city/district queues share names).
                val subQueues = result.items.filter { it.queueType == "sub" }
                if (label.isNotBlank() && subQueues.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    pendingPrefsWrites.incrementAndGet()
                    var wroteRecents = false
                    try {
                        prefsWriteMutex.withLock {
                            subQueues.forEach { q ->
                                preferencesStore.addRecentAddress(
                                    RecentAddress(
                                        label = label,
                                        queueName = q.queueName,
                                        queueId = q.queueId,
                                        savedAt = now,
                                    ),
                                )
                            }
                        }
                        wroteRecents = true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Recent shortcuts are best effort; the resolved address stays visible.
                    } finally {
                        pendingPrefsWrites.decrementAndGet()
                    }
                    if (wroteRecents && pendingPrefsWrites.get() == 0) {
                        // The DataStore echo was deliberately ignored while the write
                        // was in flight; refresh the optimistic prefs once it settles so
                        // the "Recent addresses" block updates without an app restart.
                        try {
                            val latest = preferencesStore.flow.first()
                            if (pendingPrefsWrites.get() == 0) {
                                _prefs.update { it.copy(recentAddresses = latest.recentAddresses) }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Keep the previous recent list on a transient read error.
                        }
                    }
                }
            } else {
                _addressState.update {
                    it.copy(
                        resolving = false,
                        result = null,
                        error = localizeAddressError(s, result.errorCode, s.errorResolveAddress),
                        errorCode = result.errorCode,
                        failedStep = "resolve",
                    )
                }
            }
        }
    }

    fun retryAddress() {
        val state = _addressState.value
        when (state.failedStep) {
            "filii" -> loadFilii()
            "ns" -> state.selectedFilii?.let { selectFilii(it) } ?: loadFilii()
            "street" -> state.selectedNs?.let { selectNs(it) }
            "dom" -> state.selectedStreet?.let { selectStreet(it) }
            "resolve" -> state.selectedDom?.let { selectDom(it) }
            else -> loadFilii()
        }
    }

    fun resetAddress() {
        addressJob?.cancel()
        _addressState.update {
            it.copy(
                selectedFilii = null,
                ns = emptyList(),
                nsLoading = false,
                selectedNs = null,
                streets = emptyList(),
                streetsLoading = false,
                selectedStreet = null,
                doms = emptyList(),
                domsLoading = false,
                selectedDom = null,
                resolving = false,
                result = null,
                warning = null,
                error = null,
                errorCode = null,
                failedStep = null,
            )
        }
    }

    /**
     * Opens the schedule for a sub-queue resolved by address. Uses the numeric
     * queue id (names "1".."3" collide between city and district queues).
     */
    fun openQueueFromAddress(queueId: Long, queueName: String) {
        val data = _dataState.value.data
        val queue = data?.queues?.firstOrNull { it.id == queueId }
        if (queue == null) {
            postMessage(strings().msgQueueMissing(queueName))
            return
        }
        if (queue.type != "sub") {
            postMessage(strings().msgGavNoSchedule)
            return
        }
        selectionVersion.incrementAndGet()
        _selectedQueueName.value = queue.name
        _selectedQueueId.value = queue.id
        _selectedTab.value = AppTab.SCHEDULE
        _subScreens.value = emptyList()
        _followToday.value = true
        _scheduleDate.value = KyivTime.today().toString()
        _prefs.update { prefs ->
            val active = prefs.activeProfile()
            prefs.copy(
                profiles = prefs.profiles.map { profile ->
                    if (profile.id == active.id) profile.copy(queueName = queue.name, queueId = queue.id) else profile
                },
                selectedQueue = queue.name,
                selectedQueueId = queue.id,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    val active = latest.activeProfile()
                    val updatedProfiles = latest.profiles.map { profile ->
                        if (profile.id == active.id) profile.copy(queueName = queue.name, queueId = queue.id) else profile
                    }
                    preferencesStore.persistProfiles(updatedProfiles, active.id, queue.name, queue.id)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
            BackgroundWork.syncMode(app)
            reloadHistoryIfNeeded()
        }
    }

    fun clearRecentAddresses() {
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(recentAddresses = emptyList()) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.clearRecentAddresses() }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    /** Entry point for notification taps; switches to the requested profile and opens the schedule. */
    fun openProfileFromNotification(profileId: String?) {
        if (profileId.isNullOrBlank()) return
        if (!_prefsLoaded.value) {
            pendingProfileFromIntent = profileId
            return
        }
        _subScreens.value = emptyList()
        _selectedTab.value = AppTab.SCHEDULE
        if (_prefs.value.profiles.none { it.id == profileId }) return
        selectProfile(profileId)
    }

    // -----------------------------------------------------------------------
    // Preferences
    // -----------------------------------------------------------------------

    fun setThemeMode(mode: String) {
        if (mode !in setOf("system", "light", "dark")) return
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(themeMode = mode) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setThemeMode(mode) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    fun setDynamicColor(enabled: Boolean) {
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(dynamicColor = enabled) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setDynamicColor(enabled) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    fun setLanguage(language: String) {
        val normalized = AppLanguage.normalize(language)
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(language = normalized) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock {
                    preferencesStore.setLanguage(normalized)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (_prefs.value.language != normalized) return@launch
            val s = AppStrings.forLanguage(app, normalized)
            relocalizeStoredText(s)
            withContext(Dispatchers.IO) {
                val latestLanguage = try {
                    preferencesStore.flow.first().language
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    _prefs.value.language
                }
                EnergyNotifications.createChannels(app, AppStrings.forLanguage(app, latestLanguage))
            }
            if (_prefs.value.language != normalized) return@launch
            WidgetUpdater.updateAll(app)
        }
    }

    /**
     * Re-resolves error/warning text that is already stored in UI state after a
     * language switch, so banners never mix languages. Warnings keep their raw
     * diagnostic text and are localized by the screen; here only view-model
     * owned error strings need refreshing.
     */
    private fun relocalizeStoredText(s: AppStrings) {
        _dataState.update { st ->
            if (st.error == null) st
            else st.copy(error = localizeRefreshError(s, st.errorCode, st.errorRaw))
        }
        _compareState.update { st ->
            if (st.errorKind == null) st
            else st.copy(error = compareErrorText(s, st.errorKind))
        }
        _addressState.update { st ->
            if (st.error == null) st
            else st.copy(
                error = localizeAddressError(s, st.errorCode, addressFallbackError(s, st.failedStep)),
            )
        }
    }

    private fun addressFallbackError(s: AppStrings, step: String?): String = when (step) {
        "filii" -> s.errorLoadAddressFilii
        "ns" -> s.errorLoadAddressNs
        "street" -> s.errorLoadAddressStreets
        "dom" -> s.errorLoadAddressDoms
        "resolve" -> s.errorResolveAddress
        else -> s.addressErrorInternal
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(notificationsEnabled = enabled) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setNotificationsEnabled(enabled) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            BackgroundWork.syncMode(app)
        }
    }

    fun markNotificationPromptShown() {
        selectionVersion.incrementAndGet()
        _prefs.update { it.copy(notificationPromptShown = true) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setNotificationPromptShown(true) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
        }
    }

    fun sendTestNotification() {
        viewModelScope.launch {
            val activeId = _prefs.value.activeProfileId
            val posted = EnergyNotifications.postTestNotification(app, activeId)
            reloadNotificationHistory()
            val s = strings()
            postMessage(if (posted) s.notificationsTestSent else s.notificationsTestDisabled)
        }
    }

    fun postMessage(message: String) {
        _messages.tryEmit(UiMessage(message))
    }

    // -----------------------------------------------------------------------
    // Address profiles
    // -----------------------------------------------------------------------

    /** Activates [profileId]: updates the selected queue, widgets, alerts and history. */
    fun selectProfile(profileId: String) {
        val current = _prefs.value
        val profile = current.profiles.firstOrNull { it.id == profileId } ?: return
        val data = _dataState.value.data
        val (resolvedName, resolvedId) = resolveSelectedQueue(profile.queueName, profile.queueId, data)
        if (current.activeProfileId == profile.id &&
            profile.queueName == resolvedName &&
            profile.queueId == resolvedId &&
            _selectedQueueId.value == resolvedId &&
            _selectedQueueName.value == resolvedName
        ) {
            return
        }
        val queueChanged = _selectedQueueId.value != resolvedId || _selectedQueueName.value != resolvedName
        val version = selectionVersion.incrementAndGet()
        _selectedQueueName.value = resolvedName
        _selectedQueueId.value = resolvedId
        if (queueChanged) {
            _followToday.value = true
            _scheduleDate.value = KyivTime.today().toString()
        }
        _prefs.update { prefs ->
            prefs.copy(
                profiles = prefs.profiles.map {
                    if (it.id == profile.id) it.copy(queueName = resolvedName, queueId = resolvedId) else it
                },
                activeProfileId = profile.id,
                selectedQueue = resolvedName,
                selectedQueueId = resolvedId,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val persistedSelection: Pair<String, Long>? = try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    val latestData = _dataState.value.data
                    val latestProfile = latest.profiles.firstOrNull { it.id == profile.id }
                    if (latestProfile == null) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                            val (name, id) = resolveSelectedQueue(latest.selectedQueue, latest.selectedQueueId, latestData)
                            _selectedQueueName.value = name
                            _selectedQueueId.value = id
                        }
                        return@withLock null
                    }
                    val (name, id) = resolveSelectedQueue(latestProfile.queueName, latestProfile.queueId, latestData)
                    val updated = latest.profiles.map {
                        if (it.id == profile.id) it.copy(queueName = name, queueId = id) else it
                    }
                    preferencesStore.persistProfiles(updated, profile.id, name, id)
                    name to id
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (persistedSelection == null) return@launch
            val (persistedName, persistedId) = persistedSelection
            if (selectionVersion.get() == version &&
                (_selectedQueueName.value != persistedName || _selectedQueueId.value != persistedId)
            ) {
                _selectedQueueName.value = persistedName
                _selectedQueueId.value = persistedId
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
            BackgroundWork.syncMode(app)
            reloadHistoryIfNeeded()
        }
    }

    /** Adds a new profile or updates an existing one. */
    fun saveProfile(profile: AddressProfile, makeActive: Boolean = false) {
        val current = _prefs.value
        val data = _dataState.value.data
        val sanitized = profile.sanitized()
        val resolved = resolveProfileQueue(sanitized, data)
        val prepared = sanitized.copy(
            queueName = resolved.first,
            queueId = resolved.second,
            createdAt = if (sanitized.createdAt > 0L) sanitized.createdAt else System.currentTimeMillis(),
        )
        val exists = current.profiles.any { it.id == prepared.id }
        if (!exists && current.profiles.size >= AddressProfile.MAX_PROFILES) {
            postMessage(strings().raw(R.string.core_msg_profile_limit, AddressProfile.MAX_PROFILES))
            return
        }
        val updated = if (exists) {
            current.profiles.map { if (it.id == prepared.id) prepared else it }
        } else {
            current.profiles + prepared
        }
        val activeId = if (makeActive) prepared.id else current.activeProfileId
            .takeIf { id -> updated.any { it.id == id } } ?: updated.first().id
        val active = updated.first { it.id == activeId }
        val activeChanged = activeId != current.activeProfileId
        val (activeName, activeQueueId) = if (activeChanged || active.id == prepared.id) {
            resolveSelectedQueue(active.queueName, active.queueId, data)
        } else {
            _selectedQueueName.value to _selectedQueueId.value
        }
        val queueChanged = activeQueueId != _selectedQueueId.value || activeName != _selectedQueueName.value
        val version = selectionVersion.incrementAndGet()
        if (activeChanged || active.id == prepared.id) {
            _selectedQueueName.value = activeName
            _selectedQueueId.value = activeQueueId
        }
        if (activeChanged || queueChanged) {
            _followToday.value = true
            _scheduleDate.value = KyivTime.today().toString()
        }
        _prefs.update {
            it.copy(
                profiles = updated,
                activeProfileId = activeId,
                selectedQueue = activeName,
                selectedQueueId = activeQueueId,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val persisted = try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    val latestData = _dataState.value.data
                    val latestExists = latest.profiles.any { it.id == prepared.id }
                    if (!latestExists && latest.profiles.size >= AddressProfile.MAX_PROFILES) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                            val (name, id) = resolveSelectedQueue(latest.selectedQueue, latest.selectedQueueId, latestData)
                            _selectedQueueName.value = name
                            _selectedQueueId.value = id
                        }
                        return@withLock false
                    }
                    val latestResolved = resolveProfileQueue(sanitized, latestData)
                    val latestPrepared = prepared.copy(
                        queueName = latestResolved.first,
                        queueId = latestResolved.second,
                    )
                    val latestUpdated = if (latestExists) {
                        latest.profiles.map { if (it.id == latestPrepared.id) latestPrepared else it }
                    } else {
                        latest.profiles + latestPrepared
                    }
                    val latestActiveId = if (makeActive) latestPrepared.id else latest.activeProfileId
                        .takeIf { id -> latestUpdated.any { it.id == id } } ?: latestUpdated.first().id
                    val latestActive = latestUpdated.first { it.id == latestActiveId }
                    val latestActiveChanged = latestActiveId != latest.activeProfileId
                    val (latestName, latestQueueId) = if (latestActiveChanged || latestActive.id == latestPrepared.id) {
                        resolveSelectedQueue(latestActive.queueName, latestActive.queueId, latestData)
                    } else {
                        latest.selectedQueue to latest.selectedQueueId
                    }
                    preferencesStore.persistProfiles(latestUpdated, latestActiveId, latestName, latestQueueId)
                    true
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (!persisted) {
                postMessage(strings().raw(R.string.core_msg_profile_limit, AddressProfile.MAX_PROFILES))
                return@launch
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
            BackgroundWork.syncMode(app)
            reloadHistoryIfNeeded()
            postMessage(strings().raw(R.string.core_msg_profile_saved))
        }
    }

    /** Deletes a profile; the last remaining profile cannot be removed. */
    fun deleteProfile(profileId: String) {
        val current = _prefs.value
        if (current.profiles.size <= 1) {
            postMessage(strings().raw(R.string.core_msg_last_profile))
            return
        }
        val remaining = current.profiles.filterNot { it.id == profileId }
        if (remaining.size == current.profiles.size) return
        val data = _dataState.value.data
        val activeChanged = current.activeProfileId == profileId
        val activeId = if (activeChanged) remaining.first().id else current.activeProfileId
            .takeIf { id -> remaining.any { it.id == id } } ?: remaining.first().id
        val active = remaining.first { it.id == activeId }
        val (activeName, activeQueueId) = if (activeChanged) {
            resolveSelectedQueue(active.queueName, active.queueId, data)
        } else {
            _selectedQueueName.value to _selectedQueueId.value
        }
        val version = selectionVersion.incrementAndGet()
        if (activeChanged) {
            _selectedQueueName.value = activeName
            _selectedQueueId.value = activeQueueId
            _followToday.value = true
            _scheduleDate.value = KyivTime.today().toString()
        }
        _prefs.update {
            it.copy(
                profiles = remaining,
                activeProfileId = activeId,
                selectedQueue = activeName,
                selectedQueueId = activeQueueId,
            )
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val outcome = try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    val latestData = _dataState.value.data
                    if (latest.profiles.size <= 1) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                            val (name, id) = resolveSelectedQueue(latest.selectedQueue, latest.selectedQueueId, latestData)
                            _selectedQueueName.value = name
                            _selectedQueueId.value = id
                        }
                        return@withLock DeleteProfileOutcome.LAST_PROFILE
                    }
                    val latestRemaining = latest.profiles.filterNot { it.id == profileId }
                    if (latestRemaining.size == latest.profiles.size) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                            val (name, id) = resolveSelectedQueue(latest.selectedQueue, latest.selectedQueueId, latestData)
                            _selectedQueueName.value = name
                            _selectedQueueId.value = id
                        }
                        return@withLock DeleteProfileOutcome.NOT_FOUND
                    }
                    val latestActiveChanged = latest.activeProfileId == profileId
                    val latestActiveId = if (latestActiveChanged) latestRemaining.first().id else latest.activeProfileId
                        .takeIf { id -> latestRemaining.any { it.id == id } } ?: latestRemaining.first().id
                    val latestActive = latestRemaining.first { it.id == latestActiveId }
                    val (latestName, latestQueueId) = if (latestActiveChanged) {
                        resolveSelectedQueue(latestActive.queueName, latestActive.queueId, latestData)
                    } else {
                        latest.selectedQueue to latest.selectedQueueId
                    }
                    preferencesStore.persistProfiles(latestRemaining, latestActiveId, latestName, latestQueueId)
                    DeleteProfileOutcome.DELETED
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            when (outcome) {
                DeleteProfileOutcome.DELETED -> {
                    WidgetUpdater.updateAll(app)
                    BackgroundWork.scheduleNextTransitionCheck(app)
                    BackgroundWork.syncMode(app)
                    reloadHistoryIfNeeded()
                    postMessage(strings().raw(R.string.core_msg_profile_deleted))
                }
                DeleteProfileOutcome.LAST_PROFILE -> {
                    postMessage(strings().raw(R.string.core_msg_last_profile))
                }
                DeleteProfileOutcome.NOT_FOUND -> Unit
            }
        }
    }

    /** Replaces the per-address notification rules. */
    fun updateProfileRules(profileId: String, rules: NotificationRules) {
        val current = _prefs.value
        if (current.profiles.none { it.id == profileId }) return
        val sanitizedRules = rules.sanitized()
        val version = selectionVersion.incrementAndGet()
        val updated = current.profiles.map {
            if (it.id == profileId) it.copy(notifications = sanitizedRules) else it
        }
        _prefs.update { it.copy(profiles = updated) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val persisted = try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    if (latest.profiles.none { it.id == profileId }) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                        }
                        return@withLock false
                    }
                    val latestUpdated = latest.profiles.map {
                        if (it.id == profileId) it.copy(notifications = sanitizedRules) else it
                    }
                    val active = latest.activeProfile()
                    preferencesStore.persistProfiles(latestUpdated, active.id, latest.selectedQueue, latest.selectedQueueId)
                    true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (selectionVersion.get() == version) {
                    _prefs.value = current
                }
                false
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (persisted) {
                BackgroundWork.syncMode(app)
                postMessage(strings().raw(R.string.nset_rules_saved))
            } else {
                postMessage(strings().coreErrorInternal)
            }
        }
    }

    /** Creates a profile from an address-directory resolution and returns to the Profiles screen. */
    fun createProfileFromAddress(
        addressLabel: String,
        queueId: Long,
        queueName: String,
        name: String,
        colorIndex: Int,
    ) {
        val data = _dataState.value.data
        val sub = data?.subQueues().orEmpty()
        val queue = if (queueId > 0L) {
            sub.firstOrNull { it.id == queueId }
        } else {
            sub.firstOrNull { it.name == queueName }
        }
        if (queue == null) {
            postMessage(strings().msgQueueMissing(queueName))
            return
        }
        val current = _prefs.value
        if (current.profiles.size >= AddressProfile.MAX_PROFILES) {
            postMessage(strings().raw(R.string.core_msg_profile_limit, AddressProfile.MAX_PROFILES))
            return
        }
        val profile = AddressProfile(
            id = UUID.randomUUID().toString(),
            name = name,
            addressLabel = addressLabel,
            queueName = queue.name,
            queueId = queue.id,
            colorIndex = colorIndex.coerceIn(0, ProfilePalette.SIZE - 1),
            notifications = NotificationRules(),
            createdAt = System.currentTimeMillis(),
        ).sanitized()
        val version = selectionVersion.incrementAndGet()
        _prefs.update { it.copy(profiles = it.profiles + profile) }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val created = try {
                prefsWriteMutex.withLock {
                    val latest = preferencesStore.flow.first()
                    if (latest.profiles.size >= AddressProfile.MAX_PROFILES) {
                        if (selectionVersion.get() == version) {
                            _prefs.value = latest
                        }
                        return@withLock false
                    }
                    val updated = latest.profiles + profile
                    val active = latest.activeProfile()
                    preferencesStore.persistProfiles(updated, active.id, latest.selectedQueue, latest.selectedQueueId)
                    true
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (!created) {
                postMessage(strings().raw(R.string.core_msg_profile_limit, AddressProfile.MAX_PROFILES))
                return@launch
            }
            _subScreens.update { stack ->
                if (stack.lastOrNull() == AppSubScreen.ADDRESS_SEARCH) stack.dropLast(1) else stack
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.syncMode(app)
            postMessage(strings().raw(R.string.core_msg_profile_saved))
        }
    }

    private fun resolveProfileQueue(profile: AddressProfile, data: AppData?): Pair<String, Long> {
        if (data == null) return profile.queueName.ifBlank { UserPrefs.DEFAULT_QUEUE } to profile.queueId
        val sub = data.subQueues()
        val byId = if (profile.queueId > 0L) sub.firstOrNull { it.id == profile.queueId } else null
        val byName = sub.firstOrNull { it.name == profile.queueName }
        val chosen = byId ?: byName
        return if (chosen != null) chosen.name to chosen.id else resolveSelectedQueue(profile.queueName, profile.queueId, data)
    }

    // -----------------------------------------------------------------------
    // Schedule change history
    // -----------------------------------------------------------------------

    fun reloadHistoryIfNeeded() {
        if (_selectedTab.value == AppTab.HISTORY) reloadHistory()
    }

    fun reloadHistory() {
        historyJob?.cancel()
        val queueId = _selectedQueueId.value
        val queueName = _selectedQueueName.value
        if (queueId <= 0L) {
            _historyState.value = HistoryUiState(queueName = queueName)
            return
        }
        val previous = _historyState.value
        val previousSelected = previous.selectedDate.takeIf { previous.queueId == queueId }
        _historyState.value = HistoryUiState(
            queueId = queueId,
            queueName = queueName,
            dates = if (previous.queueId == queueId) previous.dates else emptyList(),
            selectedDate = previousSelected,
            versions = if (previous.queueId == queueId) previous.versions else emptyList(),
            loading = true,
        )
        historyJob = viewModelScope.launch {
            val data = _dataState.value.data
            val storedDates = withContext(Dispatchers.IO) {
                runCatching { historyStore.availableDates(queueId) }.getOrDefault(emptyList())
            }
            val publishedDates = data?.days?.filter { it.hasSchedule }?.map { it.date }.orEmpty()
            val dates = (storedDates + publishedDates).distinct().sorted()
            val selected = previousSelected?.takeIf { it in dates } ?: preferredHistoryDate(dates, data)
            val versions = loadHistoryVersions(queueId, selected)
            ensureActive()
            if (_selectedQueueId.value != queueId) return@launch
            _historyState.value = HistoryUiState(
                queueId = queueId,
                queueName = _selectedQueueName.value.ifBlank { queueName },
                dates = dates,
                selectedDate = selected,
                versions = versions,
                loading = false,
            )
        }
    }

    fun selectHistoryDate(date: String) {
        val state = _historyState.value
        if (date !in state.dates || state.queueId <= 0L) return
        if (state.selectedDate == date && !state.loading) return
        historyJob?.cancel()
        _historyState.value = state.copy(selectedDate = date, versions = emptyList(), loading = true)
        val queueId = state.queueId
        historyJob = viewModelScope.launch {
            val versions = loadHistoryVersions(queueId, date)
            ensureActive()
            val current = _historyState.value
            if (current.queueId == queueId && current.selectedDate == date) {
                _historyState.value = current.copy(versions = versions, loading = false)
            }
        }
    }

    private fun preferredHistoryDate(dates: List<String>, data: AppData?): String? {
        if (dates.isEmpty()) return null
        val today = KyivTime.today().toString()
        val todayKyiv = data?.todayKyiv
        return when {
            today in dates -> today
            todayKyiv != null && todayKyiv in dates -> todayKyiv
            else -> dates.lastOrNull()
        }
    }

    private suspend fun loadHistoryVersions(queueId: Long, date: String?): List<ScheduleVersion> {
        if (date == null || queueId <= 0L) return emptyList()
        return withContext(Dispatchers.IO) {
            runCatching { historyStore.versions(queueId, date) }.getOrDefault(emptyList())
        }
    }

    // -----------------------------------------------------------------------
    // Notification history, API diagnostics and background mode
    // -----------------------------------------------------------------------

    fun reloadNotificationHistory() {
        viewModelScope.launch {
            _notificationHistory.value = withContext(Dispatchers.IO) {
                runCatching { NotificationHistoryStore.list(app) }.getOrDefault(emptyList())
            }
        }
    }

    fun clearNotificationHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    NotificationHistoryStore.clear(app)
                } catch (_: Throwable) {
                    // Best effort.
                }
            }
            reloadNotificationHistory()
            postMessage(strings().raw(R.string.core_msg_notif_history_cleared))
        }
    }

    fun reloadDiagnostics() {
        viewModelScope.launch {
            _diagnostics.value = withContext(Dispatchers.IO) {
                runCatching { DiagnosticsStore.list(app) }.getOrDefault(emptyList())
            }
        }
    }

    fun clearDiagnostics() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    DiagnosticsStore.clear(app)
                } catch (_: Throwable) {
                    // Best effort.
                }
            }
            reloadDiagnostics()
            postMessage(strings().raw(R.string.core_msg_history_cleared))
        }
    }

    fun setBackgroundMode(mode: String) {
        val normalized = BackgroundModes.normalize(mode)
        selectionVersion.incrementAndGet()
        if (normalized != _prefs.value.backgroundMode) {
            _prefs.update { it.copy(backgroundMode = normalized) }
        }
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            try {
                prefsWriteMutex.withLock { preferencesStore.setBackgroundMode(normalized) }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            BackgroundWork.syncMode(app)
        }
    }

    /**
     * Reconciles background scheduling with the current system permissions and
     * preferences (for example after returning from the exact-alarm access screen).
     */
    fun rescheduleBackground() {
        BackgroundWork.syncMode(app)
    }

    // -----------------------------------------------------------------------
    // Export, calendar and backup
    // -----------------------------------------------------------------------

    private suspend fun writeTextToUri(uri: Uri, content: String, successMessage: String) {
        val ok = withContext(Dispatchers.IO) {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val resolver = app.contentResolver
            var stream: OutputStream? = try {
                resolver.openOutputStream(uri, "wt")
            } catch (_: Throwable) {
                null
            }
            var usedFallback = false
            if (stream == null) {
                // Some document providers reject the "wt" mode; fall back to plain "w"
                // only when opening with "wt" failed before any bytes were written.
                usedFallback = true
                stream = try {
                    resolver.openOutputStream(uri, "w")
                } catch (_: Throwable) {
                    null
                }
            }
            if (stream == null) return@withContext false
            try {
                stream.use { out ->
                    if (usedFallback && out is FileOutputStream) {
                        try {
                            out.channel.truncate(0L)
                        } catch (_: Throwable) {
                            // Best effort on non-seekable streams.
                        }
                    }
                    out.write(bytes)
                }
                true
            } catch (_: Throwable) {
                false
            }
        }
        postMessage(if (ok) successMessage else strings().raw(R.string.core_export_failed))
    }

    private suspend fun readTextFromUri(uri: Uri, maxBytes: Int = 4 * 1024 * 1024): String? =
        withContext(Dispatchers.IO) {
            try {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) return@use null
                        out.write(buffer, 0, read)
                    }
                    val decoder = Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                    decoder.decode(ByteBuffer.wrap(out.toByteArray())).toString()
                }
            } catch (_: Throwable) {
                null
            }
        }

    private fun activeQueueSnapshot(): Triple<AppData, String, Long>? {
        val data = _dataState.value.data ?: return null
        val queueId = _selectedQueueId.value
        val queue = data.subQueues().firstOrNull { it.id == queueId }
            ?: data.subQueues().firstOrNull { it.name == _selectedQueueName.value }
            ?: return null
        return Triple(data, queue.name, queue.id)
    }

    private fun activeProfileDisplayName(prefs: UserPrefs, s: AppStrings): String =
        prefs.activeProfile().name.ifBlank { s.raw(R.string.prof_default_name) }

    fun exportCsv(uri: Uri) {
        viewModelScope.launch {
            val s = strings()
            val snapshot = activeQueueSnapshot()
            if (snapshot == null) {
                postMessage(s.raw(R.string.core_export_no_data))
                return@launch
            }
            val (data, queueName, queueId) = snapshot
            val prefs = _prefs.value
            val csv = withContext(Dispatchers.IO) {
                runCatching {
                    val analytics = analyzeWeek(data.days, queueId, data.timeSeries)
                    ExportManager.buildScheduleCsv(
                        data = data,
                        queueId = queueId,
                        queueName = queueName,
                        profileName = activeProfileDisplayName(prefs, s),
                        analytics = analytics,
                        timeSeries = data.timeSeries,
                    )
                }.getOrNull()
            }
            if (csv == null) postMessage(s.raw(R.string.core_export_failed))
            else writeTextToUri(uri, csv, s.raw(R.string.core_export_saved))
        }
    }

    fun exportJson(uri: Uri) {
        viewModelScope.launch {
            val s = strings()
            val snapshot = activeQueueSnapshot()
            if (snapshot == null) {
                postMessage(s.raw(R.string.core_export_no_data))
                return@launch
            }
            val (data, queueName, queueId) = snapshot
            val prefs = _prefs.value
            val json = withContext(Dispatchers.IO) {
                runCatching {
                    val analytics = analyzeWeek(data.days, queueId, data.timeSeries)
                    val history = loadAllHistoryForQueue(queueId)
                    ExportManager.buildJsonExport(
                        appVersion = appVersion,
                        exportedAtMs = System.currentTimeMillis(),
                        prefs = prefs,
                        data = data,
                        queueId = queueId,
                        queueName = queueName,
                        profileName = activeProfileDisplayName(prefs, s),
                        analytics = analytics,
                        history = history,
                    )
                }.getOrNull()
            }
            if (json == null) postMessage(s.raw(R.string.core_export_failed))
            else writeTextToUri(uri, json, s.raw(R.string.core_export_saved))
        }
    }

    fun exportIcs(uri: Uri) {
        viewModelScope.launch {
            val s = strings()
            val data = _dataState.value.data
            if (data == null) {
                postMessage(s.raw(R.string.core_export_no_data))
                return@launch
            }
            val prefs = _prefs.value
            val ics = withContext(Dispatchers.IO) {
                runCatching {
                    val active = prefs.activeProfile()
                    val orderedProfiles = listOf(active) + prefs.profiles.filterNot { it.id == active.id }
                    val calStrings = calendarStrings(s)
                    val subQueueIds = data.subQueues().map { it.id }.toHashSet()
                    val queueIds = resolveProfileQueues(orderedProfiles, data, calStrings)
                        .map { it.queueId }
                        .filter { it in subQueueIds }
                        .distinct()
                    val historyByQueue = queueIds.associateWith { loadAllHistoryForQueue(it) }
                        .filterValues { it.isNotEmpty() }
                    IcsBuilder.build(
                        IcsBuildInput(
                            appVersion = appVersion,
                            generatedAtMs = System.currentTimeMillis(),
                            strings = calStrings,
                            profiles = orderedProfiles,
                            data = data,
                            historyByQueue = historyByQueue,
                        ),
                    )
                }.getOrNull()
            }
            if (ics == null) postMessage(s.raw(R.string.core_export_failed))
            else writeTextToUri(uri, ics, s.raw(R.string.core_export_saved))
        }
    }

    private fun loadAllHistoryForQueue(queueId: Long): List<ScheduleVersion> {
        val dates = runCatching { historyStore.availableDates(queueId, limit = 30) }.getOrDefault(emptyList())
        return dates.flatMap { date ->
            runCatching { historyStore.versions(queueId, date) }.getOrDefault(emptyList())
        }.sortedBy { it.id }
    }

    fun writeBackup(uri: Uri) {
        viewModelScope.launch {
            val s = strings()
            val raw = withContext(Dispatchers.IO) {
                runCatching { BackupManager.encode(_prefs.value, appVersion, System.currentTimeMillis()) }.getOrNull()
            }
            if (raw == null) postMessage(s.raw(R.string.core_export_failed))
            else writeTextToUri(uri, raw, s.raw(R.string.core_export_saved))
        }
    }

    fun previewBackup(uri: Uri) {
        viewModelScope.launch {
            val s = strings()
            val raw = readTextFromUri(uri)
            if (raw == null) {
                postMessage(s.raw(R.string.core_export_read_failed))
                return@launch
            }
            val payload = withContext(Dispatchers.Default) { BackupManager.parse(raw) }
            if (payload == null) {
                postMessage(s.raw(R.string.core_backup_invalid))
            } else {
                _pendingBackup.value = payload
            }
        }
    }

    fun cancelRestoreBackup() {
        _pendingBackup.value = null
    }

    fun confirmRestoreBackup() {
        val payload = _pendingBackup.value ?: return
        _pendingBackup.value = null
        val firstProfile = payload.profiles.firstOrNull()
        if (firstProfile == null) {
            postMessage(strings().raw(R.string.core_backup_invalid))
            return
        }
        val version = selectionVersion.incrementAndGet()
        pendingPrefsWrites.incrementAndGet()
        viewModelScope.launch {
            val data = _dataState.value.data
            val restoredPrefs = try {
                prefsWriteMutex.withLock {
                    val latestData = _dataState.value.data
                    val active = payload.profiles.firstOrNull { it.id == payload.activeProfileId } ?: firstProfile
                    val language = AppLanguage.normalize(payload.language)
                    val (resolvedName, resolvedId) = resolveSelectedQueue(active.queueName, active.queueId, latestData)
                    val resolvedProfiles = payload.profiles.map { profile ->
                        if (profile.id == active.id) {
                            profile.copy(queueName = resolvedName, queueId = resolvedId)
                        } else {
                            profile
                        }
                    }
                    val sanitizedCompare = sanitizeCompareQueues(payload.compareQueues, latestData)
                    preferencesStore.restoreState(
                        profiles = resolvedProfiles,
                        activeProfileId = active.id,
                        compareQueues = sanitizedCompare,
                        themeMode = payload.themeMode,
                        dynamicColor = payload.dynamicColor,
                        language = language,
                        notificationsEnabled = payload.notificationsEnabled,
                        backgroundMode = payload.backgroundMode,
                        recentAddresses = payload.recentAddresses,
                    )
                    val manual = UserPrefs(
                        selectedQueue = resolvedName,
                        selectedQueueId = resolvedId,
                        compareQueues = sanitizedCompare,
                        themeMode = payload.themeMode,
                        dynamicColor = payload.dynamicColor,
                        recentAddresses = payload.recentAddresses,
                        language = language,
                        notificationsEnabled = payload.notificationsEnabled,
                        notificationPromptShown = _prefs.value.notificationPromptShown,
                        profiles = resolvedProfiles,
                        activeProfileId = active.id,
                        backgroundMode = BackgroundModes.normalize(payload.backgroundMode),
                    )
                    // Apply synchronously so the DataStore echo of the restore matches
                    // the UI state instead of rolling it back.
                    _prefs.value = manual
                    manual
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                pendingPrefsWrites.decrementAndGet()
            }
            if (selectionVersion.get() == version) {
                _selectedQueueName.value = restoredPrefs.selectedQueue
                _selectedQueueId.value = restoredPrefs.selectedQueueId
                _followToday.value = true
                _scheduleDate.value = KyivTime.today().toString()
                _compareQueueNames.value = restoredPrefs.compareQueues
            }
            val s = AppStrings.forLanguage(app, restoredPrefs.language)
            relocalizeStoredText(s)
            withContext(Dispatchers.IO) {
                try {
                    EnergyNotifications.createChannels(app, s)
                } catch (_: Throwable) {
                    // Channel setup is idempotent and retried on the next evaluation.
                }
            }
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
            BackgroundWork.syncMode(app)
            if (data != null) scheduleCompareRefresh()
            reloadHistory()
            reloadDiagnostics()
            reloadNotificationHistory()
            val loadedCalendar = withContext(Dispatchers.IO) {
                try {
                    CalendarSyncManager.resetAfterRestore(app)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best effort: markers are reconciled by the sync below.
                }
                if (data != null) {
                    try {
                        val stateNow = _dataState.value
                        val statusesExact = statusFormatIsExact(
                            stateNow.fromCache,
                            stateNow.transport,
                            data.transport,
                        )
                        CalendarSyncManager.autoSyncIfNeeded(app, restoredPrefs, data, statusesExact)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Calendar reconciliation is best effort.
                    }
                }
                runCatching { CalendarSyncStore.loadState(app) }.getOrNull()
            }
            if (loadedCalendar != null) {
                _calendarState.update { current ->
                    loadedCalendar.copy(
                        syncing = loadedCalendar.syncing || (calendarJob?.isActive == true) || current.syncing,
                    )
                }
            }
            postMessage(s.raw(R.string.core_backup_restored))
        }
    }

    fun syncCalendar() {
        if (calendarJob?.isActive == true || _calendarState.value.syncing) return
        calendarJob = viewModelScope.launch {
            val s = strings()
            val dataState = _dataState.value
            val data = dataState.data
            if (data == null) {
                postMessage(s.raw(R.string.core_export_no_data))
                return@launch
            }
            val prefs = _prefs.value
            // Cache-first snapshots/legacy pre-1.3 caches do not carry exact
            // five-state codes; keep them marked as legacy until a 1.3.0 refresh.
            val statusesExact = statusFormatIsExact(
                dataState.fromCache,
                dataState.transport,
                data.transport,
            )
            _calendarState.update { it.copy(syncing = true, errorCode = null) }
            val result = withContext(Dispatchers.IO) {
                try {
                    val active = prefs.activeProfile()
                    val orderedProfiles = listOf(active) + prefs.profiles.filterNot { it.id == active.id }
                    val subQueueIds = data.subQueues().map { it.id }.toHashSet()
                    val queueIds = resolveProfileQueues(orderedProfiles, data, calendarStrings(s))
                        .map { it.queueId }
                        .filter { it in subQueueIds }
                        .distinct()
                    val historyByQueue = queueIds.associateWith { loadAllHistoryForQueue(it) }
                        .filterValues { it.isNotEmpty() }
                    CalendarSyncManager.sync(app, prefs, data, historyByQueue, statusesExact)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            val loaded = withContext(Dispatchers.IO) {
                runCatching { CalendarSyncStore.loadState(app) }.getOrNull()
            }
            if (loaded != null) {
                _calendarState.value = loaded.copy(
                    syncing = false,
                    errorCode = if (result == null) (loaded.errorCode ?: "failed") else loaded.errorCode,
                )
            } else {
                _calendarState.update { current ->
                    current.copy(
                        syncing = false,
                        errorCode = if (result?.ok == true) null else (result?.errorCode ?: "failed"),
                    )
                }
            }
            if (result != null && result.ok) {
                postMessage(
                    s.raw(
                        R.string.core_calendar_synced,
                        result.totalEvents,
                        result.inserted,
                        result.updated,
                        result.deleted,
                    ),
                )
            } else {
                postMessage(s.raw(R.string.core_calendar_failed))
            }
        }
    }

    companion object {
        private const val RESUME_REFRESH_MS = 5 * 60 * 1000L
        private const val RETRY_AFTER_ERROR_MS = 90 * 1000L
        private const val PERIODIC_REFRESH_MS = 10 * 60 * 1000L
        private const val MANUAL_COOLDOWN_MS = 10 * 1000L
    }
}
