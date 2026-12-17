package ua.mk.energy.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.widget.WidgetUpdater

/**
 * Background refresh shared by the periodic worker, the slot-boundary one-shot
 * checks and the forced immediate refresh.
 *
 * The worker never fails: a failed refresh keeps the previous cached snapshot,
 * widgets still update when possible, and the next scheduled run tries again.
 * Returning Result.success() on handled failures avoids WorkManager retry storms.
 */
class BackgroundRefreshWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? EnergyApplication ?: return Result.success()
        return try {
            runRefresh(app)
            rearmBoundaryChain(app)
            Result.success()
        } catch (ce: CancellationException) {
            // A genuinely newer worker replaced this one; let the cancellation propagate.
            throw ce
        } catch (_: Throwable) {
            // Re-arm even after an unexpected failure so the next boundary is covered.
            rearmBoundaryChain(app)
            Result.success()
        }
    }

    /**
     * Slot-boundary workers alternate unique names (A → B → A …). Only those
     * workers carry [BackgroundWork.KEY_NEXT_CHECK_NAME]; periodic and immediate
     * workers leave the existing boundary chain untouched.
     */
    private suspend fun rearmBoundaryChain(app: EnergyApplication) {
        val nextUniqueName = inputData.getString(BackgroundWork.KEY_NEXT_CHECK_NAME) ?: return
        BackgroundWork.rearmNextBoundary(
            context = app,
            nextUniqueName = nextUniqueName,
            nowMs = System.currentTimeMillis(),
        )
    }

    private suspend fun runRefresh(app: EnergyApplication) {
        val force = inputData.getBoolean(KEY_FORCE, false)
        val startedAtMs = System.currentTimeMillis()

        val prefs: UserPrefs? = try {
            app.preferences.flow.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        val previous: AppData? = try {
            withContext(Dispatchers.IO) { app.repository.loadCache() }
                .takeIf { it.ok }?.data
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }

        // Skip the network when a forced refresh was not requested and the cached
        // snapshot is still fresh. This avoids duplicate relay traffic when the
        // boundary worker fires seconds after a foreground or periodic refresh.
        val fetchedMs = KyivTime.parseIsoMillis(previous?.fetchedAt)
        val cacheIsFresh = previous != null && fetchedMs != null &&
            startedAtMs - fetchedMs < FRESH_CACHE_WINDOW_MS
        val current: AppData? = if (force || !cacheIsFresh) {
            val refreshed: AppData? = try {
                withContext(Dispatchers.IO) { app.repository.refresh() }
                    .takeIf { it.ok }?.data
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            refreshed ?: previous
        } else {
            previous
        }

        // Notifications are evaluated even without network access: the cached
        // schedule is authoritative for the current slot.
        if (current != null && prefs?.notificationsEnabled == true) {
            try {
                // Re-read the clock after a possibly slow network refresh so the
                // transition check evaluates the slot that is current right now.
                EnergyNotifications.evaluateBackground(
                    context = app,
                    previous = previous,
                    current = current,
                    nowMs = System.currentTimeMillis(),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Notification evaluation is best effort; widgets still update below.
            }
        }

        try {
            WidgetUpdater.updateAllNow(app)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Widget refresh must not prevent re-arming the next check.
        }
    }

    companion object {
        /** Input key that forces a network refresh even when the cache is fresh. */
        const val KEY_FORCE = "force"

        /** Cached snapshots younger than this are reused without hitting the network. */
        private const val FRESH_CACHE_WINDOW_MS = 5 * 60 * 1000L
    }
}
