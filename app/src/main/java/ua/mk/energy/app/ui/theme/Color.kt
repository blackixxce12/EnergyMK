package ua.mk.energy.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand palette — electric blue + warm amber accent.
// Status colors are fixed (never derived from the wallpaper) so the five
// official statuses keep stable semantics with readable contrast in both themes.

@Immutable
data class EnergyStatusColors(
    // ON / ENABLE — "Є світло"
    val on: Color,
    val onContainer: Color,
    val onOnContainer: Color,
    // POSSIBLE_OUTAGE — "Відключення можливе"
    val possible: Color,
    val possibleContainer: Color,
    val onPossibleContainer: Color,
    // PROBABLY_OFF — "Заживлення/знеструмлення"
    val probably: Color,
    val probablyContainer: Color,
    val onProbablyContainer: Color,
    val probablyStripe: Color,
    // OFF — "Прогнозоване відключення"
    val off: Color,
    val offContainer: Color,
    val onOffContainer: Color,
    // SURE_OFF — "Додаткове відключення"
    val sureOff: Color,
    val sureOffContainer: Color,
    val onSureOffContainer: Color,
    /** Icon/text color placed on a solid accent-colored circle. */
    val onAccent: Color,
    /** Distinct hue for "queue A has light, queue B does not" in pairwise bars. */
    val pairA: Color,
    /** Distinct hue for "queue B has light, queue A does not" in pairwise bars. */
    val pairB: Color,
)

val LightStatusColors = EnergyStatusColors(
    on = Color(0xFF167C42),
    onContainer = Color(0xFFC6F3D5),
    onOnContainer = Color(0xFF07351B),
    possible = Color(0xFF7A5F00),
    possibleContainer = Color(0xFFFFF6BF),
    onPossibleContainer = Color(0xFF3A2F00),
    probably = Color(0xFF8B5A00),
    probablyContainer = Color(0xFFFFE08A),
    onProbablyContainer = Color(0xFF3D2800),
    probablyStripe = Color(0xFFB37400),
    off = Color(0xFFA82F4F),
    offContainer = Color(0xFFFFDCE5),
    onOffContainer = Color(0xFF4A0B20),
    sureOff = Color(0xFFB3261E),
    sureOffContainer = Color(0xFFFFD3CE),
    onSureOffContainer = Color(0xFF4A0704),
    onAccent = Color(0xFFFFFFFF),
    pairA = Color(0xFF2563EB),
    pairB = Color(0xFF7C3AED),
)

val DarkStatusColors = EnergyStatusColors(
    on = Color(0xFF64D99A),
    onContainer = Color(0xFF174D2E),
    onOnContainer = Color(0xFFC6F3D5),
    possible = Color(0xFFEAD56B),
    possibleContainer = Color(0xFF39340F),
    onPossibleContainer = Color(0xFFFFF2B0),
    probably = Color(0xFFF5C451),
    probablyContainer = Color(0xFF5A3D00),
    onProbablyContainer = Color(0xFFFFE08A),
    probablyStripe = Color(0xFFFFD166),
    off = Color(0xFFFF9FB2),
    offContainer = Color(0xFF52222F),
    onOffContainer = Color(0xFFFFD9E1),
    sureOff = Color(0xFFFF8A80),
    sureOffContainer = Color(0xFF641818),
    onSureOffContainer = Color(0xFFFFDAD6),
    onAccent = Color(0xFF0F141A),
    pairA = Color(0xFF8AB4F8),
    pairB = Color(0xFFC58AF9),
)

val LocalEnergyStatusColors = staticCompositionLocalOf { LightStatusColors }
