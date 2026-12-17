package ua.mk.energy.app.analytics

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.DayQueue
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot

/** Pure-JVM tests for personal statistics, smart schedule analysis and comfort scoring. */
class ScheduleAnalyticsTest {

    private companion object {
        const val QID = 7L
    }

    // -----------------------------------------------------------------------
    // Builders
    // -----------------------------------------------------------------------

    private fun range(first: Int, last: Int): List<Int> = (first..last).toList()

    /**
     * Builds a 48-slot status list. Slots listed in [on] become ON, those in
     * [sureOff] become SURE_OFF, those in [probably] become PROBABLY_OFF, and
     * every remaining slot gets [base] (OFF by default).
     */
    private fun slots(
        on: Collection<Int> = emptyList(),
        sureOff: Collection<Int> = emptyList(),
        probably: Collection<Int> = emptyList(),
        base: String = Statuses.OFF,
    ): List<String> {
        val onSet = on.toSet()
        val sureSet = sureOff.toSet()
        val probablySet = probably.toSet()
        return (0 until Statuses.SLOT_COUNT).map { i ->
            when {
                i in onSet -> Statuses.ON
                i in sureSet -> Statuses.SURE_OFF
                i in probablySet -> Statuses.PROBABLY_OFF
                else -> base
            }
        }
    }

    private fun dayWith(
        date: String,
        statuses: List<String>,
        queueId: Long = QID,
        queueName: String = "6.2",
        hasSchedule: Boolean = true,
    ): DayData = DayData(
        date = date,
        dateLabel = date,
        hasSchedule = hasSchedule,
        queues = listOf(DayQueue(queueId = queueId, queueName = queueName, statuses = statuses)),
    )

    private fun dayWithQueues(
        date: String,
        vararg queues: DayQueue,
        hasSchedule: Boolean = true,
    ): DayData = DayData(
        date = date,
        dateLabel = date,
        hasSchedule = hasSchedule,
        queues = queues.toList(),
    )

    private fun queueInfo(id: Long, name: String): QueueInfo =
        QueueInfo(id = id, name = name, typeId = 1, type = "sub", enabled = true)

    /**
     * Rich published day used by several tests:
     * ON 00:00–01:00, 06:00–12:00, 17:00–18:00, 19:00–22:00;
     * PROBABLY_OFF 01:00–02:00, 14:00–15:30, 18:00–19:00;
     * SURE_OFF 02:00–03:30; OFF 03:30–06:00, 12:00–14:00, 15:30–17:00, 22:00–24:00.
     */
    private fun richDay(date: String = "2026-12-17", queueId: Long = QID): DayData = dayWith(
        date = date,
        statuses = slots(
            on = range(0, 1) + range(12, 23) + range(34, 35) + range(38, 43),
            sureOff = range(4, 6),
            probably = range(2, 3) + range(28, 30) + range(36, 37),
        ),
        queueId = queueId,
    )

    private fun defaultTimeSeries(): List<TimeSlot> = (0 until Statuses.SLOT_COUNT).map { i ->
        val startMinutes = i * Statuses.SLOT_MINUTES
        val endMinutes = (i + 1) * Statuses.SLOT_MINUTES
        TimeSlot(
            id = (i + 1).toLong(),
            start = String.format(Locale.ROOT, "%02d:%02d", startMinutes / 60, startMinutes % 60),
            end = String.format(Locale.ROOT, "%02d:%02d", endMinutes / 60, endMinutes % 60),
        )
    }

    // -----------------------------------------------------------------------
    // timeLabel / slotRangesLabel
    // -----------------------------------------------------------------------

    @Test
    fun timeLabel_usesFallbackFormattingAndTimeSeriesOverrides() {
        assertEquals("00:00", timeLabel(0))
        assertEquals("00:30", timeLabel(1))
        assertEquals("14:00", timeLabel(28))
        assertEquals("17:00", timeLabel(34))
        assertEquals("23:30", timeLabel(47))
        assertEquals("24:00", timeLabel(48))

        // Indices outside 0..48 wrap around midnight using slot * 30 mod 1440.
        assertEquals("00:30", timeLabel(49))
        assertEquals("23:30", timeLabel(-1))

        val series = defaultTimeSeries().toMutableList()
        series[28] = series[28].copy(start = "14:05", end = "14:35")
        series[34] = series[34].copy(start = "   ", end = "17:00") // blank start -> arithmetic fallback
        series[38] = series[38].copy(start = "", end = "19:30")
        series[47] = series[47].copy(start = "23:30", end = " 24:00 ")

        assertEquals("14:05", timeLabel(28, series)) // non-blank timeSeries start wins
        assertEquals("17:00", timeLabel(34, series)) // blank start falls back to slot * 30
        assertEquals("19:00", timeLabel(38, series))
        assertEquals("24:00", timeLabel(48, series)) // trailing timeSeries[47].end, trimmed

        // Slot 48 falls back to "24:00" when slot 47 has no usable end.
        val blankEnd = series.toMutableList()
        blankEnd[47] = blankEnd[47].copy(end = "  ")
        assertEquals("24:00", timeLabel(48, blankEnd))
        assertEquals("23:30", timeLabel(47, blankEnd))

        // A short timeSeries only overrides the indices it actually contains.
        val partial = listOf(
            TimeSlot(id = 1L, start = "07:00", end = "07:30"),
            TimeSlot(id = 2L, start = "07:30", end = "08:00"),
        )
        assertEquals("07:00", timeLabel(0, partial))
        assertEquals("07:30", timeLabel(1, partial))
        assertEquals("01:00", timeLabel(2, partial))
        assertEquals("14:00", timeLabel(28, partial))
        assertEquals("24:00", timeLabel(48, partial))
    }

    @Test
    fun slotRangesLabel_joinsLabelsWithEnDash() {
        assertEquals("14:00–17:00", slotRangesLabel(28, 34))
        assertEquals("00:00–00:30", slotRangesLabel(0, 1))
        assertEquals("20:00–24:00", slotRangesLabel(40, 48))

        val series = defaultTimeSeries().toMutableList()
        series[28] = series[28].copy(start = "14:05", end = "14:35")
        series[47] = series[47].copy(start = "23:30", end = "24:00")
        assertEquals("14:05–17:00", slotRangesLabel(28, 34, series))
        assertEquals("20:00–24:00", slotRangesLabel(40, 48, series))
    }

    @Test
    fun timeLabel_isAsciiDigitsRegardlessOfDefaultLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val label = timeLabel(28)
            val range = slotRangesLabel(28, 34)
            assertEquals("14:00", label)
            assertEquals("14:00–17:00", range)
            assertEquals("24:00", timeLabel(48))
            // Digits stay ASCII; only the separator en dash is non-ASCII by design.
            assertTrue(label.all { it.code in 0x30..0x39 || it == ':' })
            assertTrue(range.all { it.code < 0x80 || it == '–' })
            assertTrue(range.filter { it.isDigit() }.all { it.code in 0x30..0x39 })
        } finally {
            Locale.setDefault(original)
        }
    }

    // -----------------------------------------------------------------------
    // analyzeDay
    // -----------------------------------------------------------------------

    @Test
    fun analyzeDay_computesCategoryTotalsRunsAndTransitions() {
        val a = analyzeDay(richDay(), QID)

        assertEquals("2026-12-17", a.date)
        assertEquals(4, a.weekday) // Thursday
        assertEquals(660, a.onMinutes)
        assertEquals(570, a.offMinutes)
        assertEquals(210, a.probablyMinutes)
        assertEquals(1440, a.onMinutes + a.offMinutes + a.probablyMinutes)

        assertEquals(12, a.longestOnStartSlot)
        assertEquals(24, a.longestOnEndSlotExclusive)
        assertEquals(360, a.longestOnMinutes)

        assertEquals(4, a.onWindows) // [0,2), [12,24), [34,36), [38,44)
        assertEquals(4, a.outageWindows) // confirmed OFF only: [4,12), [24,28), [31,34), [44,48)
        assertEquals(4, a.nonOnWindows) // OFF or PROBABLY: [2,12), [24,34), [36,38), [44,48)
        assertEquals(2, a.shortOnWindows) // [0,2) and [34,36) are 60 min each
        // SURE_OFF -> OFF at slot 6 -> 7 is not a category change; categories change 10 times.
        assertEquals(10, a.transitions)

        assertEquals(360, a.morningOnMinutes) // slots 12..23 -> 06:00–12:00
        assertEquals(240, a.eveningOnMinutes) // slots 34,35 and 38..43 -> 17:00–22:00

        // Weekday mapping: Monday = 1 .. Sunday = 7.
        val allOn = slots(base = Statuses.ON)
        assertEquals(1, analyzeDay(dayWith("2026-12-14", allOn), QID).weekday)
        assertEquals(7, analyzeDay(dayWith("2026-12-20", allOn), QID).weekday)
    }

    @Test
    fun analyzeDay_noOnSlotsYieldsNullLongestRunAndZeroOn() {
        val statuses = slots(
            probably = range(10, 11),
            sureOff = range(20, 21),
            base = Statuses.OFF,
        )
        val a = analyzeDay(dayWith("2026-12-17", statuses), QID)

        assertEquals(0, a.onMinutes)
        assertEquals(1380, a.offMinutes) // 46 slots OFF/SURE_OFF (44 OFF + 2 SURE_OFF)
        assertEquals(60, a.probablyMinutes) // slots 10..11
        assertNull(a.longestOnStartSlot)
        assertNull(a.longestOnEndSlotExclusive)
        assertEquals(0, a.longestOnMinutes)
        assertEquals(0, a.onWindows)
        assertEquals(0, a.shortOnWindows)
        assertEquals(2, a.outageWindows) // confirmed OFF: [0,10) and [12,48) - SURE_OFF joins OFF
        // Non-ON runs include PROBABLY_OFF, so with no ON slots the whole day is a single run.
        assertEquals(1, a.nonOnWindows)
        assertEquals(2, a.transitions) // OFF->PROBABLY at 10, PROBABLY->OFF at 12
        assertEquals(0, a.morningOnMinutes)
        assertEquals(0, a.eveningOnMinutes)
    }

    @Test
    fun analyzeDay_unpublishedDayReturnsZeroAnalytics() {
        val unpublished = analyzeDay(richDay().copy(hasSchedule = false), QID)

        assertEquals("2026-12-17", unpublished.date)
        assertEquals(4, unpublished.weekday)
        assertEquals(0, unpublished.onMinutes)
        assertEquals(0, unpublished.offMinutes)
        assertEquals(0, unpublished.probablyMinutes)
        assertNull(unpublished.longestOnStartSlot)
        assertNull(unpublished.longestOnEndSlotExclusive)
        assertEquals(0, unpublished.longestOnMinutes)
        assertEquals(0, unpublished.onWindows)
        assertEquals(0, unpublished.outageWindows)
        assertEquals(0, unpublished.nonOnWindows)
        assertEquals(0, unpublished.shortOnWindows)
        assertEquals(0, unpublished.transitions)
        assertEquals(0, unpublished.morningOnMinutes)
        assertEquals(0, unpublished.eveningOnMinutes)
    }

    @Test
    fun analyzeDay_missingQueueDefaultsToAllOn() {
        val a = analyzeDay(richDay(), queueId = 999L)

        assertEquals(1440, a.onMinutes)
        assertEquals(0, a.offMinutes)
        assertEquals(0, a.probablyMinutes)
        assertEquals(0, a.longestOnStartSlot)
        assertEquals(48, a.longestOnEndSlotExclusive)
        assertEquals(1440, a.longestOnMinutes)
        assertEquals(1, a.onWindows)
        assertEquals(0, a.outageWindows)
        assertEquals(0, a.nonOnWindows)
        assertEquals(0, a.shortOnWindows)
        assertEquals(0, a.transitions)
        assertEquals(360, a.morningOnMinutes)
        assertEquals(300, a.eveningOnMinutes)
    }

    // -----------------------------------------------------------------------
    // analyzeWeek: filtering, sorting, totals, bestDay
    // -----------------------------------------------------------------------

    @Test
    fun analyzeWeek_filtersPublishedDaysSortsAndSums() {
        // Tuesday: 06:00–10:00 ON (240 min), rest OFF.
        val tuesday = dayWith("2026-12-15", slots(on = range(12, 19)))
        // Wednesday: empty status list -> all 48 slots default to ON.
        val wednesday = dayWith("2026-12-16", emptyList())
        // Saturday: 17:00–22:00 ON (300 min), all other slots PROBABLY_OFF.
        val saturday = dayWith(
            "2026-12-19",
            slots(on = range(34, 43), probably = range(0, 33) + range(44, 47)),
        )
        // Unpublished day between them: must be excluded from every aggregate.
        val unpublished = richDay("2026-12-17").copy(hasSchedule = false)

        // Deliberately shuffled input order.
        val week = analyzeWeek(listOf(saturday, unpublished, tuesday, wednesday), QID)

        assertFalse(week.isEmpty)
        assertEquals(3, week.totalDays)
        assertEquals(3, week.days.size)
        assertEquals(4320, week.totalMinutes)
        assertEquals(listOf("2026-12-15", "2026-12-16", "2026-12-19"), week.days.map { it.date })
        assertEquals(listOf(2, 3, 6), week.days.map { it.weekday })

        assertEquals(240, week.days[0].onMinutes)
        assertEquals(1200, week.days[0].offMinutes)
        assertEquals(0, week.days[0].probablyMinutes)
        assertEquals(2, week.days[0].outageWindows)
        assertEquals(240, week.days[0].morningOnMinutes)
        assertEquals(0, week.days[0].eveningOnMinutes)

        assertEquals(1440, week.days[1].onMinutes)
        assertEquals(0, week.days[1].outageWindows)
        assertEquals(360, week.days[1].morningOnMinutes)
        assertEquals(300, week.days[1].eveningOnMinutes)

        assertEquals(300, week.days[2].onMinutes)
        assertEquals(1140, week.days[2].probablyMinutes)
        assertEquals(0, week.days[2].outageWindows)
        assertEquals(0, week.days[2].morningOnMinutes)
        assertEquals(300, week.days[2].eveningOnMinutes)

        assertEquals(1980, week.onMinutes)
        assertEquals(1200, week.offMinutes)
        assertEquals(1140, week.probablyMinutes)
        assertEquals(week.totalMinutes, week.onMinutes + week.offMinutes + week.probablyMinutes)
        assertEquals(2, week.totalOutageWindows)

        val longest = week.longestOn!!
        assertEquals("2026-12-16", longest.startDate)
        assertEquals(0, longest.startSlot)
        assertEquals("2026-12-16", longest.endDate)
        assertEquals(48, longest.endSlotExclusive)
        assertEquals(1440, longest.minutes)

        val bestDay = week.bestDay!!
        assertEquals("2026-12-16", bestDay.date)
        assertEquals(1440, bestDay.onMinutes)
    }

    @Test
    fun analyzeWeek_emptyOrAllUnpublishedIsEmpty() {
        val empty = analyzeWeek(emptyList(), QID)
        assertTrue(empty.isEmpty)
        assertEquals(0, empty.totalDays)
        assertEquals(0, empty.totalMinutes)
        assertTrue(empty.days.isEmpty())
        assertEquals(0, empty.onMinutes)
        assertEquals(0, empty.offMinutes)
        assertEquals(0, empty.probablyMinutes)
        assertNull(empty.longestOn)
        assertNull(empty.bestDay)
        assertEquals(0, empty.totalOutageWindows)

        val unpublishedOnly = analyzeWeek(
            listOf(
                dayWith("2026-12-17", slots(base = Statuses.ON), hasSchedule = false),
                dayWith("2026-12-18", slots(base = Statuses.ON), hasSchedule = false),
            ),
            QID,
        )
        assertTrue(unpublishedOnly.isEmpty)
        assertEquals(0, unpublishedOnly.totalDays)
        assertNull(unpublishedOnly.longestOn)
        assertNull(unpublishedOnly.bestDay)
    }

    @Test
    fun analyzeWeek_filtersByQueueAndTreatsMissingQueueAsOn() {
        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(7L, "6.2", slots(on = range(12, 23), base = Statuses.OFF)),
            DayQueue(8L, "6.1", slots(base = Statuses.OFF)),
        )

        val q7 = analyzeWeek(listOf(day), 7L)
        assertEquals(360, q7.onMinutes)
        assertEquals(1080, q7.offMinutes)
        assertEquals(0, q7.probablyMinutes)
        val q7Best = q7.bestDay!!
        assertEquals(12, q7Best.longestOnStartSlot)
        assertEquals(24, q7Best.longestOnEndSlotExclusive)
        assertEquals(360, q7.longestOn!!.minutes)
        assertEquals(360, q7.days.single().morningOnMinutes)

        val q8 = analyzeWeek(listOf(day), 8L)
        assertEquals(0, q8.onMinutes)
        assertEquals(1440, q8.offMinutes)
        assertEquals(0, q8.probablyMinutes)
        assertNull(q8.longestOn)
        assertEquals(0, q8.bestDay!!.onMinutes)
        assertEquals(1, q8.totalOutageWindows) // the whole day is one confirmed OFF run

        // Queue 9 has no DayQueue entry in this published day -> statusesFor defaults every slot to ON.
        val q9 = analyzeWeek(listOf(day), 9L)
        assertEquals(1440, q9.onMinutes)
        assertEquals(0, q9.offMinutes)
        val q9Longest = q9.longestOn!!
        assertEquals(1440, q9Longest.minutes)
        assertEquals(0, q9Longest.startSlot)
        assertEquals(48, q9Longest.endSlotExclusive)
    }

    // -----------------------------------------------------------------------
    // analyzeWeek: longestOn across midnight
    // -----------------------------------------------------------------------

    @Test
    fun analyzeWeek_mergesLongestOnRunAcrossAdjacentMidnight() {
        val d1 = dayWith("2026-12-17", slots(on = range(46, 47))) // 23:00–24:00 ON
        val d2 = dayWith("2026-12-18", slots(on = range(0, 2))) // 00:00–01:30 ON
        val d3 = dayWith("2026-12-19", slots(on = range(0, 1))) // 00:00–01:00 ON, d2 ends OFF

        val week = analyzeWeek(listOf(d3, d1, d2), QID)

        assertEquals(3, week.totalDays)
        assertEquals(60, week.days[0].onMinutes)
        assertEquals(90, week.days[1].onMinutes)
        assertEquals(60, week.days[2].onMinutes)
        assertEquals(210, week.onMinutes)

        // Per-day stats stay inside the day.
        assertEquals(46, week.days[0].longestOnStartSlot)
        assertEquals(48, week.days[0].longestOnEndSlotExclusive)
        assertEquals(60, week.days[0].longestOnMinutes)
        assertEquals(0, week.days[1].longestOnStartSlot)
        assertEquals(3, week.days[1].longestOnEndSlotExclusive)
        assertEquals(90, week.days[1].longestOnMinutes)

        // 2 slots of 12-17 + 3 slots of 12-18 = 5 slots = 150 min.
        val longest = week.longestOn!!
        assertEquals("2026-12-17", longest.startDate)
        assertEquals(46, longest.startSlot)
        assertEquals("2026-12-18", longest.endDate)
        assertEquals(3, longest.endSlotExclusive)
        assertEquals(150, longest.minutes)
    }

    @Test
    fun analyzeWeek_allOnAdjacentDaysFormOneRunAcrossYearBoundary() {
        val d1 = dayWith("2026-12-31", slots(base = Statuses.ON))
        val d2 = dayWith("2027-01-01", emptyList()) // empty -> all ON via statusesFor

        val longest = analyzeWeek(listOf(d2, d1), QID).longestOn!!

        assertEquals("2026-12-31", longest.startDate)
        assertEquals(0, longest.startSlot)
        assertEquals("2027-01-01", longest.endDate)
        assertEquals(48, longest.endSlotExclusive)
        assertEquals(2880, longest.minutes)
    }

    @Test
    fun analyzeWeek_mergesRunAcrossFullMiddleDay() {
        val d1 = dayWith("2026-12-17", slots(on = range(46, 47))) // 2 trailing slots
        val d2 = dayWith("2026-12-18", emptyList()) // all 48 slots ON
        val d3 = dayWith("2026-12-19", slots(on = range(0, 2))) // 3 leading slots

        val longest = analyzeWeek(listOf(d1, d2, d3), QID).longestOn!!

        assertEquals("2026-12-17", longest.startDate)
        assertEquals(46, longest.startSlot)
        assertEquals("2026-12-19", longest.endDate)
        assertEquals(3, longest.endSlotExclusive)
        assertEquals((2 + 48 + 3) * 30, longest.minutes) // 1590
    }

    @Test
    fun analyzeWeek_doesNotMergeNonAdjacentDates() {
        val d1 = dayWith("2026-12-17", slots(on = range(46, 47)))
        // Unpublished gap day: excluded from the week and breaks date adjacency.
        val gap = dayWith("2026-12-18", emptyList(), hasSchedule = false)
        val d2 = dayWith("2026-12-19", slots(on = range(0, 2)))

        val week = analyzeWeek(listOf(d1, gap, d2), QID)

        assertEquals(2, week.totalDays)
        assertEquals(listOf("2026-12-17", "2026-12-19"), week.days.map { it.date })
        val longest = week.longestOn!!
        assertEquals("2026-12-19", longest.startDate)
        assertEquals(0, longest.startSlot)
        assertEquals("2026-12-19", longest.endDate)
        assertEquals(3, longest.endSlotExclusive)
        assertEquals(90, longest.minutes)

        // Same result with the middle day absent from the input altogether.
        val sparse = analyzeWeek(listOf(d1, d2), QID).longestOn!!
        assertEquals("2026-12-19", sparse.startDate)
        assertEquals(0, sparse.startSlot)
        assertEquals(90, sparse.minutes)
    }

    @Test
    fun analyzeWeek_trailingOnRunIsNotExtendedWhenNextDayStartsOff() {
        val d1 = dayWith("2026-12-17", slots(on = range(46, 47))) // 60 min at day end
        val d2 = dayWith("2026-12-18", slots(on = range(12, 13))) // 60 min, starts OFF

        val longest = analyzeWeek(listOf(d1, d2), QID).longestOn!!

        // Equal length -> earliest start wins, and the run never entered 12-18.
        assertEquals("2026-12-17", longest.startDate)
        assertEquals(46, longest.startSlot)
        assertEquals("2026-12-17", longest.endDate)
        assertEquals(48, longest.endSlotExclusive)
        assertEquals(60, longest.minutes)
    }

    @Test
    fun analyzeWeek_longestOnTieChoosesEarliestStart() {
        // Merged run: 12-17 slots 46..47 + 12-18 slots 0..1 = 4 slots (120 min).
        // Same-day run on 12-18: slots 10..13 = 4 slots (120 min).
        val d1 = dayWith("2026-12-17", slots(on = range(46, 47)))
        val d2 = dayWith("2026-12-18", slots(on = range(0, 1) + range(10, 13)))

        val longest = analyzeWeek(listOf(d1, d2), QID).longestOn!!

        assertEquals("2026-12-17", longest.startDate)
        assertEquals(46, longest.startSlot)
        assertEquals("2026-12-18", longest.endDate)
        assertEquals(2, longest.endSlotExclusive)
        assertEquals(120, longest.minutes)
    }

    @Test
    fun analyzeWeek_bestDayTieBreaks() {
        // All three days have 360 guaranteed ON minutes.
        val splitRuns = dayWith("2026-12-15", slots(on = range(12, 17) + range(30, 35))) // longest 180
        val singleMorning = dayWith("2026-12-16", slots(on = range(12, 23))) // longest 360
        val singleNight = dayWith("2026-12-17", slots(on = range(0, 11))) // longest 360

        val week = analyzeWeek(listOf(singleNight, splitRuns, singleMorning), QID)
        assertEquals(360, week.days[0].onMinutes)
        assertEquals(180, week.days[0].longestOnMinutes)
        assertEquals(360, week.days[1].onMinutes)
        assertEquals(360, week.days[1].longestOnMinutes)
        assertEquals(360, week.days[2].onMinutes)
        assertEquals(360, week.days[2].longestOnMinutes)
        // 12-16 beats 12-15 on longest run and 12-17 on earlier date.
        val bestDay = week.bestDay!!
        assertEquals("2026-12-16", bestDay.date)
        assertEquals(360, bestDay.longestOnMinutes)

        // Only the two identical-longest days -> earliest date wins.
        val tieOnly = analyzeWeek(listOf(singleNight, singleMorning), QID)
        assertEquals("2026-12-16", tieOnly.bestDay!!.date)

        // More ON minutes wins even with a shorter longest run.
        val biggerTotal = dayWith("2026-12-18", slots(on = range(12, 21) + range(34, 37))) // 420 ON, longest 300
        assertEquals(420, analyzeDay(biggerTotal, QID).onMinutes)
        assertEquals(300, analyzeDay(biggerTotal, QID).longestOnMinutes)
        val weekWithBiggerTotal = analyzeWeek(listOf(biggerTotal, singleNight, singleMorning), QID)
        val biggerBest = weekWithBiggerTotal.bestDay!!
        assertEquals("2026-12-18", biggerBest.date)
        assertEquals(420, biggerBest.onMinutes)
    }

    // -----------------------------------------------------------------------
    // bestApplianceWindow
    // -----------------------------------------------------------------------

    @Test
    fun bestApplianceWindow_picksDaytimeWindowWithinRun() {
        // 12:00–17:00 (slots 24..33): every 2h candidate is inside 09:00–21:00 -> earliest 12:00.
        val noonToFive = dayWith("2026-12-17", slots(on = range(24, 33)))
        val w = bestApplianceWindow(noonToFive, QID)!!
        assertEquals("2026-12-17", w.date)
        assertEquals(24, w.startSlot) // 12:00–14:00
        assertEquals(120, w.cycleMinutes)
        assertEquals(24, w.runStartSlot)
        assertEquals(34, w.runEndSlotExclusive)
        assertEquals(300, w.runMinutes)

        // 08:00–16:00 (slots 16..31): 08:00–10:00 overlaps only 2h, 09:00–11:00 is the earliest fully-daytime start.
        val eightToFour = dayWith("2026-12-17", slots(on = range(16, 31)))
        val w2 = bestApplianceWindow(eightToFour, QID)!!
        assertEquals(18, w2.startSlot) // 09:00
        assertEquals(16, w2.runStartSlot)
        assertEquals(32, w2.runEndSlotExclusive)
        assertEquals(480, w2.runMinutes)

        // 09:00–15:00 (slots 18..29): all candidates tie at full overlap -> earliest 09:00.
        val nineToThree = dayWith("2026-12-17", slots(on = range(18, 29)))
        val w3 = bestApplianceWindow(nineToThree, QID)!!
        assertEquals(18, w3.startSlot)
        assertEquals(18, w3.runStartSlot)
        assertEquals(30, w3.runEndSlotExclusive)
        assertEquals(360, w3.runMinutes)
    }

    @Test
    fun bestApplianceWindow_prefersDaytimeRunOverEarlierEarlyMorningRun() {
        // 05:00–08:00 (slots 10..15) is long enough but has zero overlap with 09:00–21:00.
        // 15:00–18:00 (slots 30..35) is fully inside the preferred window.
        val day = dayWith("2026-12-17", slots(on = range(10, 15) + range(30, 35)))

        val w = bestApplianceWindow(day, QID)!!

        assertEquals(30, w.startSlot) // 15:00–17:00
        assertEquals(120, w.cycleMinutes)
        assertEquals(30, w.runStartSlot)
        assertEquals(36, w.runEndSlotExclusive)
        assertEquals(180, w.runMinutes)
        assertEquals("15:00–17:00", slotRangesLabel(w.startSlot, w.startSlot + w.cycleMinutes / 30))
    }

    @Test
    fun bestApplianceWindow_lateNightRunUsesEarliestCandidateWithBestOverlap() {
        // 22:00–24:00 (slots 44..47) has zero overlap with 09:00–21:00 -> earliest start 22:00.
        val late = dayWith("2026-12-17", slots(on = range(44, 47)))
        val w = bestApplianceWindow(late, QID, cycleMinutes = 60)!!
        assertEquals(44, w.startSlot) // 22:00–23:00
        assertEquals(60, w.cycleMinutes)
        assertEquals(44, w.runStartSlot)
        assertEquals(48, w.runEndSlotExclusive)
        assertEquals(120, w.runMinutes)

        // 20:00–24:00 (slots 40..47), 2h cycle: 20:00–22:00 overlaps 09:00–21:00 by 2 slots; later starts overlap less.
        val evening = dayWith("2026-12-17", slots(on = range(40, 47)))
        val w2 = bestApplianceWindow(evening, QID, cycleMinutes = 120)!!
        assertEquals(40, w2.startSlot) // 20:00–22:00
        assertEquals(40, w2.runStartSlot)
        assertEquals(48, w2.runEndSlotExclusive)
        assertEquals(240, w2.runMinutes)
    }

    @Test
    fun bestApplianceWindow_returnsNullWhenNoRunIsLongEnough() {
        // Runs of 90 min each: too short for the default 120-minute cycle.
        val day = dayWith("2026-12-17", slots(on = range(12, 14) + range(36, 38)))
        assertNull(bestApplianceWindow(day, QID))
        assertNull(bestApplianceWindow(day, QID, cycleMinutes = 120))

        // A 90-minute cycle fits both runs; the 18:00–19:30 run wins because it is inside 09:00–21:00.
        val ninety = bestApplianceWindow(day, QID, cycleMinutes = 90)!!
        assertEquals(36, ninety.startSlot)
        assertEquals(90, ninety.cycleMinutes)
        assertEquals(36, ninety.runStartSlot)
        assertEquals(39, ninety.runEndSlotExclusive)
        assertEquals(90, ninety.runMinutes)

        // A run exactly as long as the cycle qualifies: 14:00–16:00 (slots 28..31).
        val exact = dayWith("2026-12-17", slots(on = range(28, 31)))
        val exactWindow = bestApplianceWindow(exact, QID, cycleMinutes = 120)!!
        assertEquals(28, exactWindow.startSlot)
        assertEquals(28, exactWindow.runStartSlot)
        assertEquals(32, exactWindow.runEndSlotExclusive)
        assertEquals(120, exactWindow.runMinutes)

        // Non-multiples of 30 round the occupied slots up: 100 min -> 4 slots (2h) inside 10:00–12:30.
        val roundUp = dayWith("2026-12-17", slots(on = range(20, 24))) // 5 slots = 150 min
        val rounded = bestApplianceWindow(roundUp, QID, cycleMinutes = 100)!!
        assertEquals(20, rounded.startSlot)
        assertEquals(100, rounded.cycleMinutes) // requested length is reported unchanged
        assertEquals(20, rounded.runStartSlot)
        assertEquals(25, rounded.runEndSlotExclusive)
        assertEquals(150, rounded.runMinutes)

        // No ON slots at all -> null.
        val allOff = dayWith("2026-12-17", slots(base = Statuses.OFF))
        assertNull(bestApplianceWindow(allOff, QID))

        // Unpublished days never yield a recommendation, even though their statuses would default to ON.
        val unpublished = dayWith("2026-12-17", emptyList(), hasSchedule = false)
        assertNull(bestApplianceWindow(unpublished, QID))
    }

    // -----------------------------------------------------------------------
    // analyzeComfort
    // -----------------------------------------------------------------------

    @Test
    fun analyzeComfort_structuredDayOutranksFragmentedDay() {
        // A (queue 1): 06:00–12:00 and 17:00–22:00 ON, rest OFF -> 660 ON min, two long windows.
        // B (queue 2): alternating 30-min ON/OFF all day -> 720 ON min, 24 short windows.
        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(1L, "6.2", slots(on = range(12, 23) + range(34, 43))),
            DayQueue(2L, "6.1", slots(on = (0 until 48).filter { it % 2 == 0 })),
        )
        val queues = listOf(queueInfo(1L, "6.2"), queueInfo(2L, "6.1"))

        val result = analyzeComfort(day, queues)

        assertEquals(2, result.size)

        val a = result[0]
        assertEquals(1L, a.queueId)
        assertEquals("6.2", a.queueName)
        assertEquals(1, a.rank)
        assertEquals(660, a.onMinutes)
        assertEquals(780, a.offMinutes)
        assertEquals(0, a.probablyMinutes)
        assertEquals(360, a.longestOnMinutes)
        assertEquals(360, a.longestOffMinutes) // longest confirmed OFF run: 00:00–06:00
        assertEquals(2, a.onWindows)
        assertEquals(3, a.offWindows) // non-ON runs: 00–06, 12–17, 22–24
        assertEquals(0, a.shortOnWindows)
        assertEquals(4, a.transitions)
        assertEquals(360, a.morningOnMinutes)
        assertEquals(300, a.eveningOnMinutes)
        assertEquals(78, a.comfortScore)

        val b = result[1]
        assertEquals(2L, b.queueId)
        assertEquals("6.1", b.queueName)
        assertEquals(2, b.rank)
        assertEquals(720, b.onMinutes)
        assertEquals(720, b.offMinutes)
        assertEquals(0, b.probablyMinutes)
        assertEquals(30, b.longestOnMinutes)
        assertEquals(30, b.longestOffMinutes)
        assertEquals(24, b.onWindows)
        assertEquals(24, b.offWindows)
        assertEquals(24, b.shortOnWindows)
        assertEquals(47, b.transitions)
        assertEquals(180, b.morningOnMinutes) // slots 12,14,16,18,20,22
        assertEquals(150, b.eveningOnMinutes) // slots 34,36,38,40,42
        assertEquals(30, b.comfortScore)

        assertTrue(a.comfortScore > b.comfortScore)
        assertTrue(a.rank < b.rank)
    }

    @Test
    fun analyzeComfort_fragmentationLosesEvenWithSameOnMinutes() {
        // B' has the same 660 ON minutes as A, split into 22 alternating 30-min ON windows.
        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(1L, "6.2", slots(on = range(12, 23) + range(34, 43))),
            DayQueue(2L, "6.1", slots(on = (0 until 44 step 2).toList())),
        )
        val result = analyzeComfort(day, listOf(queueInfo(1L, "6.2"), queueInfo(2L, "6.1")))

        val a = result.first { it.queueId == 1L }
        val b = result.first { it.queueId == 2L }

        assertEquals(660, a.onMinutes)
        assertEquals(660, b.onMinutes)
        assertEquals(780, b.offMinutes)
        assertEquals(0, b.probablyMinutes)
        assertEquals(22, b.onWindows)
        assertEquals(22, b.offWindows) // 21 single OFF gaps + the 22:00–24:00 tail
        assertEquals(22, b.shortOnWindows)
        assertEquals(30, b.longestOnMinutes)
        assertEquals(150, b.longestOffMinutes) // tail slots 43..47 (5 slots)
        assertEquals(43, b.transitions)
        assertEquals(180, b.morningOnMinutes)
        assertEquals(150, b.eveningOnMinutes)
        assertEquals(28, b.comfortScore)

        assertTrue(a.comfortScore > b.comfortScore)
        assertEquals(1, a.rank)
        assertEquals(2, b.rank)
    }

    @Test
    fun analyzeComfort_includesOnlyQueuesWithNonEmptyEntriesAndPadsWithOn() {
        val day = dayWithQueues(
            "2026-12-17",
            // 1 slot OFF, padded with 47 ON: 1410 ON min, a single 30-min OFF run.
            DayQueue(1L, "short", listOf(Statuses.OFF)),
            // Empty statuses -> excluded.
            DayQueue(2L, "empty", emptyList()),
            // Queue 3 has no entry in day.queues -> excluded (no all-ON fallback).
            // SURE_OFF 00:00–02:00, PROBABLY_OFF 02:00–04:00, OFF 04:00–06:00, ON 06:00–24:00.
            DayQueue(
                4L,
                "mixed",
                slots(
                    sureOff = range(0, 3),
                    probably = range(4, 7),
                    on = range(12, 47),
                    base = Statuses.OFF,
                ),
            ),
            hasSchedule = false, // comfort looks only at day.queues entries
        )
        val queues = listOf(
            queueInfo(1L, "Q1"),
            queueInfo(2L, "Q2"),
            queueInfo(3L, "Q3"),
            queueInfo(4L, "Q4"),
        )

        val result = analyzeComfort(day, queues)

        assertEquals(listOf(1L, 4L), result.map { it.queueId })
        assertEquals(listOf(1, 2), result.map { it.rank })

        val q1 = result[0]
        assertEquals("Q1", q1.queueName)
        assertEquals(1410, q1.onMinutes) // slots 1..47 default to ON
        assertEquals(30, q1.offMinutes)
        assertEquals(0, q1.probablyMinutes)
        assertEquals(1410, q1.longestOnMinutes)
        assertEquals(30, q1.longestOffMinutes)
        assertEquals(1, q1.onWindows)
        assertEquals(1, q1.offWindows)
        assertEquals(0, q1.shortOnWindows)
        assertEquals(1, q1.transitions)
        assertEquals(360, q1.morningOnMinutes)
        assertEquals(300, q1.eveningOnMinutes)
        assertEquals(99, q1.comfortScore)

        val q4 = result[1]
        assertEquals("Q4", q4.queueName)
        assertEquals(1080, q4.onMinutes) // slots 12..47
        assertEquals(240, q4.offMinutes) // SURE_OFF 0..3 + OFF 8..11
        assertEquals(120, q4.probablyMinutes)
        assertEquals(1080, q4.longestOnMinutes)
        // PROBABLY_OFF (slots 4..7) breaks confirmed OFF: longest confirmed run is 4 slots (120 min),
        // not the 12 non-ON slots (360 min) from 00:00 to 06:00.
        assertEquals(120, q4.longestOffMinutes)
        assertEquals(1, q4.onWindows)
        assertEquals(1, q4.offWindows) // one non-ON run over slots 0..11
        assertEquals(0, q4.shortOnWindows)
        assertEquals(3, q4.transitions) // OFF->PROBABLY at 4, PROBABLY->OFF at 8, OFF->ON at 12
        assertEquals(360, q4.morningOnMinutes)
        assertEquals(300, q4.eveningOnMinutes)
        assertEquals(91, q4.comfortScore)
    }

    @Test
    fun analyzeComfort_tieBreaksByOnMinutesThenLongestOn() {
        // All three score 80 (raw 79.5 / 79.5 / 80.229):
        // Q1: ON 06:00–12:00 + 17:00–23:00 -> 720 ON min, longest run 360.
        // Q2: ON 06:00–13:00 + 17:00–22:00 -> 720 ON min, longest run 420.
        // Q3: ON 06:00–13:00 + 17:00–22:30 -> 750 ON min, longest run 420.
        val queues = listOf(queueInfo(1L, "Q1"), queueInfo(2L, "Q2"), queueInfo(3L, "Q3"))
        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(1L, "Q1", slots(on = range(12, 23) + range(34, 45))),
            DayQueue(2L, "Q2", slots(on = range(12, 25) + range(34, 43))),
            DayQueue(3L, "Q3", slots(on = range(12, 25) + range(34, 44))),
        )

        val result = analyzeComfort(day, queues)

        assertEquals(listOf(3L, 2L, 1L), result.map { it.queueId })
        assertEquals(listOf(1, 2, 3), result.map { it.rank })
        assertTrue(result.all { it.comfortScore == 80 })

        assertEquals(750, result[0].onMinutes)
        assertEquals(420, result[0].longestOnMinutes)
        assertEquals(720, result[1].onMinutes)
        assertEquals(420, result[1].longestOnMinutes)
        assertEquals(720, result[2].onMinutes)
        assertEquals(360, result[2].longestOnMinutes)
    }

    @Test
    fun analyzeComfort_identicalQueuesRankByQueueIdAscending() {
        val same = slots(on = range(12, 23) + range(34, 43))
        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(30L, "Q30", same),
            DayQueue(10L, "Q10", same),
            DayQueue(20L, "Q20", same),
        )
        val queues = listOf(queueInfo(30L, "Q30"), queueInfo(10L, "Q10"), queueInfo(20L, "Q20"))

        val result = analyzeComfort(day, queues)

        assertEquals(listOf(10L, 20L, 30L), result.map { it.queueId })
        assertEquals(listOf(1, 2, 3), result.map { it.rank })
        assertTrue(result.all { it.comfortScore == 78 })
    }

    @Test
    fun analyzeComfort_emptyWhenNoMatchingQueues() {
        val emptyDay = DayData(date = "2026-12-17", dateLabel = "17.12", hasSchedule = true)
        assertTrue(analyzeComfort(emptyDay, listOf(queueInfo(1L, "Q1"))).isEmpty())

        val day = dayWithQueues(
            "2026-12-17",
            DayQueue(1L, "6.2", slots(base = Statuses.ON)),
        )
        assertTrue(analyzeComfort(day, emptyList()).isEmpty())
    }
}
