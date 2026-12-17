package ua.mk.energy.app.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.DayQueue
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.Statuses

/**
 * Pure-JVM tests for DST handling in the shared calendar event builder and ICS
 * export: runs whose Kyiv wall-clock interval collapses to zero length across
 * the spring-forward gap must be skipped, while real intervals stay.
 */
class DstCalendarTest {

    private val queueId = 6L
    private val profile = AddressProfile(
        id = "p1",
        name = "Home",
        queueName = "6.2",
        queueId = queueId,
    )

    private fun strings(): CalendarStrings = CalendarStrings(
        calendarName = "Energy MK",
        defaultProfileName = "Home",
        outagePrefix = "Outage",
        restorePrefix = "Restore",
        changePrefix = "Change",
        outageDescription = "%1\$s-%2\$s %3\$s %4\$s",
        restoreDescription = "%1\$s-%2\$s %3\$s %4\$s",
        changeDescriptionHeader = "Changed %1\$s",
        addedOutageLabel = "Added outage %1\$s",
        removedOutageLabel = "Removed outage %1\$s",
        addedUncertaintyLabel = "Added uncertainty %1\$s",
        removedUncertaintyLabel = "Removed uncertainty %1\$s",
        uncertaintyToOutageLabel = "Uncertainty to outage %1\$s",
        outageToUncertaintyLabel = "Outage to uncertainty %1\$s",
        detailChangedLabel = "Detail %1\$s",
        moreChangesLabel = "More %1\$d",
    )

    private fun statuses(offSlots: Set<Int>): List<String> =
        List(Statuses.SLOT_COUNT) { if (it in offSlots) Statuses.OFF else Statuses.ON }

    private fun day(date: String, offSlots: Set<Int>): DayData = DayData(
        date = date,
        dateLabel = date,
        hasSchedule = true,
        queues = listOf(
            DayQueue(
                queueId = queueId,
                queueName = "6.2",
                statuses = statuses(offSlots),
            ),
        ),
    )

    private fun appData(vararg days: DayData): AppData = AppData(
        source = "off.energy.mk.ua",
        fetchedAt = "2026-03-29T08:00:00Z",
        transport = "direct",
        revisionAt = "rev-1",
        todayKyiv = days.first().date,
        queues = listOf(
            QueueInfo(id = queueId, name = "6.2", typeId = 1, type = "sub", enabled = true),
        ),
        timeSeries = emptyList(),
        days = days.toList(),
    )

    private fun build(data: AppData): List<CalendarEvent> = CalendarEventBuilder.build(
        nowMs = 1_700_000_000_000L,
        strings = strings(),
        profiles = listOf(profile),
        data = data,
    )

    @Test
    fun springForwardGapOnlyRun_isSkipped() {
        val date = "2026-03-29"
        // Slots 6..7 = 03:00–04:00 local, which does not exist on this date.
        val events = build(appData(day(date, (6..7).toSet())))

        val outageKey = outageEventKey("p1", date, 6, 8)
        val restoreKey = restoreEventKey("p1", date, 8)
        assertTrue("gap-only outage must be skipped", events.none { it.key == outageKey })
        // The restore event at 04:00–04:15 EEST is a real positive interval.
        assertTrue("valid restore event must stay", events.any { it.key == restoreKey })
    }

    @Test
    fun runSpanningGapIntoRealTime_isKept() {
        val date = "2026-03-29"
        // Slots 6..8 = 03:00–04:30 local -> 01:00Z–01:30Z (30 real minutes).
        val events = build(appData(day(date, (6..8).toSet())))

        val outage = events.firstOrNull { it.key == outageEventKey("p1", date, 6, 9) }
        assertNotNull("run extending past the gap has positive duration", outage)
        assertNotNull(events.firstOrNull { it.key == restoreEventKey("p1", date, 9) })
    }

    @Test
    fun regularAndFallBackDays_keepOutageEvents() {
        // Day before spring forward: 03:00–04:00 is a real hour.
        val before = build(appData(day("2026-03-28", (6..7).toSet())))
        assertNotNull(before.firstOrNull { it.key == outageEventKey("p1", "2026-03-28", 6, 8) })

        // Fall-back day: 03:00–04:00 spans 2 real hours (ambiguous hour repeats).
        val fall = build(appData(day("2026-10-25", (6..7).toSet())))
        assertNotNull(fall.firstOrNull { it.key == outageEventKey("p1", "2026-10-25", 6, 8) })
    }

    @Test
    fun icsExport_omitsGapOnlyEventAndKeepsRestore() {
        val date = "2026-03-29"
        val data = appData(day(date, (6..7).toSet()))
        val ics = IcsBuilder.build(
            IcsBuildInput(
                appVersion = "1.1.0",
                generatedAtMs = 1_700_000_000_000L,
                strings = strings(),
                profiles = listOf(profile),
                data = data,
            ),
        )
        val gapUid = eventUid(outageEventKey("p1", date, 6, 8))
        val restoreUid = eventUid(restoreEventKey("p1", date, 8))
        assertFalse("ICS must not contain the zero-length gap outage", ics.contains(gapUid))
        assertTrue("ICS must keep the restore event", ics.contains(restoreUid))
    }
}
