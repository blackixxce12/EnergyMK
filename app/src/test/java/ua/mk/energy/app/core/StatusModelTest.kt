package ua.mk.energy.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.history.SlotDiffKind
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.ui.components.clockFocusSpan
import ua.mk.energy.app.ui.components.spansFor

class StatusModelTest {

    private fun series(): List<TimeSlot> = List(Statuses.SLOT_COUNT) { i ->
        TimeSlot(
            id = (i + 1).toLong(),
            start = KyivTime_format(i * 30),
            end = KyivTime_format(i * 30 + 30),
        )
    }

    private fun KyivTime_format(minutes: Int): String =
        if (minutes >= 24 * 60) "24:00" else "%02d:%02d".format(minutes / 60, minutes % 60)

    @Test
    fun statusKeyAndCategory_coverFiveOfficialStates() {
        assertEquals(Statuses.ON, statusKey("ON"))
        assertEquals(Statuses.ON, statusKey("ENABLE"))
        assertEquals(Statuses.POSSIBLE_OUTAGE, statusKey("possible_outage"))
        assertEquals(Statuses.PROBABLY_OFF, statusKey("PROBABLY_OFF"))
        assertEquals(Statuses.OFF, statusKey("OFF"))
        assertEquals(Statuses.SURE_OFF, statusKey("SURE_OFF"))
        assertEquals(Statuses.OFF, statusKey("unknown-legacy"))

        assertEquals(StatusCategory.ON, statusCategory(Statuses.ON))
        assertEquals(StatusCategory.PROBABLY, statusCategory(Statuses.POSSIBLE_OUTAGE))
        assertEquals(StatusCategory.PROBABLY, statusCategory(Statuses.PROBABLY_OFF))
        assertEquals(StatusCategory.OFF, statusCategory(Statuses.OFF))
        assertEquals(StatusCategory.OFF, statusCategory(Statuses.SURE_OFF))
        assertEquals(StatusCategory.OFF, statusCategory("BOGUS"))

        val five = setOf(
            statusKey(Statuses.ON),
            statusKey(Statuses.POSSIBLE_OUTAGE),
            statusKey(Statuses.PROBABLY_OFF),
            statusKey(Statuses.OFF),
            statusKey(Statuses.SURE_OFF),
        )
        assertEquals(5, five.size)
    }

    @Test
    fun spansFor_keepsAllFiveOfficialStatesSeparate() {
        val statuses = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        val sequence = listOf(
            Statuses.ON, Statuses.ON,
            Statuses.POSSIBLE_OUTAGE,
            Statuses.PROBABLY_OFF,
            Statuses.OFF,
            Statuses.SURE_OFF,
            Statuses.OFF,
            Statuses.POSSIBLE_OUTAGE,
        )
        sequence.forEachIndexed { index, code -> statuses[index] = code }
        val spans = spansFor(statuses, series())
        assertEquals(
            listOf(
                Statuses.ON,
                Statuses.POSSIBLE_OUTAGE,
                Statuses.PROBABLY_OFF,
                Statuses.OFF,
                Statuses.SURE_OFF,
                Statuses.OFF,
                Statuses.POSSIBLE_OUTAGE,
            ),
            spans.take(7).map { it.rawCode },
        )
        assertEquals(listOf(60, 30, 30, 30, 30, 30, 30), spans.take(7).map { it.minutes })
        assertEquals("00:00", spans[0].start)
        assertEquals("01:00", spans[0].end)
        assertEquals("01:30", spans[1].end)
        assertEquals(StatusCategory.PROBABLY, spans[1].category)
        assertEquals(StatusCategory.PROBABLY, spans[2].category)
        assertEquals(StatusCategory.OFF, spans[3].category)
        assertEquals(StatusCategory.OFF, spans[4].category)
    }

    @Test
    fun clockFocusSpan_findsContainingIntervalForReferenceSlot() {
        val statuses = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        for (slot in 10..13) statuses[slot] = Statuses.POSSIBLE_OUTAGE
        statuses[14] = Statuses.PROBABLY_OFF
        statuses[15] = Statuses.POSSIBLE_OUTAGE

        val inside = clockFocusSpan(statuses, referenceSlot = 11, timeSeries = series())!!
        assertEquals(Statuses.POSSIBLE_OUTAGE, inside.rawCode)
        assertEquals(10, inside.startIndex)
        assertEquals(13, inside.endIndex)
        assertEquals("05:00", inside.start)
        assertEquals("07:00", inside.end)

        val edge = clockFocusSpan(statuses, referenceSlot = 14, timeSeries = series())!!
        assertEquals(Statuses.PROBABLY_OFF, edge.rawCode)
        assertEquals("07:00", edge.start)
        assertEquals("07:30", edge.end)

        val clamped = clockFocusSpan(statuses, referenceSlot = 999, timeSeries = series())!!
        assertEquals(Statuses.ON, clamped.rawCode)
        assertEquals(Statuses.SLOT_COUNT - 1, clamped.endIndex)

        assertNull(clockFocusSpan(emptyList(), 0, series()))
        assertTrue(spansFor(emptyList(), series()).isEmpty())
    }

    @Test
    fun historyDiff_distinguishesRawFiveStatesWithinMacroCategory() {
        val before = ScheduleVersion(
            id = 1,
            queueId = 6,
            queueName = "6.2",
            date = "2026-12-21",
            capturedAtMs = 1,
            fetchedAt = "2026-12-21T00:00:00Z",
            statuses = listOf(
                Statuses.POSSIBLE_OUTAGE,
                Statuses.OFF,
                Statuses.PROBABLY_OFF,
                Statuses.ON,
            ),
        )
        val after = before.copy(
            id = 2,
            statuses = listOf(
                Statuses.PROBABLY_OFF,
                Statuses.SURE_OFF,
                Statuses.POSSIBLE_OUTAGE,
                Statuses.POSSIBLE_OUTAGE,
            ),
        )
        val diff = diffVersions(before, after, series())
        // POSSIBLE_OUTAGE ↔ PROBABLY_OFF and OFF ↔ SURE_OFF stay detail changes.
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[0].kind)
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[1].kind)
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[2].kind)
        // ON -> POSSIBLE_OUTAGE is uncertainty in the macro category.
        assertEquals(SlotDiffKind.ADDED_UNCERTAINTY, diff.slots[3].kind)
    }
}
