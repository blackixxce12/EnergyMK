package ua.mk.energy.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.net.toUri
import kotlin.math.roundToInt
import ua.mk.energy.app.MainActivity
import ua.mk.energy.app.R
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusShortLabel
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.util.KyivTime

/**
 * Builds [RemoteViews] for both widgets from a resolved [WidgetState].
 * Only classic RemoteViews setters are used so everything works down to API 26:
 * text and resources are swapped, state containers are toggled with visibility,
 * and no dynamic view-background mutation is required.
 *
 * Every config-dependent property (backgrounds, text colours, icon tints,
 * accent bar, compact-mode visibilities) is explicitly set on every render so
 * switching colour scheme or size never leaves stale styling behind.
 */
internal object WidgetRenderer {

    private const val REQ_STATUS_OPEN = 4101
    private const val REQ_STATUS_REFRESH = 4102
    private const val REQ_SCHEDULE_OPEN = 4201
    private const val REQ_SCHEDULE_REFRESH = 4202
    private const val REQ_SCHEDULE_GRID = 4203
    private const val REQUEST_CODE_STRIDE = 256

    // Dark "navy" palette (original widget look).
    private val NAVY_TEXT_PRIMARY = 0xFFFFFFFF.toInt()
    private val NAVY_TEXT_SECONDARY = 0xFFB9D3EA.toInt()
    private val NAVY_TEXT_FOOTER = 0xFF8FB4D6.toInt()
    private val NAVY_NEXT_TEXT = 0xFFE6F0FA.toInt()
    private val NAVY_SUMMARY_ON = 0xFF4ADE80.toInt()
    private val NAVY_SUMMARY_OFF = 0xFFF87171.toInt()
    private val NAVY_SUMMARY_PROBABLY = 0xFFFBBF24.toInt()

    // Light palette (dark text and pastel surfaces with accessible contrast).
    private val LIGHT_TEXT_PRIMARY = 0xFF0B2E4F.toInt()
    private val LIGHT_TEXT_SECONDARY = 0xFF35506B.toInt()
    private val LIGHT_TEXT_FOOTER = 0xFF5A7188.toInt()
    private val LIGHT_SUMMARY_ON = 0xFF15803D.toInt()
    private val LIGHT_SUMMARY_OFF = 0xFFB91C1C.toInt()
    private val LIGHT_SUMMARY_PROBABLY = 0xFFB45309.toInt()

    /** Per-process salt keeps adapter URIs distinct across restarts and reboots. */
    private val processToken: String = "${System.currentTimeMillis()}_${SystemClock.elapsedRealtimeNanos()}"

    /** FLAG_MUTABLE only exists on API 31+; older releases are mutable by default. */
    private val mutableFlag: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

    // -----------------------------------------------------------------------
    // Status widget
    // -----------------------------------------------------------------------

    fun statusViews(context: Context, state: WidgetState, appWidgetId: Int): RemoteViews {
        val s = state.s
        val views = RemoteViews(context.packageName, R.layout.widget_status)
        // At large system font scales the 4x2 card cannot fit secondary rows
        // together with a two-line official status label; treat it like the
        // compact layout (status + slot progress stay visible).
        val largeFont = context.resources.configuration.fontScale >= 1.5f
        val compact = state.config.isCompact || largeFont
        val header = headerText(state)

        applyStatusTheme(views, state)

        // Header interactions are identical in every state.
        val profileId = state.resolvedProfileId
        views.setTextViewText(R.id.widget_queue_pill, header)
        views.setContentDescription(R.id.widget_refresh_touch, s.widgetRefresh)
        views.setOnClickPendingIntent(
            R.id.widget_refresh_touch,
            refreshPendingIntent(context, REQ_STATUS_REFRESH, appWidgetId),
        )
        views.setOnClickPendingIntent(
            R.id.widget_status_root,
            openAppPendingIntent(context, REQ_STATUS_OPEN, appWidgetId, profileId),
        )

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
                val displayKey = statusKey(code)

                views.setViewVisibility(R.id.widget_status_active, View.VISIBLE)
                views.setImageViewResource(R.id.widget_status_badge_plate, badgePlateRes(displayKey))
                views.setImageViewResource(R.id.widget_status_badge_icon, badgeIconRes(displayKey))
                views.setTextViewText(R.id.widget_status_label, statusFullLabel(s, code))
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

                if (!compact) {
                    views.setViewVisibility(R.id.widget_next_row, View.VISIBLE)
                    views.setTextViewText(R.id.widget_next_text, nextChangeText(state, statuses))

                    val updated = state.updatedLabel
                    if (updated != null) {
                        views.setViewVisibility(R.id.widget_status_footer, View.VISIBLE)
                        views.setTextViewText(R.id.widget_status_footer, updated)
                    }
                }
            }

            WidgetUiState.NO_SCHEDULE_TODAY -> {
                views.setViewVisibility(R.id.widget_status_noschedule, View.VISIBLE)
                views.setTextViewText(R.id.widget_noschedule_title, s.widgetNoScheduleToday)
                views.setTextViewText(R.id.widget_noschedule_subtitle, todayTitle(state))
                showStatusFooter(views, state, compact)
            }

            WidgetUiState.NON_SUB -> {
                views.setViewVisibility(R.id.widget_status_nonsub, View.VISIBLE)
                views.setTextViewText(R.id.widget_nonsub_title, s.widgetNonSub)
                showStatusFooter(views, state, compact)
            }

            WidgetUiState.NO_DATA -> {
                views.setViewVisibility(R.id.widget_status_nodata, View.VISIBLE)
                views.setTextViewText(R.id.widget_nodata_title, s.widgetNoDataTitle)
                views.setTextViewText(R.id.widget_nodata_text, s.widgetNoDataText)
            }
        }
        return views
    }

    private fun showStatusFooter(views: RemoteViews, state: WidgetState, compact: Boolean) {
        if (compact) return
        val updated = state.updatedLabel ?: return
        views.setViewVisibility(R.id.widget_status_footer, View.VISIBLE)
        views.setTextViewText(R.id.widget_status_footer, updated)
    }

    /**
     * Applies the colour scheme to every themed view of the status widget:
     * navy = original dark card; light = light card with dark text; accent =
     * navy card plus a top accent bar tinted with the profile colour.
     */
    private fun applyStatusTheme(views: RemoteViews, state: WidgetState) {
        val light = state.isLight

        views.setInt(
            R.id.widget_status_root,
            "setBackgroundResource",
            if (light) R.drawable.widget_card_bg_light else R.drawable.widget_card_bg,
        )
        applyAccentLine(views, state)

        views.setTextColor(
            R.id.widget_brand_title,
            if (light) LIGHT_TEXT_PRIMARY else NAVY_TEXT_PRIMARY,
        )

        views.setInt(
            R.id.widget_queue_pill,
            "setBackgroundResource",
            if (light) R.drawable.widget_chip_bg_light else R.drawable.widget_chip_bg,
        )
        views.setTextColor(
            R.id.widget_queue_pill,
            if (light) LIGHT_TEXT_PRIMARY else NAVY_TEXT_PRIMARY,
        )

        views.setInt(
            R.id.widget_refresh,
            "setBackgroundResource",
            if (light) R.drawable.widget_refresh_bg_light else R.drawable.widget_refresh_bg,
        )
        views.setInt(
            R.id.widget_refresh,
            "setColorFilter",
            if (light) LIGHT_TEXT_SECONDARY else NAVY_TEXT_PRIMARY,
        )

        val primary = if (light) LIGHT_TEXT_PRIMARY else NAVY_TEXT_PRIMARY
        val secondary = if (light) LIGHT_TEXT_SECONDARY else NAVY_TEXT_SECONDARY
        val footer = if (light) LIGHT_TEXT_FOOTER else NAVY_TEXT_FOOTER

        views.setTextColor(R.id.widget_status_label, primary)
        views.setTextColor(R.id.widget_status_subtitle, secondary)
        views.setTextColor(R.id.widget_noschedule_title, primary)
        views.setTextColor(R.id.widget_noschedule_subtitle, secondary)
        views.setTextColor(R.id.widget_nonsub_title, primary)
        views.setTextColor(R.id.widget_nodata_title, primary)
        views.setTextColor(R.id.widget_nodata_text, secondary)

        views.setInt(
            R.id.widget_next_row,
            "setBackgroundResource",
            if (light) R.drawable.widget_next_bg_light else R.drawable.widget_next_bg,
        )
        views.setTextColor(R.id.widget_next_text, if (light) LIGHT_TEXT_PRIMARY else NAVY_NEXT_TEXT)
        views.setInt(
            R.id.widget_next_icon,
            "setColorFilter",
            if (light) LIGHT_TEXT_SECONDARY else NAVY_TEXT_SECONDARY,
        )

        views.setTextColor(R.id.widget_status_footer, footer)
    }

    // -----------------------------------------------------------------------
    // Schedule widget
    // -----------------------------------------------------------------------

    @Suppress("DEPRECATION")
    fun scheduleViews(context: Context, state: WidgetState, appWidgetId: Int, gridGeneration: Long): RemoteViews {
        val s = state.s
        val views = RemoteViews(context.packageName, R.layout.widget_schedule)
        val compact = state.config.isCompact
        val header = headerText(state)

        applyScheduleTheme(views, state)

        // Compact size hides the day summary and the legend, keeping the date,
        // title, grid and footer.
        val secondaryVisibility = if (compact) View.GONE else View.VISIBLE
        views.setViewVisibility(R.id.widget_schedule_summary_row, secondaryVisibility)
        views.setViewVisibility(R.id.widget_schedule_legend_row, secondaryVisibility)

        val profileId = state.resolvedProfileId
        views.setTextViewText(R.id.widget_schedule_title, s.widgetScheduleLabel)
        views.setTextViewText(R.id.widget_queue_pill, header)
        views.setContentDescription(R.id.widget_refresh_touch, s.widgetRefresh)
        views.setOnClickPendingIntent(
            R.id.widget_refresh_touch,
            refreshPendingIntent(context, REQ_SCHEDULE_REFRESH, appWidgetId),
        )
        views.setOnClickPendingIntent(
            R.id.widget_schedule_root,
            openAppPendingIntent(context, REQ_SCHEDULE_OPEN, appWidgetId, profileId),
        )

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
                views.setTextViewText(R.id.widget_summary_light_value, summaryDurationLabel(onMinutes, s))
                views.setTextViewText(R.id.widget_summary_off_value, summaryDurationLabel(offMinutes, s))
                views.setTextViewText(
                    R.id.widget_summary_probably_value,
                    summaryDurationLabel(probablyMinutes, s),
                )

                views.setTextViewText(R.id.widget_legend_on, statusShortLabel(s, Statuses.ON))
                views.setTextViewText(R.id.widget_legend_possible, statusShortLabel(s, Statuses.POSSIBLE_OUTAGE))
                views.setTextViewText(R.id.widget_legend_probably, statusShortLabel(s, Statuses.PROBABLY_OFF))
                views.setTextViewText(R.id.widget_legend_off, statusShortLabel(s, Statuses.OFF))
                views.setTextViewText(R.id.widget_legend_sure_off, statusShortLabel(s, Statuses.SURE_OFF))
                views.setContentDescription(R.id.widget_legend_on, statusFullLabel(s, Statuses.ON))
                views.setContentDescription(R.id.widget_legend_possible, statusFullLabel(s, Statuses.POSSIBLE_OUTAGE))
                views.setContentDescription(R.id.widget_legend_probably, statusFullLabel(s, Statuses.PROBABLY_OFF))
                views.setContentDescription(R.id.widget_legend_off, statusFullLabel(s, Statuses.OFF))
                views.setContentDescription(R.id.widget_legend_sure_off, statusFullLabel(s, Statuses.SURE_OFF))

                // The grid is backed by ScheduleWidgetService. The 2-argument overload is the
                // stable public API for API 26+; per-instance intents are told apart by their
                // unique data URI (set in gridAdapterIntent).
                views.setRemoteAdapter(R.id.widget_schedule_grid, gridAdapterIntent(context, appWidgetId, gridGeneration))
                views.setPendingIntentTemplate(
                    R.id.widget_schedule_grid,
                    gridTemplatePendingIntent(context, appWidgetId, profileId),
                )

                views.setViewVisibility(R.id.widget_schedule_footer_row, View.VISIBLE)
                views.setTextViewText(R.id.widget_schedule_updated, state.updatedLabel.orEmpty())
                views.setTextViewText(R.id.widget_schedule_kyiv, KyivTime.kyivChipLabel(state.nowMs, s))
            }

            WidgetUiState.NO_SCHEDULE_TODAY, WidgetUiState.NON_SUB -> {
                val noSchedule = state.ui == WidgetUiState.NO_SCHEDULE_TODAY
                // Avoid repeating "Today" in both the date line and the empty-state subtitle.
                views.setViewVisibility(R.id.widget_schedule_date, View.GONE)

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

    /**
     * Applies the colour scheme to every themed view of the schedule widget.
     * The grid cells read the light flag from the per-widget [ScheduleGridSnapshot].
     */
    private fun applyScheduleTheme(views: RemoteViews, state: WidgetState) {
        val light = state.isLight

        views.setInt(
            R.id.widget_schedule_root,
            "setBackgroundResource",
            if (light) R.drawable.widget_card_bg_light else R.drawable.widget_card_bg,
        )
        applyAccentLine(views, state)

        val primary = if (light) LIGHT_TEXT_PRIMARY else NAVY_TEXT_PRIMARY
        val secondary = if (light) LIGHT_TEXT_SECONDARY else NAVY_TEXT_SECONDARY
        val footer = if (light) LIGHT_TEXT_FOOTER else NAVY_TEXT_FOOTER

        views.setTextColor(R.id.widget_schedule_title, primary)
        views.setInt(
            R.id.widget_queue_pill,
            "setBackgroundResource",
            if (light) R.drawable.widget_chip_bg_light else R.drawable.widget_chip_bg,
        )
        views.setTextColor(R.id.widget_queue_pill, primary)
        views.setInt(
            R.id.widget_refresh,
            "setBackgroundResource",
            if (light) R.drawable.widget_refresh_bg_light else R.drawable.widget_refresh_bg,
        )
        views.setInt(
            R.id.widget_refresh,
            "setColorFilter",
            if (light) LIGHT_TEXT_SECONDARY else NAVY_TEXT_PRIMARY,
        )
        views.setTextColor(R.id.widget_schedule_date, secondary)

        val summaryBg = if (light) R.drawable.widget_summary_bg_light else R.drawable.widget_summary_bg
        views.setInt(R.id.widget_summary_light_card, "setBackgroundResource", summaryBg)
        views.setInt(R.id.widget_summary_off_card, "setBackgroundResource", summaryBg)
        views.setInt(R.id.widget_summary_probably_card, "setBackgroundResource", summaryBg)
        views.setTextColor(R.id.widget_summary_light_label, secondary)
        views.setTextColor(R.id.widget_summary_off_label, secondary)
        views.setTextColor(R.id.widget_summary_probably_label, secondary)
        views.setTextColor(
            R.id.widget_summary_light_value,
            if (light) LIGHT_SUMMARY_ON else NAVY_SUMMARY_ON,
        )
        views.setTextColor(
            R.id.widget_summary_off_value,
            if (light) LIGHT_SUMMARY_OFF else NAVY_SUMMARY_OFF,
        )
        views.setTextColor(
            R.id.widget_summary_probably_value,
            if (light) LIGHT_SUMMARY_PROBABLY else NAVY_SUMMARY_PROBABLY,
        )

        views.setTextColor(R.id.widget_legend_on, secondary)
        views.setTextColor(R.id.widget_legend_possible, secondary)
        views.setTextColor(R.id.widget_legend_probably, secondary)
        views.setTextColor(R.id.widget_legend_off, secondary)
        views.setTextColor(R.id.widget_legend_sure_off, secondary)

        views.setTextColor(R.id.widget_empty_title, primary)
        views.setTextColor(R.id.widget_empty_text, secondary)

        views.setTextColor(R.id.widget_schedule_updated, footer)
        views.setTextColor(R.id.widget_schedule_kyiv, footer)
    }

    /**
     * Accent bar: hidden for navy (and the clean light theme), visible and
     * tinted with the profile colour for the "accent" colour scheme.
     */
    private fun applyAccentLine(views: RemoteViews, state: WidgetState) {
        if (state.config.isAccent) {
            views.setViewVisibility(R.id.widget_accent_line, View.VISIBLE)
            views.setInt(R.id.widget_accent_line, "setColorFilter", state.accentArgb)
        } else {
            views.setViewVisibility(R.id.widget_accent_line, View.GONE)
        }
    }

    private fun headerText(state: WidgetState): String =
        state.headerLabel.ifBlank { state.queueName }

    /** Short exact duration for the 3-column summary cards ("8 год", "1,5 год", "30 хв"). */
    private fun summaryDurationLabel(minutes: Int, s: AppStrings): String = when {
        minutes <= 0 || minutes < 60 || minutes % 60 == 0 -> KyivTime.formatDuration(minutes, s)
        else -> KyivTime.formatHoursCompact(minutes, s)
    }

    // -----------------------------------------------------------------------
    // Resources & intents
    // -----------------------------------------------------------------------

    private fun badgePlateRes(displayKey: String): Int = when (displayKey) {
        Statuses.ON -> R.drawable.widget_badge_on
        Statuses.POSSIBLE_OUTAGE -> R.drawable.widget_badge_possible
        Statuses.PROBABLY_OFF -> R.drawable.widget_badge_probably
        Statuses.SURE_OFF -> R.drawable.widget_badge_sure_off
        else -> R.drawable.widget_badge_off
    }

    private fun openAppIntent(context: Context, profileId: String): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .apply {
                if (profileId.isNotBlank()) {
                    putExtra(EnergyNotifications.EXTRA_PROFILE_ID, profileId)
                }
            }

    /**
     * Base request codes are closer than [REQUEST_CODE_STRIDE], so scaling the
     * widget id keeps every per-widget PendingIntent request code distinct.
     */
    private fun widgetRequestCode(base: Int, appWidgetId: Int): Int =
        base + appWidgetId * REQUEST_CODE_STRIDE

    private fun openAppPendingIntent(
        context: Context,
        requestCode: Int,
        appWidgetId: Int,
        profileId: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            widgetRequestCode(requestCode, appWidgetId),
            openAppIntent(context, profileId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun refreshIntent(context: Context): Intent =
        Intent(context, WidgetRefreshReceiver::class.java)
            .setAction(WidgetRefreshReceiver.ACTION_REFRESH)
            .setPackage(context.packageName)

    private fun refreshPendingIntent(context: Context, requestCode: Int, appWidgetId: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            widgetRequestCode(requestCode, appWidgetId),
            refreshIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Cancels all PendingIntents previously registered for a deleted widget instance. */
    fun cancelPendingIntents(context: Context, appWidgetId: Int, isSchedule: Boolean) {
        val appContext = context.applicationContext ?: context
        val openReq = if (isSchedule) REQ_SCHEDULE_OPEN else REQ_STATUS_OPEN
        val refreshReq = if (isSchedule) REQ_SCHEDULE_REFRESH else REQ_STATUS_REFRESH

        PendingIntent.getActivity(
            appContext,
            widgetRequestCode(openReq, appWidgetId),
            openAppIntent(appContext, ""),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )?.cancel()

        PendingIntent.getBroadcast(
            appContext,
            widgetRequestCode(refreshReq, appWidgetId),
            refreshIntent(appContext),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )?.cancel()

        if (isSchedule) {
            PendingIntent.getActivity(
                appContext,
                widgetRequestCode(REQ_SCHEDULE_GRID, appWidgetId),
                openAppIntent(appContext, ""),
                PendingIntent.FLAG_NO_CREATE or mutableFlag,
            )?.cancel()
        }
    }

    /**
     * Template for grid cell taps. Collection items combine this template with a
     * fill-in intent, so it must be mutable on Android 12+; the intent itself is
     * explicit (MainActivity) and the fill-in intent is empty.
     */
    private fun gridTemplatePendingIntent(
        context: Context,
        appWidgetId: Int,
        profileId: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            widgetRequestCode(REQ_SCHEDULE_GRID, appWidgetId),
            openAppIntent(context, profileId),
            PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag,
        )

    /**
     * Unique adapter intent per widget instance and per grid generation, so the
     * launcher rebinds when grid content changes while preserving the existing
     * binding across unchanged refreshes. [processToken] keeps URIs distinct
     * after a process restart or reboot resets [gridGeneration] to zero.
     */
    private fun gridAdapterIntent(context: Context, appWidgetId: Int, gridGeneration: Long): Intent =
        Intent(context, ScheduleWidgetService::class.java).apply {
            val token = "${gridGeneration}_$processToken"
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = "energywidget://schedule/$appWidgetId/$token".toUri()
        }
}

/** Badge glyph per official status; OFF and SURE_OFF intentionally differ. */
internal fun badgeIconRes(displayKey: String): Int = when (statusKey(displayKey)) {
    Statuses.ON -> R.drawable.widget_ic_lightbulb_navy
    Statuses.POSSIBLE_OUTAGE -> R.drawable.widget_ic_question_navy
    Statuses.PROBABLY_OFF -> R.drawable.widget_ic_swap_navy
    Statuses.SURE_OFF -> R.drawable.widget_ic_power_navy
    else -> R.drawable.widget_ic_power_settings_navy
}
