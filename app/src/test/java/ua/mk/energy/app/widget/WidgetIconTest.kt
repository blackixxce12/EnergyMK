package ua.mk.energy.app.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.mk.energy.app.core.Statuses

/** Five official statuses must map to five distinct widget glyphs (colour is never the only cue). */
class WidgetIconTest {

    private val codes = listOf(
        Statuses.ON,
        Statuses.POSSIBLE_OUTAGE,
        Statuses.PROBABLY_OFF,
        Statuses.OFF,
        Statuses.SURE_OFF,
    )

    @Test
    fun cellIcons_distinguishAllFiveStatusesInBothThemes() {
        for (light in listOf(false, true)) {
            val icons = codes.map { cellIconRes(it, light) }
            assertEquals("expected 5 distinct grid icons (light=$light): $icons", 5, icons.toSet().size)
            assertEquals(
                "OFF and SURE_OFF must differ in the grid",
                true,
                cellIconRes(Statuses.OFF, light) != cellIconRes(Statuses.SURE_OFF, light),
            )
        }
    }

    @Test
    fun badgeIcons_distinguishOffAndSureOff() {
        val icons = codes.map { badgeIconRes(it) }
        assertEquals("expected 5 distinct badge icons: $icons", 5, icons.toSet().size)
        assertEquals(
            true,
            badgeIconRes(Statuses.OFF) != badgeIconRes(Statuses.SURE_OFF),
        )
    }
}
