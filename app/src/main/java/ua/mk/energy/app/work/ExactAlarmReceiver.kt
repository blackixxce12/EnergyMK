package ua.mk.energy.app.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.notifications.EnergyNotifications

/**
 * Receives the exact slot-boundary / warning alarm scheduled in Exact mode.
 *
 * When the mode is still Exact and exact-alarm access is still granted, runs
 * the full background refresh pipeline with trigger `exact_alarm`. Otherwise
 * (mode changed, access revoked, anything unexpected) reconciles the background
 * mechanisms so the app falls back to WorkManager / the foreground service.
 * Always finishes the goAsync() result.
 */
class ExactAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext ?: context
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = appContext as? EnergyApplication
                val mode = try {
                    app?.preferences?.flow?.first()
                        ?.let { BackgroundModes.normalize(it.backgroundMode) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                if (mode == BackgroundModes.EXACT && EnergyNotifications.hasExactAlarmAccess(appContext)) {
                    try {
                        BackgroundEngine.refreshAndEvaluate(
                            context = appContext,
                            trigger = "exact_alarm",
                            force = false,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: SecurityException) {
                        // Exact-alarm access was revoked mid-flight: reconcile modes.
                        try {
                            BackgroundWork.syncModeBlocking(appContext)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Best effort.
                        }
                    } catch (_: Throwable) {
                        try {
                            BackgroundWork.syncModeBlocking(appContext)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Best effort.
                        }
                    }
                } else {
                    BackgroundWork.syncModeBlocking(appContext)
                }
            } catch (_: CancellationException) {
                // Receiver scope is never cancelled externally; ignore defensively.
            } catch (_: Throwable) {
                try {
                    BackgroundWork.syncModeBlocking(appContext)
                } catch (ce: CancellationException) {
                    // Ignore.
                } catch (_: Throwable) {
                    // Best effort.
                }
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Throwable) {
                    // Already finished.
                }
            }
        }
    }

    companion object {
        const val ACTION_EXACT_ALARM = "ua.mk.energy.app.action.EXACT_ALARM"
    }
}
