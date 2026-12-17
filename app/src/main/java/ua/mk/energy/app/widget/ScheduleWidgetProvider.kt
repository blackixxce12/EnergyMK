package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * "Day schedule" widget: summary durations, the 48-slot half-hour grid backed
 * by [ScheduleWidgetService], a legend and the last update time.
 *
 * Updates are dispatched through [WidgetUpdater] using goAsync() so the update
 * finishes even when the broadcast cold-starts the process for a freshly placed
 * widget or after a reboot.
 */
class ScheduleWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        runAsyncUpdate(context)
    }

    override fun onEnabled(context: Context) {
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
