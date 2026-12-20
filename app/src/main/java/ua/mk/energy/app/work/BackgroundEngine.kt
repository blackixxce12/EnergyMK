package ua.mk.energy.app.work

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.BuildConfig
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.Envelope
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategoryLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.data.DiagnosticsStore
import ua.mk.energy.app.data.RefreshAttempt
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.export.CalendarSyncManager
import ua.mk.energy.app.history.NewHistoryVersion
import ua.mk.energy.app.history.ScheduleHistoryStore
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.notifications.profileDisplayName
import ua.mk.energy.app.notifications.resolveProfileQueue
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.widget.WidgetUpdater

/**
 * Orchestrates background refreshes for every trigger (WorkManager periodic,
 * boundary and alert workers, exact alarms, foreground-service ticks).
 *
 * One refresh performs: cache freshness check -> network refresh (unless cache
 * is fresh and [force] is false) -> diagnostics record -> schedule-history
 * snapshot -> notification evaluation -> widget/tile update -> next alert/exact
 * alarm planning. Each stage is isolated so a failure in one (notifications,
 * widgets, history) never skips the others.
 */
object BackgroundEngine {

    data class EngineOutcome(val data: AppData?, val refreshed: Boolean, val ok: Boolean)

    data class MonitorSnapshot(val body: String, val shouldContinue: Boolean)

    private data class ForegroundDispatchKey(
        val slotKey: String,
        val fetchedAt: String?,
        val revisionAt: String?,
        val activeProfileId: String,
        val language: String,
        val notificationsEnabled: Boolean,
        val mode: String,
    )

    private const val FRESH_CACHE_WINDOW_MS = 5 * 60 * 1000L
    private const val FOREGROUND_REFRESH_AGE_MS = 10 * 60 * 1000L
    private const val FOREGROUND_WIDGET_REFRESH_MS = 25 * 1000L
    private const val MAX_CLOCK_SKEW_MS = 5 * 60 * 1000L
    private const val RUNTIME_PREFS = "energy_bg_runtime"
    private const val KEY_LAST_SLOT = "last_slot_key"
    private const val KEY_LAST_ATTEMPT = "last_attempt_ms"

    @Volatile
    private var lastForegroundDispatch: ForegroundDispatchKey? = null

    /** Last time foreground ticks refreshed widgets (minutes-left/progress change intra-slot). */
    @Volatile
    private var lastForegroundWidgetRefreshMs: Long = 0L

    /**
     * Refreshes the schedule when needed (or always with [force]) and runs the
     * full background evaluation pipeline for [trigger]. Never throws except for
     * coroutine cancellation.
     */
    suspend fun refreshAndEvaluate(context: Context, trigger: String, force: Boolean): EngineOutcome {
        val app = context.applicationContext as? EnergyApplication
            ?: return EngineOutcome(null, refreshed = false, ok = false)
        val prefs = try {
            app.preferences.flow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            UserPrefs()
        }

        val startedMs = System.currentTimeMillis()
        val previous = try {
            withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val fetchedMs = KyivTime.parseIsoMillis(previous?.fetchedAt)
        val ageMs = fetchedMs?.let { startedMs - it }
        val cacheFresh = previous != null && ageMs != null &&
            ageMs in -MAX_CLOCK_SKEW_MS until FRESH_CACHE_WINDOW_MS

        var current: AppData? = null
        var ok = false
        var refreshed = false

        // cacheFresh is false whenever previous is null, so this also covers the
        // "no cached snapshot yet" case.
        if (force || !cacheFresh) {
            val startedAt = System.currentTimeMillis()
            var failure: Throwable? = null
            var reusedFreshCache: AppData? = null
            val result: Envelope? = try {
                withContext(Dispatchers.IO) {
                    RefreshGate.mutex.withLock {
                        if (!force) {
                            val latest = try {
                                app.repository.loadCache().takeIf { it.ok }?.data
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                null
                            }
                            val latestFetchedMs = KyivTime.parseIsoMillis(latest?.fetchedAt)
                            val checkNowMs = System.currentTimeMillis()
                            val latestAgeMs = latestFetchedMs?.let { checkNowMs - it }
                            if (latest != null && latestAgeMs != null &&
                                latestAgeMs in -MAX_CLOCK_SKEW_MS until FRESH_CACHE_WINDOW_MS
                            ) {
                                reusedFreshCache = latest
                                return@withLock null
                            }
                        }
                        app.repository.refresh()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failure = t
                null
            }
            val finishedAt = System.currentTimeMillis()
            val durationMs = (finishedAt - startedAt).coerceAtLeast(0L)
            val reused = reusedFreshCache
            val freshData = if (result != null && result.ok) result.data else null

            if (reused != null) {
                // Another refresh populated a fresh cache while we waited for the gate.
                current = reused
                ok = true
                refreshed = false
                try {
                    EnergyNotifications.evaluateBackground(
                        context = app,
                        previous = reused,
                        current = reused,
                        newVersions = emptyList(),
                        nowMs = System.currentTimeMillis(),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Notification evaluation is best effort.
                }
            } else if (result != null && freshData != null) {
                recordDiagnostics(
                    app,
                    RefreshAttempt(
                        timestampMs = finishedAt,
                        trigger = trigger,
                        ok = true,
                        transport = result.transport.ifBlank { freshData.transport },
                        fromCache = false,
                        errorCode = null,
                        errorRaw = null,
                        durationMs = durationMs,
                        fetchedAt = freshData.fetchedAt,
                        revisionAt = freshData.revisionAt,
                        warningsCount = freshData.warnings.size,
                        appVersion = BuildConfig.VERSION_NAME,
                    ),
                )
                val changes = recordHistory(app, freshData, finishedAt)
                current = freshData
                ok = true
                refreshed = true
                try {
                    EnergyNotifications.evaluateBackground(
                        context = app,
                        previous = previous,
                        current = freshData,
                        newVersions = changes,
                        nowMs = System.currentTimeMillis(),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Notification evaluation is best effort.
                }
                if (changes.isNotEmpty()) {
                    try {
                        val latestPrefs = try {
                            app.preferences.flow.first()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            prefs
                        }
                        withContext(Dispatchers.IO) {
                            CalendarSyncManager.autoSyncIfNeeded(app, latestPrefs, freshData)
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Calendar resync is best effort and must not fail the refresh.
                    }
                }
            } else {
                recordDiagnostics(
                    app,
                    RefreshAttempt(
                        timestampMs = finishedAt,
                        trigger = trigger,
                        ok = false,
                        transport = result?.transport?.ifBlank { "none" } ?: "none",
                        fromCache = result?.fromCache ?: false,
                        errorCode = result?.errorCode ?: if (failure != null) "internal" else null,
                        errorRaw = result?.error ?: failure?.message,
                        durationMs = durationMs,
                        fetchedAt = previous?.fetchedAt,
                        revisionAt = previous?.revisionAt,
                        warningsCount = 0,
                        appVersion = BuildConfig.VERSION_NAME,
                    ),
                )
                // Another refresh (foreground or background) may have updated the
                // cache while this failed attempt was waiting for / holding the gate.
                // Re-read the latest snapshot and evaluate it against itself so a
                // stale `previous` can never fabricate a transition notification.
                val latestCache = try {
                    withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                val fallback = latestCache ?: previous ?: result?.data
                current = fallback
                if (fallback != null) {
                    // Offline/degraded run: evaluate the cached schedule so
                    // transitions and warnings are still announced on time.
                    try {
                        EnergyNotifications.evaluateBackground(
                            context = app,
                            previous = fallback,
                            current = fallback,
                            newVersions = emptyList(),
                            nowMs = System.currentTimeMillis(),
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Notification evaluation is best effort.
                    }
                }
            }
        } else {
            current = previous
            ok = true
            refreshed = false
            try {
                EnergyNotifications.evaluateBackground(
                    context = app,
                    previous = previous,
                    current = previous,
                    newVersions = emptyList(),
                    nowMs = System.currentTimeMillis(),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Notification evaluation is best effort.
            }
        }

        try {
            WidgetUpdater.updateAllNow(app)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Widget refresh must not skip alert planning.
        }
        try {
            BackgroundWork.afterEvaluation(app, prefs, current, System.currentTimeMillis())
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Scheduling the next alert must never fail the refresh.
        }

        return EngineOutcome(data = current, refreshed = refreshed, ok = ok)
    }

    /**
     * Lightweight alert-only pulse: evaluates advance warnings against the
     * cached schedule without any network access, refreshes widgets/tile and
     * re-plans the next alert/exact alarm.
     */
    suspend fun evaluateAlertPulse(context: Context, trigger: String): EngineOutcome {
        val app = context.applicationContext as? EnergyApplication
            ?: return EngineOutcome(null, refreshed = false, ok = false)
        val prefs = try {
            app.preferences.flow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return EngineOutcome(null, refreshed = false, ok = false)
        }
        val data = try {
            withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        val nowMs = System.currentTimeMillis()
        if (data != null && prefs.notificationsEnabled) {
            try {
                EnergyNotifications.evaluateAlerts(app, data, nowMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Alert evaluation is best effort.
            }
        }
        try {
            WidgetUpdater.updateAllNow(app)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Widget refresh is best effort.
        }
        try {
            BackgroundWork.afterEvaluation(app, prefs, data, nowMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Scheduling the next alert is best effort.
        }
        return EngineOutcome(data = data, refreshed = false, ok = data != null)
    }

    /**
     * One tick of the foreground-service monitor. Refreshes when the cache is
     * missing/stale (>= 10 min) or the Kyiv half-hour slot changed; otherwise
     * evaluates alerts and updates widgets/tile. Returns the body for the
     * ongoing monitor notification and whether the service should keep running.
     */
    suspend fun foregroundTick(context: Context): MonitorSnapshot {
        val app = context.applicationContext as? EnergyApplication
            ?: return MonitorSnapshot("", shouldContinue = false)
        val prefs = try {
            app.preferences.flow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return MonitorSnapshot("", shouldContinue = false)
        }
        if (prefs.backgroundMode != BackgroundModes.FOREGROUND) {
            lastForegroundDispatch = null
            lastForegroundWidgetRefreshMs = 0L
            return MonitorSnapshot("", shouldContinue = false)
        }

        val nowMs = System.currentTimeMillis()
        val now = KyivTime.now(nowMs)
        val runtime = try {
            app.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        }
        val data = try {
            withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        val lastSlotKey = try {
            runtime?.getString(KEY_LAST_SLOT, "").orEmpty()
        } catch (_: Throwable) {
            ""
        }
        val lastAttemptMs = try {
            runtime?.getLong(KEY_LAST_ATTEMPT, 0L) ?: 0L
        } catch (_: Throwable) {
            0L
        }
        val slotKey = "${now.date}|${now.slotIndex}"
        val fetchedMs = KyivTime.parseIsoMillis(data?.fetchedAt)
        val ageMs = if (data != null && fetchedMs != null && nowMs >= fetchedMs - MAX_CLOCK_SKEW_MS) {
            nowMs - fetchedMs
        } else {
            null
        }
        val retryDue = nowMs < lastAttemptMs - MAX_CLOCK_SKEW_MS ||
            nowMs - lastAttemptMs >= FOREGROUND_REFRESH_AGE_MS
        val shouldRefresh = slotKey != lastSlotKey ||
            ((data == null || ageMs == null || ageMs >= FOREGROUND_REFRESH_AGE_MS) && retryDue)

        var current = data
        val activeProfile = prefs.activeProfile()
        if (shouldRefresh) {
            saveLastAttempt(runtime, nowMs)
            val outcome = try {
                refreshAndEvaluate(app, trigger = "foreground_service", force = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            saveLastSlot(runtime, slotKey)
            if (outcome?.data != null) current = outcome.data
            if (outcome != null) {
                lastForegroundDispatch = ForegroundDispatchKey(
                    slotKey = slotKey,
                    fetchedAt = current?.fetchedAt,
                    revisionAt = current?.revisionAt,
                    activeProfileId = activeProfile.id,
                    language = prefs.language,
                    notificationsEnabled = prefs.notificationsEnabled,
                    mode = prefs.backgroundMode,
                )
                // refreshAndEvaluate already refreshed widgets and re-planned alerts.
                lastForegroundWidgetRefreshMs = System.currentTimeMillis()
            }
        } else {
            // Fresh cache: always evaluate warning windows; skip redundant
            // WorkManager alert planning when state is unchanged, but keep
            // refreshing time-dependent widgets (minutes left / slot progress)
            // on each ~30 s tick even while the slot key is unchanged.
            val cached = data
            if (prefs.notificationsEnabled && cached != null) {
                try {
                    EnergyNotifications.evaluateAlerts(app, cached, nowMs)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Alert evaluation is best effort.
                }
            }
            val dispatchKey = ForegroundDispatchKey(
                slotKey = slotKey,
                fetchedAt = cached?.fetchedAt,
                revisionAt = cached?.revisionAt,
                activeProfileId = activeProfile.id,
                language = prefs.language,
                notificationsEnabled = prefs.notificationsEnabled,
                mode = prefs.backgroundMode,
            )
            val stateChanged = dispatchKey != lastForegroundDispatch
            if (stateChanged) {
                try {
                    BackgroundWork.afterEvaluation(app, prefs, cached, nowMs)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Scheduling the next alert is best effort.
                }
                lastForegroundDispatch = dispatchKey
            }
            val widgetDue = stateChanged ||
                lastForegroundWidgetRefreshMs == 0L ||
                nowMs < lastForegroundWidgetRefreshMs ||
                nowMs - lastForegroundWidgetRefreshMs >= FOREGROUND_WIDGET_REFRESH_MS
            if (widgetDue) {
                try {
                    WidgetUpdater.updateAllNow(app)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Widget refresh is best effort.
                }
                lastForegroundWidgetRefreshMs = nowMs
            }
        }

        val s = AppStrings.forLanguage(app, prefs.language)
        val profile = activeProfile
        val profileName = profileDisplayName(profile, s)
        val queue = current?.let { resolveProfileQueue(profile, it) }
        val day = current?.days?.firstOrNull { it.date == now.date && it.hasSchedule }
        val fallbackQueueName = profile.queueName.trim().ifBlank {
            prefs.selectedQueue.ifBlank { UserPrefs.DEFAULT_QUEUE }
        }
        val body = when {
            current == null -> s.raw(R.string.ne_monitor_body_no_data)
            day != null && queue != null -> {
                val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
                val code = day.statusesFor(queue.id).getOrNull(slotIndex) ?: Statuses.ON
                s.raw(
                    R.string.ne_monitor_body,
                    profileName,
                    queue.name,
                    statusCategoryLabel(s, code),
                    now.currentSlotRange,
                )
            }
            else -> s.raw(
                R.string.ne_monitor_body_no_schedule,
                profileName,
                queue?.name ?: fallbackQueueName,
            )
        }
        return MonitorSnapshot(body = body, shouldContinue = true)
    }

    private fun saveLastSlot(runtime: SharedPreferences?, slotKey: String) {
        if (runtime == null) return
        try {
            runtime.edit(commit = true) { putString(KEY_LAST_SLOT, slotKey) }
        } catch (_: Throwable) {
            // Runtime marker is an optimization only.
        }
    }

    private fun saveLastAttempt(runtime: SharedPreferences?, attemptMs: Long) {
        if (runtime == null) return
        try {
            runtime.edit(commit = true) { putLong(KEY_LAST_ATTEMPT, attemptMs) }
        } catch (_: Throwable) {
            // Runtime marker is an optimization only.
        }
    }

    private suspend fun recordDiagnostics(context: Context, attempt: RefreshAttempt) =
        withContext(Dispatchers.IO) {
            try {
                DiagnosticsStore.record(context, attempt)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Diagnostics must never break a refresh.
            }
        }

    private suspend fun recordHistory(
        context: Context,
        data: AppData,
        capturedAtMs: Long,
    ): List<NewHistoryVersion> = withContext(Dispatchers.IO) {
        val sharedStore = try {
            ((context.applicationContext ?: context) as? EnergyApplication)?.historyStore
        } catch (_: Throwable) {
            null
        }
        if (sharedStore != null) {
            return@withContext try {
                sharedStore.recordSnapshot(data, capturedAtMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
        }
        var fallbackStore: ScheduleHistoryStore? = null
        try {
            val created = ScheduleHistoryStore(context)
            fallbackStore = created
            created.recordSnapshot(data, capturedAtMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        } finally {
            try {
                fallbackStore?.close()
            } catch (_: Throwable) {
                // Closing the helper is best effort.
            }
        }
    }
}
