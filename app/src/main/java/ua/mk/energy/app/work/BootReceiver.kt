package ua.mk.energy.app.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reconciles background scheduling after boot, app update/replacement, a
 * device clock/time-zone change or an exact-alarm permission change. The periodic worker + boundary chain are
 * re-ensured, and the configured mode (exact alarm or foreground monitor
 * service) is restored. Uses goAsync() so the work is persisted before the
 * process can be killed.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in HANDLED_ACTIONS) return
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        val appContext = context.applicationContext ?: context
        val forceRebaseBoundary = action == Intent.ACTION_TIME_CHANGED
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(SYNC_TIMEOUT_MS) {
                    BackgroundWork.syncModeBlocking(
                        appContext,
                        forceRebaseBoundary = forceRebaseBoundary,
                    )
                }
            } catch (_: CancellationException) {
                // Receiver scope is never cancelled externally; ignore defensively.
            } catch (_: Throwable) {
                // Reconciliation is best effort.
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
        private const val SYNC_TIMEOUT_MS = 8_000L
        private const val ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

        private val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
