package ua.mk.energy.app.work

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications

/**
 * Foreground monitor for the "Foreground service" background mode. Keeps a
 * low-importance, silent ongoing notification on [EnergyNotifications.MONITOR_CHANNEL_ID]
 * with the live status of the active profile, and ticks [BackgroundEngine.foregroundTick]
 * immediately and then every 30 seconds while the mode is still Foreground.
 *
 * The service starts in the foreground within onStartCommand (well inside the
 * 5-second ANR window) using a placeholder body and updates it as soon as the
 * first tick completes. Duplicate start commands cancel the previous tick job
 * and restart the loop cleanly.
 */
class MonitorForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var currentStrings: AppStrings? = null

    @Volatile
    private var currentBody: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val s = AppStrings.forLanguage(this, AppLanguage.UK)
            currentStrings = s
            currentBody = lastBody ?: s.raw(R.string.ne_monitor_placeholder)
            EnergyNotifications.createChannels(this, s)
        } catch (_: Throwable) {
            // Channels are retried in onStartCommand and the tick loop.
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            tickJob?.cancel()
            tickJob = null
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val s = currentStrings
                ?: AppStrings.forLanguage(this, AppLanguage.UK).also { currentStrings = it }
            EnergyNotifications.createChannels(this, s)
            val initialBody = currentBody.ifBlank { s.raw(R.string.ne_monitor_placeholder) }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            ServiceCompat.startForeground(
                this,
                MONITOR_NOTIFICATION_ID,
                buildNotification(initialBody),
                type,
            )
        } catch (_: Throwable) {
            // Without a foreground notification the service must not keep running.
            stopSelf()
            return START_NOT_STICKY
        }

        // Keep the CPU awake between 30-second ticks while monitoring. The
        // timeout is refreshed on every loop iteration and the lock is released
        // in onDestroy, so a killed service can never leak it indefinitely.
        refreshWakeLock()

        // A repeated start command restarts the loop without duplicating it.
        tickJob?.cancel()
        tickJob = serviceScope.launch { runTickLoop() }
        return START_STICKY
    }

    private suspend fun runTickLoop() {
        // Align channel names and notification language with the stored app language.
        try {
            val s = resolveStrings()
            currentStrings = s
            EnergyNotifications.createChannels(this, s)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Keep the default strings.
        }

        while (true) {
            val snapshot = try {
                BackgroundEngine.foregroundTick(this)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep the previous body and retry on the next tick.
                null
            }
            if (snapshot != null && !snapshot.shouldContinue) {
                stopSelf()
                break
            }
            if (snapshot != null && snapshot.body.isNotBlank()) {
                currentBody = snapshot.body
                lastBody = snapshot.body
            }
            // Follow in-app language switches without waiting for a service restart.
            try {
                currentStrings = resolveStrings()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep the previous strings.
            }
            postMonitorUpdate(currentBody)
            refreshWakeLock()
            delay(TICK_INTERVAL_MS)
        }
    }

    /** Best effort: a missing WAKE_LOCK permission must not break the service. */
    private fun refreshWakeLock() {
        try {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                ?.also {
                    it.setReferenceCounted(false)
                    wakeLock = it
                }
            lock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (_: Throwable) {
            // Wake lock is an optimization only; release is attempted in onDestroy.
        }
    }

    private suspend fun resolveStrings(): AppStrings {
        val app = applicationContext as? EnergyApplication
        val language = if (app != null) {
            try {
                app.preferences.flow.first().language
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                AppLanguage.UK
            }
        } else {
            AppLanguage.UK
        }
        return AppStrings.forLanguage(this, language)
    }

    private fun postMonitorUpdate(body: String) {
        try {
            val text = body.ifBlank {
                (currentStrings ?: AppStrings.forLanguage(this, AppLanguage.UK))
                    .raw(R.string.ne_monitor_placeholder)
            }
            NotificationManagerCompat.from(this)
                .notify(MONITOR_NOTIFICATION_ID, buildNotification(text))
        } catch (_: SecurityException) {
            // Notification permission revoked: the foreground service keeps running.
        } catch (_: Throwable) {
            // Updating the monitor notification must never kill the service.
        }
    }

    private fun buildNotification(body: String): Notification {
        val s = currentStrings ?: AppStrings.forLanguage(this, AppLanguage.UK)
        val builder = NotificationCompat.Builder(this, EnergyNotifications.MONITOR_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ms_bolt_fill)
            .setContentTitle(s.raw(R.string.ne_monitor_title))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setSilent(true)
        try {
            val contentIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setContentIntent(contentIntent)
        } catch (_: Throwable) {
            // Content intent is optional for the ongoing notification.
        }
        return builder.build()
    }

    override fun onDestroy() {
        tickJob?.cancel()
        tickJob = null
        try {
            wakeLock?.let { lock ->
                if (lock.isHeld) lock.release()
            }
        } catch (_: Throwable) {
            // Releasing an already-released/revoked wake lock is best effort.
        }
        wakeLock = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {
            // Already detached from the foreground.
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ua.mk.energy.app.action.MONITOR_START"
        const val ACTION_STOP = "ua.mk.energy.app.action.MONITOR_STOP"
        const val MONITOR_NOTIFICATION_ID = 9100
        private const val WAKE_LOCK_TAG = "EnergyMK:monitor"
        private const val TICK_INTERVAL_MS = 30_000L
        /** Refreshed every tick; keeps the lock at most five minutes after a kill. */
        private const val WAKE_LOCK_TIMEOUT_MS = 5 * 60 * 1000L

        /** Last rendered monitor body, reused for faster restarts within one process. */
        @Volatile
        private var lastBody: String? = null
    }
}
