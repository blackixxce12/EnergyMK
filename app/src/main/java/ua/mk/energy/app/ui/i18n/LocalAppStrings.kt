package ua.mk.energy.app.ui.i18n

import androidx.compose.runtime.staticCompositionLocalOf
import ua.mk.energy.app.i18n.AppStrings

/**
 * Active localisation, bound to the language selected in preferences.
 * Provided once in MainActivity; switching the language replaces the value and
 * recomposes the whole UI without recreating the activity.
 */
val LocalAppStrings = staticCompositionLocalOf<AppStrings> {
    error("LocalAppStrings is not provided")
}
