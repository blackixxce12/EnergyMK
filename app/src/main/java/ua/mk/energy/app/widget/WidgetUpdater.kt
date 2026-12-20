package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.i18n.AppStrings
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

    /** Suspending refresh of every widget instance. Propagates cancellation. */
    suspend fun updateAllNow(context: Context) {
        try {
            updateInternal(context.applicationContext ?: context)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "Widget update failed", t)
        }
    }

    /** Suspending refresh of a single widget instance. Propagates cancellation. */
    suspend fun updateOneNow(context: Context, appWidgetId: Int) {
        try {
            updateSingleInternal(context.applicationContext ?: context, appWidgetId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "Widget update failed for $appWidgetId", t)
        }
    }

    private suspend fun updateSingleInternal(context: Context, appWidgetId: Int) {
        val app = context as? EnergyApplication ?: return
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val manager = try {
            AppWidgetManager.getInstance(context)
        } catch (t: Throwable) {
            Log.w(TAG, "AppWidgetManager is unavailable", t)
            null
        } ?: return

        val provider = try {
            manager.getAppWidgetInfo(appWidgetId)?.provider
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query widget info for $appWidgetId", t)
            null
        } ?: return

        val isStatus = provider == ComponentName(context, StatusWidgetProvider::class.java)
        val isSchedule = provider == ComponentName(context, ScheduleWidgetProvider::class.java)
        if (!isStatus && !isSchedule) return

        updateMutex.withLock {
            withContext(Dispatchers.IO) {
                val inputs = loadWidgetInputs(app)
                val s = AppStrings.forLanguage(context, inputs.prefs.language)
                val nowMs = System.currentTimeMillis()
                val config = WidgetConfigStore.load(context, appWidgetId)
                val state = resolveWidgetState(
                    context = context,
                    prefs = inputs.prefs,
                    envelope = inputs.envelope,
                    nowMs = nowMs,
                    config = config,
                    strings = s,
                )
                if (isStatus) {
                    manager.updateAppWidget(appWidgetId, WidgetRenderer.statusViews(context, state, appWidgetId))
                } else {
                    updateScheduleWidget(manager, context, appWidgetId, state)
                }
            }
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

        val statusResult = try {
            manager.getAppWidgetIds(ComponentName(context, StatusWidgetProvider::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query status widget ids", t)
            null
        }
        val statusQueryOk = statusResult != null
        val statusIds = statusResult ?: IntArray(0)

        val scheduleResult = try {
            manager.getAppWidgetIds(ComponentName(context, ScheduleWidgetProvider::class.java))
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query schedule widget ids", t)
            null
        }
        val scheduleQueryOk = scheduleResult != null
        val scheduleIds = scheduleResult ?: IntArray(0)

        // Nothing to draw: skip the preference/cache reads, prune stale state
        // when the corresponding queries succeeded, and still poke the tile.
        if (statusIds.isEmpty() && scheduleIds.isEmpty()) {
            updateMutex.withLock {
                if (scheduleQueryOk) {
                    WidgetSnapshots.retain(emptySet())
                    lastGridSignatures.clear()
                    lastGridGenerations.clear()
                }
                if (statusQueryOk && scheduleQueryOk) {
                    WidgetConfigStore.retain(context, emptySet())
                }
            }
            requestTileUpdate(context)
            return
        }

        // Serialise updates so two concurrent callers cannot publish stale state last.
        updateMutex.withLock {
            withContext(Dispatchers.IO) {
                // Preferences, strings and the cached envelope are resolved once and shared
                // by every widget instance; each instance resolves its own profile, colour
                // scheme and size on top of that snapshot.
                val inputs = loadWidgetInputs(app)
                val s = AppStrings.forLanguage(context, inputs.prefs.language)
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
                            strings = s,
                        )
                        manager.updateAppWidget(id, WidgetRenderer.statusViews(context, state, id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.w(TAG, "Unable to update status widget $id", t)
                    }
                }

                // Each schedule update carries a fresh adapter URI only when its grid
                // content actually changed so the launcher rebinds when needed without
                // needlessly tearing down the RemoteViewsService on unchanged refreshes.
                for (id in scheduleIds) {
                    try {
                        val config = WidgetConfigStore.load(context, id)
                        val state = resolveWidgetState(
                            context = context,
                            prefs = inputs.prefs,
                            envelope = inputs.envelope,
                            nowMs = nowMs,
                            config = config,
                            strings = s,
                        )
                        updateScheduleWidget(manager, context, id, state)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        Log.w(TAG, "Unable to update schedule widget $id", t)
                    }
                }
                if (scheduleQueryOk) {
                    val activeScheduleIds = scheduleIds.toSet()
                    WidgetSnapshots.retain(activeScheduleIds)
                    lastGridSignatures.keys.retainAll(activeScheduleIds)
                    lastGridGenerations.keys.retainAll(activeScheduleIds)
                }
                if (statusQueryOk && scheduleQueryOk) {
                    WidgetConfigStore.retain(context, statusIds.toSet() + scheduleIds.toSet())
                }
            }
        }
        requestTileUpdate(context)
    }

    private fun updateScheduleWidget(
        manager: AppWidgetManager,
        context: Context,
        id: Int,
        state: WidgetState,
    ) {
        val snapshot = buildGridSnapshot(state)
        val generation = generationFor(id, snapshot)
        // Publish this widget's grid snapshot (including its light flag)
        // before the launcher can bind the service for the new URI.
        WidgetSnapshots.put(id, snapshot)
        manager.updateAppWidget(id, WidgetRenderer.scheduleViews(context, state, id, generation))
        lastGridSignatures[id] = snapshot
        lastGridGenerations[id] = generation
    }

    private fun generationFor(appWidgetId: Int, snapshot: ScheduleGridSnapshot): Long {
        val existingSig = lastGridSignatures[appWidgetId]
        val existingGen = lastGridGenerations[appWidgetId]
        val snapshotPresent = WidgetSnapshots.get(appWidgetId) == snapshot
        if (existingSig == snapshot && existingGen != null && snapshotPresent) {
            return existingGen
        }
        gridGeneration += 1
        return gridGeneration
    }

    /** Quick-settings tile mirrors the active profile; best-effort only. */
    private fun requestTileUpdate(context: Context) {
        try {
            EnergyTileService.requestUpdate(context)
        } catch (_: Throwable) {
            // The tile service is optional for widget refreshes.
        }
    }

    private val lastGridSignatures = HashMap<Int, ScheduleGridSnapshot>()
    private val lastGridGenerations = HashMap<Int, Long>()

    @Volatile
    private var gridGeneration: Long = 0L
}
