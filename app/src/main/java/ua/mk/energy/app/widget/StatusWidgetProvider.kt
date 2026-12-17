package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Compact "power status" widget: current status for the selected queue, time
 * left in the running half-hour slot, a slot progress bar and the next change.
 *
 * Updates are dispatched through [WidgetUpdater] using goAsync() so the update
 * finishes even when the broadcast cold-starts the process for a freshly placed
 * widget or after a reboot.
 */
class StatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        runAsyncUpdate(context)
    }

    override fun onEnabled(context: Context) {
        runAsyncUpdate(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            try {
                WidgetConfigStore.remove(context, id)
            } catch (_: Throwable) {
                // Config cleanup is best effort.
            }
            WidgetSnapshots.remove(id)
        }
        super.onDeleted(context, appWidgetIds)
    }

    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        try {
            WidgetConfigStore.restore(context, oldWidgetIds, newWidgetIds)
        } catch (_: Throwable) {
            // Config migration is best effort.
        }
        super.onRestored(context, oldWidgetIds, newWidgetIds)
        runAsyncUpdate(context)
    }

    private fun runAsyncUpdate(context: Context) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext ?: context
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                WidgetUpdater.updateAllNow(appContext)
            } catch (_: Throwable) {
                // Widget updates are best effort.
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Throwable) {
                    // Already finished.
                }
            }
        }
    }
}
