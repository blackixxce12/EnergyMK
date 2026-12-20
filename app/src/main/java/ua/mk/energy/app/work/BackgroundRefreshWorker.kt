package ua.mk.energy.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import ua.mk.energy.app.EnergyApplication

/**
 * Background refresh shared by the periodic worker, the slot-boundary one-shot
 * checks, the forced immediate refresh and the alert-pulse worker.
 *
 * Three flavours are distinguished by input data:
 *  - [BackgroundWork.KEY_ALERT_ONLY] = true: cached warning pulse only, no
 *    network access ([BackgroundEngine.evaluateAlertPulse]);
 *  - [BackgroundWork.KEY_FORCE] = true: immediate forced network refresh;
 *  - [BackgroundWork.KEY_NEXT_CHECK_NAME] present: slot-boundary check, which
 *    rearms the alternate boundary chain after finishing;
 *  - otherwise: periodic refresh.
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
            // Re-arm the alternate boundary chain (or self-heal from periodic work)
            // before runWork() so cancellation mid-refresh cannot break the chain.
            try {
                rearmBoundaryChain(app)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Scheduling is best effort.
            }
            runWork(app)
            Result.success()
        } catch (ce: CancellationException) {
            // A genuinely newer worker replaced this one; let the cancellation propagate.
            throw ce
        } catch (_: Throwable) {
            Result.success()
        }
    }

    /**
     * Slot-boundary workers alternate unique names (A → B → A …). Periodic
     * workers also self-heal the periodic/boundary chain if both A and B are
     * inactive. Immediate and alert workers leave the boundary chain untouched.
     */
    private suspend fun rearmBoundaryChain(app: EnergyApplication) {
        val nextUniqueName = inputData.getString(BackgroundWork.KEY_NEXT_CHECK_NAME)
        if (nextUniqueName != null) {
            BackgroundWork.rearmNextBoundary(
                context = app,
                nextUniqueName = nextUniqueName,
                nowMs = System.currentTimeMillis(),
            )
            return
        }
        val alertOnly = inputData.getBoolean(BackgroundWork.KEY_ALERT_ONLY, false)
        val force = inputData.getBoolean(BackgroundWork.KEY_FORCE, false)
        if (!alertOnly && !force) {
            BackgroundWork.ensureScheduledBlocking(app)
        }
    }

    private suspend fun runWork(app: EnergyApplication) {
        val alertOnly = inputData.getBoolean(BackgroundWork.KEY_ALERT_ONLY, false)
        if (alertOnly) {
            try {
                BackgroundEngine.evaluateAlertPulse(app, trigger = "worker_alert")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // The alert pulse never fails the worker.
            }
            return
        }

        val nextCheckName = inputData.getString(BackgroundWork.KEY_NEXT_CHECK_NAME)
        val force = inputData.getBoolean(BackgroundWork.KEY_FORCE, false)
        val trigger = when {
            force -> "worker_immediate"
            nextCheckName != null -> "worker_boundary"
            else -> "worker_periodic"
        }
        try {
            BackgroundEngine.refreshAndEvaluate(app, trigger = trigger, force = force)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // The engine isolates its stages; any unexpected failure keeps the
            // worker successful so WorkManager does not retry in a storm.
        }
    }

    companion object {
        /** Input key that forces a network refresh even when the cache is fresh. */
        const val KEY_FORCE = BackgroundWork.KEY_FORCE
    }
}
