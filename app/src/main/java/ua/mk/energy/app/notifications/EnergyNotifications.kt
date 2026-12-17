package ua.mk.energy.app.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusCategoryLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Notification engine for the selected GPV sub-queue.
 *
 * Three kinds of notifications live on one channel ([CHANNEL_ID]):
 *  - "schedule updated" (foreground and background refresh),
 *  - "status changed" (background evaluation only, at half-hour slot boundaries),
 *  - a manual test notification.
 *
 * Every user-visible string comes from [AppStrings] in the language stored in
 * [UserPrefs.language]. The persistent dedupe state stores only ASCII
 * fingerprints and never localized text, so switching the language does not
 * re-trigger notifications.
 */
object EnergyNotifications {

    const val CHANNEL_ID = "energy_schedule"

    private const val STATE_PREFS_NAME = "energy_notif_state"
    private const val KEY_SCHEDULE_HASH = "schedule_hash"

    /**
     * Last evaluated slot for transition notifications: "yyyy-MM-dd|queueId|slot|category".
     * Comparing against it (instead of only slot-1) lets a delayed run catch a
     * change that happened while the worker was deferred, and handles midnight.
     */
    private const val KEY_LAST_SEEN = "last_seen_slot"

    private const val NOTIF_ID_STATUS = 1001
    private const val NOTIF_ID_SCHEDULE = 1002
    private const val NOTIF_ID_TEST = 1003

    /**
     * Serializes foreground and background evaluations so a single refresh is
     * never announced twice when the ViewModel and the worker run together.
     */
    private val evaluationMutex = Mutex()

    /**
     * Creates or updates the notification channel. Idempotent; calling it again
     * after a language change updates the channel name and description.
     */
    fun createChannels(
        context: Context,
        strings: AppStrings = AppStrings.forLanguage(context, AppLanguage.UK),
    ) {
        try {
            val appContext = context.applicationContext ?: context
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                strings.notificationChannelName,
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = strings.notificationChannelDesc
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        } catch (_: Throwable) {
            // Channel setup must never break app startup or a language change.
        }
    }

    /**
     * True when the user blocked our notification channel in system settings.
     * App-level [NotificationManagerCompat.areNotificationsEnabled] stays true in
     * that case, so it must be checked separately. Never throws.
     */
    fun isChannelBlocked(context: Context): Boolean {
        return try {
            val appContext = context.applicationContext ?: context
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
            val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
            channel.importance == NotificationManager.IMPORTANCE_NONE
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * True only when the in-app toggle is on, the system allows notifications
     * for the app, our channel is not blocked, and (on Android 13+) the runtime
     * permission is granted. Never throws.
     */
    fun effectivelyEnabled(context: Context, prefs: UserPrefs): Boolean {
        if (!prefs.notificationsEnabled) return false
        return try {
            val appContext = context.applicationContext ?: context
            if (!NotificationManagerCompat.from(appContext).areNotificationsEnabled()) return false
            if (isChannelBlocked(appContext)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Posts an immediate test notification using the selected queue's current
     * status when today's schedule is cached, or a "no data" body otherwise.
     * Returns true when the notification was posted, false when notifications
     * are disabled, permission is missing, or anything failed.
     */
    suspend fun postTestNotification(context: Context): Boolean {
        return try {
            withContext(Dispatchers.IO) {
                val app = energyApp(context) ?: return@withContext false
                val prefs = app.preferences.flow.first()
                if (!effectivelyEnabled(app, prefs)) return@withContext false
                val s = AppStrings.forLanguage(app, prefs.language)
                createChannels(app, s)

                val cache = app.repository.loadCache()
                val data = if (cache.ok) cache.data else null
                val now = KyivTime.now()
                val day = data?.days?.firstOrNull { it.date == now.date && it.hasSchedule }
                val queue = data?.let { resolveSelectedQueue(it, prefs) }
                val body = if (day != null && queue != null) {
                    val statuses = day.statusesFor(queue.id)
                    val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
                    val code = statuses.getOrNull(slotIndex) ?: Statuses.ON
                    s.notifTestBody(statusCategoryLabel(s, code), queue.name, now.currentSlotRange)
                } else {
                    s.notifTestBodyNoData
                }
                postNotification(app, NOTIF_ID_TEST, s.notifTestTitle, body, now.epochMs)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Called after a successful foreground refresh. Evaluates only the
     * "schedule updated" notification: status transitions are announced by the
     * background worker, not while the user is looking at the app.
     */
    suspend fun onDataRefreshed(context: Context, previous: AppData?, current: AppData) {
        try {
            evaluationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val app = energyApp(context) ?: return@withContext
                    val prefs = app.preferences.flow.first()
                    if (!effectivelyEnabled(app, prefs)) return@withContext
                    val s = AppStrings.forLanguage(app, prefs.language)
                    val queue = resolveSelectedQueue(current, prefs) ?: return@withContext
                    createChannels(app, s)
                    evaluateScheduleUpdate(
                        context = app,
                        s = s,
                        queue = queue,
                        previous = previous,
                        current = current,
                        now = KyivTime.now(),
                        state = statePrefs(app),
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Notification evaluation must never break refresh handling.
        }
    }

    /**
     * Called by the background worker after refresh. Evaluates both the
     * "schedule updated" notification and the current-status transition
     * notification. Never throws (except for coroutine cancellation).
     */
    suspend fun evaluateBackground(
        context: Context,
        previous: AppData?,
        current: AppData,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            evaluationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val app = energyApp(context) ?: return@withContext
                    val prefs = app.preferences.flow.first()
                    if (!effectivelyEnabled(app, prefs)) return@withContext
                    val s = AppStrings.forLanguage(app, prefs.language)
                    val queue = resolveSelectedQueue(current, prefs) ?: return@withContext
                    createChannels(app, s)
                    val now = KyivTime.now(nowMs)
                    val state = statePrefs(app)
                    evaluateScheduleUpdate(
                        context = app,
                        s = s,
                        queue = queue,
                        previous = previous,
                        current = current,
                        now = now,
                        state = state,
                    )
                    evaluateTransition(
                        context = app,
                        s = s,
                        queue = queue,
                        current = current,
                        now = now,
                        state = state,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Background evaluation must never crash the worker.
        }
    }

    // -----------------------------------------------------------------------
    // Schedule-updated notification
    // -----------------------------------------------------------------------

    /**
     * Fingerprint of today's published schedule for one queue:
     * `"yyyy-MM-dd|queueId|STATUS,STATUS,..."`, or null when today's schedule is
     * not published. Pure ASCII, independent of the interface language.
     */
    private fun todayFingerprint(data: AppData, queueId: Long, todayIso: String): String? {
        val day = data.days.firstOrNull { it.date == todayIso && it.hasSchedule } ?: return null
        val statuses = day.statusesFor(queueId)
        return "$todayIso|$queueId|${statuses.joinToString(",")}"
    }

    /**
     * Compares today's schedule fingerprint between the previous snapshot, the
     * freshly loaded snapshot and the persisted hash, then notifies at most once
     * per distinct schedule state.
     */
    private fun evaluateScheduleUpdate(
        context: Context,
        s: AppStrings,
        queue: QueueInfo,
        previous: AppData?,
        current: AppData,
        now: KyivTime.Now,
        state: SharedPreferences,
    ) {
        val todayIso = now.date
        val prefix = "$todayIso|${queue.id}|"
        val curFp = todayFingerprint(current, queue.id, todayIso)
        val stored = state.getString(KEY_SCHEDULE_HASH, "").orEmpty()

        // First observation: there is nothing to compare against, so seed silently.
        if (previous == null) {
            writeScheduleHash(state, curFp.orEmpty())
            return
        }

        val prevFp = todayFingerprint(previous, queue.id, todayIso)

        // No change since the previous snapshot. Keep the stored hash in sync
        // (it may lag after a queue switch) and stay silent.
        if (prevFp == curFp) {
            if (curFp != null && stored != curFp) writeScheduleHash(state, curFp)
            return
        }

        // Today's schedule disappeared: nothing useful to announce. Reset the
        // tracker so the next published schedule starts from a clean slate.
        if (curFp == null) {
            writeScheduleHash(state, "")
            return
        }

        // This exact state has already been announced.
        if (stored == curFp) return

        val shouldNotify = when {
            // First tracked refresh: announce a change from a cached snapshot the
            // user could have seen, but never buzz on a cold first fetch.
            stored.isEmpty() -> prevFp != null
            // Normal chain: the stored hash matches the cached snapshot we replaced.
            stored == prevFp -> true
            // An older known state for the same day and queue (for example a refresh
            // was missed while offline): still a real schedule change.
            stored.startsWith(prefix) -> true
            // Stored hash belongs to another queue or day (queue switch, long gap):
            // treat this refresh as the new baseline instead of a spurious alert.
            else -> false
        }

        writeScheduleHash(state, curFp)
        if (!shouldNotify) return

        postScheduleNotification(context, s, queue, current, now)
    }

    private fun writeScheduleHash(state: SharedPreferences, value: String) {
        // commit = true: called from Dispatchers.IO, and the dedupe fingerprint
        // must survive a process death right after the notification.
        state.edit(commit = true) { putString(KEY_SCHEDULE_HASH, value) }
    }

    private fun postScheduleNotification(
        context: Context,
        s: AppStrings,
        queue: QueueInfo,
        current: AppData,
        now: KyivTime.Now,
    ) {
        val day = current.days.firstOrNull { it.date == now.date && it.hasSchedule } ?: return
        val statuses = day.statusesFor(queue.id)
        var onSlots = 0
        var offSlots = 0
        var probablySlots = 0
        for (code in statuses) {
            when (statusCategory(code)) {
                StatusCategory.ON -> onSlots++
                StatusCategory.OFF -> offSlots++
                StatusCategory.PROBABLY -> probablySlots++
            }
        }
        val onDur = KyivTime.formatDuration(onSlots * Statuses.SLOT_MINUTES, s)
        val offDur = KyivTime.formatDuration(offSlots * Statuses.SLOT_MINUTES, s)
        val probablyDur = KyivTime.formatDuration(probablySlots * Statuses.SLOT_MINUTES, s)
        val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
        val currentCode = statuses.getOrNull(slotIndex) ?: Statuses.ON
        val dateLabel = day.dateLabel.ifBlank { KyivTime.formatDateLabel(now.date) }
        val body = s.notifScheduleBody(
            queue.name,
            dateLabel,
            onDur,
            offDur,
            probablyDur,
            statusCategoryLabel(s, currentCode),
        )
        postNotification(
            context = context,
            id = NOTIF_ID_SCHEDULE,
            title = s.notifScheduleTitle,
            body = body,
            whenMs = now.epochMs,
        )
    }

    // -----------------------------------------------------------------------
    // Current-status transition notification (background only)
    // -----------------------------------------------------------------------

    /**
     * Notifies when the selected queue's status category differs from the last
     * evaluated slot. Comparing with the persisted last-seen slot (instead of
     * only slot−1) means a Doze-delayed run still catches a change that happened
     * while the worker was deferred, and the midnight boundary is covered by
     * comparing with the previous Kyiv day's last slot. Each evaluated slot is
     * recorded once, so repeated runs inside the same slot stay silent.
     */
    private fun evaluateTransition(
        context: Context,
        s: AppStrings,
        queue: QueueInfo,
        current: AppData,
        now: KyivTime.Now,
        state: SharedPreferences,
    ) {
        val todayIso = now.date
        val day = current.days.firstOrNull { it.date == todayIso && it.hasSchedule } ?: return
        val statuses = day.statusesFor(queue.id)
        val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
        val code = statuses.getOrNull(slotIndex) ?: Statuses.ON
        val category = statusCategory(code)

        val currentKey = "$todayIso|${queue.id}|$slotIndex|${category.name}"
        val storedKey = state.getString(KEY_LAST_SEEN, "").orEmpty()
        if (storedKey == currentKey) return

        val previousCategory = storedPreviousCategory(storedKey, todayIso, queue.id, slotIndex)
            ?: previousSlotCategory(current, queue, todayIso, slotIndex)
        if (previousCategory == category) {
            state.edit(commit = true) { putString(KEY_LAST_SEEN, currentKey) }
            return
        }

        val nextSentence = buildNextChangeSentence(s, current, statuses, slotIndex, category, now)
        val title = s.notifStatusTitle(statusCategoryLabel(s, code))
        val body = s.notifStatusBody(queue.name, now.currentSlotRange, nextSentence)
        postNotification(context, NOTIF_ID_STATUS, title, body, now.epochMs)
        // Record after the attempt: even if the system drops the post, one
        // notification per transition per slot is the intended dedupe invariant.
        state.edit(commit = true) { putString(KEY_LAST_SEEN, currentKey) }
    }

    /**
     * Category recorded for the last evaluated slot, if it belongs to the same
     * queue and is chronologically earlier than the current slot (or the same
     * slot, so a mid-slot schedule revision is still detected).
     */
    private fun storedPreviousCategory(
        stored: String,
        todayIso: String,
        queueId: Long,
        slotIndex: Int,
    ): StatusCategory? {
        if (stored.isBlank()) return null
        val parts = stored.split('|')
        if (parts.size != 4) return null
        if (parts[1].toLongOrNull() != queueId) return null
        val storedSlot = parts[2].toIntOrNull() ?: return null
        val storedDate = parts[0]
        val earlierOrSame = storedDate < todayIso ||
            (storedDate == todayIso && storedSlot <= slotIndex)
        if (!earlierOrSame) return null
        return StatusCategory.entries.firstOrNull { it.name == parts[3] }
    }

    /** Category of the slot immediately before [slotIndex], crossing midnight if needed. */
    private fun previousSlotCategory(
        data: AppData,
        queue: QueueInfo,
        todayIso: String,
        slotIndex: Int,
    ): StatusCategory {
        if (slotIndex > 0) {
            val day = data.days.firstOrNull { it.date == todayIso && it.hasSchedule }
            val statuses = day?.statusesFor(queue.id)
            return statusCategory(statuses?.getOrNull(slotIndex - 1) ?: Statuses.ON)
        }
        val previousDate = runCatching { LocalDate.parse(todayIso).minusDays(1).toString() }.getOrNull()
        val previousDay = previousDate?.let { date ->
            data.days.firstOrNull { it.date == date && it.hasSchedule }
        }
        val previousStatuses = previousDay?.statusesFor(queue.id)
        return statusCategory(
            previousStatuses?.getOrNull(Statuses.SLOT_COUNT - 1) ?: Statuses.ON,
        )
    }

    private fun buildNextChangeSentence(
        s: AppStrings,
        data: AppData,
        statuses: List<String>,
        slotIndex: Int,
        category: StatusCategory,
        now: KyivTime.Now,
    ): String {
        val nextIndex = ((slotIndex + 1) until Statuses.SLOT_COUNT).firstOrNull { index ->
            statusCategory(statuses.getOrNull(index) ?: Statuses.ON) != category
        } ?: return s.notifStatusBodyNoNext

        val nextCode = statuses.getOrNull(nextIndex) ?: Statuses.ON
        val nextTime = data.timeSeries.getOrNull(nextIndex)?.start?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatMinutesOfDay(nextIndex * Statuses.SLOT_MINUTES)
        val nextLabel = when (statusCategory(nextCode)) {
            StatusCategory.ON -> s.heroNextOn
            StatusCategory.PROBABLY -> s.heroNextProbably
            StatusCategory.OFF -> s.heroNextOff
        }
        val remainingSeconds =
            (nextIndex - slotIndex) * (Statuses.SLOT_MINUTES * 60L) - now.secondsIntoSlot
        val millis = remainingSeconds.coerceAtLeast(0L) * 1000L
        return s.notifStatusBodyNext(nextTime, nextLabel, KyivTime.formatCountdownMillis(millis, s))
    }

    // -----------------------------------------------------------------------
    // Shared helpers
    // -----------------------------------------------------------------------

    private fun energyApp(context: Context): EnergyApplication? =
        context.applicationContext as? EnergyApplication

    private fun statePrefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Resolves the selected GPV sub-queue: by stored id first, then by stored
     * name, then the default queue, then the first available sub-queue.
     */
    private fun resolveSelectedQueue(data: AppData, prefs: UserPrefs): QueueInfo? {
        val subQueues = data.subQueues()
        if (subQueues.isEmpty()) return null
        if (prefs.selectedQueueId > 0L) {
            subQueues.firstOrNull { it.id == prefs.selectedQueueId }?.let { return it }
        }
        subQueues.firstOrNull { it.name == prefs.selectedQueue }?.let { return it }
        subQueues.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE }?.let { return it }
        return subQueues.firstOrNull()
    }

    /**
     * Builds and posts one notification. Re-checks channel state and runtime
     * permission right before posting, and swallows posting failures.
     */
    @SuppressLint("MissingPermission") // Channel state and POST_NOTIFICATIONS are checked right below.
    private fun postNotification(
        context: Context,
        id: Int,
        title: String,
        body: String,
        whenMs: Long,
    ): Boolean {
        val appContext = context.applicationContext ?: context
        return try {
            val manager = NotificationManagerCompat.from(appContext)
            if (!manager.areNotificationsEnabled()) return false
            if (isChannelBlocked(appContext)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }

            val contentIntent = PendingIntent.getActivity(
                appContext,
                id,
                Intent(appContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ms_bolt_fill)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setOnlyAlertOnce(false)
                .setShowWhen(true)
                .setWhen(whenMs)
                .setContentIntent(contentIntent)
                .build()

            manager.notify(id, notification)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}
