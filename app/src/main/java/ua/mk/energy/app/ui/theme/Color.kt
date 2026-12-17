package ua.mk.energy.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand palette — electric blue + warm amber accent.
// Status colors are intentionally fixed (not derived from the wallpaper) so
// green / amber / red always mean the same thing, with AA contrast in both themes.

@Immutable
data class EnergyStatusColors(
    // Power is ON
    val on: Color,
    val onContainer: Color,
    val onOnContainer: Color,
    // PROBABLY_OFF (uncertain)
    val probably: Color,
    val probablyContainer: Color,
    val onProbablyContainer: Color,
    val probablyStripe: Color,
    // Confirmed outage (OFF / SURE_OFF)
    val off: Color,
    val offContainer: Color,
    val onOffContainer: Color,
    val sureOff: Color,
    /** Icon/text colour placed on a solid accent-coloured circle. */
    val onAccent: Color,
    /** Distinct hue for "queue A has light, queue B does not" in pairwise bars. */
    val pairA: Color,
    /** Distinct hue for "queue B has light, queue A does not" in pairwise bars. */
    val pairB: Color,
)

val LightStatusColors = EnergyStatusColors(
    on = Color(0xFF1B8A4B),
    onContainer = Color(0xFFC6F3D5),
    onOnContainer = Color(0xFF07351B),
    probably = Color(0xFF9A6400),
    probablyContainer = Color(0xFFFFE08A),
    onProbablyContainer = Color(0xFF3D2800),
    probablyStripe = Color(0xFFD99A0B),
    off = Color(0xFFC0392B),
    offContainer = Color(0xFFFFDAD6),
    onOffContainer = Color(0xFF410002),
    sureOff = Color(0xFF9B1C1C),
    onAccent = Color(0xFFFFFFFF),
    pairA = Color(0xFF2F6FDE),
    pairB = Color(0xFF8B5CF6),
)

val DarkStatusColors = EnergyStatusColors(
    on = Color(0xFF64D99A),
    onContainer = Color(0xFF174D2E),
    onOnContainer = Color(0xFFC6F3D5),
    probably = Color(0xFFF5C451),
    probablyContainer = Color(0xFF5A3D00),
    onProbablyContainer = Color(0xFFFFE08A),
    probablyStripe = Color(0xFFFFD166),
    off = Color(0xFFFF8A80),
    offContainer = Color(0xFF6E1414),
    onOffContainer = Color(0xFFFFDAD6),
    sureOff = Color(0xFFFF6B6B),
    onAccent = Color(0xFF0B1220),
    pairA = Color(0xFF8AB4F8),
    pairB = Color(0xFFC58AF9),
)

val LocalEnergyStatusColors = staticCompositionLocalOf { LightStatusColors }
