package ua.mk.energy.app.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Schedules background refreshes and slot-boundary checks through WorkManager.
 * Every public call is best-effort: an unavailable WorkManager must never crash
 * the app, so all scheduling is wrapped in try/catch.
 *
 * Slot-boundary checks alternate between two unique work names (A → B → A …):
 * each worker arms the *other* name after it finishes, so it never replaces
 * itself. Scheduling is deliberately non-destructive: a chain that is already
 * ENQUEUED/RUNNING/BLOCKED is left untouched. This matters on cold process
 * starts — when Android starts the process just to run a pending boundary job,
 * Application.onCreate() runs before the worker, and replacing/cancelling that
 * job there would throw away the very boundary check the OS was about to run.
 */
object BackgroundWork {

    const val UNIQUE_PERIODIC = "energy_periodic_refresh"
    const val UNIQUE_NEXT_CHECK_A = "energy_next_slot_check_a"
    const val UNIQUE_NEXT_CHECK_B = "energy_next_slot_check_b"
    const val UNIQUE_IMMEDIATE = "energy_immediate_refresh"

    /** Input key: unique name under which the next boundary check must be armed. */
    internal const val KEY_NEXT_CHECK_NAME = "next_check_name"

    private const val PERIOD_MINUTES = 30L
    private const val FLEX_MINUTES = 5L
    private const val BACKOFF_SECONDS = 30L
    private const val SLOT_SECONDS = 1800L
    private const val MIN_REMAINING_MS = 1_000L
    private const val BOUNDARY_BUFFER_MS = 3_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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
            } catch (_: Throwable) {
                // Scheduling is best effort.
            }
        }
    }

    private fun ensureBoundaryChain(appContext: Context, nowMs: Long) {
        try {
            val manager = WorkManager.getInstance(appContext)
            val aActive = isChainActive(manager, UNIQUE_NEXT_CHECK_A)
            val bActive = isChainActive(manager, UNIQUE_NEXT_CHECK_B)
            if (aActive || bActive) return
            enqueueBoundary(
                manager = manager,
                appContext = appContext,
                uniqueName = UNIQUE_NEXT_CHECK_A,
                nextCheckName = UNIQUE_NEXT_CHECK_B,
                nowMs = nowMs,
            )
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    /**
     * Called by a boundary worker after its work completes: arms the next slot
     * check under [nextUniqueName] (the alternate of the chain that just ran).
     * Suspending and awaited inside doWork so the next check is persisted before
     * the worker returns. Never replaces an already active alternate chain.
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
                val manager = WorkManager.getInstance(appContext)
                if (isChainActive(manager, nextUniqueName)) return@withContext
                enqueueBoundary(manager, appContext, nextUniqueName, followingName, nowMs)
            }
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }

    private fun isChainActive(manager: WorkManager, uniqueName: String): Boolean = try {
        manager.getWorkInfosForUniqueWork(uniqueName).get().any { info ->
            info.state == WorkInfo.State.ENQUEUED ||
                info.state == WorkInfo.State.RUNNING ||
                info.state == WorkInfo.State.BLOCKED
        }
    } catch (_: Throwable) {
        // Unknown state: treat as active so we never cancel/replace existing work.
        true
    }

    private fun enqueueBoundary(
        manager: WorkManager,
        appContext: Context,
        uniqueName: String,
        nextCheckName: String,
        nowMs: Long,
    ) {
        val now = KyivTime.now(nowMs)
        val remainingMs = (SLOT_SECONDS - now.secondsIntoSlot) * 1000L
        val delayMs = remainingMs.coerceAtLeast(MIN_REMAINING_MS) + BOUNDARY_BUFFER_MS
        val request = OneTimeWorkRequestBuilder<BackgroundRefreshWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(KEY_NEXT_CHECK_NAME to nextCheckName))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()
        manager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, request)
    }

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
    internal fun enqueueImmediateRefreshBlocking(context: Context) {
        try {
            val appContext = context.applicationContext ?: context
            val request = OneTimeWorkRequestBuilder<BackgroundRefreshWorker>()
                .setInputData(workDataOf(BackgroundRefreshWorker.KEY_FORCE to true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
                .build()
            val operation = WorkManager.getInstance(appContext)
                .enqueueUniqueWork(UNIQUE_IMMEDIATE, ExistingWorkPolicy.REPLACE, request)
            operation.result.get()
        } catch (_: Throwable) {
            // Scheduling is best effort.
        }
    }
}
