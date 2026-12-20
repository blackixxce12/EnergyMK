package ua.mk.energy.app.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.notifications.EnergyNotifications

/**
 * Receives the exact slot-boundary / warning alarm scheduled in Exact mode
 * (or the fallback exact alarm when foreground-service startup was blocked).
 *
 * When the alarm is expected and exact-alarm access is still granted, hands
 * the network refresh off to WorkManager immediately, runs a fast cache-only
 * transition + warning evaluation so boundary alerts are delivered right at
 * the alarm even under Doze, and reconciles/re-arms the background mode.
 * Any exact alarm in Foreground mode is treated as the expected fallback even
 * after a process restart (the start-blocked flag is process-local).
 * Always finishes the goAsync() result once within the broadcast deadline.
 */
class ExactAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_EXACT_ALARM) return
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        val appContext = context.applicationContext ?: context
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = appContext as? EnergyApplication
                val prefs = try {
                    withTimeoutOrNull(PREFS_TIMEOUT_MS) { app?.preferences?.flow?.first() }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                val mode = prefs?.let { BackgroundModes.normalize(it.backgroundMode) }
                // In Foreground mode the exact alarm only exists as the fallback
                // when a foreground-service start was blocked. That flag is
                // process-local, so treat any Foreground exact alarm as expected
                // even after the process was restarted.
                val modeExpectsAlarm = mode == BackgroundModes.EXACT ||
                    mode == BackgroundModes.FOREGROUND
                if (prefs != null &&
                    app != null &&
                    modeExpectsAlarm &&
                    EnergyNotifications.hasExactAlarmAccess(appContext)
                ) {
                    // Hand off the network refresh to WorkManager immediately instead of
                    // running it inline inside goAsync().
                    BackgroundWork.enqueueImmediateRefreshBlocking(
                        appContext,
                        timeoutMs = ENQUEUE_TIMEOUT_MS,
                    )
                    val cached = try {
                        app.repository.loadCache().takeIf { it.ok }?.data
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    // Evaluate cached transitions and warnings immediately so the
                    // exact alarm still delivers boundary notifications on time even
                    // if the WorkManager refresh is delayed by Doze. The worker later
                    // evaluates the same state idempotently through the mutex/dedupe.
                    if (cached != null && prefs.notificationsEnabled) {
                        try {
                            withTimeoutOrNull(EVALUATION_TIMEOUT_MS) {
                                EnergyNotifications.evaluateBackground(
                                    context = app,
                                    previous = cached,
                                    current = cached,
                                    newVersions = emptyList(),
                                    nowMs = System.currentTimeMillis(),
                                )
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Best effort; the enqueued worker will also evaluate.
                        }
                    }
                    // Reconcile/re-arm the mode: retries the foreground service in
                    // Foreground mode or schedules the next exact alarm.
                    try {
                        withTimeoutOrNull(SYNC_TIMEOUT_MS) {
                            BackgroundWork.syncModeBlocking(appContext)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Best effort.
                    }
                } else {
                    withTimeoutOrNull(SYNC_TIMEOUT_MS) {
                        BackgroundWork.syncModeBlocking(appContext)
                    }
                }
            } catch (_: CancellationException) {
                // Receiver scope is never cancelled externally; ignore defensively.
            } catch (_: Throwable) {
                try {
                    withTimeoutOrNull(SYNC_TIMEOUT_MS) {
                        BackgroundWork.syncModeBlocking(appContext)
                    }
                } catch (_: CancellationException) {
                    // Ignore.
                } catch (_: Throwable) {
                    // Best effort.
                }
            } finally {
                if (finished.compareAndSet(false, true)) {
                    try {
                        pendingResult.finish()
                    } catch (_: Throwable) {
                        // Already finished.
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_EXACT_ALARM = "ua.mk.energy.app.action.EXACT_ALARM"
        private const val PREFS_TIMEOUT_MS = 1_200L
        private const val ENQUEUE_TIMEOUT_MS = 2_000L
        private const val EVALUATION_TIMEOUT_MS = 2_500L
        private const val SYNC_TIMEOUT_MS = 4_000L
    }
}
