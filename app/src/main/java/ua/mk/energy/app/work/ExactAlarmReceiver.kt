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
 * warning check so the current warning is marked before re-arming, and plans
 * the next boundary/warning alarm. Otherwise reconciles background modes.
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
                val modeExpectsAlarm = mode == BackgroundModes.EXACT ||
                    (mode == BackgroundModes.FOREGROUND && BackgroundWork.isMonitorStartBlocked())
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
                    // Cache-only alert check avoids re-arming the same unwarned run at +1s.
                    if (cached != null && prefs.notificationsEnabled) {
                        try {
                            withTimeoutOrNull(ALERT_TIMEOUT_MS) {
                                EnergyNotifications.evaluateAlerts(app, cached, System.currentTimeMillis())
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Best effort; the enqueued worker will also evaluate alerts.
                        }
                    }
                    try {
                        withTimeoutOrNull(REARM_TIMEOUT_MS) {
                            BackgroundWork.afterEvaluation(
                                appContext,
                                prefs,
                                cached,
                                System.currentTimeMillis(),
                            )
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
        private const val PREFS_TIMEOUT_MS = 1_500L
        private const val ENQUEUE_TIMEOUT_MS = 3_000L
        private const val ALERT_TIMEOUT_MS = 2_000L
        private const val REARM_TIMEOUT_MS = 2_500L
        private const val SYNC_TIMEOUT_MS = 5_000L
    }
}
