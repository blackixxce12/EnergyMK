package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlinx.coroutines.runBlocking
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusKey

/**
 * Backs the schedule widget's grid with 48 half-hour cells: 12 columns x 4 rows,
 * where each row covers six hours (00-06, 06-12, 12-18, 18-24).
 *
 * The factory reads the per-widget snapshot published by [WidgetUpdater] through
 * [WidgetSnapshots]. After a process restart the snapshot can be missing, in
 * which case the factory rebuilds it from preferences, the widget configuration
 * and the cached envelope.
 */
class ScheduleWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        val appWidgetId = intent.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        )
        return ScheduleViewsFactory(applicationContext, appWidgetId)
    }
}

private class ScheduleViewsFactory(
    private val context: Context,
    private val appWidgetId: Int,
) : RemoteViewsService.RemoteViewsFactory {

    @Volatile
    private var snapshot: ScheduleGridSnapshot = ScheduleGridSnapshot.EMPTY

    override fun onCreate() {
        // Data is resolved lazily in onDataSetChanged().
    }

    override fun onDataSetChanged() {
        snapshot = resolveSnapshot()
    }

    override fun onDestroy() {
        snapshot = ScheduleGridSnapshot.EMPTY
    }

    override fun getCount(): Int = snapshot.statuses.size

    override fun getViewAt(position: Int): RemoteViews? {
        val snap = snapshot
        val statuses = snap.statuses
        if (position !in statuses.indices) return null
        val code = statuses[position]
        val light = snap.light
        val views = RemoteViews(context.packageName, R.layout.widget_schedule_item)
        views.setImageViewResource(R.id.widget_cell_plate, plateRes(code, light))
        views.setImageViewResource(R.id.widget_cell_icon, cellIconRes(code, light))
        views.setImageViewResource(
            R.id.widget_cell_now,
            if (light) R.drawable.widget_cell_now_ring_light else R.drawable.widget_cell_now_ring,
        )
        views.setViewVisibility(
            R.id.widget_cell_now,
            if (position == snap.nowSlotIndex) View.VISIBLE else View.GONE,
        )
        val description = snap.descriptions.getOrNull(position)
        if (!description.isNullOrBlank()) {
            views.setContentDescription(R.id.widget_cell_root, description)
        }
        // Merged with the widget's collection template (opens the app).
        views.setOnClickFillInIntent(R.id.widget_cell_root, Intent())
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = true

    private fun resolveSnapshot(): ScheduleGridSnapshot {
        val hasWidgetId = appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        // Normal path: the updater published a snapshot right before notifying the grid.
        if (hasWidgetId) {
            WidgetSnapshots.get(appWidgetId)?.let { return it }
        } else {
            WidgetSnapshots.grid?.let { return it }
        }
        // Fallback (e.g. process was restarted and the launcher re-bound the factory):
        // onDataSetChanged() runs on a binder thread, so a blocking read is acceptable here.
        return try {
            val app = context.applicationContext as? EnergyApplication ?: return ScheduleGridSnapshot.EMPTY
            val config = if (hasWidgetId) {
                WidgetConfigStore.load(context, appWidgetId)
            } else {
                WidgetConfig()
            }
            val rebuilt = runBlocking { loadGridSnapshot(app, config) }
            if (hasWidgetId) {
                WidgetSnapshots.putIfAbsent(appWidgetId, rebuilt)
            } else {
                WidgetSnapshots.putGridIfAbsent(rebuilt)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to resolve the schedule grid snapshot", t)
            ScheduleGridSnapshot.EMPTY
        }
    }

    companion object {
        private const val TAG = "ScheduleWidgetService"
    }
}

private fun plateRes(code: String, light: Boolean): Int {
    val key = statusKey(code)
    return if (light) {
        when (key) {
            Statuses.ON -> R.drawable.widget_cell_on_light
            Statuses.POSSIBLE_OUTAGE -> R.drawable.widget_cell_possible_light
            Statuses.PROBABLY_OFF -> R.drawable.widget_cell_probably_light
            Statuses.SURE_OFF -> R.drawable.widget_cell_sure_off_light
            else -> R.drawable.widget_cell_off_light
        }
    } else {
        when (key) {
            Statuses.ON -> R.drawable.widget_cell_on
            Statuses.POSSIBLE_OUTAGE -> R.drawable.widget_cell_possible
            Statuses.PROBABLY_OFF -> R.drawable.widget_cell_probably
            Statuses.SURE_OFF -> R.drawable.widget_cell_sure_off
            else -> R.drawable.widget_cell_off
        }
    }
}

internal fun cellIconRes(code: String, light: Boolean): Int = when (statusKey(code)) {
    Statuses.ON -> if (light) R.drawable.widget_ic_lightbulb_green_dark else R.drawable.widget_ic_lightbulb_green
    Statuses.POSSIBLE_OUTAGE ->
        if (light) R.drawable.widget_ic_question_amber_dark else R.drawable.widget_ic_question_amber
    Statuses.PROBABLY_OFF ->
        if (light) R.drawable.widget_ic_swap_amber_dark else R.drawable.widget_ic_swap_amber
    Statuses.SURE_OFF ->
        if (light) R.drawable.widget_ic_power_red_dark else R.drawable.widget_ic_power_red
    else ->
        if (light) R.drawable.widget_ic_power_settings_red_dark else R.drawable.widget_ic_power_settings_red
}
