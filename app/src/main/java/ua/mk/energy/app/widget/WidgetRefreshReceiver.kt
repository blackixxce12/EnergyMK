package ua.mk.energy.app.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ua.mk.energy.app.work.BackgroundWork

/**
 * Handles taps on the widgets' refresh button. The network refresh and the
 * follow-up widget update run in [BackgroundWork] (WorkManager), so this
 * broadcast returns quickly; goAsync() keeps the process alive until the work
 * request has been durably persisted (bounded by [REFRESH_TIMEOUT_MS]).
 */
class WidgetRefreshReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_REFRESH) return
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) {
                try {
                    pendingResult.finish()
                } catch (_: Throwable) {
                    // Already finished.
                }
            }
        }
        val appContext = context.applicationContext ?: context
        // enqueueImmediateRefreshBlocking() blocks on ListenableFuture.get(), so run a
        // parallel timer to guarantee pendingResult.finish() fires before the ANR limit.
        val timeoutJob = receiverScope.launch {
            delay(REFRESH_TIMEOUT_MS)
            Log.w(TAG, "Timed out waiting to enqueue an immediate refresh from the widget")
            finishOnce()
        }
        receiverScope.launch {
            try {
                BackgroundWork.enqueueImmediateRefreshBlocking(appContext)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to enqueue an immediate refresh from the widget", t)
            } finally {
                timeoutJob.cancel()
                finishOnce()
            }
        }
    }

    companion object {
        private const val TAG = "WidgetRefreshReceiver"
        private const val REFRESH_TIMEOUT_MS = 8_000L
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val ACTION_REFRESH = "ua.mk.energy.app.widget.ACTION_REFRESH"
    }
}
