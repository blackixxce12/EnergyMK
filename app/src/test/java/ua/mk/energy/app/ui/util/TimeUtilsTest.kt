package ua.mk.energy.app.ui.util

import org.junit.Assert.assertEquals
import org.junit.Test

class TimeUtilsTest {

    @Test
    fun formatSlotBoundaryMinutes_rendersEndOfDayAs24() {
        assertEquals("00:00", KyivTime.formatSlotBoundaryMinutes(0))
        assertEquals("23:30", KyivTime.formatSlotBoundaryMinutes(23 * 60 + 30))
        assertEquals("24:00", KyivTime.formatSlotBoundaryMinutes(24 * 60))
        // formatMinutesOfDay keeps its clock-face modulo semantics.
        assertEquals("00:00", KyivTime.formatMinutesOfDay(24 * 60))
    }
}
