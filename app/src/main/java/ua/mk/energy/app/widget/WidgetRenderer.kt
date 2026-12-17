package ua.mk.energy.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.net.toUri
import kotlin.math.roundToInt
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusCategoryLabel
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Builds [RemoteViews] for both widgets from a resolved [WidgetState].
 * Only classic RemoteViews setters are used so everything works down to API 26:
 * text and resources are swapped, state containers are toggled with visibility,
 * and no dynamic view-background mutation is required.
 */
internal object WidgetRenderer {

    private const val REQ_STATUS_OPEN = 4101
    private const val REQ_STATUS_REFRESH = 4102
    private const val REQ_SCHEDULE_OPEN = 4201
    private const val REQ_SCHEDULE_REFRESH = 4202
    private const val REQ_SCHEDULE_GRID = 4203

    /** FLAG_MUTABLE only exists on API 31+; older releases are mutable by default. */
    private val mutableFlag: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    // -----------------------------------------------------------------------
    // Status widget
    // -----------------------------------------------------------------------

    fun statusViews(context: Context, state: WidgetState, appWidgetId: Int): RemoteViews {
        val s = state.s
        val views = RemoteViews(context.packageName, R.layout.widget_status)

        // Header interactions are identical in every state.
        views.setTextViewText(R.id.widget_queue_pill, state.queueName)
        views.setContentDescription(R.id.widget_refresh, s.widgetRefresh)
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshPendingIntent(context, REQ_STATUS_REFRESH))
        views.setOnClickPendingIntent(R.id.widget_status_root, openAppPendingIntent(context, REQ_STATUS_OPEN))

        // Reset every switchable part, then enable what the current state needs.
        views.setViewVisibility(R.id.widget_status_active, View.GONE)
        views.setViewVisibility(R.id.widget_status_noschedule, View.GONE)
        views.setViewVisibility(R.id.widget_status_nonsub, View.GONE)
        views.setViewVisibility(R.id.widget_status_nodata, View.GONE)
        views.setViewVisibility(R.id.widget_progress_on, View.GONE)
        views.setViewVisibility(R.id.widget_progress_probably, View.GONE)
        views.setViewVisibility(R.id.widget_progress_off, View.GONE)
        views.setViewVisibility(R.id.widget_next_row, View.GONE)
        views.setViewVisibility(R.id.widget_status_footer, View.GONE)

        when (state.ui) {
            WidgetUiState.ACTIVE -> {
                val statuses = state.statuses.orEmpty()
                val code = statuses.getOrElse(state.now.slotIndex) { Statuses.ON }
                val category = statusCategory(code)

                views.setViewVisibility(R.id.widget_status_active, View.VISIBLE)
                views.setImageViewResource(R.id.widget_status_badge_plate, badgePlateRes(category))
                views.setImageViewResource(R.id.widget_status_badge_icon, badgeIconRes(category))
                views.setTextViewText(R.id.widget_status_label, statusCategoryLabel(s, code))
                val minutesLeft = KyivTime.minutesLeftInSlot(state.now.secondsIntoSlot)
                views.setTextViewText(
                    R.id.widget_status_subtitle,
                    s.widgetSlotLeft(state.now.currentSlotRange, minutesLeft),
                )

                val progressId = when (category) {
                    StatusCategory.ON -> R.id.widget_progress_on
                    StatusCategory.PROBABLY -> R.id.widget_progress_probably
                    StatusCategory.OFF -> R.id.widget_progress_off
                }
                val percent = (state.now.slotProgress * 100f).roundToInt().coerceIn(0, 100)
                views.setViewVisibility(progressId, View.VISIBLE)
                views.setProgressBar(progressId, 100, percent, false)

                views.setViewVisibility(R.id.widget_next_row, View.VISIBLE)
                views.setTextViewText(R.id.widget_next_text, nextChangeText(state, statuses))

                val updated = state.updatedLabel
                if (updated != null) {
                    views.setViewVisibility(R.id.widget_status_footer, View.VISIBLE)
                    views.setTextViewText(R.id.widget_status_footer, updated)
                }
            }

            WidgetUiState.NO_SCHEDULE_TODAY -> {
                views.setViewVisibility(R.id.widget_status_noschedule, View.VISIBLE)
                views.setTextViewText(R.id.widget_noschedule_title, s.widgetNoScheduleToday)
                views.setTextViewText(R.id.widget_noschedule_subtitle, todayTitle(state))
                val updated = state.updatedLabel
                if (updated != null) {
                    views.setViewVisibility(R.id.widget_status_footer, View.VISIBLE)
                    views.setTextViewText(R.id.widget_status_footer, updated)
                }
            }

            WidgetUiState.NON_SUB -> {
                views.setViewVisibility(R.id.widget_status_nonsub, View.VISIBLE)
                views.setTextViewText(R.id.widget_nonsub_title, s.widgetNonSub)
                val updated = state.updatedLabel
                if (updated != null) {
                    views.setViewVisibility(R.id.widget_status_footer, View.VISIBLE)
                    views.setTextViewText(R.id.widget_status_footer, updated)
                }
            }

            WidgetUiState.NO_DATA -> {
                views.setViewVisibility(R.id.widget_status_nodata, View.VISIBLE)
                views.setTextViewText(R.id.widget_nodata_title, s.widgetNoDataTitle)
                views.setTextViewText(R.id.widget_nodata_text, s.widgetNoDataText)
            }
        }
        return views
    }

    // -----------------------------------------------------------------------
    // Schedule widget
    // -----------------------------------------------------------------------

    @Suppress("DEPRECATION")
    fun scheduleViews(context: Context, state: WidgetState, appWidgetId: Int, gridGeneration: Long): RemoteViews {
        val s = state.s
        val views = RemoteViews(context.packageName, R.layout.widget_schedule)

        views.setTextViewText(R.id.widget_schedule_title, s.widgetScheduleLabel)
        views.setTextViewText(R.id.widget_queue_pill, state.queueName)
        views.setContentDescription(R.id.widget_refresh, s.widgetRefresh)
        views.setOnClickPendingIntent(R.id.widget_refresh, refreshPendingIntent(context, REQ_SCHEDULE_REFRESH))
        views.setOnClickPendingIntent(R.id.widget_schedule_root, openAppPendingIntent(context, REQ_SCHEDULE_OPEN))

        views.setViewVisibility(R.id.widget_schedule_active, View.GONE)
        views.setViewVisibility(R.id.widget_schedule_empty, View.GONE)
        views.setViewVisibility(R.id.widget_schedule_footer_row, View.GONE)

        when (state.ui) {
            WidgetUiState.ACTIVE -> {
                val statuses = state.statuses.orEmpty()
                val dayLabel = state.day?.dateLabel?.takeIf { it.isNotBlank() }
                    ?: KyivTime.formatDateLabel(state.now.date)

                views.setViewVisibility(R.id.widget_schedule_date, View.VISIBLE)
                views.setTextViewText(R.id.widget_schedule_date, "${s.widgetToday} · $dayLabel")

                views.setViewVisibility(R.id.widget_schedule_active, View.VISIBLE)

                views.setTextViewText(R.id.widget_summary_light_label, s.widgetSummaryLight)
                views.setTextViewText(R.id.widget_summary_off_label, s.widgetSummaryOff)
                views.setTextViewText(R.id.widget_summary_probably_label, s.widgetSummaryProbably)
                val (onMinutes, offMinutes, probablyMinutes) = summaryMinutes(statuses)
                views.setTextViewText(R.id.widget_summary_light_value, KyivTime.formatDuration(onMinutes, s))
                views.setTextViewText(R.id.widget_summary_off_value, KyivTime.formatDuration(offMinutes, s))
                views.setTextViewText(
                    R.id.widget_summary_probably_value,
                    KyivTime.formatDuration(probablyMinutes, s),
                )

                views.setTextViewText(R.id.widget_legend_on, s.legendOn)
                views.setTextViewText(R.id.widget_legend_probably, s.legendProbably)
                views.setTextViewText(R.id.widget_legend_off, s.legendOff)

                // The grid is backed by ScheduleWidgetService. The 2-argument overload is the
                // stable public API for API 26+; per-instance intents are told apart by their
                // unique data URI (set in gridAdapterIntent).
                views.setRemoteAdapter(R.id.widget_schedule_grid, gridAdapterIntent(context, appWidgetId, gridGeneration))
                views.setPendingIntentTemplate(R.id.widget_schedule_grid, gridTemplatePendingIntent(context))

                views.setViewVisibility(R.id.widget_schedule_footer_row, View.VISIBLE)
                views.setTextViewText(R.id.widget_schedule_updated, state.updatedLabel.orEmpty())
                views.setTextViewText(R.id.widget_schedule_kyiv, KyivTime.kyivChipLabel(state.nowMs, s))
            }

            WidgetUiState.NO_SCHEDULE_TODAY, WidgetUiState.NON_SUB -> {
                val noSchedule = state.ui == WidgetUiState.NO_SCHEDULE_TODAY
                val dayLabel = state.day?.dateLabel?.takeIf { it.isNotBlank() }
                views.setViewVisibility(R.id.widget_schedule_date, View.VISIBLE)
                views.setTextViewText(
                    R.id.widget_schedule_date,
                    if (dayLabel != null) "${s.widgetToday} · $dayLabel" else s.widgetToday,
                )

                views.setViewVisibility(R.id.widget_schedule_empty, View.VISIBLE)
                views.setImageViewResource(
                    R.id.widget_empty_icon,
                    if (noSchedule) R.drawable.widget_ic_calendar_light else R.drawable.widget_ic_power_light,
                )
                views.setTextViewText(
                    R.id.widget_empty_title,
                    if (noSchedule) s.widgetNoScheduleToday else s.widgetNonSub,
                )
                views.setTextViewText(R.id.widget_empty_text, todayTitle(state))

                views.setViewVisibility(R.id.widget_schedule_footer_row, View.VISIBLE)
                views.setTextViewText(R.id.widget_schedule_updated, state.updatedLabel.orEmpty())
                views.setTextViewText(R.id.widget_schedule_kyiv, KyivTime.kyivChipLabel(state.nowMs, s))
            }

            WidgetUiState.NO_DATA -> {
                views.setViewVisibility(R.id.widget_schedule_date, View.GONE)
                views.setViewVisibility(R.id.widget_schedule_empty, View.VISIBLE)
                views.setImageViewResource(R.id.widget_empty_icon, R.drawable.widget_ic_cloud_off_light)
                views.setTextViewText(R.id.widget_empty_title, s.widgetNoDataTitle)
                views.setTextViewText(R.id.widget_empty_text, s.widgetNoDataText)
            }
        }
        return views
    }

    // -----------------------------------------------------------------------
    // Resources & intents
    // -----------------------------------------------------------------------

    private fun badgePlateRes(category: StatusCategory): Int = when (category) {
        StatusCategory.ON -> R.drawable.widget_badge_on
        StatusCategory.PROBABLY -> R.drawable.widget_badge_probably
        StatusCategory.OFF -> R.drawable.widget_badge_off
    }

    private fun badgeIconRes(category: StatusCategory): Int = when (category) {
        StatusCategory.ON -> R.drawable.widget_ic_lightbulb_navy
        StatusCategory.PROBABLY -> R.drawable.widget_ic_question_navy
        StatusCategory.OFF -> R.drawable.widget_ic_power_navy
    }

    private fun openAppIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun openAppPendingIntent(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            openAppIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun refreshPendingIntent(context: Context, requestCode: Int): PendingIntent {
        val intent = Intent(context, WidgetRefreshReceiver::class.java)
            .setAction(WidgetRefreshReceiver.ACTION_REFRESH)
            .setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Template for grid cell taps. Collection items combine this template with a
     * fill-in intent, so it must be mutable on Android 12+; the intent itself is
     * explicit (MainActivity) and the fill-in intent is empty.
     */
    private fun gridTemplatePendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQ_SCHEDULE_GRID,
            openAppIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
        )

    /**
     * Unique adapter intent per widget instance and per update generation, so the
     * launcher binds a distinct factory and reloads the grid on every update.
     */
    private fun gridAdapterIntent(context: Context, appWidgetId: Int, gridGeneration: Long): Intent =
        Intent(context, ScheduleWidgetService::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = "energywidget://schedule/$appWidgetId/$gridGeneration".toUri()
        }
}
