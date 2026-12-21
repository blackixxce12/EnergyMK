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
    fun liveTimeSeriesWithLastEnd0000_normalizesTo2400Everywhere() {
        val liveSeries = List(Statuses.SLOT_COUNT) { i ->
            TimeSlot(
                id = (i + 1).toLong(),
                start = "%02d:%02d".format((i * 30) / 60, (i * 30) % 60),
                // Live API contract: slot 47 end is "00:00".
                end = if (i == Statuses.SLOT_COUNT - 1) "00:00" else "%02d:%02d".format(((i + 1) * 30) / 60, ((i + 1) * 30) % 60),
            )
        }
        val allOn = List(Statuses.SLOT_COUNT) { Statuses.ON }
        val spans = spansFor(allOn, liveSeries)
        assertEquals(1, spans.size)
        assertEquals("00:00", spans[0].start)
        assertEquals("24:00", spans[0].end)

        val midnightOnly = MutableList(Statuses.SLOT_COUNT) { Statuses.OFF }
        midnightOnly[47] = Statuses.ON
        val lateSpan = spansFor(midnightOnly, liveSeries).last()
        assertEquals("23:30", lateSpan.start)
        assertEquals("24:00", lateSpan.end)

        assertEquals("24:00", ua.mk.energy.app.analytics.timeLabel(Statuses.SLOT_COUNT, liveSeries))
        assertEquals("20:00–24:00", ua.mk.energy.app.analytics.slotRangesLabel(40, 48, liveSeries))
    }

    @Test
    fun spansFor_blankTimeFieldsFallBackToGrid() {
        val blankSeries = List(Statuses.SLOT_COUNT) { i -> TimeSlot((i + 1).toLong(), "", " ") }
        val statuses = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        statuses[47] = Statuses.OFF
        val spans = spansFor(statuses, blankSeries)
        assertEquals("00:00", spans[0].start)
        assertEquals("23:30", spans[0].end)
        assertEquals("23:30", spans[1].start)
        assertEquals("24:00", spans[1].end)
    }

    @Test
    fun diffVersions_legacyCollapsedRefinementIsSilentButRealChangesRemain() {
        val legacyStatuses = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        legacyStatuses[10] = Statuses.PROBABLY_OFF
        legacyStatuses[11] = Statuses.PROBABLY_OFF
        legacyStatuses[12] = Statuses.OFF
        val legacy = ScheduleVersion(
            id = 1,
            queueId = 6,
            queueName = "6.2",
            date = "2026-12-21",
            capturedAtMs = 1,
            fetchedAt = "2026-12-21T00:00:00Z",
            statuses = legacyStatuses,
            fingerprint = ua.mk.energy.app.history.statusFingerprint(legacyStatuses),
            legacyCollapsed = true,
        )
        val exactStatuses = legacyStatuses.toMutableList()
        exactStatuses[10] = Statuses.POSSIBLE_OUTAGE
        exactStatuses[11] = Statuses.POSSIBLE_OUTAGE
        val exact = legacy.copy(id = 2, statuses = exactStatuses, legacyCollapsed = false)
        val refinementOnly = diffVersions(legacy, exact)
        assertTrue(refinementOnly.slots[10].kind == SlotDiffKind.SAME)
        assertTrue(refinementOnly.slots[11].kind == SlotDiffKind.SAME)
        assertEquals(0, refinementOnly.changedCount)
        assertTrue(ua.mk.energy.app.history.isLegacyRefinement(legacy.fingerprint, exactStatuses))

        // A real change in the same refresh still reports only that change.
        val mixedStatuses = exactStatuses.toMutableList()
        mixedStatuses[12] = Statuses.SURE_OFF
        val mixed = exact.copy(id = 3, statuses = mixedStatuses)
        val mixedDiff = diffVersions(legacy, mixed)
        assertEquals(SlotDiffKind.SAME, mixedDiff.slots[10].kind)
        assertEquals(SlotDiffKind.DETAIL_CHANGED, mixedDiff.slots[12].kind)
        assertEquals(1, mixedDiff.changedCount)

        // 1.1.0 did not know POSSIBLE_OUTAGE and stored it as OFF. The first
        // exact refresh after upgrading from 1.1.0 is likewise a refinement.
        val legacy110Statuses = legacyStatuses.toMutableList()
        legacy110Statuses[10] = Statuses.OFF
        legacy110Statuses[11] = Statuses.OFF
        val legacy110 = legacy.copy(
            id = 4,
            statuses = legacy110Statuses,
            fingerprint = ua.mk.energy.app.history.statusFingerprint(legacy110Statuses),
        )
        val exact110 = exact.copy(id = 5)
        val upgrade110 = diffVersions(legacy110, exact110)
        assertEquals(SlotDiffKind.SAME, upgrade110.slots[10].kind)
        assertEquals(SlotDiffKind.SAME, upgrade110.slots[11].kind)
        assertEquals(0, upgrade110.changedCount)
        assertTrue(ua.mk.energy.app.history.isLegacyRefinement(legacy110.fingerprint, exactStatuses))
        // A real change on another slot is still reported for 1.1.0 too.
        val mixed110 = diffVersions(legacy110, mixed)
        assertEquals(SlotDiffKind.SAME, mixed110.slots[10].kind)
        assertEquals(SlotDiffKind.DETAIL_CHANGED, mixed110.slots[12].kind)
        assertEquals(1, mixed110.changedCount)
    }

    @Test
    fun diffVersions_treatsLegacyEnableAliasAsSameAndUnknownCodesAsDifferent() {
        val before = ScheduleVersion(
            id = 1, queueId = 6, queueName = "6.2", date = "2026-12-21",
            capturedAtMs = 1, fetchedAt = "t",
            statuses = listOf("ENABLE", "CUSTOM_A"),
        )
        val after = before.copy(id = 2, statuses = listOf("ON", "CUSTOM_B"))
        val diff = diffVersions(before, after)
        assertEquals(SlotDiffKind.SAME, diff.slots[0].kind)
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[1].kind)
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
