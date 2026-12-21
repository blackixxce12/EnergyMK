package ua.mk.energy.app.history

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot

/** Pure-JVM tests for schedule fingerprinting and version diffing (no Android classes). */
class HistoryDiffTest {

    private fun version(
        statuses: List<String>,
        id: Long = 1L,
        queueId: Long = 6L,
        queueName: String = "6.1",
        date: String = "2026-12-17",
        capturedAtMs: Long = 1_700_000_000_000L,
        fetchedAt: String = "2026-12-17T08:00:00Z",
        transport: String = "direct",
        revisionAt: String? = null,
        fingerprint: String = statusFingerprint(statuses),
    ): ScheduleVersion = ScheduleVersion(
        id = id,
        queueId = queueId,
        queueName = queueName,
        date = date,
        capturedAtMs = capturedAtMs,
        fetchedAt = fetchedAt,
        statuses = statuses,
        transport = transport,
        revisionAt = revisionAt,
        fingerprint = fingerprint,
    )

    /** 48 half-hour slots defaulting to ON, with selected indices overridden. */
    private fun slots(vararg overrides: Pair<Int, String>): MutableList<String> {
        val list = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        for ((index, code) in overrides) list[index] = code
        return list
    }

    private fun formattedTime(index: Int, end: Boolean): String {
        val minutes = (if (end) index + 1 else index) * Statuses.SLOT_MINUTES
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
    }

    @Test
    fun diffVersions_classifiesEveryTransitionKind() {
        val before = version(
            slots(
                1 to Statuses.OFF,
                2 to Statuses.SURE_OFF,
                3 to Statuses.PROBABLY_OFF,
                6 to Statuses.OFF,
                7 to Statuses.SURE_OFF,
                9 to Statuses.PROBABLY_OFF,
                10 to Statuses.PROBABLY_OFF,
                11 to Statuses.PROBABLY_OFF,
                12 to Statuses.OFF,
                13 to Statuses.SURE_OFF,
                14 to Statuses.OFF,
                15 to Statuses.SURE_OFF,
            ),
            id = 10L,
        )
        val after = version(
            slots(
                1 to Statuses.OFF,
                2 to Statuses.SURE_OFF,
                3 to Statuses.PROBABLY_OFF,
                4 to Statuses.OFF,
                5 to Statuses.SURE_OFF,
                8 to Statuses.PROBABLY_OFF,
                10 to Statuses.OFF,
                11 to Statuses.SURE_OFF,
                12 to Statuses.PROBABLY_OFF,
                13 to Statuses.PROBABLY_OFF,
                14 to Statuses.SURE_OFF,
                15 to Statuses.OFF,
            ),
            id = 11L,
        )

        val diff = diffVersions(before, after)

        assertEquals(before, diff.before)
        assertEquals(after, diff.after)
        assertEquals(Statuses.SLOT_COUNT, diff.slots.size)
        assertEquals((0 until Statuses.SLOT_COUNT).toList(), diff.slots.map { it.index })

        val expectedKinds = listOf(
            SlotDiffKind.SAME, // 0: ON -> ON
            SlotDiffKind.SAME, // 1: OFF -> OFF
            SlotDiffKind.SAME, // 2: SURE_OFF -> SURE_OFF
            SlotDiffKind.SAME, // 3: PROBABLY_OFF -> PROBABLY_OFF
            SlotDiffKind.ADDED_OUTAGE, // 4: ON -> OFF
            SlotDiffKind.ADDED_OUTAGE, // 5: ON -> SURE_OFF
            SlotDiffKind.REMOVED_OUTAGE, // 6: OFF -> ON
            SlotDiffKind.REMOVED_OUTAGE, // 7: SURE_OFF -> ON
            SlotDiffKind.ADDED_UNCERTAINTY, // 8: ON -> PROBABLY_OFF
            SlotDiffKind.REMOVED_UNCERTAINTY, // 9: PROBABLY_OFF -> ON
            SlotDiffKind.UNCERTAINTY_TO_OUTAGE, // 10: PROBABLY_OFF -> OFF
            SlotDiffKind.UNCERTAINTY_TO_OUTAGE, // 11: PROBABLY_OFF -> SURE_OFF
            SlotDiffKind.OUTAGE_TO_UNCERTAINTY, // 12: OFF -> PROBABLY_OFF
            SlotDiffKind.OUTAGE_TO_UNCERTAINTY, // 13: SURE_OFF -> PROBABLY_OFF
            SlotDiffKind.DETAIL_CHANGED, // 14: OFF -> SURE_OFF
            SlotDiffKind.DETAIL_CHANGED, // 15: SURE_OFF -> OFF
        )
        for (i in expectedKinds.indices) {
            assertEquals("slot $i kind", expectedKinds[i], diff.slots[i].kind)
            assertEquals("slot $i before", before.statuses[i], diff.slots[i].before)
            assertEquals("slot $i after", after.statuses[i], diff.slots[i].after)
        }
        for (i in 16 until Statuses.SLOT_COUNT) {
            assertEquals("slot $i kind", SlotDiffKind.SAME, diff.slots[i].kind)
            assertEquals(Statuses.ON, diff.slots[i].before)
            assertEquals(Statuses.ON, diff.slots[i].after)
        }

        for (slot in diff.slots) {
            assertEquals(slot.kind != SlotDiffKind.SAME, slot.changed)
        }
        assertEquals(SlotDiffKind.entries.toSet(), diff.slots.map { it.kind }.toSet())

        assertEquals(2, diff.addedOutageSlots)
        assertEquals(2, diff.removedOutageSlots)
        assertEquals(1, diff.addedUncertaintySlots)
        assertEquals(1, diff.removedUncertaintySlots)
        assertEquals(2, diff.uncertaintyToOutageSlots)
        assertEquals(2, diff.outageToUncertaintySlots)
        assertEquals(2, diff.detailChangedSlots)

        assertEquals((4..15).toList(), diff.changedIndices)
        assertEquals(12, diff.changedCount)
        assertTrue(diff.hasChanges)
        assertEquals(60, diff.addedOutageMinutes)
        assertEquals(60, diff.removedOutageMinutes)
        assertEquals(0, diff.netOffMinutes)
    }

    @Test
    fun diffVersions_identicalVersions_haveNoChanges() {
        val statuses = slots(
            0 to Statuses.OFF,
            1 to Statuses.SURE_OFF,
            2 to Statuses.PROBABLY_OFF,
            47 to Statuses.OFF,
        )
        val before = version(statuses, id = 1L)
        val after = version(statuses.toList(), id = 2L)

        val diff = diffVersions(before, after)

        assertEquals(Statuses.SLOT_COUNT, diff.slots.size)
        assertTrue(diff.slots.all { it.kind == SlotDiffKind.SAME })
        assertTrue(diff.slots.none { it.changed })
        assertTrue(diff.changedIndices.isEmpty())
        assertEquals(0, diff.changedCount)
        assertFalse(diff.hasChanges)
        assertEquals(0, diff.addedOutageSlots)
        assertEquals(0, diff.removedOutageSlots)
        assertEquals(0, diff.addedUncertaintySlots)
        assertEquals(0, diff.removedUncertaintySlots)
        assertEquals(0, diff.uncertaintyToOutageSlots)
        assertEquals(0, diff.outageToUncertaintySlots)
        assertEquals(0, diff.detailChangedSlots)
        assertEquals(0, diff.addedOutageMinutes)
        assertEquals(0, diff.removedOutageMinutes)
        assertEquals(0, diff.netOffMinutes)
        // OFF vs OFF must stay SAME rather than DETAIL_CHANGED.
        assertEquals(SlotDiffKind.SAME, diff.slots[0].kind)
        assertEquals(Statuses.OFF, diff.slots[0].before)
        assertEquals(Statuses.OFF, diff.slots[0].after)
    }

    @Test
    fun diffVersions_padsMissingStatusesWithOn() {
        val before = version(listOf(Statuses.OFF), id = 1L)
        val after = version(listOf(Statuses.OFF, Statuses.OFF), id = 2L)

        val diff = diffVersions(before, after)

        assertEquals(Statuses.SLOT_COUNT, diff.slots.size)
        assertEquals(SlotDiffKind.SAME, diff.slots[0].kind)
        assertEquals(SlotDiffKind.ADDED_OUTAGE, diff.slots[1].kind)
        assertEquals(Statuses.ON, diff.slots[1].before)
        assertEquals(Statuses.OFF, diff.slots[1].after)
        for (i in 2 until Statuses.SLOT_COUNT) {
            assertEquals(SlotDiffKind.SAME, diff.slots[i].kind)
            assertEquals(Statuses.ON, diff.slots[i].before)
            assertEquals(Statuses.ON, diff.slots[i].after)
        }
        assertEquals(1, diff.addedOutageSlots)
        assertEquals(1, diff.changedCount)
        assertEquals(listOf(1), diff.changedIndices)

        // Padding the other direction: a short "after" list counts as ON.
        val reverse = diffVersions(
            version(listOf(Statuses.PROBABLY_OFF), id = 3L),
            version(emptyList(), id = 4L),
        )
        assertEquals(Statuses.SLOT_COUNT, reverse.slots.size)
        assertEquals(SlotDiffKind.REMOVED_UNCERTAINTY, reverse.slots[0].kind)
        assertEquals(Statuses.PROBABLY_OFF, reverse.slots[0].before)
        assertEquals(Statuses.ON, reverse.slots[0].after)
        assertEquals(Statuses.ON, reverse.slots[1].before)
        assertEquals(Statuses.ON, reverse.slots[1].after)
        assertEquals(1, reverse.removedUncertaintySlots)
        assertEquals(1, reverse.changedCount)
    }

    @Test
    fun diffVersions_fallsBackToFormattedHalfHourLabels() {
        val diff = diffVersions(version(slots(), id = 1L), version(slots(), id = 2L))

        assertEquals("00:00", diff.slots[0].start)
        assertEquals("00:30", diff.slots[0].end)
        assertEquals("06:00", diff.slots[12].start)
        assertEquals("06:30", diff.slots[12].end)
        assertEquals("12:30", diff.slots[25].start)
        assertEquals("13:00", diff.slots[25].end)
        assertEquals("23:30", diff.slots[47].start)
        assertEquals("24:00", diff.slots[47].end)
        for (i in 0 until Statuses.SLOT_COUNT) {
            assertEquals(formattedTime(i, end = false), diff.slots[i].start)
            assertEquals(formattedTime(i, end = true), diff.slots[i].end)
        }
    }

    @Test
    fun diffVersions_prefersTimeSeriesLabelsAndFallsBackPerField() {
        val before = version(slots(0 to Statuses.OFF), id = 1L)
        val after = version(slots(0 to Statuses.ON), id = 2L)

        val fullSeries = List(Statuses.SLOT_COUNT) { i ->
            TimeSlot(
                id = i.toLong(),
                start = String.format(Locale.ROOT, "S%02d", i),
                end = String.format(Locale.ROOT, "E%02d", i),
            )
        }
        val full = diffVersions(before, after, fullSeries)
        assertTrue(full.slots.all { it.start == String.format(Locale.ROOT, "S%02d", it.index) })
        assertTrue(full.slots.all { it.end == String.format(Locale.ROOT, "E%02d", it.index) })
        assertEquals("S00", full.slots[0].start)
        assertEquals("E00", full.slots[0].end)
        assertEquals("S47", full.slots[47].start)
        assertEquals("E47", full.slots[47].end)

        val partialSeries = listOf(
            TimeSlot(id = 1L, start = "07:00", end = "07:30"), // index 0: both from series
            TimeSlot(id = 2L, start = "07:30", end = "   "), // index 1: blank end -> fallback
            TimeSlot(id = 3L, start = "", end = "08:30"), // index 2: blank start -> fallback
        )
        val partial = diffVersions(before, after, partialSeries)
        assertEquals("07:00", partial.slots[0].start)
        assertEquals("07:30", partial.slots[0].end)
        assertEquals("07:30", partial.slots[1].start)
        assertEquals("01:00", partial.slots[1].end)
        assertEquals("01:00", partial.slots[2].start)
        assertEquals("08:30", partial.slots[2].end)
        assertEquals("01:30", partial.slots[3].start)
        assertEquals("02:00", partial.slots[3].end)
        assertEquals("23:30", partial.slots[47].start)
        assertEquals("24:00", partial.slots[47].end)
    }

    @Test
    fun statusFingerprint_joinsRawCodes() {
        assertEquals("", statusFingerprint(emptyList()))
        assertEquals(
            "ON,OFF,SURE_OFF,PROBABLY_OFF",
            statusFingerprint(listOf(Statuses.ON, Statuses.OFF, Statuses.SURE_OFF, Statuses.PROBABLY_OFF)),
        )
        val off = slots(0 to Statuses.OFF)
        val sureOff = slots(0 to Statuses.SURE_OFF)
        assertNotEquals(statusFingerprint(off), statusFingerprint(sureOff))
        assertEquals(off.joinToString(","), statusFingerprint(off))
        val allOn = List(Statuses.SLOT_COUNT) { Statuses.ON }
        val allOnFingerprint = statusFingerprint(allOn)
        assertEquals(List(Statuses.SLOT_COUNT) { "ON" }.joinToString(","), allOnFingerprint)
        assertEquals(Statuses.SLOT_COUNT, allOnFingerprint.split(',').size)
    }

    @Test
    fun diffVersions_summaryMinutesAndNetOffMinutes() {
        val before = version(
            slots(
                2 to Statuses.OFF,
                3 to Statuses.PROBABLY_OFF,
                4 to Statuses.SURE_OFF,
                6 to Statuses.PROBABLY_OFF,
                7 to Statuses.OFF,
            ),
            id = 1L,
        )
        val after = version(
            slots(
                0 to Statuses.OFF,
                1 to Statuses.SURE_OFF,
                2 to Statuses.ON,
                3 to Statuses.OFF,
                4 to Statuses.PROBABLY_OFF,
                5 to Statuses.PROBABLY_OFF,
                6 to Statuses.ON,
                7 to Statuses.SURE_OFF,
            ),
            id = 2L,
        )

        val diff = diffVersions(before, after)

        assertEquals(SlotDiffKind.ADDED_OUTAGE, diff.slots[0].kind) // ON -> OFF
        assertEquals(SlotDiffKind.ADDED_OUTAGE, diff.slots[1].kind) // ON -> SURE_OFF
        assertEquals(SlotDiffKind.REMOVED_OUTAGE, diff.slots[2].kind) // OFF -> ON
        assertEquals(SlotDiffKind.UNCERTAINTY_TO_OUTAGE, diff.slots[3].kind) // PROBABLY_OFF -> OFF
        assertEquals(SlotDiffKind.OUTAGE_TO_UNCERTAINTY, diff.slots[4].kind) // SURE_OFF -> PROBABLY_OFF
        assertEquals(SlotDiffKind.ADDED_UNCERTAINTY, diff.slots[5].kind) // ON -> PROBABLY_OFF
        assertEquals(SlotDiffKind.REMOVED_UNCERTAINTY, diff.slots[6].kind) // PROBABLY_OFF -> ON
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[7].kind) // OFF -> SURE_OFF

        assertEquals(2, diff.addedOutageSlots)
        assertEquals(1, diff.removedOutageSlots)
        assertEquals(1, diff.addedUncertaintySlots)
        assertEquals(1, diff.removedUncertaintySlots)
        assertEquals(1, diff.uncertaintyToOutageSlots)
        assertEquals(1, diff.outageToUncertaintySlots)
        assertEquals(1, diff.detailChangedSlots)

        assertEquals(60, diff.addedOutageMinutes)
        assertEquals(30, diff.removedOutageMinutes)
        // +2 added, -1 removed, +1 uncertainty->outage, -1 outage->uncertainty = +1 slot = 30 min.
        assertEquals(30, diff.netOffMinutes)
        assertEquals((0..7).toList(), diff.changedIndices)
        assertEquals(8, diff.changedCount)
        assertTrue(diff.hasChanges)
    }

    @Test
    fun diffVersions_netOffMinutesIsNegativeWhenOutagesShrink() {
        val before = version(slots(0 to Statuses.OFF, 1 to Statuses.OFF), id = 1L)
        val after = version(slots(0 to Statuses.ON, 1 to Statuses.PROBABLY_OFF), id = 2L)

        val diff = diffVersions(before, after)

        assertEquals(0, diff.addedOutageSlots)
        assertEquals(1, diff.removedOutageSlots)
        assertEquals(1, diff.outageToUncertaintySlots)
        assertEquals(30, diff.removedOutageMinutes)
        // -30 for the removed outage and -30 for outage -> uncertainty.
        assertEquals(-60, diff.netOffMinutes)
        assertEquals(2, diff.changedCount)
        assertEquals(listOf(0, 1), diff.changedIndices)
    }

    @Test
    fun diffVersions_unknownCodesFallBackToStatusCategory() {
        val before = version(
            slots(
                0 to "CUSTOM_A",
                1 to "CUSTOM_A",
                3 to "CUSTOM_A",
                4 to Statuses.PROBABLY_OFF,
                5 to "CUSTOM_A",
            ),
            id = 1L,
        )
        val after = version(
            slots(
                0 to "CUSTOM_B",
                1 to Statuses.ON,
                2 to "CUSTOM_A",
                3 to Statuses.PROBABLY_OFF,
                4 to "CUSTOM_A",
                5 to "CUSTOM_A",
            ),
            id = 2L,
        )

        val diff = diffVersions(before, after)

        // Two different unknown codes both fall into the OFF category.
        assertEquals(SlotDiffKind.DETAIL_CHANGED, diff.slots[0].kind)
        // Unknown off-category code -> ON is a removed outage.
        assertEquals(SlotDiffKind.REMOVED_OUTAGE, diff.slots[1].kind)
        // ON -> unknown off-category code is an added outage.
        assertEquals(SlotDiffKind.ADDED_OUTAGE, diff.slots[2].kind)
        // Unknown off-category code -> PROBABLY_OFF is outage -> uncertainty.
        assertEquals(SlotDiffKind.OUTAGE_TO_UNCERTAINTY, diff.slots[3].kind)
        // PROBABLY_OFF -> unknown off-category code is uncertainty -> outage.
        assertEquals(SlotDiffKind.UNCERTAINTY_TO_OUTAGE, diff.slots[4].kind)
        // Identical raw unknown codes are SAME, never DETAIL_CHANGED.
        assertEquals(SlotDiffKind.SAME, diff.slots[5].kind)

        assertEquals(1, diff.detailChangedSlots)
        assertEquals(1, diff.addedOutageSlots)
        assertEquals(1, diff.removedOutageSlots)
        assertEquals(1, diff.outageToUncertaintySlots)
        assertEquals(1, diff.uncertaintyToOutageSlots)
        assertEquals(listOf(0, 1, 2, 3, 4), diff.changedIndices)
        assertEquals(5, diff.changedCount)
        assertEquals(0, diff.netOffMinutes)
        assertEquals("CUSTOM_A", diff.slots[1].before)
        assertEquals(Statuses.ON, diff.slots[1].after)
    }

    @Test
    fun changeSummaryRanges_splitsDetailChangedByBeforeAfterPair() {
        val before = version(
            slots(2 to Statuses.OFF, 3 to Statuses.OFF, 4 to Statuses.PROBABLY_OFF),
            id = 1L,
        )
        val after = version(
            slots(2 to Statuses.SURE_OFF, 3 to Statuses.SURE_OFF, 4 to Statuses.POSSIBLE_OUTAGE),
            id = 2L,
        )
        val ranges = changeSummaryRanges(diffVersions(before, after))
        assertEquals(2, ranges.size)
        assertEquals(Statuses.OFF, ranges[0].before)
        assertEquals(Statuses.SURE_OFF, ranges[0].after)
        assertEquals("01:00", ranges[0].start)
        assertEquals("02:00", ranges[0].end)
        assertEquals(Statuses.PROBABLY_OFF, ranges[1].before)
        assertEquals(Statuses.POSSIBLE_OUTAGE, ranges[1].after)
        assertEquals("02:00", ranges[1].start)
        assertEquals("02:30", ranges[1].end)
    }

    @Test
    fun diffVersions_usesLiveSeriesEvenIfLastEndIs0000() {
        val series = List(Statuses.SLOT_COUNT) { i ->
            TimeSlot(
                id = (i + 1).toLong(),
                start = formattedTime(i, end = false),
                end = if (i == Statuses.SLOT_COUNT - 1) "00:00" else formattedTime(i, end = true),
            )
        }
        val diff = diffVersions(version(slots(), id = 1L), version(slots(), id = 2L), series)
        assertEquals("23:30", diff.slots[47].start)
        assertEquals("24:00", diff.slots[47].end)
    }

    @Test
    fun scheduleVersion_defaultsAndCopy() {
        val v = ScheduleVersion(
            id = 7L,
            queueId = 3L,
            queueName = "3.1",
            date = "2026-12-17",
            capturedAtMs = 123L,
            fetchedAt = "2026-12-17T09:00:00Z",
            statuses = List(Statuses.SLOT_COUNT) { Statuses.ON },
        )
        assertEquals("direct", v.transport)
        assertNull(v.revisionAt)
        assertEquals("", v.fingerprint)

        val withFingerprint = v.copy(fingerprint = statusFingerprint(v.statuses))
        assertEquals(v.statuses.joinToString(","), withFingerprint.fingerprint)
    }
}
