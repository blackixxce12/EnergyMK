package ua.mk.energy.app.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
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
import androidx.core.net.toUri
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.NotificationKinds
import ua.mk.energy.app.core.NotificationRules
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.isZeroLengthKyivSlotRange
import ua.mk.energy.app.core.kyivSlotDelayMs
import ua.mk.energy.app.core.kyivSlotInstantMs
import ua.mk.energy.app.core.kyivSlotRangeStatusCodes
import ua.mk.energy.app.core.mergedOffRuns
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusNextLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.core.notificationTag
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.history.ChangeSummaryRange
import ua.mk.energy.app.history.NewHistoryVersion
import ua.mk.energy.app.history.SlotDiffKind
import ua.mk.energy.app.history.VersionDiff
import ua.mk.energy.app.history.changeSummaryRanges
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Smart notification engine for every saved address profile.
 *
 * Notifications are posted per profile and kind under tag `energy:<profileId>:<kind>`
 * with a stable id per kind, so different profiles and kinds never overwrite each
 * other while a newer notification of the same kind replaces the previous one.
 *
 * The engine evaluates:
 *  - schedule changes (foreground and background) from history diffs,
 *  - status transitions (background only): restore / uncertainty / outage start,
 *  - advance outage warnings (whenever the alert pulse or a refresh runs).
 *
 * Every attempt — posted, suppressed by quiet hours, suppressed by the system or
 * failed — is written to [NotificationHistoryStore] with the localized text that
 * was current at that moment. Persistent dedupe state stores only ASCII keys, so
 * switching the interface language never re-triggers a notification.
 */
object EnergyNotifications {

    const val CHANNEL_ID = "energy_schedule"
    const val MONITOR_CHANNEL_ID = "energy_monitor"
    const val EXTRA_PROFILE_ID = "ua.mk.energy.app.extra.PROFILE_ID"

    private const val STATE_PREFS_NAME = "energy_notif_state"
    private const val KEY_LAST_SEEN_PREFIX = "last_seen|"
    private const val KEY_WARNED_PREFIX = "warned|"
    private const val QUIET_DETAIL = "quiet_hours"

    private const val MAX_CHANGE_LINES = 3

    private const val NOTIF_ID_WARNING = 1101
    private const val NOTIF_ID_OUTAGE_START = 1102
    private const val NOTIF_ID_RESTORE = 1103
    private const val NOTIF_ID_UNCERTAINTY = 1104
    private const val NOTIF_ID_SCHEDULE_CHANGE = 1105
    private const val NOTIF_ID_TEST = 1106

    /**
     * Serializes foreground and background evaluations so a single refresh is
     * never announced twice when the ViewModel and a worker run together.
     */
    private val evaluationMutex = Mutex()

    /**
     * State preferences seen by the last entry point (always obtained from the
     * application context). Used only by the context-less [nextWarningTriggerAt]
     * overload required by the alert planner; every call made by this module
     * passes the context explicitly.
     */
    @Volatile
    private var cachedStatePrefs: SharedPreferences? = null

    // -----------------------------------------------------------------------
    // Channels & permission state
    // -----------------------------------------------------------------------

    /**
     * Creates or updates both notification channels. Idempotent; calling it
     * again after a language change updates the channel names and descriptions.
     */
    fun createChannels(
        context: Context,
        strings: AppStrings = AppStrings.forLanguage(context, "uk"),
    ) {
        try {
            val appContext = context.applicationContext ?: context
            rememberContext(appContext)
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
            val scheduleChannel = NotificationChannel(
                CHANNEL_ID,
                strings.notificationChannelName,
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = strings.notificationChannelDesc
                setShowBadge(true)
            }
            val monitorChannel = NotificationChannel(
                MONITOR_CHANNEL_ID,
                strings.raw(R.string.ne_monitor_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = strings.raw(R.string.ne_monitor_channel_desc)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannels(listOf(scheduleChannel, monitorChannel))
        } catch (_: Throwable) {
            // Channel setup must never break app startup or a language change.
        }
    }

    /**
     * True when the user blocked our main notification channel in system
     * settings. [NotificationManagerCompat.areNotificationsEnabled] stays true
     * in that case, so it must be checked separately. Never throws.
     */
    fun isChannelBlocked(context: Context): Boolean {
        return try {
            val appContext = context.applicationContext ?: context
            rememberContext(appContext)
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false
            val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return false
            channel.importance == NotificationManager.IMPORTANCE_NONE
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * True only when the in-app master switch is on, the system allows
     * notifications for the app, our channel is not blocked and (on Android 13+)
     * the runtime permission is granted. Never throws.
     */
    fun effectivelyEnabled(context: Context, prefs: UserPrefs): Boolean {
        if (!prefs.notificationsEnabled) return false
        return isSystemDeliveryAllowed(context)
    }

    /**
     * True when an exact alarm may be scheduled. Before Android 12 exact alarms
     * need no special access; from Android 12 on the user grants it separately.
     */
    internal fun hasExactAlarmAccess(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
            val appContext = context.applicationContext ?: context
            val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return false
            alarmManager.canScheduleExactAlarms()
        } catch (_: Throwable) {
            false
        }
    }

    // -----------------------------------------------------------------------
    // Public evaluation entry points
    // -----------------------------------------------------------------------

    /**
     * Posts an immediate test notification for [profileId] (or the active
     * profile when null). Ignores quiet hours and per-profile rule switches, but
     * requires notifications to be effectively enabled. Logs a TEST record and
     * returns true only when the notification was actually posted.
     */
    suspend fun postTestNotification(context: Context, profileId: String? = null): Boolean {
        return try {
            withContext(Dispatchers.IO) {
                val app = energyApp(context) ?: return@withContext false
                rememberContext(app)
                val prefs = app.preferences.flow.first()
                if (!effectivelyEnabled(app, prefs)) return@withContext false
                val s = AppStrings.forLanguage(app, prefs.language)
                createChannels(app, s)

                val profile = (if (profileId != null) prefs.profileById(profileId) else null)
                    ?: prefs.activeProfile()
                val profileName = profileDisplayName(profile, s)
                val now = KyivTime.now(System.currentTimeMillis())
                val cache = try {
                    app.repository.loadCache()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                val data = if (cache?.ok == true) cache.data else null
                val queue = data?.let { resolveProfileQueue(profile, it) }
                val day = data?.days?.firstOrNull { it.date == now.date && it.hasSchedule }
                val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
                val body = if (day != null && queue != null) {
                    val code = day.statusesFor(queue.id).getOrNull(slotIndex) ?: Statuses.ON
                    s.notifTestBody(statusFullLabel(s, code), queue.name, now.currentSlotRange)
                } else {
                    s.notifTestBodyNoData
                }
                val queueName = queue?.name ?: profile.queueName.trim().ifBlank {
                    prefs.selectedQueue.ifBlank { UserPrefs.DEFAULT_QUEUE }
                }
                val delivery = dispatch(
                    context = app,
                    profile = profile,
                    profileName = profileName,
                    queueName = queueName,
                    kind = NotificationKinds.TEST,
                    title = s.notifTestTitle,
                    body = body,
                    nowMs = now.epochMs,
                    rules = null,
                    ignoreQuiet = true,
                )
                delivery == NotificationDelivery.POSTED
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Called after a successful foreground refresh. Evaluates schedule changes
     * and advance warnings; status transitions are announced only by the
     * background evaluation so the user is not buzzed while looking at the app.
     */
    suspend fun onDataRefreshed(
        context: Context,
        previous: AppData?,
        current: AppData,
        newVersions: List<NewHistoryVersion> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            evaluationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val app = energyApp(context) ?: return@withContext
                    rememberContext(app)
                    val prefs = app.preferences.flow.first()
                    // Master switch off: stay completely silent, do not even log.
                    if (!prefs.notificationsEnabled) return@withContext
                    val s = AppStrings.forLanguage(app, prefs.language)
                    createChannels(app, s)
                    val now = KyivTime.now(nowMs)
                    val state = statePrefs(app)
                    try {
                        evaluateScheduleChanges(app, s, prefs, current, newVersions, now)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep evaluating the remaining kinds.
                    }
                    try {
                        evaluateWarnings(app, s, prefs, current, now, state)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep the refresh pipeline alive.
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Notification evaluation must never break refresh handling.
        }
    }

    /**
     * Called after a background refresh or cached evaluation. Evaluates schedule
     * changes, status transitions and advance warnings. Never throws except for
     * coroutine cancellation.
     */
    suspend fun evaluateBackground(
        context: Context,
        previous: AppData?,
        current: AppData,
        newVersions: List<NewHistoryVersion> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            evaluationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val app = energyApp(context) ?: return@withContext
                    rememberContext(app)
                    val prefs = app.preferences.flow.first()
                    if (!prefs.notificationsEnabled) return@withContext
                    val s = AppStrings.forLanguage(app, prefs.language)
                    createChannels(app, s)
                    val now = KyivTime.now(nowMs)
                    val state = statePrefs(app)
                    try {
                        evaluateScheduleChanges(app, s, prefs, current, newVersions, now)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep evaluating the remaining kinds.
                    }
                    try {
                        evaluateTransitions(app, s, prefs, current, now, state)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep evaluating the remaining kinds.
                    }
                    try {
                        evaluateWarnings(app, s, prefs, current, now, state)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Keep the worker alive.
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Background evaluation must never crash the worker.
        }
    }

    /**
     * Evaluates only advance outage warnings for the current snapshot. Used by
     * the alert pulse worker, exact alarms and foreground-service ticks. No
     * network access and no transition/change evaluation.
     */
    suspend fun evaluateAlerts(
        context: Context,
        current: AppData,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        try {
            evaluationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val app = energyApp(context) ?: return@withContext
                    rememberContext(app)
                    val prefs = app.preferences.flow.first()
                    if (!prefs.notificationsEnabled) return@withContext
                    val s = AppStrings.forLanguage(app, prefs.language)
                    createChannels(app, s)
                    val now = KyivTime.now(nowMs)
                    val state = statePrefs(app)
                    try {
                        evaluateWarnings(app, s, prefs, current, now, state)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Alert evaluation is always best effort.
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Alert evaluation must never crash the caller.
        }
    }

    // -----------------------------------------------------------------------
    // Schedule-change notifications
    // -----------------------------------------------------------------------

    private fun evaluateScheduleChanges(
        context: Context,
        s: AppStrings,
        prefs: UserPrefs,
        current: AppData,
        newVersions: List<NewHistoryVersion>,
        now: KyivTime.Now,
    ) {
        if (newVersions.isEmpty()) return
        val relevant = newVersions.filter { !it.isInitial && it.previous != null }
        if (relevant.isEmpty()) return
        for (profile in prefs.profiles) {
            try {
                val rules = profile.notifications.sanitized()
                if (!rules.enabled || !rules.notifyScheduleChange) continue
                val queue = resolveProfileQueue(profile, current) ?: continue
                val profileName = profileDisplayName(profile, s)
                for (entry in relevant) {
                    val version = entry.version
                    if (version.queueId != queue.id) continue
                    val previous = entry.previous ?: continue
                    val diff = diffVersions(previous, version, current.timeSeries)
                    if (diff.changedCount <= 0) continue
                    val summary = buildChangeSummary(s, diff)
                    if (summary.isBlank()) continue
                    val dateLabel = current.days.firstOrNull { it.date == version.date }
                        ?.dateLabel
                        ?.takeIf { it.isNotBlank() }
                        ?: KyivTime.formatDateLabel(version.date)
                    val title = s.raw(R.string.ne_schedule_change_title, profileName)
                    val body = s.raw(
                        R.string.ne_schedule_change_body,
                        profileName,
                        queue.name,
                        dateLabel,
                        summary,
                    )
                    dispatch(
                        context = context,
                        profile = profile,
                        profileName = profileName,
                        queueName = queue.name,
                        kind = NotificationKinds.SCHEDULE_CHANGE,
                        title = title,
                        body = body,
                        nowMs = now.epochMs,
                        rules = rules,
                        tagSuffix = version.date,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // One profile must not block notifications for the others.
            }
        }
    }

    private fun buildChangeSummary(s: AppStrings, diff: VersionDiff): String {
        val lines = changeSummaryRanges(diff).map { entry ->
            changeLine(s, entry)
        }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return ""
        if (lines.size <= MAX_CHANGE_LINES) return lines.joinToString("\n")
        val shown = lines.take(MAX_CHANGE_LINES).toMutableList()
        shown.add(s.raw(R.string.ne_change_more, lines.size - MAX_CHANGE_LINES))
        return shown.joinToString("\n")
    }

    private fun changeLine(s: AppStrings, entry: ChangeSummaryRange): String {
        val range = "${entry.start}–${entry.end}"
        return when (entry.kind) {
            SlotDiffKind.ADDED_OUTAGE -> s.raw(R.string.ne_change_added_outage, range)
            SlotDiffKind.REMOVED_OUTAGE -> s.raw(R.string.ne_change_removed_outage, range)
            SlotDiffKind.ADDED_UNCERTAINTY -> s.raw(R.string.ne_change_added_uncertainty, range)
            SlotDiffKind.REMOVED_UNCERTAINTY -> s.raw(R.string.ne_change_removed_uncertainty, range)
            SlotDiffKind.UNCERTAINTY_TO_OUTAGE -> s.raw(R.string.ne_change_uncertainty_to_outage, range)
            SlotDiffKind.OUTAGE_TO_UNCERTAINTY -> s.raw(R.string.ne_change_outage_to_uncertainty, range)
            SlotDiffKind.DETAIL_CHANGED -> s.raw(
                R.string.ne_change_detail,
                range,
                statusFullLabel(s, entry.before),
                statusFullLabel(s, entry.after),
            )
            SlotDiffKind.SAME -> ""
        }
    }

    // -----------------------------------------------------------------------
    // Status transition notifications (background only)
    // -----------------------------------------------------------------------

    private fun evaluateTransitions(
        context: Context,
        s: AppStrings,
        prefs: UserPrefs,
        data: AppData,
        now: KyivTime.Now,
        state: SharedPreferences,
    ) {
        val todayIso = now.date
        val day = data.days.firstOrNull { it.date == todayIso && it.hasSchedule } ?: return
        for (profile in prefs.profiles) {
            try {
                val rules = profile.notifications.sanitized()
                if (!rules.enabled) continue
                val queue = resolveProfileQueue(profile, data) ?: continue
                val statuses = day.statusesFor(queue.id)
                val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
                val code = statuses.getOrNull(slotIndex) ?: Statuses.ON
                val category = statusCategory(code)

                val stateKey = lastSeenKey(profile.id)
                val currentKey = "$todayIso|${queue.id}|$slotIndex|${category.name}|${now.epochMs}"
                val storedKey = state.getString(stateKey, "").orEmpty()
                if (storedKey.isBlank()) {
                    // First observation for this profile (fresh install, new profile
                    // or backup restore that cleared dedupe state): seed silently so
                    // there is no spurious transition notification or history entry.
                    state.edit(commit = true) { putString(stateKey, currentKey) }
                    continue
                }
                val stored = parseLastSeen(storedKey)
                if (stored != null) {
                    // Genuine backward clock jump: re-seed silently without firing a transition.
                    if (stored.epochMs != null && now.epochMs < stored.epochMs) {
                        state.edit(commit = true) { putString(stateKey, currentKey) }
                        continue
                    }
                    // Already observed this exact date/queue/slot/category.
                    if (stored.date == todayIso &&
                        stored.queueId == queue.id &&
                        stored.slotIndex == slotIndex &&
                        stored.category == category
                    ) {
                        continue
                    }
                    // Legacy 4-part key pointing backward in wall-clock time: re-seed silently.
                    if (stored.epochMs == null &&
                        (stored.date > todayIso || (stored.date == todayIso && slotIndex < stored.slotIndex))
                    ) {
                        state.edit(commit = true) { putString(stateKey, currentKey) }
                        continue
                    }
                }

                val previousCategory = when {
                    stored != null &&
                        stored.date == todayIso &&
                        slotIndex < stored.slotIndex &&
                        stored.epochMs != null &&
                        now.epochMs >= stored.epochMs -> {
                        if (stored.queueId == queue.id) {
                            stored.category
                        } else {
                            state.edit(commit = true) { putString(stateKey, currentKey) }
                            continue
                        }
                    }
                    stored != null &&
                        stored.queueId == queue.id &&
                        (stored.date < todayIso || (stored.date == todayIso && stored.slotIndex <= slotIndex)) ->
                        stored.category
                    else -> previousSlotCategory(data, queue, todayIso, slotIndex)
                }
                if (previousCategory == category) {
                    state.edit(commit = true) { putString(stateKey, currentKey) }
                    continue
                }

                val profileName = profileDisplayName(profile, s)
                when (category) {
                    StatusCategory.ON -> {
                        if (rules.notifyRestore) {
                            val nextSentence = buildNextChangeSentence(s, data, statuses, slotIndex, category, now)
                            val title = s.raw(R.string.ne_restore_title)
                            val body = s.raw(
                                R.string.ne_restore_body,
                                profileName,
                                queue.name,
                                now.currentSlotRange,
                                nextSentence,
                            )
                            dispatch(
                                context = context,
                                profile = profile,
                                profileName = profileName,
                                queueName = queue.name,
                                kind = NotificationKinds.RESTORE,
                                title = title,
                                body = body,
                                nowMs = now.epochMs,
                                rules = rules,
                            )
                        }
                    }
                    StatusCategory.PROBABLY -> {
                        if (rules.notifyUncertainty) {
                            val nextSentence = buildNextChangeSentence(s, data, statuses, slotIndex, category, now)
                            val statusLabel = statusFullLabel(s, code)
                            val title = s.raw(R.string.ne_uncertainty_title, statusLabel)
                            val body = s.raw(
                                R.string.ne_uncertainty_body,
                                profileName,
                                queue.name,
                                now.currentSlotRange,
                                statusLabel,
                                nextSentence,
                            )
                            dispatch(
                                context = context,
                                profile = profile,
                                profileName = profileName,
                                queueName = queue.name,
                                kind = NotificationKinds.UNCERTAINTY,
                                title = title,
                                body = body,
                                nowMs = now.epochMs,
                                rules = rules,
                            )
                        }
                    }
                    StatusCategory.OFF -> {
                        if (rules.notifyOutageStart) {
                            var startSlot = slotIndex
                            while (startSlot > 0 &&
                                statusCategory(statuses.getOrNull(startSlot - 1) ?: Statuses.ON) ==
                                StatusCategory.OFF
                            ) {
                                startSlot--
                            }
                            var endSlot = slotIndex + 1
                            while (endSlot < Statuses.SLOT_COUNT &&
                                statusCategory(statuses.getOrNull(endSlot) ?: Statuses.ON) ==
                                StatusCategory.OFF
                            ) {
                                endSlot++
                            }
                            val windowRange =
                                "${slotStartLabel(data, startSlot)}–${slotStartLabel(data, endSlot)}"
                            val nextOnLabel = nextConfirmedOnLabel(data, queue.id, todayIso, endSlot)
                            val title = s.raw(R.string.ne_outage_start_title)
                            val body = s.raw(
                                R.string.ne_outage_start_body,
                                profileName,
                                queue.name,
                                statusFullLabel(s, code),
                                windowRange,
                                nextOnLabel,
                            )
                            dispatch(
                                context = context,
                                profile = profile,
                                profileName = profileName,
                                queueName = queue.name,
                                kind = NotificationKinds.OUTAGE_START,
                                title = title,
                                body = body,
                                nowMs = now.epochMs,
                                rules = rules,
                            )
                        }
                    }
                }
                // Recorded after evaluation regardless of the delivery outcome so a
                // quiet or system-suppressed transition is never re-logged.
                state.edit(commit = true) { putString(stateKey, currentKey) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // One profile must not block transitions for the others.
            }
        }
    }

    private data class LastSeenState(
        val date: String,
        val queueId: Long,
        val slotIndex: Int,
        val category: StatusCategory,
        val epochMs: Long?,
    )

    /**
     * Parses `date|queueId|slotIndex|CATEGORY[|epochMs]` while remaining
     * compatible with legacy 4-part keys written before `epochMs` was stored.
     */
    private fun parseLastSeen(stored: String): LastSeenState? {
        if (stored.isBlank()) return null
        val parts = stored.split('|')
        if (parts.size != 4 && parts.size != 5) return null
        val queueId = parts[1].toLongOrNull() ?: return null
        val slotIndex = parts[2].toIntOrNull() ?: return null
        val category = StatusCategory.entries.firstOrNull { it.name == parts[3] } ?: return null
        val epochMs = if (parts.size == 5) parts[4].toLongOrNull() ?: return null else null
        return LastSeenState(
            date = parts[0],
            queueId = queueId,
            slotIndex = slotIndex,
            category = category,
            epochMs = epochMs,
        )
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
        @Suppress("UNUSED_PARAMETER") category: StatusCategory,
        now: KyivTime.Now,
    ): String {
        val currentKey = statusKey(statuses.getOrNull(slotIndex) ?: Statuses.ON)
        val nextIndex = ((slotIndex + 1) until Statuses.SLOT_COUNT).firstOrNull { index ->
            statusKey(statuses.getOrNull(index) ?: Statuses.ON) != currentKey
        } ?: return s.notifStatusBodyNoNext

        val nextCode = statuses.getOrNull(nextIndex) ?: Statuses.ON
        val nextTime = data.timeSeries.getOrNull(nextIndex)?.start?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatMinutesOfDay(nextIndex * Statuses.SLOT_MINUTES)
        val nextLabel = statusNextLabel(s, nextCode)
        val millis = try {
            kyivSlotDelayMs(now.date, nextIndex, now.epochMs)
        } catch (_: Throwable) {
            val remainingSeconds =
                (nextIndex - slotIndex) * (Statuses.SLOT_MINUTES * 60L) - now.secondsIntoSlot
            remainingSeconds.coerceAtLeast(0L) * 1000L
        }
        return s.notifStatusBodyNext(nextTime, nextLabel, KyivTime.formatCountdownMillis(millis, s))
    }

    // -----------------------------------------------------------------------
    // Advance outage warnings
    // -----------------------------------------------------------------------

    private data class OutageRun(
        val profile: AddressProfile,
        val rules: NotificationRules,
        val queue: QueueInfo,
        val date: String,
        val startSlot: Int,
        /** Exclusive end slot on [endDate]: first slot after the run, or [Statuses.SLOT_COUNT]. */
        val endSlot: Int,
        /** Calendar date on which the run ends (differs from [date] when crossing midnight). */
        val endDate: String = date,
        /** Distinct exact official five-state codes of all slots in the run, in order. */
        val statusCodes: List<String>,
        val startMs: Long,
        val warnAtMs: Long,
    )

    /**
     * Collects every confirmed-off run (contiguous slots with category OFF) for
     * every enabled profile whose warning is switched on. Runs that cross
     * midnight over consecutive published calendar dates are merged into one
     * run so they warn only once. Sorted by profile, then start date, then start
     * slot index.
     */
    private fun collectOutageRuns(prefs: UserPrefs, data: AppData): List<OutageRun> {
        val result = ArrayList<OutageRun>()
        val days = data.days.filter { it.hasSchedule }.sortedBy { it.date }
        if (days.isEmpty()) return result
        for (profile in prefs.profiles) {
            val rules = profile.notifications.sanitized()
            if (!rules.enabled || rules.warnMinutes <= 0) continue
            if (rules.warnMinutes !in NotificationRules.ALLOWED_WARN_MINUTES) continue
            val queue = resolveProfileQueue(profile, data) ?: continue
            val statusesByDate = LinkedHashMap<String, List<String>>()
            for (day in days) {
                statusesByDate[day.date] = day.statusesFor(queue.id)
            }
            for (run in mergedOffRuns(statusesByDate)) {
                val startMs = try {
                    kyivSlotInstantMs(run.startDate, run.startSlot)
                } catch (_: Throwable) {
                    continue
                }
                // Spring-forward gap slots do not exist in wall-clock time;
                // skip runs that collapse to zero length (calendar/ICS already
                // skips them), otherwise a warning could fire for a non-slot.
                if (isZeroLengthKyivSlotRange(
                        run.startDate,
                        run.startSlot,
                        run.endDate,
                        run.endSlot,
                    )
                ) {
                    continue
                }
                val statusCodes = kyivSlotRangeStatusCodes(
                    run.startDate,
                    run.startSlot,
                    run.endDate,
                    run.endSlot,
                    statusesByDate,
                )
                if (statusCodes.isEmpty()) continue
                val warnAtMs = startMs - rules.warnMinutes * 60_000L
                result.add(
                    OutageRun(
                        profile = profile,
                        rules = rules,
                        queue = queue,
                        date = run.startDate,
                        startSlot = run.startSlot,
                        endSlot = run.endSlot,
                        endDate = run.endDate,
                        statusCodes = statusCodes,
                        startMs = startMs,
                        warnAtMs = warnAtMs,
                    ),
                )
            }
        }
        return result
    }

    private fun evaluateWarnings(
        context: Context,
        s: AppStrings,
        prefs: UserPrefs,
        data: AppData,
        now: KyivTime.Now,
        state: SharedPreferences,
    ) {
        val staleWarnedKeys = try {
            val cutoff = LocalDate.parse(now.date).minusDays(2)
            state.all.keys.filter { key ->
                if (!key.startsWith(KEY_WARNED_PREFIX)) return@filter false
                val parts = key.split('|')
                if (parts.size < 6) return@filter false
                val date = runCatching { LocalDate.parse(parts[parts.size - 3]) }.getOrNull()
                    ?: return@filter false
                date.isBefore(cutoff)
            }
        } catch (_: Throwable) {
            emptyList()
        }
        var pruned = false

        val runs = collectOutageRuns(prefs, data)
        for (run in runs) {
            try {
                if (now.epochMs < run.warnAtMs || now.epochMs >= run.startMs) continue
                val key = warnedKey(
                    run.profile.id,
                    run.queue.id,
                    run.date,
                    run.startSlot,
                    run.rules.warnMinutes,
                )
                val alreadyWarned = try {
                    state.getBoolean(key, false)
                } catch (_: Throwable) {
                    false
                }
                if (alreadyWarned) continue

                val startLabel = slotStartLabel(data, run.startSlot)
                val endLabel = slotStartLabel(data, run.endSlot)
                val windowRange = if (run.endDate != run.date) {
                    "${KyivTime.shortDate(run.date)} $startLabel–${KyivTime.shortDate(run.endDate)} $endLabel"
                } else {
                    "$startLabel–$endLabel"
                }
                val nextOnLabel = nextConfirmedOnLabel(data, run.queue.id, run.endDate, run.endSlot)
                val minutesLeft = ceil((run.startMs - now.epochMs) / 60_000.0)
                    .toInt()
                    .coerceIn(1, run.rules.warnMinutes)
                val profileName = profileDisplayName(run.profile, s)
                val title = s.raw(R.string.ne_warn_title, minutesLeft)
                val body = s.raw(
                    R.string.ne_warn_body,
                    profileName,
                    run.queue.name,
                    run.statusCodes.joinToString(" / ") { statusFullLabel(s, it) },
                    windowRange,
                    nextOnLabel,
                )
                dispatch(
                    context = context,
                    profile = run.profile,
                    profileName = profileName,
                    queueName = run.queue.name,
                    kind = NotificationKinds.WARNING,
                    title = title,
                    body = body,
                    nowMs = now.epochMs,
                    rules = run.rules,
                )
                // Marked regardless of quiet/system suppression: the warning window
                // is announced at most once per profile, queue, run and lead time.
                state.edit(commit = true) {
                    if (!pruned) {
                        for (stale in staleWarnedKeys) remove(stale)
                        pruned = true
                    }
                    putBoolean(key, true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Continue with the remaining runs.
            }
        }
        if (!pruned && staleWarnedKeys.isNotEmpty()) {
            try {
                state.edit(commit = true) {
                    for (stale in staleWarnedKeys) remove(stale)
                }
            } catch (_: Throwable) {
                // Pruning is best effort.
            }
        }
    }

    /**
     * Earliest moment the alert planner should fire for an advance warning:
     * a future warning window start, or `now + 500 ms` when the current time is
     * already inside an un-warned window. Returns null when there is nothing to
     * plan (master switch off, no enabled rules, no upcoming outage).
     *
     * Quiet hours are deliberately not considered here — dispatch applies them
     * when the alert actually fires, and a quiet-suppressed warning is recorded
     * as such.
     */
    internal fun nextWarningTriggerAt(prefs: UserPrefs, data: AppData, nowMs: Long): Long? =
        nextWarningTriggerAt(cachedStatePrefs, prefs, data, nowMs)

    internal fun nextWarningTriggerAt(
        context: Context,
        prefs: UserPrefs,
        data: AppData,
        nowMs: Long,
    ): Long? = nextWarningTriggerAt(statePrefsSafe(context), prefs, data, nowMs)

    private fun nextWarningTriggerAt(
        state: SharedPreferences?,
        prefs: UserPrefs,
        data: AppData,
        nowMs: Long,
    ): Long? {
        return try {
            if (!prefs.notificationsEnabled) return null
            var best: Long? = null
            for (run in collectOutageRuns(prefs, data)) {
                val candidate: Long? = when {
                    run.warnAtMs > nowMs -> run.warnAtMs
                    nowMs < run.startMs -> {
                        val key = warnedKey(
                            run.profile.id,
                            run.queue.id,
                            run.date,
                            run.startSlot,
                            run.rules.warnMinutes,
                        )
                        val alreadyWarned = try {
                            state?.getBoolean(key, false) == true
                        } catch (_: Throwable) {
                            false
                        }
                        if (alreadyWarned) null else nowMs + 500L
                    }
                    else -> null
                }
                if (candidate != null) {
                    val currentBest = best
                    if (currentBest == null || candidate < currentBest) best = candidate
                }
            }
            best
        } catch (_: Throwable) {
            null
        }
    }

    // -----------------------------------------------------------------------
    // Time & text helpers
    // -----------------------------------------------------------------------

    /** Label for the start boundary of [index] (0..48); 48 renders as "24:00". */
    private fun slotStartLabel(data: AppData, index: Int): String {
        val i = index.coerceIn(0, Statuses.SLOT_COUNT)
        if (i >= Statuses.SLOT_COUNT) return "24:00"
        data.timeSeries.getOrNull(i)?.start?.takeIf { it.isNotBlank() }?.let { return it }
        return formatSlotMinutes(i * Statuses.SLOT_MINUTES)
    }

    /** "HH:mm" fallback from slot minutes; 1440 renders as "24:00". */
    private fun formatSlotMinutes(minutesFromMidnight: Int): String {
        val hours = minutesFromMidnight / 60
        val minutes = minutesFromMidnight % 60
        return String.format(Locale.ROOT, "%02d:%02d", hours, minutes)
    }

    /**
     * Time label of the next confirmed ON slot for [queueId] after the confirmed
     * OFF run that ends at [endSlot] on [dateIso]: scans the remainder of the
     * same published day first (skipping PROBABLY_OFF slots), then later
     * published days in ascending order. Falls back to the run's end boundary
     * when no confirmed ON slot is published anywhere.
     */
    private fun nextConfirmedOnLabel(data: AppData, queueId: Long, dateIso: String, endSlot: Int): String {
        val today = data.days.firstOrNull { it.date == dateIso && it.hasSchedule }
        if (today != null) {
            val statuses = today.statusesFor(queueId)
            for (index in endSlot.coerceIn(0, Statuses.SLOT_COUNT) until Statuses.SLOT_COUNT) {
                if (statusCategory(statuses.getOrNull(index) ?: Statuses.ON) == StatusCategory.ON) {
                    return slotStartLabel(data, index)
                }
            }
        }
        val laterDays = data.days
            .filter { it.hasSchedule && it.date > dateIso }
            .sortedBy { it.date }
        for (day in laterDays) {
            val statuses = day.statusesFor(queueId)
            val index = (0 until Statuses.SLOT_COUNT).firstOrNull { slot ->
                statusCategory(statuses.getOrNull(slot) ?: Statuses.ON) == StatusCategory.ON
            }
            if (index != null) return "${KyivTime.shortDate(day.date)} ${slotStartLabel(data, index)}"
        }
        return slotStartLabel(data, endSlot)
    }

    private fun kyivMinuteOfDay(nowMs: Long): Int {
        val zdt = Instant.ofEpochMilli(nowMs).atZone(KyivTime.zone)
        return zdt.hour * 60 + zdt.minute
    }

    private fun lastSeenKey(profileId: String): String = "$KEY_LAST_SEEN_PREFIX$profileId"

    private fun warnedKey(
        profileId: String,
        queueId: Long,
        date: String,
        startSlot: Int,
        warnMinutes: Int,
    ): String = "$KEY_WARNED_PREFIX$profileId|$queueId|$date|$startSlot|$warnMinutes"

    // -----------------------------------------------------------------------
    // Dispatch & history
    // -----------------------------------------------------------------------

    /**
     * Delivers one per-profile notification and records the outcome:
     * quiet hours first, then the system permission/channel state, then the post.
     * Never throws.
     */
    @SuppressLint("MissingPermission") // System permission and channel state are checked right above notify().
    private fun dispatch(
        context: Context,
        profile: AddressProfile,
        profileName: String,
        queueName: String,
        kind: String,
        title: String,
        body: String,
        nowMs: Long,
        rules: NotificationRules?,
        ignoreQuiet: Boolean = false,
        tagSuffix: String? = null,
    ): String {
        val appContext = context.applicationContext ?: context
        if (!ignoreQuiet && rules != null && rules.isQuietAt(kyivMinuteOfDay(nowMs))) {
            recordHistory(
                appContext, nowMs, profile, profileName, queueName, kind, title, body,
                NotificationDelivery.SUPPRESSED_QUIET, QUIET_DETAIL,
            )
            return NotificationDelivery.SUPPRESSED_QUIET
        }
        if (!isSystemDeliveryAllowed(appContext)) {
            recordHistory(
                appContext, nowMs, profile, profileName, queueName, kind, title, body,
                NotificationDelivery.SUPPRESSED_SYSTEM, null,
            )
            return NotificationDelivery.SUPPRESSED_SYSTEM
        }
        val tag = notificationTag(profile.id, kind, tagSuffix)
        val id = kindStableId(kind)
        var failureDetail: String? = null
        val delivery = try {
            val contentIntent = PendingIntent.getActivity(
                appContext,
                tag.hashCode(),
                Intent(appContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    data = "energymk://notification/$tag".toUri()
                    putExtra(EXTRA_PROFILE_ID, profile.id)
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
                .setWhen(nowMs)
                .setContentIntent(contentIntent)
                .build()
            NotificationManagerCompat.from(appContext).notify(tag, id, notification)
            NotificationDelivery.POSTED
        } catch (t: Throwable) {
            failureDetail = buildString {
                append(t.javaClass.simpleName)
                val message = t.message?.trim().orEmpty()
                if (message.isNotEmpty()) append(": ").append(message)
            }.take(160)
            NotificationDelivery.FAILED
        }
        recordHistory(
            appContext, nowMs, profile, profileName, queueName, kind, title, body,
            delivery, failureDetail,
        )
        return delivery
    }

    private fun recordHistory(
        context: Context,
        timestampMs: Long,
        profile: AddressProfile,
        profileName: String,
        queueName: String,
        kind: String,
        title: String,
        body: String,
        delivery: String,
        deliveryDetail: String?,
    ) {
        try {
            NotificationHistoryStore.recordNew(
                context = context,
                timestampMs = timestampMs,
                profileId = profile.id,
                profileName = profileName,
                queueName = queueName,
                kind = kind,
                title = title,
                body = body,
                delivery = delivery,
                deliveryDetail = deliveryDetail,
            )
        } catch (_: Throwable) {
            // Logging must never break delivery.
        }
    }

    private fun kindStableId(kind: String): Int = when (kind) {
        NotificationKinds.WARNING -> NOTIF_ID_WARNING
        NotificationKinds.OUTAGE_START -> NOTIF_ID_OUTAGE_START
        NotificationKinds.RESTORE -> NOTIF_ID_RESTORE
        NotificationKinds.UNCERTAINTY -> NOTIF_ID_UNCERTAINTY
        NotificationKinds.SCHEDULE_CHANGE -> NOTIF_ID_SCHEDULE_CHANGE
        NotificationKinds.TEST -> NOTIF_ID_TEST
        else -> NOTIF_ID_SCHEDULE_CHANGE
    }

    private fun isSystemDeliveryAllowed(context: Context): Boolean {
        return try {
            val appContext = context.applicationContext ?: context
            rememberContext(appContext)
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

    // -----------------------------------------------------------------------
    // Shared helpers
    // -----------------------------------------------------------------------

    private fun rememberContext(context: Context) {
        try {
            val appContext = context.applicationContext ?: context
            cachedStatePrefs = appContext.getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            // Best effort: only the context-less planner overload depends on it.
        }
    }

    private fun energyApp(context: Context): EnergyApplication? =
        context.applicationContext as? EnergyApplication

    private fun statePrefs(context: Context): SharedPreferences =
        (context.applicationContext ?: context)
            .getSharedPreferences(STATE_PREFS_NAME, Context.MODE_PRIVATE)

    private fun statePrefsSafe(context: Context): SharedPreferences? = try {
        statePrefs(context)
    } catch (_: Throwable) {
        null
    }
}

/**
 * Resolves the GPV sub-queue of an address profile: stored queue id first, then
 * trimmed queue name. Returns null when a profile specifies a non-empty queue
 * name or positive queue id that matches no sub-queue (never silently falls
 * back to another queue). The default "6.2" / first sub-queue fallback applies
 * only to uninitialized legacy profiles (`queueId <= 0L && queueName.isBlank()`).
 */
internal fun resolveProfileQueue(profile: AddressProfile, data: AppData): QueueInfo? {
    val subQueues = data.subQueues()
    if (subQueues.isEmpty()) return null
    val name = profile.queueName.trim()
    if (profile.queueId > 0L) {
        subQueues.firstOrNull { it.id == profile.queueId }?.let { return it }
    }
    if (name.isNotEmpty()) {
        subQueues.firstOrNull { it.name == name }?.let { return it }
    }
    if (profile.queueId <= 0L && name.isEmpty()) {
        subQueues.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE }?.let { return it }
        return subQueues.firstOrNull()
    }
    return null
}

/** User-facing profile name with the localized fallback for unnamed profiles. */
internal fun profileDisplayName(profile: AddressProfile, s: AppStrings): String =
    profile.name.trim().ifBlank { s.raw(R.string.prof_default_name) }
