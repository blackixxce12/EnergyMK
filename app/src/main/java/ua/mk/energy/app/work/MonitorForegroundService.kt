package ua.mk.energy.app.work

import android.app.Notification
import android.app.NotificationManager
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
 * first tick completes. Duplicate start commands keep an active tick loop
 * running instead of restarting it unnecessarily.
 */
class MonitorForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wakeLockLock = Any()
    private var tickJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var destroyed = false

    @Volatile
    private var currentStrings: AppStrings? = null

    @Volatile
    private var currentLanguage: String = AppLanguage.UK

    @Volatile
    private var lastChannelLanguage: String? = null

    @Volatile
    private var currentBody: String = ""

    @Volatile
    private var lastPostedBody: String? = null

    @Volatile
    private var lastPostedLanguage: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val s = AppStrings.forLanguage(this, AppLanguage.UK)
            currentStrings = s
            currentLanguage = AppLanguage.UK
            currentBody = lastBody ?: s.raw(R.string.ne_monitor_placeholder)
            ensureChannelsIfMissing(s)
        } catch (_: Throwable) {
            // Channels are retried in onStartCommand and the tick loop.
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            destroyed = true
            tickJob?.cancel()
            tickJob = null
            releaseWakeLock(clear = true)
            stopSelf()
            return START_NOT_STICKY
        }
        val initialBody: String
        try {
            val s = currentStrings
                ?: AppStrings.forLanguage(this, AppLanguage.UK).also {
                    currentStrings = it
                    currentLanguage = AppLanguage.UK
                }
            ensureChannelsIfMissing(s)
            initialBody = currentBody.ifBlank { s.raw(R.string.ne_monitor_placeholder) }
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
            lastPostedBody = initialBody
            lastPostedLanguage = currentLanguage
            BackgroundWork.markMonitorRunning()
        } catch (_: Throwable) {
            // Without a foreground notification the service must not keep running.
            stopSelf()
            return START_NOT_STICKY
        }

        destroyed = false
        // Foreground mode promises 30-second checks even with the screen off, so
        // keep the partial WakeLock held between ticks and refresh its timeout
        // on every loop iteration (released in onDestroy/ACTION_STOP).
        acquireWakeLock()
        // Avoid cancelling and restarting an already-active tick loop on duplicate ACTION_START.
        if (tickJob?.isActive != true) {
            tickJob = serviceScope.launch { runTickLoop() }
        }
        return START_STICKY
    }

    private suspend fun runTickLoop() {
        // Align channel names and notification language with the stored app language.
        try {
            val (language, s) = resolveStrings()
            if (lastChannelLanguage != language) {
                EnergyNotifications.createChannels(this, s)
                lastChannelLanguage = language
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Keep the default strings.
        }

        while (!destroyed) {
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
            val language = try {
                val (lang, s) = resolveStrings()
                if (lastChannelLanguage != lang) {
                    EnergyNotifications.createChannels(this, s)
                    lastChannelLanguage = lang
                }
                lang
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                currentLanguage
            }
            val bodyToPost = currentBody.ifBlank {
                (currentStrings ?: AppStrings.forLanguage(this, AppLanguage.UK))
                    .raw(R.string.ne_monitor_placeholder)
            }
            if (bodyToPost != lastPostedBody || language != lastPostedLanguage) {
                if (postMonitorUpdate(bodyToPost)) {
                    lastPostedBody = bodyToPost
                    lastPostedLanguage = language
                }
            }
            // Refresh the WakeLock timeout before sleeping; without holding it
            // across the delay, deep sleep pauses the loop and breaks the 30 s cadence.
            acquireWakeLock()
            delay(TICK_INTERVAL_MS)
        }
    }

    /** Create channels before reading DataStore only if missing, preserving localized names. */
    private fun ensureChannelsIfMissing(strings: AppStrings) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(EnergyNotifications.MONITOR_CHANNEL_ID) == null) {
            EnergyNotifications.createChannels(this, strings)
        }
    }

    /** Best effort: a missing WAKE_LOCK permission must not break the service. */
    private fun acquireWakeLock() { // refreshed every tick while the service is active
        synchronized(wakeLockLock) {
            if (destroyed) return
            try {
                val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                    ?.also {
                        it.setReferenceCounted(false)
                        wakeLock = it
                    }
                lock?.acquire(WAKE_LOCK_TIMEOUT_MS)
            } catch (_: Throwable) {
                // Wake lock is an optimization only.
            }
        }
    }

    private fun releaseWakeLock(clear: Boolean) {
        synchronized(wakeLockLock) {
            try {
                wakeLock?.let { lock ->
                    if (lock.isHeld) lock.release()
                }
            } catch (_: Throwable) {
                // Releasing an already-released/revoked wake lock is best effort.
            } finally {
                if (clear) wakeLock = null
            }
        }
    }

    private suspend fun resolveStrings(): Pair<String, AppStrings> {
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
        val cached = currentStrings
        val s = if (cached != null && currentLanguage == language) {
            cached
        } else {
            AppStrings.forLanguage(this, language).also {
                currentStrings = it
                currentLanguage = language
            }
        }
        return language to s
    }

    private fun postMonitorUpdate(body: String): Boolean {
        return try {
            val text = body.ifBlank {
                (currentStrings ?: AppStrings.forLanguage(this, AppLanguage.UK))
                    .raw(R.string.ne_monitor_placeholder)
            }
            NotificationManagerCompat.from(this)
                .notify(MONITOR_NOTIFICATION_ID, buildNotification(text))
            true
        } catch (_: SecurityException) {
            // Notification permission revoked: the foreground service keeps running.
            false
        } catch (_: Throwable) {
            // Updating the monitor notification must never kill the service.
            false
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
        destroyed = true
        tickJob?.cancel()
        tickJob = null
        releaseWakeLock(clear = true)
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
