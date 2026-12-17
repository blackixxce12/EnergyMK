package ua.mk.energy.app.widget

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Per-widget configuration chosen in [WidgetConfigActivity].
 *
 * @property targetProfileId `null` = follow the active address profile; a non-null
 *   value pins the widget to that profile id (falls back to the active profile when
 *   the stored id no longer exists).
 * @property colorScheme one of [COLOR_NAVY], [COLOR_LIGHT] or [COLOR_ACCENT].
 * @property size one of [SIZE_REGULAR] or [SIZE_COMPACT].
 */
data class WidgetConfig(
    val targetProfileId: String? = null,
    val colorScheme: String = COLOR_NAVY,
    val size: String = SIZE_REGULAR,
) {
    val isLight: Boolean get() = colorScheme == COLOR_LIGHT
    val isAccent: Boolean get() = colorScheme == COLOR_ACCENT
    val isCompact: Boolean get() = size == SIZE_COMPACT

    /** Replaces unknown/blank values with safe defaults. */
    fun sanitized(): WidgetConfig = copy(
        targetProfileId = targetProfileId?.trim()?.takeIf { it.isNotEmpty() },
        colorScheme = normalizeColorScheme(colorScheme),
        size = normalizeSize(size),
    )

    companion object {
        const val COLOR_NAVY = "navy"
        const val COLOR_LIGHT = "light"
        const val COLOR_ACCENT = "accent"
        val COLOR_SCHEMES: List<String> = listOf(COLOR_NAVY, COLOR_LIGHT, COLOR_ACCENT)

        const val SIZE_REGULAR = "regular"
        const val SIZE_COMPACT = "compact"
        val SIZES: List<String> = listOf(SIZE_REGULAR, SIZE_COMPACT)

        fun normalizeColorScheme(value: String?): String =
            if (value != null && value in COLOR_SCHEMES) value else COLOR_NAVY

        fun normalizeSize(value: String?): String =
            if (value != null && value in SIZES) value else SIZE_REGULAR
    }
}

/**
 * Small SharedPreferences-backed store for per-widget settings. Keys are scoped
 * by appWidgetId; unknown or corrupted entries silently fall back to defaults so
 * a widget update can never fail because of stored configuration.
 */
object WidgetConfigStore {

    private const val PREFS_NAME = "energy_widget_config"
    private const val KEY_PROFILE_PREFIX = "profile_"
    private const val KEY_COLOR_PREFIX = "color_"
    private const val KEY_SIZE_PREFIX = "size_"

    fun load(context: Context, appWidgetId: Int): WidgetConfig {
        val prefs = preferences(context) ?: return WidgetConfig()
        return try {
            val profile = prefs.getString(KEY_PROFILE_PREFIX + appWidgetId, null)
            val color = prefs.getString(KEY_COLOR_PREFIX + appWidgetId, null)
            val size = prefs.getString(KEY_SIZE_PREFIX + appWidgetId, null)
            WidgetConfig(
                targetProfileId = profile?.trim()?.takeIf { it.isNotEmpty() },
                colorScheme = WidgetConfig.normalizeColorScheme(color),
                size = WidgetConfig.normalizeSize(size),
            )
        } catch (_: Throwable) {
            WidgetConfig()
        }
    }

    fun save(context: Context, appWidgetId: Int, config: WidgetConfig) {
        val prefs = preferences(context) ?: return
        val clean = config.sanitized()
        try {
            prefs.edit { write(this, appWidgetId, clean) }
        } catch (_: Throwable) {
            // Missing storage must not crash the configuration screen.
        }
    }

    fun remove(context: Context, appWidgetId: Int) {
        val prefs = preferences(context) ?: return
        try {
            prefs.edit { erase(this, appWidgetId) }
        } catch (_: Throwable) {
            // Best effort cleanup.
        }
    }

    /**
     * Moves configuration from restored (old) widget ids to their new ids.
     * Called from the providers' onRestored.
     */
    fun restore(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) {
        val prefs = preferences(context) ?: return
        val count = minOf(oldWidgetIds.size, newWidgetIds.size)
        if (count <= 0) return
        try {
            prefs.edit {
                for (i in 0 until count) {
                    val oldId = oldWidgetIds[i]
                    val newId = newWidgetIds[i]
                    if (oldId == newId) continue
                    val config = load(context, oldId)
                    write(this, newId, config)
                    erase(this, oldId)
                }
            }
        } catch (_: Throwable) {
            // Best effort migration.
        }
    }

    private fun preferences(context: Context): SharedPreferences? = try {
        val appContext = context.applicationContext ?: context
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    } catch (_: Throwable) {
        null
    }

    private fun write(editor: SharedPreferences.Editor, appWidgetId: Int, config: WidgetConfig) {
        val profile = config.targetProfileId
        if (profile == null) {
            editor.remove(KEY_PROFILE_PREFIX + appWidgetId)
        } else {
            editor.putString(KEY_PROFILE_PREFIX + appWidgetId, profile)
        }
        editor.putString(KEY_COLOR_PREFIX + appWidgetId, config.colorScheme)
        editor.putString(KEY_SIZE_PREFIX + appWidgetId, config.size)
    }

    private fun erase(editor: SharedPreferences.Editor, appWidgetId: Int) {
        editor.remove(KEY_PROFILE_PREFIX + appWidgetId)
        editor.remove(KEY_COLOR_PREFIX + appWidgetId)
        editor.remove(KEY_SIZE_PREFIX + appWidgetId)
    }
}
