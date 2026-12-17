package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.tile.EnergyTileService

/**
 * Single entry point for refreshing the home-screen widgets.
 *
 * [updateAll] is safe to call from the main thread: it returns immediately and
 * performs the preference/cache reads and AppWidgetManager calls on an IO
 * coroutine. [updateAllNow] is the suspending variant awaited by background
 * workers. Neither function throws.
 */
object WidgetUpdater {

    private const val TAG = "WidgetUpdater"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val updateMutex = Mutex()

    /** Fire-and-forget refresh of every widget instance. Safe from any thread. */
    fun updateAll(context: Context) {
        val appContext = context.applicationContext ?: context
        scope.launch {
            try {
                updateInternal(appContext)
            } catch (t: Throwable) {
                Log.w(TAG, "Widget update failed", t)
            }
        }
    }

    /** Suspending refresh of every widget instance. Never throws. */
    suspend fun updateAllNow(context: Context) {
        try {
            updateInternal(context.applicationContext ?: context)
        } catch (t: Throwable) {
            Log.w(TAG, "Widget update failed", t)
        }
    }

    private suspend fun updateInternal(context: Context) {
        val app = context as? EnergyApplication ?: return
        val manager = try {
            AppWidgetManager.getInstance(context)
        } catch (t: Throwable) {
            Log.w(TAG, "AppWidgetManager is unavailable", t)
            null
        } ?: return

        val statusIds = try {
            manager.getAppWidgetIds(ComponentName(context, StatusWidgetProvider::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query status widget ids", t)
            null
        } ?: IntArray(0)

        val scheduleIds = try {
            manager.getAppWidgetIds(ComponentName(context, ScheduleWidgetProvider::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query schedule widget ids", t)
            null
        } ?: IntArray(0)

        // Nothing to draw: skip the preference/cache reads entirely, but still
        // poke the quick-settings tile so it refreshes along with the data.
        if (statusIds.isEmpty() && scheduleIds.isEmpty()) {
            requestTileUpdate(context)
            return
        }

        // Serialise updates so two concurrent callers cannot publish stale state last.
        updateMutex.withLock {
            withContext(Dispatchers.IO) {
                // Preferences and the cached envelope are read once and shared by
                // every widget instance; each instance resolves its own profile,
                // colour scheme and size on top of that snapshot.
                val inputs = loadWidgetInputs(app)
                val nowMs = System.currentTimeMillis()

                for (id in statusIds) {
                    try {
                        val config = WidgetConfigStore.load(context, id)
                        val state = resolveWidgetState(
                            context = context,
                            prefs = inputs.prefs,
                            envelope = inputs.envelope,
                            nowMs = nowMs,
                            config = config,
                        )
                        manager.updateAppWidget(id, WidgetRenderer.statusViews(context, state, id))
                    } catch (t: Throwable) {
                        Log.w(TAG, "Unable to update status widget $id", t)
                    }
                }

                // Each schedule update carries a fresh adapter URI so the launcher rebinds
                // the grid RemoteViewsService and reloads its data as part of the same
                // updateAppWidget transaction. A separate notifyAppWidgetViewDataChanged
                // call is intentionally avoided: some OEM launchers re-apply the previous
                // RemoteViews snapshot when it arrives right after the update, leaving
                // every outer text of the schedule widget stale.
                gridGeneration += 1
                val generation = gridGeneration
                for (id in scheduleIds) {
                    try {
                        val config = WidgetConfigStore.load(context, id)
                        val state = resolveWidgetState(
                            context = context,
                            prefs = inputs.prefs,
                            envelope = inputs.envelope,
                            nowMs = nowMs,
                            config = config,
                        )
                        // Publish this widget's grid snapshot (including its light flag)
                        // before the launcher can bind the service for the new URI.
                        WidgetSnapshots.put(id, buildGridSnapshot(state))
                        manager.updateAppWidget(id, WidgetRenderer.scheduleViews(context, state, id, generation))
                    } catch (t: Throwable) {
                        Log.w(TAG, "Unable to update schedule widget $id", t)
                    }
                }
                // Drop snapshots of schedule widgets that no longer exist.
                WidgetSnapshots.retain(scheduleIds.toSet())
            }
        }
        requestTileUpdate(context)
    }

    /** Quick-settings tile mirrors the active profile; best-effort only. */
    private fun requestTileUpdate(context: Context) {
        try {
            EnergyTileService.requestUpdate(context)
        } catch (_: Throwable) {
            // The tile service is optional for widget refreshes.
        }
    }

    @Volatile
    private var gridGeneration: Long = 0L
}
