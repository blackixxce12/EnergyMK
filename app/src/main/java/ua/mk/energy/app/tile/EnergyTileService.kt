package ua.mk.energy.app.tile

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusNextLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.notifications.profileDisplayName
import ua.mk.energy.app.notifications.resolveProfileQueue
import ua.mk.energy.app.ui.util.KyivTime

/** Immutable render state of the Quick Settings tile. */
private data class TileSnapshot(
    val label: String,
    val subtitle: String,
    val contentDescription: String,
    val state: Int,
    val profileId: String? = null,
)

/**
 * Quick Settings tile mirroring the active address profile's current status.
 *
 * All preference/cache reads happen on an IO coroutine; the tile is updated on
 * the main thread through [Handler]. The tile never blocks the main thread and
 * never crashes Quick Settings: every step is guarded and falls back to a
 * "no data" state. Tapping the tile opens [MainActivity] with the active
 * profile id extra ([EnergyNotifications.EXTRA_PROFILE_ID]).
 */
class EnergyTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshGeneration = AtomicLong(0L)
    private var refreshJob: Job? = null

    @Volatile
    private var listening = false

    @Volatile
    private var currentProfileId: String? = null

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        // Show the last known snapshot immediately, then refresh in the background.
        lastSnapshot?.let { applySnapshot(it) }
        requestRefresh()
    }

    override fun onStopListening() {
        listening = false
        refreshGeneration.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = null
        mainHandler.removeCallbacksAndMessages(null)
        super.onStopListening()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val launch = Runnable {
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    currentProfileId?.takeIf { it.isNotBlank() }?.let {
                        putExtra(EnergyNotifications.EXTRA_PROFILE_ID, it)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pendingIntent = PendingIntent.getActivity(
                        this,
                        CLICK_REQUEST_CODE,
                        intent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    )
                    startActivityAndCollapse(pendingIntent)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            } catch (_: Throwable) {
                // Opening the app from a tile must never crash the system UI.
            }
        }
        try {
            if (isLocked) {
                unlockAndRun(launch)
            } else {
                launch.run()
            }
        } catch (_: Throwable) {
            // Opening the app from a tile must never crash the system UI.
        }
    }

    override fun onDestroy() {
        listening = false
        refreshGeneration.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = null
        mainHandler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun requestRefresh() {
        val generation = refreshGeneration.incrementAndGet()
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val snapshot = try {
                loadSnapshot(applicationContext)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            } ?: return@launch
            ensureActive()
            if (refreshGeneration.get() != generation) return@launch
            lastSnapshot = snapshot
            currentProfileId = snapshot.profileId
            if (listening) {
                mainHandler.post {
                    if (listening && refreshGeneration.get() == generation) {
                        applySnapshot(snapshot)
                    }
                }
            }
        }
    }

    private fun applySnapshot(snapshot: TileSnapshot) {
        try {
            currentProfileId = snapshot.profileId
            val tile = qsTile ?: return
            tile.label = snapshot.label
            tile.state = snapshot.state
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                tile.subtitle = snapshot.subtitle
                tile.contentDescription = snapshot.contentDescription
            }
            tile.icon = Icon.createWithResource(this, R.drawable.ic_tile_energy)
            tile.updateTile()
        } catch (_: Throwable) {
            // Never let a tile refresh crash Quick Settings.
        }
    }

    private suspend fun loadSnapshot(appContext: Context): TileSnapshot {
        val nowMs = System.currentTimeMillis()
        val app = appContext as? EnergyApplication
        val prefs = try {
            app?.preferences?.flow?.first() ?: UserPrefs()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            UserPrefs()
        }
        val data = try {
            if (app != null) {
                withContext(Dispatchers.IO) { app.repository.loadCache() }.takeIf { it.ok }?.data
            } else {
                null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        return try {
            buildSnapshot(appContext, prefs, data, nowMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallbackSnapshot(appContext, prefs)
        }
    }

    companion object {
        private const val CLICK_REQUEST_CODE = 7401

        @Volatile
        private var lastSnapshot: TileSnapshot? = null

        /**
         * Kept as a no-op for caller compatibility: the manifest declares
         * `ACTIVE_TILE = false`, so Quick Settings refreshes the tile whenever
         * it enters listening state and `requestListeningState` would only send
         * wasted binder IPC.
         */
        @Suppress("UNUSED_PARAMETER")
        fun requestUpdate(context: Context) {}
    }
}

private fun buildSnapshot(
    context: Context,
    prefs: UserPrefs,
    data: AppData?,
    nowMs: Long,
): TileSnapshot {
    val s = AppStrings.forLanguage(context, prefs.language)
    val now = KyivTime.now(nowMs)
    val profile = prefs.activeProfile()
    val profileName = profileDisplayName(profile, s)
    val fallbackQueueName = profile.queueName.trim().ifBlank {
        prefs.selectedQueue.ifBlank { UserPrefs.DEFAULT_QUEUE }
    }

    if (data == null || data.queues.isEmpty()) {
        val label = s.raw(R.string.tile_label_no_data)
        val subtitle = s.raw(R.string.tile_subtitle_no_data, profileName)
        return TileSnapshot(
            label = label,
            subtitle = subtitle,
            contentDescription = "$label · $subtitle",
            state = Tile.STATE_UNAVAILABLE,
            profileId = profile.id,
        )
    }

    val queue = resolveProfileQueue(profile, data)
    if (queue == null) {
        val label = s.raw(R.string.tile_label_non_sub)
        val subtitle = s.raw(R.string.tile_subtitle_non_sub, profileName, fallbackQueueName)
        return TileSnapshot(
            label = label,
            subtitle = subtitle,
            contentDescription = "$label · $subtitle",
            state = Tile.STATE_UNAVAILABLE,
            profileId = profile.id,
        )
    }

    val day = data.days.firstOrNull { it.date == now.date && it.hasSchedule }
    if (day == null) {
        val label = s.raw(R.string.tile_label_no_schedule)
        val subtitle = s.raw(R.string.tile_subtitle_no_schedule, profileName)
        return TileSnapshot(
            label = label,
            subtitle = subtitle,
            contentDescription = "$label · $subtitle",
            state = Tile.STATE_UNAVAILABLE,
            profileId = profile.id,
        )
    }

    val statuses = day.statusesFor(queue.id)
    val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
    val code = statuses.getOrNull(slotIndex) ?: Statuses.ON
    val category = statusCategory(code)
    val displayKey = statusKey(code)
    val statusLabel = statusFullLabel(s, code)
    val label = when (displayKey) {
        Statuses.ON -> s.raw(R.string.tile_label_on, queue.name)
        Statuses.POSSIBLE_OUTAGE -> s.raw(R.string.tile_label_possible, queue.name)
        Statuses.PROBABLY_OFF -> s.raw(R.string.tile_label_probably_switching, queue.name)
        Statuses.SURE_OFF -> s.raw(R.string.tile_label_sure_off, queue.name)
        else -> s.raw(R.string.tile_label_off, queue.name)
    }
    val nextIndex = ((slotIndex + 1) until Statuses.SLOT_COUNT).firstOrNull { index ->
        statusKey(statuses.getOrNull(index) ?: Statuses.ON) != displayKey
    }
    val subtitle = if (nextIndex != null) {
        val nextCode = statuses.getOrNull(nextIndex) ?: Statuses.ON
        val nextTime = data.timeSeries.getOrNull(nextIndex)?.start?.takeIf { it.isNotBlank() }
            ?: KyivTime.formatMinutesOfDay(nextIndex * Statuses.SLOT_MINUTES)
        s.raw(
            R.string.tile_subtitle_next,
            profileName,
            now.currentSlotRange,
            "$nextTime — ${statusNextLabel(s, nextCode)}",
        )
    } else {
        s.raw(R.string.tile_subtitle, profileName, now.currentSlotRange)
    }
    return TileSnapshot(
        label = label,
        subtitle = subtitle,
        contentDescription = s.raw(
            R.string.tile_content_desc,
            profileName,
            queue.name,
            statusLabel,
            now.currentSlotRange,
        ),
        state = if (category == StatusCategory.ON) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE,
        profileId = profile.id,
    )
}

private fun fallbackSnapshot(context: Context, prefs: UserPrefs): TileSnapshot {
    return try {
        val s = AppStrings.forLanguage(context, prefs.language)
        val label = s.raw(R.string.tile_label_no_data)
        val profileName = profileDisplayName(prefs.activeProfile(), s)
        val subtitle = s.raw(R.string.tile_subtitle_no_data, profileName)
        TileSnapshot(
            label = label,
            subtitle = subtitle,
            contentDescription = "$label · $subtitle",
            state = Tile.STATE_UNAVAILABLE,
            profileId = null,
        )
    } catch (_: Throwable) {
        TileSnapshot(
            label = "Energy MK",
            subtitle = "",
            contentDescription = "Energy MK",
            state = Tile.STATE_UNAVAILABLE,
            profileId = null,
        )
    }
}
