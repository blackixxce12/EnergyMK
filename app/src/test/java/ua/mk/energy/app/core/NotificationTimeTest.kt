package ua.mk.energy.app.core

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for the DST-safe Kyiv slot time helper and for merging
 * confirmed-OFF runs across consecutive published calendar dates.
 */
class NotificationTimeTest {

    private val kyiv = ZoneId.of("Europe/Kyiv")

    private fun instant(iso: String): Long = Instant.parse(iso).toEpochMilli()

    // -----------------------------------------------------------------------
    // kyivSlotInstantMs: DST transitions
    // -----------------------------------------------------------------------

    @Test
    fun kyivSlotInstantMs_springForward_usesWallClockAcrossDst() {
        val date = "2026-03-29"
        assertEquals(instant("2026-03-28T22:00:00Z"), kyivSlotInstantMs(date, 0, kyiv))
        assertEquals(instant("2026-03-29T00:30:00Z"), kyivSlotInstantMs(date, 5, kyiv))
        // 03:00 and 03:30 do not exist on this date; both snap to the spring-forward
        // transition instant (04:00 EEST = 01:00Z), matching the calendar/ICS builder
        // instead of Java's forward shift (04:30 for 03:30).
        assertEquals(instant("2026-03-29T01:00:00Z"), kyivSlotInstantMs(date, 6, kyiv))
        assertEquals(instant("2026-03-29T01:00:00Z"), kyivSlotInstantMs(date, 7, kyiv))
        // 04:00 EEST is 01:00Z; the old "minutes from local midnight" math
        // produced 02:00Z, one hour late for the rest of the day.
        assertEquals(instant("2026-03-29T01:00:00Z"), kyivSlotInstantMs(date, 8, kyiv))
        assertEquals(instant("2026-03-29T01:30:00Z"), kyivSlotInstantMs(date, 9, kyiv))
        assertEquals(instant("2026-03-29T02:00:00Z"), kyivSlotInstantMs(date, 10, kyiv))
        assertEquals(instant("2026-03-29T20:30:00Z"), kyivSlotInstantMs(date, 47, kyiv))
    }

    @Test
    fun kyivSlotInstantMs_fallBack_handlesAmbiguousHour() {
        val date = "2026-10-25"
        assertEquals(instant("2026-10-24T21:00:00Z"), kyivSlotInstantMs(date, 0, kyiv))
        assertEquals(instant("2026-10-24T23:30:00Z"), kyivSlotInstantMs(date, 5, kyiv))
        // 03:00–03:59 occurs twice; ZoneId resolves the ambiguous wall time to
        // the earlier (+03:00) occurrence.
        assertEquals(instant("2026-10-25T00:00:00Z"), kyivSlotInstantMs(date, 6, kyiv))
        assertEquals(instant("2026-10-25T00:30:00Z"), kyivSlotInstantMs(date, 7, kyiv))
        // 04:00 EET is 02:00Z; the old math produced 01:00Z, one hour early.
        assertEquals(instant("2026-10-25T02:00:00Z"), kyivSlotInstantMs(date, 8, kyiv))
        assertEquals(instant("2026-10-25T02:30:00Z"), kyivSlotInstantMs(date, 9, kyiv))
        assertEquals(instant("2026-10-25T03:00:00Z"), kyivSlotInstantMs(date, 10, kyiv))
        assertEquals(instant("2026-10-25T21:30:00Z"), kyivSlotInstantMs(date, 47, kyiv))
    }

    @Test
    fun kyivSlotInstantMs_isMonotonicAcrossSpringForwardGap() {
        val date = "2026-03-29"
        var previous = Long.MIN_VALUE
        for (slot in 0..48) {
            val current = if (slot == 48) {
                kyivSlotBoundaryInstant(date, 48, kyiv).toEpochMilli()
            } else {
                kyivSlotInstantMs(date, slot, kyiv)
            }
            assertTrue("slot $slot must not go backwards", current >= previous)
            previous = current
        }
        assertEquals(instant("2026-03-29T21:00:00Z"), kyivSlotBoundaryInstant(date, 48, kyiv).toEpochMilli())
    }

    @Test
    fun gapSlotRuns_andMixedStatusCodes() {
        val date = "2026-03-29"
        assertTrue(isZeroLengthKyivSlotRange(date, 6, date, 8))
        assertTrue(isZeroLengthKyivSlotRange(date, 7, date, 8))
        assertTrue(!isZeroLengthKyivSlotRange(date, 8, date, 9))

        val day = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        day[10] = Statuses.OFF
        day[11] = Statuses.SURE_OFF
        day[12] = Statuses.OFF
        val codes = kyivSlotRangeStatusCodes(
            "2026-12-17", 10, "2026-12-17", 12,
            mapOf("2026-12-17" to day),
        )
        assertEquals(listOf(Statuses.OFF, Statuses.SURE_OFF), codes)
        // Cross-midnight run collects codes from both dates in order.
        val day1 = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        day1[47] = Statuses.OFF
        val day2 = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        day2[0] = Statuses.SURE_OFF
        day2[1] = Statuses.OFF
        assertEquals(
            listOf(Statuses.OFF, Statuses.SURE_OFF),
            kyivSlotRangeStatusCodes(
                "2026-12-17", 47, "2026-12-18", 2,
                mapOf("2026-12-17" to day1, "2026-12-18" to day2),
            ),
        )
    }

    @Test
    fun kyivSlotInstantMs_winter_usesEet() {
        assertEquals(instant("2026-12-16T22:00:00Z"), kyivSlotInstantMs("2026-12-17", 0, kyiv))
        assertEquals(instant("2026-12-17T03:00:00Z"), kyivSlotInstantMs("2026-12-17", 10, kyiv))
        assertEquals(instant("2026-12-17T21:30:00Z"), kyivSlotInstantMs("2026-12-17", 47, kyiv))
    }

    @Test
    fun kyivSlotDelayMs_usesLaterOccurrenceDuringAutumnOverlap() {
        val date = "2026-10-25"
        // 03:15 EET is the second pass through the repeated 03:00-03:59 hour.
        val now = instant("2026-10-25T01:15:00Z")
        // Slot 7 (03:30 wall time) nominally resolves to 00:30Z (EEST) and is
        // already in the past; the later EET occurrence is 01:30Z -> 15 minutes.
        assertEquals(15 * 60_000L, kyivSlotDelayMs(date, 7, now, kyiv))
        // Before the overlap the ordinary (earlier) occurrence is used.
        val before = instant("2026-10-24T23:00:00Z") // 02:00 EEST
        assertEquals(30 * 60_000L, kyivSlotDelayMs(date, 5, before, kyiv))
    }

    // -----------------------------------------------------------------------
    // mergedOffRuns: cross-midnight merging
    // -----------------------------------------------------------------------

    private fun statusesOff(vararg offSlots: Int): List<String> {
        val off = offSlots.toSet()
        return List(Statuses.SLOT_COUNT) { if (it in off) Statuses.OFF else Statuses.ON }
    }

    private fun statusesOffRange(range: IntRange): List<String> {
        val off = range.toSet()
        return List(Statuses.SLOT_COUNT) { if (it in off) Statuses.OFF else Statuses.ON }
    }

    private fun allOff(): List<String> = List(Statuses.SLOT_COUNT) { Statuses.OFF }

    @Test
    fun mergedOffRuns_singleDayRunUnchanged() {
        val runs = mergedOffRuns(
            mapOf("2026-12-17" to statusesOffRange(4..6)),
        )
        assertEquals(
            listOf(MergedOffRun("2026-12-17", 4, "2026-12-17", 7)),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_allDayOffEndsAtSlot48() {
        val runs = mergedOffRuns(mapOf("2026-12-17" to allOff()))
        assertEquals(
            listOf(MergedOffRun("2026-12-17", 0, "2026-12-17", 48)),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_crossMidnightMergesIntoSingleRun() {
        val day1 = statusesOffRange(40..47)
        val day2 = statusesOff(0, 1, 2, 3, 4, 5, 20, 21)
        val runs = mergedOffRuns(
            mapOf(
                "2026-12-17" to day1,
                "2026-12-18" to day2,
            ),
        )
        assertEquals(
            listOf(
                MergedOffRun("2026-12-17", 40, "2026-12-18", 6),
                MergedOffRun("2026-12-18", 20, "2026-12-18", 22),
            ),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_continuesThroughFullyOffDay() {
        val day1 = statusesOffRange(46..47)
        val day2 = allOff()
        val day3 = statusesOffRange(0..3)
        val runs = mergedOffRuns(
            mapOf(
                "2026-12-17" to day1,
                "2026-12-18" to day2,
                "2026-12-19" to day3,
            ),
        )
        assertEquals(
            listOf(MergedOffRun("2026-12-17", 46, "2026-12-19", 4)),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_unpublishedDateBreaksRun() {
        val runs = mergedOffRuns(
            mapOf(
                "2026-12-17" to statusesOff(47),
                "2026-12-19" to statusesOff(0),
            ),
        )
        assertEquals(
            listOf(
                MergedOffRun("2026-12-17", 47, "2026-12-17", 48),
                MergedOffRun("2026-12-19", 0, "2026-12-19", 1),
            ),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_nonOffFirstSlotPreventsMerge() {
        val runs = mergedOffRuns(
            mapOf(
                "2026-12-17" to statusesOff(47),
                "2026-12-18" to statusesOff(1, 2),
            ),
        )
        assertEquals(
            listOf(
                MergedOffRun("2026-12-17", 47, "2026-12-17", 48),
                MergedOffRun("2026-12-18", 1, "2026-12-18", 3),
            ),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_sourceOrderDoesNotMatter() {
        val runs = mergedOffRuns(
            mapOf(
                "2026-12-18" to statusesOffRange(0..5),
                "2026-12-17" to statusesOffRange(40..47),
            ),
        )
        assertEquals(
            listOf(MergedOffRun("2026-12-17", 40, "2026-12-18", 6)),
            runs,
        )
    }

    @Test
    fun mergedOffRuns_ignoresInvalidDatesAndEmptyInput() {
        assertTrue(mergedOffRuns(emptyMap()).isEmpty())
        val runs = mergedOffRuns(mapOf("not-a-date" to allOff()))
        assertTrue(runs.isEmpty())
    }
}
