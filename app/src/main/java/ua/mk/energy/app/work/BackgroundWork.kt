package ua.mk.energy.app.work

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Schedules background refreshes and slot-boundary checks through WorkManager,
 * exact alarms or the foreground monitor service depending on the selected
 * background mode. Every public call is best-effort: an unavailable WorkManager
 * or AlarmManager must never crash the app, so all scheduling is wrapped in
 * try/catch.
 *
 * Slot-boundary checks alternate between two unique work names (A → B → A …):
 * each worker arms the *other* name after it finishes, so it never replaces
 * itself. Scheduling is deliberately non-destructive: a chain that is already
 * ENQUEUED/RUNNING/BLOCKED is left untouched. This matters on cold process
 * starts — when Android starts the process just to run a pending boundary job,
 * Application.onCreate() runs before the worker, and replacing/cancelling that
 * job there would throw away the very boundary check the OS was about to run.
 *
 * The WorkManager periodic worker and boundary chain stay armed in every mode
 * as a safety net; the mode only adds exact alarms / the foreground service /
 * dedicated alert-pulse work for timing accuracy.
 */
object BackgroundWork {

    const val UNIQUE_PERIODIC = "energy_periodic_refresh"
    const val UNIQUE_NEXT_CHECK_A = "energy_next_slot_check_a"
    const val UNIQUE_NEXT_CHECK_B = "energy_next_slot_check_b"
    const val UNIQUE_IMMEDIATE = "energy_immediate_refresh"
    const val UNIQUE_NEXT_ALERT = "energy_next_alert"

    /** Input key: unique name under which the next boundary check must be armed. */
    internal const val KEY_NEXT_CHECK_NAME = "next_check_name"

    /** Input key: run only the cached alert/warning pulse, no network refresh. */
    internal const val KEY_ALERT_ONLY = "alert_only"

    /** Input key: force a network refresh even when the cache is fresh. */
    const val KEY_FORCE = "force"

    private const val PERIOD_MINUTES = 30L
    private const val FLEX_MINUTES = 5L
    private const val BACKOFF_SECONDS = 30L
    private const val SLOT_SECONDS = 1800L
    private const val MIN_REMAINING_MS = 1_000L
    private const val BOUNDARY_BUFFER_MS = 3_000L

    /** Exact alarm fires this long after the slot boundary, matching the boundary buffer. */
    private const val EXACT_ALARM_SLOT_BUFFER_MS = 2_000L
    private const val EXACT_ALARM_MIN_DELAY_MS = 1_000L
    private const val ALERT_MIN_DELAY_MS = 1_000L
    private const val EXACT_ALARM_REQUEST_CODE = 7301
    private const val WORK_OPERATION_TIMEOUT_MS = 5_000L
    private const val ALERT_UNSET = Long.MIN_VALUE
    private const val ALERT_NONE = -1L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Serializes mode reconciliation, boundary checks and alert planning so a
     * stale caller can never cancel/replace work that was just planned from
     * newer preferences or a newer cached snapshot.
     */
    private val schedulingMutex = Mutex()

    @Volatile
    private var lastAlertTriggerAtMs: Long = ALERT_UNSET

    @Volatile
    private var lastAlertMode: String? = null

    @Volatile
    private var lastMonitorStartBlocked: Boolean = false

    internal fun isMonitorStartBlocked(): Boolean = lastMonitorStartBlocked

    internal fun markMonitorRunning() {
        lastMonitorStartBlocked = false
    }

    /**
     * Waits for a WorkManager [Operation] with a bounded timeout, resetting
     * the thread interrupt flag on [InterruptedException]. Returns true only
     * when the operation finished cleanly within [timeoutMs].
     */
    private fun awaitOperation(
        operation: Operation,
        timeoutMs: Long = WORK_OPERATION_TIMEOUT_MS,
    ): Boolean {
        return try {
            operation.result.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: TimeoutException) {
            false
        } catch (_: ExecutionException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    // -----------------------------------------------------------------------
    // WorkManager: periodic refresh + slot-boundary chain (all modes)
    // -----------------------------------------------------------------------

    /**
     * Ensures the unique 30-minute periodic refresh exists (KEEP preserves an
     * already scheduled worker) and that a slot-boundary chain is armed if none
     * is active. Safe on every cold start and never cancels pending/running work.
     */
    fun ensureScheduled(context: Context) {
        try {
            val appContext = context.applicationContext ?: context
            val request = PeriodicWorkRequestBuilder<BackgroundRefreshWorker>(
                PERIOD_MINUTES, TimeUnit.MINUTES,
                FLEX_MINUTES, TimeUnit.MINUTES,
            )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(appContext)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        } catch (_: Throwable) {
            // WorkManager may be uninitialized (tests, direct boot); ignore.
        }
        scheduleNextTransitionCheck(context)
    }

    /**
     * Suspending variant that waits for the periodic work enqueue to persist
     * (bounded timeout) and reconciles the boundary chain inline under
     * [schedulingMutex]. Pass [forceRebaseBoundary] = true after a device clock
     * change so ENQUEUED (never RUNNING) boundary work gets rebased.
     */
    suspend fun ensureScheduledBlocking(
        appContext: Context,
        forceRebaseBoundary: Boolean = false,
    ) {
        val resolved = appContext.applicationContext ?: appContext
        withContext(Dispatchers.IO) {
            schedulingMutex.withLock {
                ensureScheduledBlockingLocked(resolved, forceRebaseBoundary)
            }
        }
    }

    /** Caller must hold [schedulingMutex]. */
    private fun ensureScheduledBlockingLocked(
        appContext: Context,
        forceRebaseBoundary: Boolean,
    ) {
        try {
            val request = PeriodicWorkRequestBuilder<BackgroundRefreshWorker>(
                PERIOD_MINUTES, TimeUnit.MINUTES,
                FLEX_MINUTES, TimeUnit.MINUTES,
            )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            val operation = WorkManager.getInstance(appContext)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
            awaitOperation(operation)
        } catch (_: Throwable) {
            // WorkManager may be uninitialized (tests, direct boot); ignore.
        }
        ensureBoundaryChainLocked(
            appContext = appContext,
            nowMs = System.currentTimeMillis(),
            forceRebase = forceRebaseBoundary,
        )
    }

    /**
     * Ensures a boundary check will fire just after the next Kyiv half-hour
     * slot starts. Non-destructive and idempotent: if chain A or B is already
     * pending or running, it is left alone; only when both are inactive is a
     * new check enqueued under chain A. Runs on an IO coroutine, so it is safe
     * from Application.onCreate() and the main thread.
     */
    fun scheduleNextTransitionCheck(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val appContext = context.applicationContext ?: context
        scope.launch {
            try {
                withContext(Dispatchers.IO) { ensureBoundaryChain(appContext, nowMs) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Scheduling is best effort.
            }
        }
    }

    private suspend fun ensureBoundaryChain(
        appContext: Context,
        nowMs: Long,
        forceRebase: Boolean = false,
    ) {
        schedulingMutex.withLock {
            ensureBoundaryChainLocked(appContext, nowMs, forceRebase)
        }
    }

    /** Caller must hold [schedulingMutex]. */
    private fun ensureBoundaryChainLocked(
        appContext: Context,
        nowMs: Long,
        forceRebase: Boolean = false,
    ) {
        try {
            val manager = WorkManager.getInstance(appContext)
            val aInfos = getWorkInfos(manager, UNIQUE_NEXT_CHECK_A) ?: return
            val bInfos = getWorkInfos(manager, UNIQUE_NEXT_CHECK_B) ?: return
            val aActive = aInfos.any { isActiveState(it.state) }
            val bActive = bInfos.any { isActiveState(it.state) }
            if (forceRebase) {
                val aRunning = aInfos.any { isRunningOrBlocked(it.state) }
                val bRunning = bInfos.any { isRunningOrBlocked(it.state) }
                val aEnqueuedOnly = aActive && !aRunning
                val bEnqueuedOnly = bActive && !bRunning
                when {
                    aEnqueuedOnly && bEnqueuedOnly -> {
                        enqueueBoundary(
                            manager = manager,
                            uniqueName = UNIQUE_NEXT_CHECK_A,
                            nextCheckName = UNIQUE_NEXT_CHECK_B,
                            nowMs = nowMs,
                            forceRebase = true,
                        )
                        awaitOperation(manager.cancelUniqueWork(UNIQUE_NEXT_CHECK_B))
                    }
                    aEnqueuedOnly -> enqueueBoundary(
                        manager = manager,
                        uniqueName = UNIQUE_NEXT_CHECK_A,
                        nextCheckName = UNIQUE_NEXT_CHECK_B,
                        nowMs = nowMs,
                        forceRebase = true,
                    )
                    bEnqueuedOnly -> enqueueBoundary(
                        manager = manager,
                        uniqueName = UNIQUE_NEXT_CHECK_B,
                        nextCheckName = UNIQUE_NEXT_CHECK_A,
                        nowMs = nowMs,
                        forceRebase = true,
                    )
                    !aActive && !bActive -> enqueueBoundary(
                        manager = manager,
                        uniqueName = UNIQUE_NEXT_CHECK_A,
                        nextCheckName = UNIQUE_NEXT_CHECK_B,
                        nowMs = nowMs,
                        forceRebase = false,
                    )
                }
                return
            }
            if (aActive || bActive) return
            enqueueBoundary(
                manager = manager,
                uniqueName = UNIQUE_NEXT_CHECK_A,
                nextCheckName = UNIQUE_NEXT_CHECK_B,
                nowMs = nowMs,
                forceRebase = false,
            )
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    /**
     * Called by a boundary worker after its work completes (or before running
     * so cancellation cannot break the chain): arms the next slot check under
     * [nextUniqueName]. Never replaces an already active alternate chain.
     */
    internal suspend fun rearmNextBoundary(
        context: Context,
        nextUniqueName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            val appContext = context.applicationContext ?: context
            val followingName = if (nextUniqueName == UNIQUE_NEXT_CHECK_B) {
                UNIQUE_NEXT_CHECK_A
            } else {
                UNIQUE_NEXT_CHECK_B
            }
            withContext(Dispatchers.IO) {
                schedulingMutex.withLock {
                    val manager = WorkManager.getInstance(appContext)
                    if (isChainActive(manager, nextUniqueName)) return@withLock
                    enqueueBoundary(
                        manager = manager,
                        uniqueName = nextUniqueName,
                        nextCheckName = followingName,
                        nowMs = nowMs,
                        forceRebase = false,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    private fun isActiveState(state: WorkInfo.State): Boolean =
        state == WorkInfo.State.ENQUEUED ||
            state == WorkInfo.State.RUNNING ||
            state == WorkInfo.State.BLOCKED

    private fun isRunningOrBlocked(state: WorkInfo.State): Boolean =
        state == WorkInfo.State.RUNNING || state == WorkInfo.State.BLOCKED

    private fun getWorkInfos(manager: WorkManager, uniqueName: String): List<WorkInfo>? = try {
        manager.getWorkInfosForUniqueWork(uniqueName)
            .get(WORK_OPERATION_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        null
    } catch (_: TimeoutException) {
        null
    } catch (_: ExecutionException) {
        null
    } catch (_: Throwable) {
        null
    }

    private fun isChainActive(manager: WorkManager, uniqueName: String): Boolean {
        // Unknown state (null): treat as active so we never cancel/replace existing work.
        val infos = getWorkInfos(manager, uniqueName) ?: return true
        return infos.any { isActiveState(it.state) }
    }

    private fun enqueueBoundary(
        manager: WorkManager,
        uniqueName: String,
        nextCheckName: String,
        nowMs: Long,
        forceRebase: Boolean = false,
    ) {
        if (forceRebase) {
            val current = getWorkInfos(manager, uniqueName) ?: return
            if (current.any { isRunningOrBlocked(it.state) }) return
        }
        val now = KyivTime.now(nowMs)
        val remainingMs = (SLOT_SECONDS - now.secondsIntoSlot) * 1000L
        val delayMs = remainingMs.coerceAtLeast(MIN_REMAINING_MS) + BOUNDARY_BUFFER_MS
        val request = OneTimeWorkRequestBuilder<BackgroundRefreshWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_NEXT_CHECK_NAME to nextCheckName))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        val policy = if (forceRebase) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        awaitOperation(manager.enqueueUniqueWork(uniqueName, policy, request))
    }

    // -----------------------------------------------------------------------
    // Immediate refresh
    // -----------------------------------------------------------------------

    /**
     * Forces an immediate network refresh without blocking the caller: used by
     * the widget refresh button and any other manual trigger that must bypass
     * the freshness window.
     */
    fun enqueueImmediateRefresh(context: Context) {
        val appContext = context.applicationContext ?: context
        scope.launch {
            try {
                enqueueImmediateRefreshBlocking(appContext)
            } catch (_: Throwable) {
                // Scheduling is best effort.
            }
        }
    }

    /**
     * Blocking variant awaited from a goAsync() broadcast receiver so the work
     * request is durably persisted before the receiver's process can be killed.
     */
    internal fun enqueueImmediateRefreshBlocking(
        context: Context,
        timeoutMs: Long = WORK_OPERATION_TIMEOUT_MS,
    ) {
        try {
            val appContext = context.applicationContext ?: context
            val builder = OneTimeWorkRequestBuilder<BackgroundRefreshWorker>()
                .setInputData(workDataOf(KEY_FORCE to true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Exact-alarm and manual refreshes are time-sensitive; run them as
                // expedited jobs on Android 12+ (falling back to regular work when
                // the expedited quota is exhausted). Below API 31 no foreground
                // service type is declared for WorkManager expedited fallback.
                builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            val request = builder.build()
            val operation = WorkManager.getInstance(appContext)
                .enqueueUniqueWork(UNIQUE_IMMEDIATE, ExistingWorkPolicy.REPLACE, request)
            awaitOperation(operation, timeoutMs)
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    // -----------------------------------------------------------------------
    // Background mode reconciliation
    // -----------------------------------------------------------------------

    /**
     * Asynchronously reconciles all background mechanisms with the stored
     * [UserPrefs.backgroundMode]. Safe from any thread, on cold start, after
     * boot and after any profile/rule/mode/notification change. Never cancels
     * the periodic worker or an active boundary chain unless
     * [forceRebaseBoundary] is true (which only replaces ENQUEUED checks).
     */
    fun syncMode(context: Context, forceRebaseBoundary: Boolean = false) {
        val appContext = context.applicationContext ?: context
        scope.launch {
            try {
                syncModeInternal(appContext, forceRebaseBoundary)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best effort.
            }
        }
    }

    /**
     * Suspending variant awaited by goAsync() receivers (boot, package
     * replacement, time changes, exact-alarm fallback) before calling finish().
     */
    internal suspend fun syncModeBlocking(
        context: Context,
        forceRebaseBoundary: Boolean = false,
    ) {
        try {
            withContext(Dispatchers.IO) {
                syncModeInternal(context.applicationContext ?: context, forceRebaseBoundary)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best effort.
        }
    }

    private suspend fun syncModeInternal(
        appContext: Context,
        forceRebaseBoundary: Boolean = false,
    ) {
        schedulingMutex.withLock {
            // WorkManager base stays armed in every mode as a safety net.
            ensureScheduledBlockingLocked(appContext, forceRebaseBoundary)

            val app = appContext as? EnergyApplication
            val prefs = readLatestPrefs(app, UserPrefs())
            val data = readLatestCache(app, null)

            val mode = BackgroundModes.normalize(prefs.backgroundMode)
            var monitorStartBlocked = false
            if (mode == BackgroundModes.FOREGROUND) {
                try {
                    ContextCompat.startForegroundService(
                        appContext,
                        Intent(appContext, MonitorForegroundService::class.java)
                            .setAction(MonitorForegroundService.ACTION_START),
                    )
                    lastMonitorStartBlocked = false
                } catch (_: SecurityException) {
                    monitorStartBlocked = true
                    lastMonitorStartBlocked = true
                } catch (_: IllegalStateException) {
                    // Includes ForegroundServiceStartNotAllowedException on API 31+
                    // and background-launch restrictions on API 26-30.
                    monitorStartBlocked = true
                    lastMonitorStartBlocked = true
                } catch (_: Throwable) {
                    monitorStartBlocked = true
                    lastMonitorStartBlocked = true
                }
            } else {
                lastMonitorStartBlocked = false
                try {
                    appContext.stopService(Intent(appContext, MonitorForegroundService::class.java))
                } catch (_: Throwable) {
                    // Stopping a non-running service is best effort.
                }
            }

            // Schedules the exact alarm (Exact mode with access, or Foreground
            // fallback when service start was blocked) or the WorkManager alert
            // pulse; cancels the exact alarm when it is not needed.
            afterEvaluationLocked(
                appContext = appContext,
                prefs = prefs,
                data = data,
                nowMs = System.currentTimeMillis(),
                monitorStartBlocked = monitorStartBlocked,
            )
        }
    }

    /**
     * Re-plans the next alert/exact alarm asynchronously from the stored prefs
     * and cached snapshot. Safe to call often (for example after every refresh).
     */
    fun scheduleNextAlert(context: Context) {
        val appContext = context.applicationContext ?: context
        scope.launch {
            try {
                val app = appContext as? EnergyApplication
                val prefs = try {
                    app?.preferences?.flow?.first() ?: UserPrefs()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    UserPrefs()
                }
                val nowMs = System.currentTimeMillis()
                val data = try {
                    if (app != null) {
                        withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
                    } else {
                        null
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                afterEvaluation(appContext, prefs, data, nowMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best effort.
            }
        }
    }

    // -----------------------------------------------------------------------
    // Alert / exact-alarm planning
    // -----------------------------------------------------------------------

    /**
     * Re-plans the next alert/exact alarm from the latest stored prefs and
     * cached snapshot under [schedulingMutex]. The caller-supplied [prefs] and
     * [data] are only fallbacks when the application services are unavailable
     * or a fresh read fails.
     */
    internal suspend fun afterEvaluation(
        context: Context,
        prefs: UserPrefs,
        data: AppData?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            val appContext = context.applicationContext ?: context
            withContext(Dispatchers.IO) {
                schedulingMutex.withLock {
                    val app = appContext as? EnergyApplication
                    val latestPrefs = readLatestPrefs(app, prefs)
                    val latestData = readLatestCache(app, data)
                    afterEvaluationLocked(appContext, latestPrefs, latestData, nowMs)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    private suspend fun readLatestPrefs(app: EnergyApplication?, fallback: UserPrefs): UserPrefs {
        if (app == null) return fallback
        return try {
            app.preferences.flow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallback
        }
    }

    private suspend fun readLatestCache(app: EnergyApplication?, fallback: AppData?): AppData? {
        if (app == null) return fallback
        return try {
            withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data ?: fallback
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallback
        }
    }

    /**
     * Chooses and arms the next background trigger according to the current mode.
     * Caller must hold [schedulingMutex]:
     *  - FOREGROUND: cancels the exact alarm and keeps the WorkManager alert pulse
     *    armed as a safety net alongside the foreground service ticks;
     *  - EXACT with alarm access: schedules one exact alarm at the earlier of the
     *    next slot boundary and the next warning trigger, cancelling alert work;
     *  - BALANCED (or EXACT without access): cancels exact alarms and enqueues a
     *    unique one-time alert-pulse worker for the next warning, or cancels it
     *    when there is no upcoming warning.
     */
    private suspend fun afterEvaluationLocked(
        appContext: Context,
        prefs: UserPrefs,
        data: AppData?,
        nowMs: Long,
        monitorStartBlocked: Boolean = lastMonitorStartBlocked,
    ) {
        val mode = BackgroundModes.normalize(prefs.backgroundMode)
        val useExact = (mode == BackgroundModes.EXACT ||
            (mode == BackgroundModes.FOREGROUND && monitorStartBlocked)) &&
            EnergyNotifications.hasExactAlarmAccess(appContext)
        when {
            mode == BackgroundModes.FOREGROUND && !monitorStartBlocked -> {
                cancelExactAlarm(appContext)
                scheduleAlertWork(appContext, prefs, data, nowMs, mode)
            }
            useExact -> {
                val boundaryMs = nextBoundaryMs(nowMs)
                val nextWarning = if (data != null && prefs.notificationsEnabled) {
                    try {
                        EnergyNotifications.nextWarningTriggerAt(appContext, prefs, data, nowMs)
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
                val target = if (nextWarning != null) minOf(boundaryMs, nextWarning) else boundaryMs
                val triggerAt = target.coerceAtLeast(nowMs + EXACT_ALARM_MIN_DELAY_MS)
                if (scheduleExactAlarm(appContext, triggerAt)) {
                    cancelAlertWork(appContext)
                } else {
                    // SecurityException / revoked access: fall back to WorkManager.
                    cancelExactAlarm(appContext)
                    scheduleAlertWork(appContext, prefs, data, nowMs, mode)
                }
            }
            else -> {
                cancelExactAlarm(appContext)
                scheduleAlertWork(appContext, prefs, data, nowMs, mode)
            }
        }
    }

    /** Next Kyiv half-hour boundary (+ buffer), matching the boundary chain timing. */
    private fun nextBoundaryMs(nowMs: Long): Long {
        val now = KyivTime.now(nowMs)
        val remainingMs = (SLOT_SECONDS - now.secondsIntoSlot).coerceAtLeast(0L) * 1000L
        return nowMs + remainingMs + EXACT_ALARM_SLOT_BUFFER_MS
    }

    private fun scheduleAlertWork(
        context: Context,
        prefs: UserPrefs,
        data: AppData?,
        nowMs: Long,
        mode: String,
    ) {
        val nextWarning = if (data != null && prefs.notificationsEnabled) {
            try {
                EnergyNotifications.nextWarningTriggerAt(context, prefs, data, nowMs)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        if (nextWarning == null) {
            cancelAlertWork(context)
            return
        }
        if (lastAlertMode == mode && lastAlertTriggerAtMs == nextWarning && nextWarning > nowMs) {
            return
        }
        try {
            val appContext = context.applicationContext ?: context
            val delayMs = (nextWarning - nowMs).coerceAtLeast(ALERT_MIN_DELAY_MS)
            val request = OneTimeWorkRequestBuilder<BackgroundRefreshWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_ALERT_ONLY to true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            val operation = WorkManager.getInstance(appContext)
                .enqueueUniqueWork(UNIQUE_NEXT_ALERT, ExistingWorkPolicy.REPLACE, request)
            if (awaitOperation(operation)) {
                lastAlertTriggerAtMs = nextWarning
                lastAlertMode = mode
            }
        } catch (_: Throwable) {
            // Alert planning is best effort.
        }
    }

    private fun cancelAlertWork(context: Context) {
        if (lastAlertTriggerAtMs == ALERT_NONE) return
        try {
            val appContext = context.applicationContext ?: context
            val operation = WorkManager.getInstance(appContext)
                .cancelUniqueWork(UNIQUE_NEXT_ALERT)
            if (awaitOperation(operation)) {
                lastAlertTriggerAtMs = ALERT_NONE
                lastAlertMode = null
            }
        } catch (_: Throwable) {
            // Cancelling absent work is best effort.
        }
    }

    // -----------------------------------------------------------------------
    // Exact alarm plumbing
    // -----------------------------------------------------------------------

    private fun exactAlarmPendingIntent(context: Context): PendingIntent {
        val appContext = context.applicationContext ?: context
        val intent = Intent(appContext, ExactAlarmReceiver::class.java).apply {
            action = ExactAlarmReceiver.ACTION_EXACT_ALARM
        }
        return PendingIntent.getBroadcast(
            appContext,
            EXACT_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Returns true when the alarm was actually scheduled. */
    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleExactAlarm(context: Context, triggerAtMs: Long): Boolean {
        return try {
            if (!EnergyNotifications.hasExactAlarmAccess(context)) return false
            val appContext = context.applicationContext ?: context
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return false
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMs,
                exactAlarmPendingIntent(appContext),
            )
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun cancelExactAlarm(context: Context) {
        try {
            val appContext = context.applicationContext ?: context
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
            alarmManager.cancel(exactAlarmPendingIntent(appContext))
        } catch (_: Throwable) {
            // Cancelling absent alarms is best effort.
        }
    }
}
