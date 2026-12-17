package ua.mk.energy.app.widget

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

/**
 * Backs the schedule widget's grid with 48 half-hour cells: 12 columns x 4 rows,
 * where each row covers six hours (00-06, 06-12, 12-18, 18-24).
 *
 * The factory reads the snapshot published by [WidgetUpdater] through
 * [WidgetSnapshots]. After a process restart the snapshot can be missing, in
 * which case the factory rebuilds it from preferences and the cached envelope.
 */
class ScheduleWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory {
        return ScheduleViewsFactory(applicationContext)
    }
}

private class ScheduleViewsFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {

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
        val statuses = snapshot.statuses
        if (position !in statuses.indices) return null
        val code = statuses[position]
        val views = RemoteViews(context.packageName, R.layout.widget_schedule_item)
        views.setImageViewResource(R.id.widget_cell_plate, plateRes(code))
        views.setImageViewResource(R.id.widget_cell_icon, cellIconRes(code))
        views.setViewVisibility(
            R.id.widget_cell_now,
            if (position == snapshot.nowSlotIndex) View.VISIBLE else View.GONE,
        )
        val description = snapshot.descriptions.getOrNull(position)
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
        // Normal path: the updater published a snapshot right before notifying the grid.
        WidgetSnapshots.grid?.let { return it }
        // Fallback (e.g. process was restarted and the launcher re-bound the factory):
        // onDataSetChanged() runs on a binder thread, so a blocking read is acceptable here.
        return try {
            val app = context.applicationContext as? EnergyApplication ?: return ScheduleGridSnapshot.EMPTY
            val rebuilt = runBlocking { loadGridSnapshot(app) }
            WidgetSnapshots.grid = rebuilt
            rebuilt
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to resolve the schedule grid snapshot", t)
            ScheduleGridSnapshot.EMPTY
        }
    }

    companion object {
        private const val TAG = "ScheduleWidgetService"
    }
}

private fun plateRes(code: String): Int = when (code) {
    Statuses.ON -> R.drawable.widget_cell_on
    Statuses.PROBABLY_OFF -> R.drawable.widget_cell_probably
    Statuses.SURE_OFF -> R.drawable.widget_cell_sure_off
    else -> R.drawable.widget_cell_off
}

private fun cellIconRes(code: String): Int = when (statusCategory(code)) {
    StatusCategory.ON -> R.drawable.widget_ic_lightbulb_green
    StatusCategory.PROBABLY -> R.drawable.widget_ic_question_amber
    StatusCategory.OFF -> R.drawable.widget_ic_power_red
}
