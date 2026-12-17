package ua.mk.energy.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.AddrItem
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.CompareResult
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.ResolvedQueue
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.widget.WidgetUpdater
import ua.mk.energy.app.work.BackgroundWork

enum class AppTab { SCHEDULE, COMPARE, ADDRESS, MORE }

/** One-off message for the snackbar; an optional action makes retry explicit. */
data class UiMessage(
    val text: String,
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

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

class EnergyViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as EnergyApplication
    private val repository = app.repository
    private val preferencesStore = app.preferences

    val appVersion: String = repository.version()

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

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    private var refreshJob: Job? = null
    private var compareJob: Job? = null
    private var addressJob: Job? = null
    private val initialStarted = AtomicBoolean(false)
    private var lastKnownKyivDate: String = KyivTime.today().toString()

    /** Localisation bound to the language currently stored in preferences. */
    private fun strings(): AppStrings = AppStrings.forLanguage(app, _prefs.value.language)

    init {
        viewModelScope.launch {
            launch {
                var prefsInitialized = false
                preferencesStore.flow.collect { p ->
                    _prefs.value = p
                    _prefsLoaded.value = true
                    // Selected queue and comparison selection are optimistically
                    // owned by this ViewModel; DataStore emissions after the first
                    // one are just echoes of our own writes and must not roll the
                    // UI back when the user taps quickly.
                    if (!prefsInitialized) {
                        prefsInitialized = true
                        val data = _dataState.value.data
                        val (resolvedName, resolvedId) = resolveSelectedQueue(p.selectedQueue, p.selectedQueueId, data)
                        _selectedQueueName.value = resolvedName
                        _selectedQueueId.value = resolvedId
                        _compareQueueNames.value = sanitizeCompareQueues(p.compareQueues, data)
                        if (data != null) scheduleCompareRefresh()
                    }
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
            refreshInternal(manual = false)
        } else {
            refreshInternal(manual = false)
        }
    }

    fun refresh(manual: Boolean = true) {
        if (manual) {
            val state = _dataState.value
            if (state.refreshing) return
            // Cooldown applies only to successful updates. After an error the
            // "Retry" buttons must work immediately.
            if (state.data != null && state.error == null && state.lastAttemptAtMs > 0 &&
                System.currentTimeMillis() - state.lastAttemptAtMs < MANUAL_COOLDOWN_MS
            ) {
                _messages.tryEmit(UiMessage(strings().msgDataAlreadyUpdated))
                return
            }
        }
        refreshInternal(manual)
    }

    private fun refreshInternal(manual: Boolean) {
        if (refreshJob?.isActive == true) return
        refreshJob = viewModelScope.launch {
            val previousData = _dataState.value.data
            _dataState.update {
                it.copy(
                    refreshing = true,
                    initialLoading = it.data == null && it.error == null,
                )
            }
            val result = withContext(Dispatchers.IO) { repository.refresh() }
            val now = System.currentTimeMillis()
            val data = result.data
            val s = strings()
            if (result.ok && data != null) {
                applyData(
                    data = data,
                    transport = result.transport.ifBlank { data.transport },
                    fromCache = false,
                    error = null,
                )
                _dataState.update {
                    it.copy(
                        data = data,
                        transport = result.transport.ifBlank { data.transport },
                        fromCache = false,
                        error = null,
                        errorCode = null,
                        errorRaw = null,
                        refreshing = false,
                        initialLoading = false,
                        lastAttemptAtMs = now,
                    )
                }
                if (manual) {
                    _messages.tryEmit(
                        UiMessage(s.msgDataUpdated(KyivTime.formatTimeShort(data.fetchedAt))),
                    )
                }
                // Foreground schedule-change notification evaluation (seeds
                // silently on first fetch; deduped against the worker).
                EnergyNotifications.onDataRefreshed(app, previousData, data)
            } else {
                val old = _dataState.value
                val effective = data ?: old.data
                val errorText = localizeRefreshError(s, result.errorCode, result.error)
                if (effective != null) {
                    // Any data shown after a failed refresh is served from the
                    // local cache, regardless of how it was originally fetched.
                    applyData(
                        data = effective,
                        transport = "cache",
                        fromCache = true,
                        error = errorText,
                    )
                }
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
        val state = _dataState.value
        if (refreshJob?.isActive == true || state.initialLoading) return
        if (state.data == null && state.error == null) return
        val now = System.currentTimeMillis()
        val lastSuccess = KyivTime.parseIsoMillis(state.data?.fetchedAt) ?: 0L
        val lastActivity = maxOf(lastSuccess, state.lastAttemptAtMs)
        val threshold = if (state.error != null) RETRY_AFTER_ERROR_MS else RESUME_REFRESH_MS
        if (now - lastActivity >= threshold) {
            refreshInternal(manual = false)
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
        if (now - lastActivity >= PERIODIC_REFRESH_MS) {
            refreshInternal(manual = false)
        }
    }

    private fun applyData(data: AppData, transport: String, fromCache: Boolean, error: String?) {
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

        _dataState.update {
            it.copy(
                data = data,
                transport = transport,
                fromCache = fromCache,
                error = error,
                initialLoading = false,
                refreshing = false,
            )
        }
        WidgetUpdater.updateAll(app)
        BackgroundWork.scheduleNextTransitionCheck(app)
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

    // -----------------------------------------------------------------------
    // Schedule / comparison selection
    // -----------------------------------------------------------------------

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        if (tab == AppTab.ADDRESS) ensureAddressLoaded()
    }

    /** Selects a GPV sub-queue by its unique id (preferred over name lookup). */
    fun selectQueueById(id: Long) {
        val data = _dataState.value.data ?: return
        val queue = data.queues.firstOrNull { it.id == id } ?: return
        if (queue.type != "sub") {
            postMessage(strings().msgGavNoSchedule)
            return
        }
        _selectedQueueName.value = queue.name
        _selectedQueueId.value = queue.id
        viewModelScope.launch {
            preferencesStore.setSelectedQueue(queue.name, queue.id)
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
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
        scheduleCompareRefresh()
        viewModelScope.launch { preferencesStore.setCompareQueues(cleaned) }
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
        scheduleCompareRefresh()
        viewModelScope.launch { preferencesStore.setCompareQueues(ordered) }
    }

    private fun scheduleCompareRefresh() {
        compareJob?.cancel()
        val data = _dataState.value.data
        val names = _compareQueueNames.value
        val ids = names.mapNotNull { name -> data?.queues?.firstOrNull { it.name == name }?.id }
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
                    subQueues.forEach { q ->
                        preferencesStore.addRecentAddress(
                            RecentAddress(
                                label = label,
                                queueName = q.queueName,
                                queueId = q.queueId,
                                savedAt = now,
                            )
                        )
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
        _selectedQueueName.value = queue.name
        _selectedQueueId.value = queue.id
        _selectedTab.value = AppTab.SCHEDULE
        _followToday.value = true
        _scheduleDate.value = KyivTime.today().toString()
        viewModelScope.launch {
            preferencesStore.setSelectedQueue(queue.name, queue.id)
            WidgetUpdater.updateAll(app)
            BackgroundWork.scheduleNextTransitionCheck(app)
        }
    }

    fun clearRecentAddresses() {
        viewModelScope.launch { preferencesStore.clearRecentAddresses() }
    }

    // -----------------------------------------------------------------------
    // Preferences
    // -----------------------------------------------------------------------

    fun setThemeMode(mode: String) {
        if (mode !in setOf("system", "light", "dark")) return
        viewModelScope.launch { preferencesStore.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { preferencesStore.setDynamicColor(enabled) }
    }

    fun setLanguage(language: String) {
        val normalized = AppLanguage.normalize(language)
        if (_prefs.value.language == normalized) return
        viewModelScope.launch {
            preferencesStore.setLanguage(normalized)
            val s = AppStrings.forLanguage(app, normalized)
            relocalizeStoredText(s)
            EnergyNotifications.createChannels(app, s)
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
        viewModelScope.launch {
            preferencesStore.setNotificationsEnabled(enabled)
            if (enabled) {
                BackgroundWork.ensureScheduled(app)
                BackgroundWork.scheduleNextTransitionCheck(app)
            }
        }
    }

    fun markNotificationPromptShown() {
        viewModelScope.launch { preferencesStore.setNotificationPromptShown(true) }
    }

    fun sendTestNotification() {
        viewModelScope.launch {
            val posted = EnergyNotifications.postTestNotification(app)
            val s = strings()
            postMessage(if (posted) s.notificationsTestSent else s.notificationsTestDisabled)
        }
    }

    fun postMessage(message: String) {
        _messages.tryEmit(UiMessage(message))
    }

    companion object {
        private const val RESUME_REFRESH_MS = 5 * 60 * 1000L
        private const val RETRY_AFTER_ERROR_MS = 90 * 1000L
        private const val PERIODIC_REFRESH_MS = 10 * 60 * 1000L
        private const val MANUAL_COOLDOWN_MS = 10 * 1000L
    }
}
