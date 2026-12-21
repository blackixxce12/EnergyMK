package ua.mk.energy.app.export

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.mk.energy.app.analytics.analyzeWeek
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.DayQueue
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.history.statusFingerprint

/**
 * Pure-JVM tests for backups, CSV/JSON/ICS exports, the shared calendar event
 * builder, diff summaries and Android-sync change markers. No Android classes
 * are loaded or mocked here.
 */
class ExportCalendarTest {

    private companion object {
        const val Q6 = 6L
        const val Q7 = 7L
        const val D1 = "2026-12-17" // Thursday
        const val D2 = "2026-12-18" // Friday
        const val D3 = "2026-12-19" // unpublished in CSV fixtures
        const val ON = Statuses.ON
        const val POSSIBLE = Statuses.POSSIBLE_OUTAGE
        const val OFF = Statuses.OFF
        const val SURE_OFF = Statuses.SURE_OFF
        const val PROBABLY = Statuses.PROBABLY_OFF
        val testJson = Json { ignoreUnknownKeys = true }
    }

    // -----------------------------------------------------------------------
    // Fixtures
    // -----------------------------------------------------------------------

    private fun strings(): CalendarStrings = CalendarStrings(
        calendarName = "Energy MK — Графік відключень",
        defaultProfileName = "Мій дім",
        outagePrefix = "Відключення",
        restorePrefix = "Планове відновлення",
        changePrefix = "Зміна графіка",
        outageDescription = "Планове відключення: %1\$s–%2\$s\nЧерга: %3\$s\nПрофіль: %4\$s\nДжерело: off.energy.mk.ua",
        restoreDescription = "Планове відновлення: %1\$s–%2\$s\nЧерга: %3\$s\nПрофіль: %4\$s\nДжерело: off.energy.mk.ua",
        changeDescriptionHeader = "Графік на %1\$s змінено",
        addedOutageLabel = "Додано відключення: %1\$s",
        removedOutageLabel = "Скасовано відключення: %1\$s",
        addedUncertaintyLabel = "Додано невизначеність: %1\$s",
        removedUncertaintyLabel = "Прибрано невизначеність: %1\$s",
        uncertaintyToOutageLabel = "Невизначеність → відключення: %1\$s",
        outageToUncertaintyLabel = "Відключення → невизначеність: %1\$s",
        detailChangedLabel = "Уточнено статус: %1\$s — %2\$s → %3\$s",
        moreChangesLabel = "Ще змін: %1\$d",
        probableSuffix = " (можливо)",
        statusLabels = mapOf(
            ON to "Є світло",
            POSSIBLE to "Відключення можливе",
            PROBABLY to "Заживлення/знеструмлення",
            OFF to "Прогнозоване відключення",
            SURE_OFF to "Додаткове відключення",
        ),
    )

    private fun slots(vararg overrides: Pair<Int, String>): List<String> {
        val list = MutableList(Statuses.SLOT_COUNT) { Statuses.ON }
        for ((index, code) in overrides) list[index] = code
        return list
    }

    private fun allOn(): List<String> = List(Statuses.SLOT_COUNT) { Statuses.ON }

    private fun dayData(
        date: String,
        queueId: Long,
        queueName: String,
        statuses: List<String>,
        hasSchedule: Boolean = true,
    ): DayData = DayData(
        date = date,
        dateLabel = date,
        hasSchedule = hasSchedule,
        queues = listOf(DayQueue(queueId = queueId, queueName = queueName, statuses = statuses)),
    )

    private fun defaultQueues(): List<QueueInfo> = listOf(
        QueueInfo(id = Q6, name = "6.2", typeId = 1, type = "sub", enabled = true),
        QueueInfo(id = Q7, name = "3.1", typeId = 1, type = "sub", enabled = true),
    )

    private fun appData(
        days: List<DayData>,
        queues: List<QueueInfo> = defaultQueues(),
        timeSeries: List<TimeSlot> = emptyList(),
        warnings: List<String> = emptyList(),
    ): AppData = AppData(
        source = "off.energy.mk.ua",
        fetchedAt = "2026-12-17T08:00:00Z",
        transport = "direct",
        revisionAt = "rev-1",
        todayKyiv = D1,
        queues = queues,
        timeSeries = timeSeries,
        days = days,
        warnings = warnings,
    )

    private fun profile(id: String, name: String, queueId: Long, queueName: String): AddressProfile =
        AddressProfile(id = id, name = name, queueName = queueName, queueId = queueId)

    private fun version(
        id: Long,
        queueId: Long,
        queueName: String,
        date: String,
        statuses: List<String>,
        capturedAtMs: Long = 1_700_000_000_000L,
    ): ScheduleVersion = ScheduleVersion(
        id = id,
        queueId = queueId,
        queueName = queueName,
        date = date,
        capturedAtMs = capturedAtMs,
        fetchedAt = "2026-12-17T08:00:00Z",
        statuses = statuses,
        transport = "direct",
        revisionAt = null,
        fingerprint = statusFingerprint(statuses),
    )

    // -----------------------------------------------------------------------
    // BackupManager
    // -----------------------------------------------------------------------

    @Test
    fun backup_encodeParse_roundTrip_preservesSanitizedPrefs() {
        val prefs = UserPrefs(
            selectedQueue = "6.2",
            selectedQueueId = Q6,
            compareQueues = listOf("6.2", "3.1", "6.1", "3.1"),
            themeMode = "dark",
            dynamicColor = false,
            recentAddresses = listOf(
                RecentAddress(label = " вул. Соборна, 1 ", queueName = " 6.2 ", queueId = 6L, savedAt = 123L),
            ),
            language = "ru",
            notificationsEnabled = false,
            notificationPromptShown = true,
            profiles = listOf(
                AddressProfile(
                    id = "home",
                    name = "  Дім  ",
                    addressLabel = " вул. Соборна, 1 ",
                    queueName = "6.2",
                    queueId = 6L,
                    colorIndex = 2,
                ),
                AddressProfile(id = "office", name = "Офіс", queueName = "3.1", queueId = 7L, colorIndex = 4),
            ),
            activeProfileId = "office",
            backgroundMode = BackgroundModes.EXACT,
        )
        val json = BackupManager.encode(prefs, "1.1.0", 1_760_000_000_000L)
        assertTrue(json.contains("\n"))
        assertTrue(json.contains("\"schemaVersion\": 1"))
        assertFalse(json.contains("notificationPromptShown", ignoreCase = true))
        assertFalse(json.contains("dedupe", ignoreCase = true))

        val parsed = BackupManager.parse(json)
        assertNotNull(parsed)
        val expected = BackupManager.payloadFromPrefs(prefs, "1.1.0", 1_760_000_000_000L)
        assertEquals(expected, parsed)
        val payload = parsed!!
        assertEquals("office", payload.activeProfileId)
        assertEquals(listOf("home", "office"), payload.profiles.map { it.id })
        assertEquals("Дім", payload.profiles[0].name)
        assertEquals("вул. Соборна, 1", payload.profiles[0].addressLabel)
        assertEquals(listOf("6.2", "3.1", "6.1"), payload.compareQueues)
        assertEquals("dark", payload.themeMode)
        assertEquals("ru", payload.language)
        assertEquals(BackgroundModes.EXACT, payload.backgroundMode)
        assertFalse(payload.dynamicColor)
        assertFalse(payload.notificationsEnabled)
        assertEquals(listOf(RecentAddress("вул. Соборна, 1", "6.2", 6L, 123L)), payload.recentAddresses)
        assertEquals(1_760_000_000_000L, payload.createdAtMs)
        assertEquals(BackupManager.CURRENT_SCHEMA, payload.schemaVersion)

        // A UTF-8 BOM in front of the document is tolerated.
        assertEquals(payload, BackupManager.parse("\uFEFF$json"))
    }

    @Test
    fun backup_parse_rejectsMalformedAndUnsupportedDocuments() {
        assertNull(BackupManager.parse(""))
        assertNull(BackupManager.parse("   "))
        assertNull(BackupManager.parse("not json at all"))
        assertNull(BackupManager.parse("[]"))
        assertNull(BackupManager.parse("{}"))
        assertNull(BackupManager.parse("""{"profiles":[{"id":"a"}]}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":2,"profiles":[{"id":"a"}]}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":"1","profiles":[{"id":"a"}]}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":1}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":1,"profiles":[]}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":1,"profiles":"oops"}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":1,"profiles":[123]}"""))
        assertNull(BackupManager.parse("""{"schemaVersion":1,"profiles":[{"id":"a"}"""))
    }

    @Test
    fun backup_parse_sanitizesProfilesAndValidatesFields() {
        val raw = """
            {
              "schemaVersion": 1,
              "appVersion": "  ",
              "createdAtMs": -5,
              "profiles": [
                {"id": "a", "name": "  A  ", "queueName": "6.2", "queueId": 6},
                {"id": "a", "name": "Duplicate", "queueName": "3.1", "queueId": 7},
                {"id": "b", "name": "  Bee  ", "queueName": "", "queueId": -5, "colorIndex": 99,
                 "notifications": {"warnMinutes": 7, "quietStartMinute": -3, "quietEndMinute": 5000}},
                {"id": "   ", "name": "No id", "queueName": "6.1", "queueId": 8}
              ],
              "activeProfileId": "missing",
              "compareQueues": ["6.2", "6.2", "", " 3.1 ", "6.1", "7.7", "8.8", "9.9"],
              "themeMode": "neon",
              "dynamicColor": false,
              "language": "de",
              "notificationsEnabled": false,
              "backgroundMode": "turbo",
              "recentAddresses": [
                {"label": " x ", "queueName": "6.2", "queueId": 6, "savedAt": -1},
                {"label": "x", "queueName": "6.2", "queueId": 6},
                {"label": " ", "queueName": "6.2", "queueId": 6}
              ]
            }
        """.trimIndent()
        val payload = BackupManager.parse(raw)
        assertNotNull(payload)
        val parsed = payload!!
        assertEquals(BackupManager.CURRENT_SCHEMA, parsed.schemaVersion)
        assertEquals("", parsed.appVersion)
        assertEquals(0L, parsed.createdAtMs)
        assertEquals(listOf("a", "b", "default"), parsed.profiles.map { it.id })
        assertEquals(listOf("A", "Bee", "No id"), parsed.profiles.map { it.name })
        assertEquals("a", parsed.activeProfileId)

        val b = parsed.profiles[1]
        assertEquals("6.2", b.queueName) // blank -> default
        assertEquals(0L, b.queueId)
        assertEquals(ProfilePalette.SIZE - 1, b.colorIndex)
        assertEquals(15, b.notifications.warnMinutes)
        assertEquals(0, b.notifications.quietStartMinute)
        assertEquals(1439, b.notifications.quietEndMinute)

        assertEquals(listOf("6.2", "3.1", "6.1", "7.7"), parsed.compareQueues)
        assertEquals("system", parsed.themeMode)
        assertEquals("uk", parsed.language)
        assertEquals(BackgroundModes.BALANCED, parsed.backgroundMode)
        assertFalse(parsed.dynamicColor)
        assertFalse(parsed.notificationsEnabled)
        assertEquals(listOf(RecentAddress("x", "6.2", 6L, 0L)), parsed.recentAddresses)
    }

    @Test
    fun backup_parse_capsProfilesAndFallsBackForInvalidActiveAndCompareQueues() {
        val profilesJson = (1..20).joinToString(",") {
            """{"id":"p$it","name":"P$it","queueName":"6.2","queueId":$it}"""
        }
        val raw = """
            {"schemaVersion":1,"profiles":[$profilesJson],"activeProfileId":"p3",
             "compareQueues":["6.2"],"themeMode":"light","language":"ru","backgroundMode":"foreground"}
        """.trimIndent()
        val parsed = BackupManager.parse(raw)!!
        assertEquals(AddressProfile.MAX_PROFILES, parsed.profiles.size)
        assertEquals((1..AddressProfile.MAX_PROFILES).map { "p$it" }, parsed.profiles.map { it.id })
        assertEquals("p3", parsed.activeProfileId)
        assertEquals(listOf("6.2", "3.1", "6.1"), parsed.compareQueues) // too few -> defaults
        assertEquals("light", parsed.themeMode)
        assertEquals("ru", parsed.language)
        assertEquals(BackgroundModes.FOREGROUND, parsed.backgroundMode)
        assertTrue(parsed.dynamicColor)
        assertTrue(parsed.notificationsEnabled)
        assertEquals(emptyList<RecentAddress>(), parsed.recentAddresses)

        // Active id pointing outside the capped list falls back to the first profile.
        val beyond = raw.replace("\"activeProfileId\":\"p3\"", "\"activeProfileId\":\"p20\"")
        assertEquals("p1", BackupManager.parse(beyond)!!.activeProfileId)
    }

    // -----------------------------------------------------------------------
    // ExportManager: file names
    // -----------------------------------------------------------------------

    @Test
    fun exportManager_fileNames_useKyivLocalTime() {
        val winter = Instant.parse("2026-12-17T08:05:00Z").toEpochMilli()
        assertEquals("energymk-schedule-20261217-1005.csv", ExportManager.csvFileName(winter))
        assertEquals("energymk-schedule-20261217-1005.json", ExportManager.jsonFileName(winter))
        assertEquals("energymk-calendar-20261217-1005.ics", ExportManager.icsFileName(winter))
        assertEquals("energymk-backup-20261217-1005.json", ExportManager.backupFileName(winter))
        // Summer time (EEST, UTC+3).
        val summer = Instant.parse("2026-07-01T08:05:00Z").toEpochMilli()
        assertEquals("energymk-schedule-20260701-1105.csv", ExportManager.csvFileName(summer))
        assertEquals("energymk-calendar-20260701-1105.ics", ExportManager.icsFileName(summer))
        assertEquals("energymk-backup-20260701-1105.json", ExportManager.backupFileName(summer))

        assertEquals("text/csv", ExportManager.MIME_CSV)
        assertEquals("application/json", ExportManager.MIME_JSON)
        assertEquals("text/calendar", ExportManager.MIME_ICS)
        assertEquals("application/json", ExportManager.MIME_BACKUP)
    }

    // -----------------------------------------------------------------------
    // ExportManager: CSV
    // -----------------------------------------------------------------------

    private fun csvFixtureData(): AppData {
        val d1 = slots(4 to OFF, 5 to OFF, 6 to OFF, 20 to PROBABLY)
        val d2 = allOn()
        val d3 = slots(0 to OFF, 1 to OFF)
        return appData(
            days = listOf(
                dayData(D1, Q6, "6.2", d1),
                dayData(D2, Q6, "6.2", d2),
                dayData(D3, Q6, "6.2", d3, hasSchedule = false),
            ),
        )
    }

    private fun parseCsv(body: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < body.length) {
            val c = body[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < body.length && body[i + 1] == '"') {
                            field.append('"')
                            i++
                        } else {
                            inQuotes = false
                        }
                    } else {
                        field.append(c)
                    }
                }
                c == '"' -> inQuotes = true
                c == ',' -> {
                    row.add(field.toString())
                    field.setLength(0)
                }
                c == '\r' && i + 1 < body.length && body[i + 1] == '\n' -> {
                    row.add(field.toString())
                    field.setLength(0)
                    rows.add(row)
                    row = ArrayList()
                    i++
                }
                c == '\n' -> {
                    row.add(field.toString())
                    field.setLength(0)
                    rows.add(row)
                    row = ArrayList()
                }
                else -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row.add(field.toString())
            rows.add(row)
        }
        return rows
    }

    @Test
    fun exportManager_csv_hasBomHeaderScheduleAndStatisticsRows() {
        val data = csvFixtureData()
        val queueName = "6.2, тест"
        val profileName = "Дім \"А\""
        val analytics = analyzeWeek(data.days, Q6, data.timeSeries)
        val csv = ExportManager.buildScheduleCsv(data, Q6, queueName, profileName, analytics)

        assertTrue(csv.startsWith("\uFEFF"))
        // CRLF terminated, no bare LF.
        assertTrue(csv.endsWith("\r\n"))
        assertFalse(csv.replace("\r\n", "").contains("\n"))
        assertFalse(csv.replace("\r\n", "").contains("\r"))

        val rows = parseCsv(csv.removePrefix("\uFEFF"))
        assertEquals(
            listOf(
                "record_type", "date", "weekday", "slot", "start", "end", "status", "category",
                "queue_id", "queue_name", "profile", "metric", "value",
            ),
            rows.first(),
        )
        assertTrue(rows.all { it.size == 13 })

        // Escaping: comma and quotes force RFC 4180 quoting in the raw text.
        assertTrue(csv.contains("\"6.2, тест\""))
        assertTrue(csv.contains("\"Дім \"\"А\"\"\""))

        // Published days only: 2 * 48 SCHEDULE rows.
        val schedule = rows.filter { it[0] == "SCHEDULE" }
        assertEquals(96, schedule.size)
        assertTrue(schedule.none { it[1] == D3 })

        val slot4 = schedule.single { it[1] == D1 && it[3] == "4" }
        assertEquals(
            listOf("SCHEDULE", D1, "4", "4", "02:00", "02:30", "OFF", "OFF", "6", queueName, profileName, "", ""),
            slot4,
        )
        val slot20 = schedule.single { it[1] == D1 && it[3] == "20" }
        assertEquals("PROBABLY_OFF", slot20[6])
        assertEquals("PROBABLY", slot20[7])
        assertEquals("10:00", slot20[4])
        assertEquals("10:30", slot20[5])
        val firstSlotD2 = schedule.single { it[1] == D2 && it[3] == "0" }
        assertEquals("5", firstSlotD2[2]) // Friday
        assertEquals("ON", firstSlotD2[6])
        assertEquals("ON", firstSlotD2[7])

        // STATISTICS: 6 overall + 4 per day * 2 days.
        val stats = rows.filter { it[0] == "STATISTICS" }
        assertEquals(14, stats.size)
        assertTrue(stats.all { it[9] == queueName && it[10] == profileName && it[8] == "6" })

        fun overall(metric: String): String = stats.single { it[1].isEmpty() && it[11] == metric }[12]
        assertEquals("2760", overall("guaranteed_light_minutes"))
        assertEquals("90", overall("outage_minutes"))
        assertEquals("30", overall("uncertainty_minutes"))
        assertEquals("2250", overall("longest_continuous_light_minutes")) // merged across D1 21:00..D2 24:00
        assertEquals("2", overall("published_days"))
        assertEquals("1", overall("total_outage_windows"))
        assertEquals(analytics.onMinutes.toString(), overall("guaranteed_light_minutes"))
        assertEquals((analytics.longestOn?.minutes ?: 0).toString(), overall("longest_continuous_light_minutes"))

        fun dayStat(date: String, metric: String): String = stats.single { it[1] == date && it[11] == metric }[12]
        assertEquals("1320", dayStat(D1, "day_on_minutes"))
        assertEquals("90", dayStat(D1, "day_off_minutes"))
        assertEquals("30", dayStat(D1, "day_probably_minutes"))
        assertEquals("1", dayStat(D1, "day_outage_windows"))
        assertEquals("1440", dayStat(D2, "day_on_minutes"))
        assertEquals("0", dayStat(D2, "day_off_minutes"))
        assertEquals("0", dayStat(D2, "day_probably_minutes"))
        assertEquals("0", dayStat(D2, "day_outage_windows"))
        assertTrue(stats.none { it[1] == D3 })

        // Without analytics the STATISTICS block is skipped entirely.
        val noStats = ExportManager.buildScheduleCsv(data, Q6, "6.2", "Дім", analytics = null)
        val noStatsRows = parseCsv(noStats.removePrefix("\uFEFF"))
        assertTrue(noStatsRows.none { it[0] == "STATISTICS" })
        assertEquals(97, noStatsRows.size) // header + 96 schedule rows
    }

    @Test
    fun exportManager_csvEscape_handlesSpecialCharacters() {
        assertEquals("plain", ExportManager.csvEscape("plain"))
        assertEquals("\"a,b\"", ExportManager.csvEscape("a,b"))
        assertEquals("\"a\"\"b\"", ExportManager.csvEscape("a\"b"))
        assertEquals("\"line1\nline2\"", ExportManager.csvEscape("line1\nline2"))
        assertEquals("\"line1\r\nline2\"", ExportManager.csvEscape("line1\r\nline2"))
        assertEquals("\" pad \"", ExportManager.csvEscape(" pad "))
        assertEquals("", ExportManager.csvEscape(""))
    }

    // -----------------------------------------------------------------------
    // ExportManager: JSON
    // -----------------------------------------------------------------------

    @Test
    fun exportManager_jsonExport_hasStableContractAndParses() {
        val data = csvFixtureData().copy(warnings = listOf("warn 1"))
        val prefs = UserPrefs(
            profiles = listOf(
                AddressProfile(
                    id = "home",
                    name = "Дім",
                    addressLabel = "вул. Соборна, 1",
                    queueName = "6.2",
                    queueId = Q6,
                    colorIndex = 1,
                ),
                AddressProfile(id = "office", name = "Офіс", queueName = "3.1", queueId = Q7, colorIndex = 3),
            ),
            activeProfileId = "office",
            compareQueues = listOf("6.2", "3.1", "6.1"),
            language = "ru",
        )
        val analytics = analyzeWeek(data.days, Q6, data.timeSeries)
        val history = listOf(
            version(1, Q6, "6.2", D1, slots(4 to OFF), capturedAtMs = 1000L),
            version(2, Q6, "6.2", D1, slots(4 to OFF, 5 to OFF), capturedAtMs = 2000L),
        )
        val exportedAt = 1_760_000_000_000L
        val json = ExportManager.buildJsonExport("1.1.0", exportedAt, prefs, data, Q6, "6.2", "Дім", analytics, history)
        assertTrue(json.contains("\n"))

        val root = Json.parseToJsonElement(json).jsonObject
        assertEquals(1, root["schema_version"]!!.jsonPrimitive.int)
        assertEquals("1.1.0", root["app_version"]!!.jsonPrimitive.content)
        assertEquals(exportedAt, root["exported_at_ms"]!!.jsonPrimitive.long)
        assertEquals("off.energy.mk.ua", root["source"]!!.jsonPrimitive.content)
        assertEquals("2026-12-17T08:00:00Z", root["fetched_at"]!!.jsonPrimitive.content)
        assertEquals("rev-1", root["revision_at"]!!.jsonPrimitive.content)
        assertEquals("direct", root["transport"]!!.jsonPrimitive.content)
        assertEquals("office", root["active_profile_id"]!!.jsonPrimitive.content)
        assertEquals(2, root["profiles"]!!.jsonArray.size)
        assertEquals("office", root["profiles"]!!.jsonArray[1].jsonObject["id"]!!.jsonPrimitive.content)

        val selected = root["selected_queue"]!!.jsonObject
        assertEquals(Q6, selected["id"]!!.jsonPrimitive.long)
        assertEquals("6.2", selected["name"]!!.jsonPrimitive.content)
        assertEquals("Дім", selected["profile_name"]!!.jsonPrimitive.content)

        assertEquals(
            listOf("6.2", "3.1", "6.1"),
            root["compare_queues"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(0, root["time_series"]!!.jsonArray.size) // empty but present
        assertEquals(3, root["days"]!!.jsonArray.size)
        assertFalse(root["days"]!!.jsonArray[2].jsonObject["has_schedule"]!!.jsonPrimitive.content.toBoolean())

        val stats = root["statistics"]!!.jsonObject
        assertEquals(Q6, stats["queue_id"]!!.jsonPrimitive.long)
        assertEquals("6.2", stats["queue_name"]!!.jsonPrimitive.content)
        assertEquals(2, stats["total_days"]!!.jsonPrimitive.int)
        assertEquals(2760, stats["on_minutes"]!!.jsonPrimitive.int)
        assertEquals(90, stats["off_minutes"]!!.jsonPrimitive.int)
        assertEquals(30, stats["probably_minutes"]!!.jsonPrimitive.int)
        assertEquals(2250, stats["longest_on_minutes"]!!.jsonPrimitive.int)
        assertEquals(2250, stats["longest_on"]!!.jsonObject["minutes"]!!.jsonPrimitive.int)
        assertEquals("2026-12-18", stats["best_day"]!!.jsonPrimitive.content)
        assertEquals(1, stats["total_outage_windows"]!!.jsonPrimitive.int)
        assertEquals(2, stats["days"]!!.jsonArray.size)

        val historyArray = root["history"]!!.jsonArray
        assertEquals(2, historyArray.size)
        val lastHistory = historyArray[1].jsonObject
        assertEquals(2L, lastHistory["id"]!!.jsonPrimitive.long)
        assertEquals(Q6, lastHistory["queue_id"]!!.jsonPrimitive.long)
        assertEquals("6.2", lastHistory["queue_name"]!!.jsonPrimitive.content)
        assertEquals(D1, lastHistory["date"]!!.jsonPrimitive.content)
        assertEquals(2000L, lastHistory["captured_at_ms"]!!.jsonPrimitive.long)
        assertEquals(48, lastHistory["statuses"]!!.jsonArray.size)

        assertEquals(listOf("warn 1"), root["warnings"]!!.jsonArray.map { it.jsonPrimitive.content })

        // Re-parses with the generated @Serializable DTO and with AppJson.
        val decoded = testJson.decodeFromString(ScheduleExport.serializer(), json)
        assertEquals(2, decoded.statistics!!.totalDays)
        assertEquals("Дім", decoded.selectedQueue.profileName)
        assertEquals(2, decoded.history.size)
        assertEquals("office", decoded.activeProfileId)
        assertEquals(decoded, AppJson.decodeFromString(ScheduleExport.serializer(), json))

        // Without analytics the statistics object is omitted.
        val withoutStats = ExportManager.buildJsonExport("1.1.0", exportedAt, prefs, data, Q6, "6.2", "Дім", null, emptyList())
        val rootNoStats = Json.parseToJsonElement(withoutStats).jsonObject
        assertFalse(rootNoStats.containsKey("statistics"))
        assertEquals(0, rootNoStats["history"]!!.jsonArray.size)
    }

    // -----------------------------------------------------------------------
    // IcsBuilder & CalendarEventBuilder
    // -----------------------------------------------------------------------

    private val generatedAt: Long = Instant.parse("2026-12-17T07:00:00Z").toEpochMilli()
    private val changeCapturedAt: Long = Instant.parse("2026-12-17T06:30:00Z").toEpochMilli() // 08:30 Kyiv

    private fun icsData(): AppData {
        val statuses = slots(
            4 to OFF, 5 to OFF, 6 to OFF, // 02:00–03:30
            8 to OFF, // 04:00–04:30
            10 to SURE_OFF, 11 to SURE_OFF, // 05:00–06:00
            20 to PROBABLY, // ignored for outage events
        )
        return appData(
            days = listOf(
                dayData(D1, Q6, "6.2", statuses),
                dayData(D2, Q6, "6.2", slots(0 to OFF, 1 to OFF), hasSchedule = false),
            ),
        )
    }

    private fun icsHistory(): Map<Long, List<ScheduleVersion>> {
        val v1 = slots(4 to OFF, 5 to OFF, 6 to OFF, 10 to SURE_OFF, 11 to SURE_OFF)
        val v2 = slots(4 to OFF, 5 to OFF, 6 to OFF, 8 to OFF, 10 to SURE_OFF, 11 to SURE_OFF)
        return mapOf(
            Q6 to listOf(
                version(1, Q6, "6.2", D1, v1, capturedAtMs = Instant.parse("2026-12-16T10:00:00Z").toEpochMilli()),
                version(2, Q6, "6.2", D1, v2, capturedAtMs = changeCapturedAt),
            ),
        )
    }

    private fun unfoldIcs(ics: String): List<String> {
        assertTrue("ICS must end with CRLF", ics.endsWith("\r\n"))
        val physical = ics.removeSuffix("\r\n").split("\r\n")
        for (line in physical) {
            assertFalse("Bare LF in: $line", line.contains('\n'))
            assertFalse("Bare CR in: $line", line.contains('\r'))
            val bytes = line.toByteArray(Charsets.UTF_8)
            assertTrue("Physical line exceeds 75 octets (${bytes.size}): $line", bytes.size <= 75)
        }
        val logical = ArrayList<String>()
        for (line in physical) {
            if (line.startsWith(" ")) {
                assertTrue("Continuation without previous line", logical.isNotEmpty())
                logical[logical.size - 1] = logical.last() + line.substring(1)
            } else {
                logical += line
            }
        }
        return logical
    }

    private fun veventBlocks(logical: List<String>): List<List<String>> {
        val blocks = ArrayList<List<String>>()
        var current: ArrayList<String>? = null
        for (line in logical) {
            when (line) {
                "BEGIN:VEVENT" -> current = ArrayList()
                "END:VEVENT" -> {
                    current?.let { blocks += it }
                    current = null
                }
                else -> current?.add(line)
            }
        }
        return blocks
    }

    private fun blockByUid(blocks: List<List<String>>, uid: String): List<String> {
        val block = blocks.firstOrNull { it.contains("UID:$uid") }
        assertNotNull("Missing event with UID $uid", block)
        return block!!
    }

    @Test
    fun icsBuilder_buildsCalendarWithOutageRestoreAndChangeEvents() {
        val input = IcsBuildInput(
            appVersion = "1.1.0",
            generatedAtMs = generatedAt,
            strings = strings(),
            profiles = listOf(profile("home", "Дім", Q6, "6.2")),
            data = icsData(),
            historyByQueue = icsHistory(),
        )
        val ics = IcsBuilder.build(input)
        assertTrue("Expected folded lines in the ICS output", ics.split("\r\n").any { it.startsWith(" ") })
        val logical = unfoldIcs(ics)

        assertEquals("BEGIN:VCALENDAR", logical.first())
        assertEquals("END:VCALENDAR", logical.last())
        assertEquals(1, logical.count { it == "BEGIN:VCALENDAR" })
        assertEquals(1, logical.count { it == "END:VCALENDAR" })
        assertTrue(logical.contains("VERSION:2.0"))
        assertTrue(logical.contains("PRODID:-//Energy MK//Outage Calendar 1.1.0//EN"))
        assertTrue(logical.contains("CALSCALE:GREGORIAN"))
        assertTrue(logical.contains("METHOD:PUBLISH"))
        assertTrue(logical.contains("X-WR-CALNAME:Energy MK — Графік відключень"))
        assertTrue(logical.contains("X-WR-TIMEZONE:Europe/Kyiv"))
        assertTrue(logical.contains("BEGIN:VTIMEZONE"))
        assertTrue(logical.contains("TZID:Europe/Kyiv"))
        assertTrue(logical.contains("TZOFFSETFROM:+0200"))
        assertTrue(logical.contains("TZOFFSETTO:+0300"))
        assertTrue(logical.contains("TZOFFSETFROM:+0300"))
        assertTrue(logical.contains("TZOFFSETTO:+0200"))
        assertTrue(logical.contains("RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU"))
        assertTrue(logical.contains("RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU"))
        assertTrue(logical.contains("BEGIN:DAYLIGHT"))
        assertTrue(logical.contains("BEGIN:STANDARD"))

        val blocks = veventBlocks(logical)
        assertEquals(7, blocks.size)
        // Sorted by start local time: 02:00, 03:30, 04:00, 04:30, 05:00, 06:00, 08:30 (06:30Z).
        assertEquals(
            listOf(
                "DTSTART;TZID=Europe/Kyiv:20261217T020000",
                "DTSTART;TZID=Europe/Kyiv:20261217T033000",
                "DTSTART;TZID=Europe/Kyiv:20261217T040000",
                "DTSTART;TZID=Europe/Kyiv:20261217T043000",
                "DTSTART;TZID=Europe/Kyiv:20261217T050000",
                "DTSTART;TZID=Europe/Kyiv:20261217T060000",
                "DTSTART:20261217T063000Z",
            ),
            blocks.map { b -> b.first { it.startsWith("DTSTART") } },
        )
        // Unpublished day generates nothing.
        assertFalse(logical.any { it.contains(D2) })

        // 1) Outage 02:00–03:30 (slots 4..6).
        val outage = blockByUid(blocks, "energymk-outage-home-2026-12-17-4-7@energymk.local")
        assertTrue(outage.contains("DTSTAMP:20261217T070000Z"))
        assertTrue(outage.contains("LAST-MODIFIED:20261217T063000Z"))
        assertTrue(outage.contains("SEQUENCE:1"))
        assertTrue(outage.contains("DTSTART;TZID=Europe/Kyiv:20261217T020000"))
        assertTrue(outage.contains("DTEND;TZID=Europe/Kyiv:20261217T033000"))
        assertTrue(outage.contains("SUMMARY:Відключення: Дім (6.2)"))
        assertTrue(outage.contains("TRANSP:OPAQUE"))
        assertTrue(outage.contains("CATEGORIES:ENERGYMK,OFF"))
        assertTrue(outage.contains("X-ENERGYMK-STATUS:OFF"))
        assertTrue(outage.contains("STATUS:CONFIRMED"))
        assertTrue(
            outage.contains(
                "DESCRIPTION:Планове відключення: 02:00–03:30\\nЧерга: 6.2\\nПрофіль: Дім\\nДжерело: off.energy.mk.ua\\nСтатус: Прогнозоване відключення",
            ),
        )

        // 2) Restore 03:30–03:45 at the end of the first window.
        val restore = blockByUid(blocks, "energymk-restore-home-2026-12-17-7@energymk.local")
        assertTrue(restore.contains("DTSTART;TZID=Europe/Kyiv:20261217T033000"))
        assertTrue(restore.contains("DTEND;TZID=Europe/Kyiv:20261217T034500"))
        assertTrue(restore.contains("SUMMARY:Планове відновлення: Дім (6.2)"))
        assertTrue(restore.contains("TRANSP:TRANSPARENT"))
        assertTrue(
            restore.contains(
                "DESCRIPTION:Планове відновлення: 02:00–03:30\\nЧерга: 6.2\\nПрофіль: Дім\\nДжерело: off.energy.mk.ua\\nСтатус: Прогнозоване відключення",
            ),
        )

        // 3) Outage 04:00–04:30 (slot 8) and 4) its restore.
        val addedOutage = blockByUid(blocks, "energymk-outage-home-2026-12-17-8-9@energymk.local")
        assertTrue(addedOutage.contains("DTSTART;TZID=Europe/Kyiv:20261217T040000"))
        assertTrue(addedOutage.contains("DTEND;TZID=Europe/Kyiv:20261217T043000"))
        val addedRestore = blockByUid(blocks, "energymk-restore-home-2026-12-17-9@energymk.local")
        assertTrue(addedRestore.contains("DTSTART;TZID=Europe/Kyiv:20261217T043000"))
        assertTrue(addedRestore.contains("DTEND;TZID=Europe/Kyiv:20261217T044500"))

        // 5) SURE_OFF window 05:00–06:00 (slots 10..11) and 6) its restore at 06:00.
        val sureOff = blockByUid(blocks, "energymk-outage-home-2026-12-17-10-12@energymk.local")
        assertTrue(sureOff.contains("DTSTART;TZID=Europe/Kyiv:20261217T050000"))
        assertTrue(sureOff.contains("DTEND;TZID=Europe/Kyiv:20261217T060000"))
        assertTrue(sureOff.contains("CATEGORIES:ENERGYMK,SURE_OFF"))
        assertTrue(sureOff.contains("X-ENERGYMK-STATUS:SURE_OFF"))
        val sureOffRestore = blockByUid(blocks, "energymk-restore-home-2026-12-17-12@energymk.local")
        assertTrue(sureOffRestore.contains("DTSTART;TZID=Europe/Kyiv:20261217T060000"))
        assertTrue(sureOffRestore.contains("DTEND;TZID=Europe/Kyiv:20261217T061500"))

        // 7) Change event at the UTC capture time of version 2 (08:30–08:45 Kyiv).
        val change = blockByUid(blocks, "energymk-change-home-6-2026-12-17-2@energymk.local")
        assertTrue(change.contains("DTSTART:20261217T063000Z"))
        assertTrue(change.contains("DTEND:20261217T064500Z"))
        assertTrue(change.contains("SEQUENCE:1"))
        assertTrue(change.contains("LAST-MODIFIED:20261217T063000Z"))
        assertTrue(change.contains("SUMMARY:Зміна графіка: Дім (6.2)"))
        assertTrue(change.contains("TRANSP:TRANSPARENT"))
        assertTrue(
            change.contains(
                "DESCRIPTION:Графік на 2026-12-17 змінено\\nДодано відключення: 04:00–04:30",
            ),
        )
    }

    @Test
    fun icsBuilder_foldsLongLinesAt75OctetsWithoutSplittingUtf8() {
        val long = "SUMMARY:" + "Відключення електроенергії ".repeat(12) + "🎉" + "кінець"
        val folded = IcsBuilder.foldIcsLine(long)
        val segments = folded.split("\r\n")
        assertTrue(segments.size > 1)
        segments.forEachIndexed { index, segment ->
            val bytes = segment.toByteArray(Charsets.UTF_8)
            assertTrue("Segment too long: ${bytes.size} octets", bytes.size <= 75)
            // Valid UTF-8 round-trip: no multi-byte character was cut.
            assertArrayEquals(bytes, String(bytes, Charsets.UTF_8).toByteArray(Charsets.UTF_8))
            if (index > 0) assertTrue("Continuation must start with a space", segment.startsWith(" "))
            assertFalse(segment.contains('\uFFFD'))
        }
        val unfolded = segments.first() + segments.drop(1).joinToString("") { it.substring(1) }
        assertEquals(long, unfolded)
        assertEquals("SUMMARY:ok", IcsBuilder.foldIcsLine("SUMMARY:ok"))
        assertTrue(long.toByteArray(Charsets.UTF_8).size > 200) // folding at 200 is needed
        assertEquals(long, IcsBuilder.foldIcsLine(long, limit = 700)) // fits -> unchanged
    }

    @Test
    fun icsBuilder_escapeIcsText_escapesBackslashNewlinesSemicolonComma() {
        assertEquals(
            "a\\,b\\;c\\\\d\\ne\\nf\\ng",
            IcsBuilder.escapeIcsText("a,b;c\\d\r\ne\nf\rg"),
        )
        assertEquals("plain text — без змін", IcsBuilder.escapeIcsText("plain text — без змін"))
    }

    @Test
    fun icsBuilder_escapesTextSpecialCharactersInSummaryAndDescription() {
        val trickyName = "Дім, «тест»; 1\\2"
        val statuses = slots(4 to OFF, 5 to OFF)
        val data = appData(days = listOf(dayData(D1, Q6, "6.2", statuses)))
        val ics = IcsBuilder.build(
            IcsBuildInput("1.1.0", generatedAt, strings(), listOf(profile("home", trickyName, Q6, "6.2")), data),
        )
        val logical = unfoldIcs(ics)
        assertTrue(logical.contains("SUMMARY:Відключення: Дім\\, «тест»\\; 1\\\\2 (6.2)"))
        val desc = logical.first { it.startsWith("DESCRIPTION:") }
        assertTrue(
            desc.contains("02:00–03:00\\nЧерга: 6.2\\nПрофіль: Дім\\, «тест»\\; 1\\\\2\\nДжерело: off.energy.mk.ua"),
        )
    }

    @Test
    fun icsBuilder_uidsAreStableAndSequenceTracksHistory() {
        val profiles = listOf(profile("home", "Дім", Q6, "6.2"))
        val data = icsData()
        val first = IcsBuilder.build(IcsBuildInput("1.1.0", generatedAt, strings(), profiles, data))
        val second = IcsBuilder.build(IcsBuildInput("1.1.0", generatedAt + 3_600_000L, strings(), profiles, data))

        val uidsFirst = veventBlocks(unfoldIcs(first)).map { block -> block.first { it.startsWith("UID:") } }
        val uidsSecond = veventBlocks(unfoldIcs(second)).map { block -> block.first { it.startsWith("UID:") } }
        assertEquals(uidsFirst, uidsSecond)
        assertTrue(uidsFirst.isNotEmpty())
        assertTrue(uidsFirst.all { it.startsWith("UID:energymk-") && it.endsWith("@energymk.local") })

        val logicalFirst = unfoldIcs(first)
        assertEquals("DTSTAMP:20261217T070000Z", logicalFirst.first { it.startsWith("DTSTAMP:") })
        assertEquals(
            "DTSTAMP:20261217T080000Z",
            unfoldIcs(second).first { it.startsWith("DTSTAMP:") },
        )

        // Without history: SEQUENCE 0 and LAST-MODIFIED == generatedAt.
        val firstBlocks = veventBlocks(logicalFirst)
        val outageNoHistory = blockByUid(firstBlocks, "energymk-outage-home-2026-12-17-4-7@energymk.local")
        assertTrue(outageNoHistory.contains("SEQUENCE:0"))
        assertTrue(outageNoHistory.contains("LAST-MODIFIED:20261217T070000Z"))
        assertTrue(firstBlocks.none { b -> b.any { it.startsWith("UID:energymk-change-") } })

        // Three versions (two changes) -> SEQUENCE 2, latest capture as LAST-MODIFIED,
        // and two change events even though the input list is unordered.
        val v1 = version(1, Q6, "6.2", D1, slots(4 to OFF, 5 to OFF, 6 to OFF), capturedAtMs = 1_000L)
        val v2 = version(2, Q6, "6.2", D1, slots(4 to OFF, 5 to OFF, 6 to OFF, 8 to OFF), capturedAtMs = 2_000L)
        val v3 = version(
            3, Q6, "6.2", D1,
            slots(4 to OFF, 5 to OFF, 6 to OFF, 8 to OFF, 10 to SURE_OFF, 11 to SURE_OFF),
            capturedAtMs = Instant.parse("2026-12-17T06:45:00Z").toEpochMilli(),
        )
        val withHistory = IcsBuilder.build(
            IcsBuildInput("1.1.0", generatedAt, strings(), profiles, icsData(), mapOf(Q6 to listOf(v3, v1, v2))),
        )
        val historyBlocks = veventBlocks(unfoldIcs(withHistory))
        val outageWithHistory = blockByUid(historyBlocks, "energymk-outage-home-2026-12-17-4-7@energymk.local")
        assertTrue(outageWithHistory.contains("SEQUENCE:2"))
        assertTrue(outageWithHistory.contains("LAST-MODIFIED:20261217T064500Z"))
        assertEquals(
            2,
            historyBlocks.count { b -> b.any { it.startsWith("UID:energymk-change-home-6-2026-12-17-") } },
        )
    }

    @Test
    fun calendarEventBuilder_fallsBackToQueueNameAndUsesDefaultProfileName() {
        val data = AppData(
            queues = listOf(QueueInfo(id = Q7, name = "3.1", typeId = 1, type = "sub", enabled = true)),
            days = listOf(dayData(D1, Q7, "3.1", slots(0 to OFF, 1 to OFF))),
        )
        val profile = AddressProfile(id = "p", name = "   ", queueName = "3.1", queueId = 0L)
        val events = CalendarEventBuilder.build(generatedAt, strings(), listOf(profile), data)
        assertEquals(2, events.size)

        val outage = events.first { it.kind == KIND_OUTAGE }
        assertEquals("outage|p|2026-12-17|0|2", outage.key)
        assertEquals("energymk-outage-p-2026-12-17-0-2@energymk.local", outage.uid)
        assertEquals("Відключення: Мій дім (3.1)", outage.title)
        assertEquals(
            "Планове відключення: 00:00–01:00\nЧерга: 3.1\nПрофіль: Мій дім\nДжерело: off.energy.mk.ua\nСтатус: Прогнозоване відключення",
            outage.description,
        )
        assertEquals(Q7, outage.queueId)
        assertEquals("3.1", outage.queueName)
        assertEquals("Мій дім", outage.profileName)
        assertEquals("p", outage.profileId)
        assertEquals(LocalDateTime.of(2026, 12, 17, 0, 0), outage.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 17, 1, 0), outage.endLocalDateTime)
        assertEquals(AVAILABILITY_BUSY, outage.availability)
        assertEquals(0, outage.sequence)
        assertEquals(generatedAt, outage.lastModifiedMs)

        val restore = events.first { it.kind == KIND_RESTORE }
        assertEquals("restore|p|2026-12-17|2", restore.key)
        assertEquals("energymk-restore-p-2026-12-17-2@energymk.local", restore.uid)
        assertEquals("Планове відновлення: Мій дім (3.1)", restore.title)
        assertEquals(
            "Планове відновлення: 00:00–01:00\nЧерга: 3.1\nПрофіль: Мій дім\nДжерело: off.energy.mk.ua\nСтатус: Прогнозоване відключення",
            restore.description,
        )
        assertEquals(LocalDateTime.of(2026, 12, 17, 1, 0), restore.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 17, 1, 15), restore.endLocalDateTime)
        assertEquals(AVAILABILITY_FREE, restore.availability)
        assertEquals(0, restore.sequence)
    }

    @Test
    fun calendarEventBuilder_deduplicatesProfilesResolvingToSameQueue_keepingFirst() {
        val data = appData(
            days = listOf(
                DayData(
                    date = D1,
                    dateLabel = D1,
                    hasSchedule = true,
                    queues = listOf(
                        DayQueue(queueId = Q6, queueName = "6.2", statuses = slots(4 to OFF)),
                        DayQueue(queueId = Q7, queueName = "3.1", statuses = slots(10 to OFF)),
                    ),
                ),
            ),
        )
        val active = AddressProfile(id = "active", name = "Дім", queueName = "6.2", queueId = Q6)
        val duplicateQueue = AddressProfile(id = "other", name = "Інша", queueName = "6.2", queueId = Q6)
        val third = AddressProfile(id = "third", name = "Офіс", queueName = "3.1", queueId = Q7)
        val events = CalendarEventBuilder.build(
            generatedAt, strings(), listOf(active, duplicateQueue, third), data,
        )
        assertEquals(4, events.size)
        assertTrue(events.none { it.profileId == "other" })
        val q6Outage = events.first { it.kind == KIND_OUTAGE && it.queueId == Q6 }
        assertEquals("active", q6Outage.profileId)
        assertEquals("Дім", q6Outage.profileName)
        val q7Outage = events.first { it.kind == KIND_OUTAGE && it.queueId == Q7 }
        assertEquals("third", q7Outage.profileId)
        assertEquals("Офіс", q7Outage.profileName)
        assertEquals("3.1", q7Outage.queueName)
    }

    @Test
    fun calendarEventBuilder_ignoresProbablyOffAndWrapsMidnightForLateRuns() {
        val statuses = slots(0 to PROBABLY, 20 to PROBABLY, 46 to OFF, 47 to SURE_OFF)
        val data = appData(days = listOf(dayData(D1, Q6, "6.2", statuses)))
        val events = CalendarEventBuilder.build(
            generatedAt, strings(), listOf(profile("home", "Дім", Q6, "6.2")), data,
        )
        assertEquals(2, events.size)

        val outage = events.first { it.kind == KIND_OUTAGE }
        assertEquals("outage|home|2026-12-17|46|48", outage.key)
        assertEquals(LocalDateTime.of(2026, 12, 17, 23, 0), outage.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 18, 0, 0), outage.endLocalDateTime)
        assertEquals(
            "Планове відключення: 23:00–24:00\nЧерга: 6.2\nПрофіль: Дім\nДжерело: off.energy.mk.ua\nСтатус: Прогнозоване відключення / Додаткове відключення",
            outage.description,
        )

        val restore = events.first { it.kind == KIND_RESTORE }
        assertEquals("restore|home|2026-12-17|48", restore.key)
        assertEquals(LocalDateTime.of(2026, 12, 18, 0, 0), restore.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 18, 0, 15), restore.endLocalDateTime)

        // A day with only PROBABLY_OFF slots and ON slots produces no events.
        val probablyOnly = appData(
            days = listOf(dayData(D1, Q6, "6.2", slots(0 to PROBABLY, 20 to PROBABLY, 21 to PROBABLY))),
        )
        assertTrue(
            CalendarEventBuilder.build(
                generatedAt, strings(), listOf(profile("home", "Дім", Q6, "6.2")), probablyOnly,
            ).isEmpty(),
        )
    }

    @Test
    fun calendarEventBuilder_createsChangeEventsFromHistoryOnlyForResolvedQueues() {
        val prof = profile("home", "Дім", Q6, "6.2")
        val data = appData(days = emptyList())
        val before = slots(4 to OFF, 5 to OFF)
        val after = slots(4 to OFF, 5 to OFF, 6 to OFF, 7 to OFF)
        val v1 = version(10, Q6, "6.2", D1, before, capturedAtMs = Instant.parse("2026-12-16T10:00:00Z").toEpochMilli())
        val v2 = version(11, Q6, "6.2", D1, after, capturedAtMs = changeCapturedAt)
        val v3 = version(12, Q6, "6.2", D1, after, capturedAtMs = Instant.parse("2026-12-17T07:00:00Z").toEpochMilli())
        val events = CalendarEventBuilder.build(
            nowMs = generatedAt,
            strings = strings(),
            profiles = listOf(prof),
            data = data,
            historyByQueue = mapOf(
                Q6 to listOf(v3, v2, v1),
                99L to listOf(v1.copy(id = 20, queueId = 99), v2.copy(id = 21, queueId = 99)),
            ),
        )
        assertEquals(1, events.size)
        val change = events.single()
        assertEquals("change|home|6|2026-12-17|11", change.key)
        assertEquals("energymk-change-home-6-2026-12-17-11@energymk.local", change.uid)
        assertEquals(KIND_CHANGE, change.kind)
        assertEquals(AVAILABILITY_FREE, change.availability)
        assertEquals("Зміна графіка: Дім (6.2)", change.title)
        assertEquals(LocalDateTime.of(2026, 12, 17, 8, 30), change.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 17, 8, 45), change.endLocalDateTime)
        assertEquals(1, change.sequence)
        assertEquals(v2.capturedAtMs, change.lastModifiedMs)
        assertEquals(
            "Графік на 2026-12-17 змінено\nДодано відключення: 03:00–04:00",
            change.description,
        )

        // Unchanged consecutive versions produce no change event.
        val unchanged = CalendarEventBuilder.build(
            generatedAt, strings(), listOf(prof), data,
            historyByQueue = mapOf(Q6 to listOf(v1, v2.copy(statuses = before))),
        )
        assertTrue(unchanged.isEmpty())
    }

    // -----------------------------------------------------------------------
    // Diff summary formatting
    // -----------------------------------------------------------------------

    @Test
    fun diffSummary_groupsRangesAndFormatsAllCategories() {
        val before = slots(1 to OFF, 2 to PROBABLY, 3 to PROBABLY, 4 to OFF, 5 to OFF)
        val after = slots(
            3 to OFF, 4 to PROBABLY, 5 to SURE_OFF, 6 to PROBABLY,
            8 to OFF, 9 to OFF, 11 to OFF,
        )
        val beforeVersion = version(1, Q6, "6.2", D1, before)
        val afterVersion = version(2, Q6, "6.2", D1, after)
        val diff = diffVersions(beforeVersion, afterVersion)

        val expectedLines = listOf(
            "Додано відключення: 04:00–05:00, 05:30–06:00",
            "Скасовано відключення: 00:30–01:00",
            "Додано невизначеність: 03:00–03:30",
            "Прибрано невизначеність: 01:00–01:30",
            "Невизначеність → відключення: 01:30–02:00",
            "Відключення → невизначеність: 02:00–02:30",
            "Уточнено статус: 02:30–03:00 — Прогнозоване відключення → Додаткове відключення",
        )
        assertEquals(expectedLines, buildDiffSummary(diff, strings()))

        // Default maxLines = 5: header + first 5 lines + "more" line.
        assertEquals(
            "Графік на 2026-12-17 змінено\n" +
                "Додано відключення: 04:00–05:00, 05:30–06:00\n" +
                "Скасовано відключення: 00:30–01:00\n" +
                "Додано невизначеність: 03:00–03:30\n" +
                "Прибрано невизначеність: 01:00–01:30\n" +
                "Невизначеність → відключення: 01:30–02:00\n" +
                "Ще змін: 2",
            formatDiffDescription(diff, strings()),
        )

        val full = formatDiffDescription(diff, strings(), maxLines = 10)
        assertEquals(8, full.split("\n").size) // header + 7 category lines
        assertTrue(full.contains("Уточнено статус: 02:30–03:00 — Прогнозоване відключення → Додаткове відключення"))

        val zeroLines = formatDiffDescription(diff, strings(), maxLines = 0)
        assertEquals("Графік на 2026-12-17 змінено\nЩе змін: 7", zeroLines)

        // No changes -> header only, empty summary.
        val unchanged = diffVersions(beforeVersion, beforeVersion.copy(id = 3))
        assertTrue(buildDiffSummary(unchanged, strings()).isEmpty())
        assertEquals("Графік на 2026-12-17 змінено", formatDiffDescription(unchanged, strings()))
    }

    // -----------------------------------------------------------------------
    // Change markers & calendar sync pure helpers
    // -----------------------------------------------------------------------

    @Test
    fun sha256Hex_matchesKnownVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc"),
        )
    }

    @Test
    fun changeMarkers_detectOnlyChangedPublishedDaysAndIncrementSequence() {
        val oldStatuses = slots(4 to OFF, 5 to OFF, 6 to OFF, 7 to OFF)
        val newStatuses = slots(4 to OFF, 5 to OFF, 6 to OFF, 7 to OFF, 8 to OFF)
        val data = appData(
            days = listOf(
                dayData(D1, Q6, "6.2", newStatuses),
                dayData(D2, Q6, "6.2", slots(0 to OFF), hasSchedule = false),
            ),
        )
        val profiles = listOf(profile("home", "Дім", Q6, "6.2"))
        val previous = mapOf(
            calendarStatusKey(Q6, D1) to statusFingerprint(oldStatuses),
            // Unpublished days are ignored even if a stale previous entry exists.
            calendarStatusKey(Q6, D2) to statusFingerprint(allOn()),
        )
        val now = Instant.parse("2026-12-17T09:00:00Z").toEpochMilli()
        val markers = computeChangeMarkers(previous, data, data.timeSeries, strings(), profiles, now)
        assertEquals(1, markers.size)
        val marker = markers.single()

        val expectedHash = sha256Hex(statusFingerprint(newStatuses)).take(12)
        // Independent SHA-256 implementation.
        val independentHash = MessageDigest.getInstance("SHA-256")
            .digest(statusFingerprint(newStatuses).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            .take(12)
        assertEquals(independentHash, expectedHash)
        assertEquals("change|home|6|2026-12-17|$expectedHash", marker.key)
        assertEquals("home", marker.profileId)
        assertEquals("Дім", marker.profileName)
        assertEquals(Q6, marker.queueId)
        assertEquals("6.2", marker.queueName)
        assertEquals(D1, marker.date)
        assertEquals(now, marker.occurredAtMs)
        assertEquals(1, marker.sequence)
        assertEquals(
            "Графік на 2026-12-17 змінено\nДодано відключення: 04:00–04:30",
            marker.description,
        )

        // Initial sync (no previous entries) -> no markers.
        assertTrue(computeChangeMarkers(emptyMap(), data, data.timeSeries, strings(), profiles, now).isEmpty())
        // Missing previous entry for this queue/day -> no marker.
        val otherQueuePrev = mapOf(calendarStatusKey(Q7, D1) to statusFingerprint(allOn()))
        assertTrue(computeChangeMarkers(otherQueuePrev, data, data.timeSeries, strings(), profiles, now).isEmpty())
        // Unchanged statuses -> no marker.
        val unchangedPrev = mapOf(calendarStatusKey(Q6, D1) to statusFingerprint(newStatuses))
        assertTrue(computeChangeMarkers(unchangedPrev, data, data.timeSeries, strings(), profiles, now).isEmpty())
        // Stored previous list with missing trailing slots is normalized (padded with ON).
        val shortPrev = mapOf(calendarStatusKey(Q6, D1) to newStatuses.take(9).joinToString(","))
        assertTrue(computeChangeMarkers(shortPrev, data, data.timeSeries, strings(), profiles, now).isEmpty())

        // Existing marker for the same queue/day increments the sequence.
        val second = computeChangeMarkers(
            previous, data, data.timeSeries, strings(), profiles, now + 1000L, existingMarkers = markers,
        )
        assertEquals(1, second.size)
        assertEquals(2, second.single().sequence)
        assertEquals(now + 1000L, second.single().occurredAtMs)
    }

    @Test
    fun changeMarkers_mergeAppliesTtlLimitAndDedupe() {
        val now = 1_800_000_000_000L
        val day = 24L * 60 * 60 * 1000
        fun marker(id: String, occurredAtMs: Long, sequence: Int = 1) = CalendarChangeMarker(
            key = "change|home|6|2026-12-17|$id",
            profileId = "home",
            profileName = "Дім",
            queueId = Q6,
            queueName = "6.2",
            date = D1,
            occurredAtMs = occurredAtMs,
            description = "d-$id",
            sequence = sequence,
        )

        val old = marker("old", now - 22 * day)
        val boundary = marker("boundary", now - 21 * day)
        val recent = marker("recent", now - day)
        val addedSameKey = marker("recent", now, sequence = 2)
        val addedNew = marker("new", now - 1000L)
        val merged = mergeCalendarMarkers(listOf(old, boundary, recent), listOf(addedSameKey, addedNew), now)
        assertEquals(listOf(addedSameKey.key, addedNew.key, boundary.key), merged.map { it.key })
        assertEquals(2, merged.first().sequence)
        assertEquals(now, merged.first().occurredAtMs)

        val many = (1..70).map { marker("m$it", now - it.toLong()) }
        val bounded = mergeCalendarMarkers(emptyList(), many, now)
        assertEquals(CALENDAR_MARKER_MAX, bounded.size)
        assertTrue(bounded.none { it.key.endsWith("|m70") || it.key.endsWith("|m61") })
        assertTrue(bounded.any { it.key.endsWith("|m60") })
        assertTrue(bounded.zipWithNext().all { (a, b) -> a.occurredAtMs >= b.occurredAtMs })
    }

    @Test
    fun changeMarkers_mapToEventsAndMergeWithBuilderEvents() {
        val now = Instant.parse("2026-12-17T09:00:00Z").toEpochMilli()
        val marker = CalendarChangeMarker(
            key = "change|home|6|2026-12-17|abcdef123456",
            profileId = "home",
            profileName = "Дім",
            queueId = Q6,
            queueName = "6.2",
            date = D1,
            occurredAtMs = now,
            description = "Графік на 2026-12-17 змінено",
            sequence = 3,
        )
        val event = calendarEventsForMarkers(listOf(marker), strings()).single()
        assertEquals(marker.key, event.key)
        assertEquals("energymk-change-home-6-2026-12-17-abcdef123456@energymk.local", event.uid)
        assertEquals("Зміна графіка: Дім (6.2)", event.title)
        assertEquals(marker.description, event.description)
        // 09:00Z is 11:00 in Kyiv (UTC+2 in December).
        assertEquals(LocalDateTime.of(2026, 12, 17, 11, 0), event.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 12, 17, 11, 15), event.endLocalDateTime)
        assertEquals(AVAILABILITY_FREE, event.availability)
        assertEquals(KIND_CHANGE, event.kind)
        assertEquals(3, event.sequence)
        assertEquals(now, event.lastModifiedMs)

        val data = icsData()
        val prof = profile("home", "Дім", Q6, "6.2")
        val base = CalendarEventBuilder.build(now, strings(), listOf(prof), data, data.timeSeries)
        assertTrue(base.isNotEmpty())
        // A marker colliding with a builder key must not override the outage event.
        val collisionMarker = marker.copy(key = "outage|home|2026-12-17|4|7")
        val desired = buildDesiredCalendarEvents(
            now, strings(), listOf(prof), data, markers = listOf(marker, collisionMarker),
        )
        assertEquals(base.size + 1, desired.size)
        assertTrue(desired.any { it.key == marker.key && it.kind == KIND_CHANGE })
        val collision = desired.single { it.key == "outage|home|2026-12-17|4|7" }
        assertEquals(KIND_OUTAGE, collision.kind)
        assertEquals(AVAILABILITY_BUSY, collision.availability)
        assertEquals(desired.map { it.startLocalDateTime }.sorted(), desired.map { it.startLocalDateTime })

        val statusesMap = currentStatusesMap(data, listOf(Q6, Q6, Q7))
        assertEquals(setOf("6|2026-12-17", "7|2026-12-17"), statusesMap.keys)
        assertEquals(statusFingerprint(data.days[0].statusesFor(Q6)), statusesMap["6|2026-12-17"])
        assertFalse(statusesMap.containsKey("6|2026-12-18")) // unpublished day excluded
        assertFalse(statusesMap.containsKey("7|2026-12-18"))
    }

    @Test
    fun orderedProfiles_putsActiveFirstAndKeepsOthersDistinct() {
        val a = AddressProfile(id = "a", name = "A", queueName = "6.2", queueId = Q6)
        val b = AddressProfile(id = "b", name = "B", queueName = "3.1", queueId = Q7)
        val c = AddressProfile(id = "c", name = "C", queueName = "6.1", queueId = 8L)
        val prefs = UserPrefs(profiles = listOf(a, b, c, b), activeProfileId = "b")
        assertEquals(listOf("b", "a", "c"), orderedProfiles(prefs).map { it.id })

        val fallback = UserPrefs(profiles = listOf(a, b), activeProfileId = "unknown")
        assertEquals(listOf("a", "b"), orderedProfiles(fallback).map { it.id })
    }

    @Test
    fun normalizeStoredStatuses_padsMissingSlotsWithOn() {
        val normalized = normalizeStoredStatuses("OFF,SURE_OFF,PROBABLY_OFF")
        assertEquals(Statuses.SLOT_COUNT, normalized.size)
        assertEquals(listOf(OFF, SURE_OFF, PROBABLY), normalized.take(3))
        assertTrue(normalized.drop(3).all { it == Statuses.ON })
        assertTrue(normalizeStoredStatuses("").all { it == Statuses.ON })
        assertEquals("6|2026-12-17", calendarStatusKey(Q6, D1))
    }

    // -----------------------------------------------------------------------
    // Regression tests: EXP-01..EXP-12, CORE-01
    // -----------------------------------------------------------------------

    @Test
    fun backup_parse_sanitizesOversizedControlCharsAndFarFutureTimestamps() {
        val farFuture = BackupManager.MAX_REASONABLE_EPOCH_MS + 1L
        val raw = """
            {
              "schemaVersion": 1,
              "appVersion": "1.0\u0000\r\n${"x".repeat(60)}",
              "createdAtMs": $farFuture,
              "profiles": [{"id": "home", "name": "Home", "queueName": "6.2", "queueId": 6}],
              "compareQueues": [
                "6.2\u0007\t${"q".repeat(60)}",
                "3.1\u001F"
              ],
              "recentAddresses": [
                {
                  "label": "Addr\u0001\n${"L".repeat(200)}",
                  "queueName": "6.2\u0007\t${"q".repeat(60)}",
                  "queueId": 6,
                  "savedAt": $farFuture
                },
                {
                  "label": "boundary",
                  "queueName": "3.1",
                  "queueId": 7,
                  "savedAt": ${BackupManager.MAX_REASONABLE_EPOCH_MS}
                }
              ]
            }
        """.trimIndent()

        val parsed = BackupManager.parse(raw)!!
        assertEquals(32, parsed.appVersion.length)
        assertTrue(parsed.appVersion.all { it.code >= 0x20 && it.code != 0x7F })
        assertEquals(0L, parsed.createdAtMs)
        assertEquals(32, parsed.compareQueues[0].length)
        assertTrue(parsed.compareQueues[0].all { it.code >= 0x20 && it.code != 0x7F })
        assertEquals("3.1", parsed.compareQueues[1])
        assertEquals(160, parsed.recentAddresses[0].label.length)
        assertTrue(parsed.recentAddresses[0].label.all { it.code >= 0x20 && it.code != 0x7F })
        assertEquals(32, parsed.recentAddresses[0].queueName.length)
        assertEquals(0L, parsed.recentAddresses[0].savedAt)
        assertEquals(BackupManager.MAX_REASONABLE_EPOCH_MS, parsed.recentAddresses[1].savedAt)

        // Missing appVersion defaults to empty string.
        val missingVersion = BackupManager.parse(
            """{"schemaVersion":1,"profiles":[{"id":"home","queueName":"6.2","queueId":6}]}""",
        )!!
        assertEquals("", missingVersion.appVersion)
        assertEquals("", BackupManager.DEFAULT_APP_VERSION)
    }

    @Test
    fun exportManager_csv_preservesFiveStatusCodeAndMacroCategory() {
        val data = appData(
            days = listOf(
                dayData(
                    D1,
                    Q6,
                    "6.2",
                    slots(
                        0 to Statuses.POSSIBLE_OUTAGE,
                        1 to Statuses.PROBABLY_OFF,
                        2 to Statuses.OFF,
                        3 to Statuses.SURE_OFF,
                    ),
                ),
            ),
        )
        val csv = ExportManager.buildScheduleCsv(data, Q6, "6.2", "home")
        val rows = parseCsv(csv.removePrefix("\uFEFF"))
        val schedule = rows.filter { it[0] == "SCHEDULE" }
        assertEquals("POSSIBLE_OUTAGE", schedule[0][6])
        assertEquals("PROBABLY", schedule[0][7])
        assertEquals("PROBABLY_OFF", schedule[1][6])
        assertEquals("PROBABLY", schedule[1][7])
        assertEquals("OFF", schedule[2][6])
        assertEquals("OFF", schedule[2][7])
        assertEquals("SURE_OFF", schedule[3][6])
        assertEquals("OFF", schedule[3][7])

        // Live API time_series has "00:00" as the end of slot 47; CSV must
        // export the monotonic end-of-day boundary "24:00".
        val liveSeries = List(Statuses.SLOT_COUNT) { i ->
            TimeSlot(
                id = (i + 1).toLong(),
                start = "%02d:%02d".format((i * 30) / 60, (i * 30) % 60),
                end = if (i == Statuses.SLOT_COUNT - 1) "00:00" else "%02d:%02d".format(((i + 1) * 30) / 60, ((i + 1) * 30) % 60),
            )
        }
        val liveData = appData(days = data.days, timeSeries = liveSeries)
        val liveCsv = ExportManager.buildScheduleCsv(liveData, Q6, "6.2", "home")
        val liveRows = parseCsv(liveCsv.removePrefix("\uFEFF")).filter { it[0] == "SCHEDULE" }
        val lastSlot = liveRows.first { it[3] == "47" }
        assertEquals("23:30", lastSlot[4])
        assertEquals("24:00", lastSlot[5])
    }

    @Test
    fun changeMarkers_legacyCollapsedRefinementProducesNoFalseChange() {
        val legacyStatuses = slots(10 to PROBABLY, 11 to PROBABLY)
        val exactStatuses = slots(10 to POSSIBLE, 11 to POSSIBLE)
        val data = appData(days = listOf(dayData(D1, Q6, "6.2", exactStatuses)))
        val profiles = listOf(profile("home", "Дім", Q6, "6.2"))
        val previous = mapOf(calendarStatusKey(Q6, D1) to statusFingerprint(legacyStatuses))
        val now = Instant.parse("2026-12-17T09:00:00Z").toEpochMilli()

        // Upgrade from 1.2.0: collapsing POSSIBLE_OUTAGE into PROBABLY_OFF is not a change.
        assertTrue(
            computeChangeMarkers(
                previous, data, data.timeSeries, strings(), profiles, now,
                previousStatusesLegacy = true,
            ).isEmpty(),
        )
        // 1.1.0 legacy snapshots stored POSSIBLE_OUTAGE as OFF; the first exact
        // refresh after that upgrade is also not a schedule change.
        val legacy110 = slots(10 to OFF, 11 to OFF)
        assertTrue(
            computeChangeMarkers(
                mapOf(calendarStatusKey(Q6, D1) to statusFingerprint(legacy110)),
                data, data.timeSeries, strings(), profiles, now,
                previousStatusesLegacy = true,
            ).isEmpty(),
        )
        // Exact snapshots compare raw five-state codes and still detect refinement.
        assertEquals(
            1,
            computeChangeMarkers(
                previous, data, data.timeSeries, strings(), profiles, now,
                previousStatusesLegacy = false,
            ).size,
        )
        // A real change in a legacy snapshot is still reported.
        val realChanged = slots(10 to POSSIBLE, 11 to POSSIBLE, 12 to OFF)
        val realData = appData(days = listOf(dayData(D1, Q6, "6.2", realChanged)))
        val realMarkers = computeChangeMarkers(
            previous, realData, realData.timeSeries, strings(), profiles, now,
            previousStatusesLegacy = true,
        )
        assertEquals(1, realMarkers.size)
        assertEquals(
            "Графік на 2026-12-17 змінено\nДодано відключення: 06:00–06:30",
            realMarkers.single().description,
        )
    }

    @Test
    fun exportManager_csv_neutralizesFormulaInjectionInTextColumnsOnly() {
        assertEquals("=SUM(A1)", ExportManager.csvEscape("=SUM(A1)"))
        assertEquals("", ExportManager.neutralizeCsvFormula(""))
        assertEquals("plain", ExportManager.neutralizeCsvFormula("plain"))
        assertEquals(" pad ", ExportManager.neutralizeCsvFormula(" pad "))
        assertEquals("\n", ExportManager.neutralizeCsvFormula("\n"))
        assertEquals("'=SUM(A1)", ExportManager.neutralizeCsvFormula("=SUM(A1)"))
        assertEquals("'+1+2", ExportManager.neutralizeCsvFormula("+1+2"))
        assertEquals("'-cmd", ExportManager.neutralizeCsvFormula("-cmd"))
        assertEquals("'@attr", ExportManager.neutralizeCsvFormula("@attr"))
        assertEquals("'\t=1", ExportManager.neutralizeCsvFormula("\t=1"))
        assertEquals("'\r=1", ExportManager.neutralizeCsvFormula("\r=1"))
        assertEquals("'  =1+1", ExportManager.neutralizeCsvFormula("  =1+1"))
        assertEquals("'\n=1+1", ExportManager.neutralizeCsvFormula("\n=1+1"))

        val data = appData(
            days = listOf(dayData(D1, Q6, "=6.2", slots(0 to "=OFF"))),
        )
        val analytics = analyzeWeek(data.days, Q6, data.timeSeries)
        val csv = ExportManager.buildScheduleCsv(data, Q6, "+6.2", "=cmd|'/C calc'!A0", analytics)
        val rows = parseCsv(csv.removePrefix("\uFEFF"))
        val slot0 = rows.first { it[0] == "SCHEDULE" && it[3] == "0" }
        assertEquals("'=OFF", slot0[6])
        assertEquals("'+6.2", slot0[9])
        assertEquals("'=cmd|'/C calc'!A0", slot0[10])
        // Numeric columns remain unprefixed.
        assertEquals("0", slot0[3])
        assertEquals("6", slot0[8])
        val statRow = rows.first { it[0] == "STATISTICS" && it[11] == "published_days" }
        assertEquals("'+6.2", statRow[9])
        assertEquals("'=cmd|'/C calc'!A0", statRow[10])
        assertEquals("1", statRow[12])
    }

    @Test
    fun changeEvents_deduplicatedWhenHistoryCoversQueueAndDate() {
        val oldStatuses = slots(4 to OFF, 5 to OFF)
        val newStatuses = slots(4 to OFF, 5 to OFF, 6 to OFF)
        val data = appData(
            days = listOf(
                dayData(D1, Q6, "6.2", newStatuses),
                dayData(D2, Q6, "6.2", newStatuses),
            ),
        )
        val profiles = listOf(profile("home", "Дім", Q6, "6.2"))
        val previous = mapOf(
            calendarStatusKey(Q6, D1) to statusFingerprint(oldStatuses),
            calendarStatusKey(Q6, D2) to statusFingerprint(oldStatuses),
        )
        val now = Instant.parse("2026-12-17T09:00:00Z").toEpochMilli()
        val markers = computeChangeMarkers(
            previousStatuses = previous,
            data = data,
            timeSeries = data.timeSeries,
            strings = strings(),
            profiles = profiles,
            nowMs = now,
            historyCoveredDates = setOf(calendarStatusKey(Q6, D1)),
        )
        assertEquals(listOf(D2), markers.map { it.date })

        // Even if a stale marker already exists for D1, history change events win without duplicating.
        val allMarkers = computeChangeMarkers(previous, data, data.timeSeries, strings(), profiles, now)
        val history = mapOf(
            Q6 to listOf(
                version(1, Q6, "6.2", D1, oldStatuses, capturedAtMs = now - 60_000L),
                version(2, Q6, "6.2", D1, newStatuses, capturedAtMs = now),
            ),
        )
        val desired = buildDesiredCalendarEvents(now, strings(), profiles, data, history, allMarkers)
        val d1Changes = desired.filter { it.kind == KIND_CHANGE && it.date == D1 }
        val d2Changes = desired.filter { it.kind == KIND_CHANGE && it.date == D2 }
        assertEquals(1, d1Changes.size)
        assertEquals("change|home|6|$D1|2", d1Changes.single().key)
        assertEquals(1, d2Changes.size) // marker kept as fallback when history is missing
        assertTrue(d2Changes.single().key.startsWith("change|home|6|$D2|"))
    }

    @Test
    fun changeEvents_useUtcInstantsAcrossDstTransitions() {
        val prof = profile("home", "Дім", Q6, "6.2")
        val data = appData(days = emptyList())
        val v1Statuses = slots(4 to OFF)
        val v2Statuses = slots(4 to OFF, 5 to OFF)
        val v3Statuses = slots(4 to OFF, 5 to OFF, 6 to OFF)
        val fallFirst = Instant.parse("2026-10-25T00:50:00Z").toEpochMilli() // 03:50 EEST
        val fallSecond = Instant.parse("2026-10-25T01:50:00Z").toEpochMilli() // 03:50 EET
        val spring = Instant.parse("2026-03-29T00:50:00Z").toEpochMilli() // 02:50 EET -> 04:05 EEST

        val history = mapOf(
            Q6 to listOf(
                version(1, Q6, "6.2", "2026-10-25", v1Statuses, capturedAtMs = fallFirst - 60_000L),
                version(2, Q6, "6.2", "2026-10-25", v2Statuses, capturedAtMs = fallFirst),
                version(3, Q6, "6.2", "2026-10-25", v3Statuses, capturedAtMs = fallSecond),
                version(4, Q6, "6.2", "2026-03-29", v1Statuses, capturedAtMs = spring - 60_000L),
                version(5, Q6, "6.2", "2026-03-29", v2Statuses, capturedAtMs = spring),
            ),
        )
        val ics = IcsBuilder.build(IcsBuildInput("1.1.0", generatedAt, strings(), listOf(prof), data, history))
        val blocks = veventBlocks(unfoldIcs(ics))

        val fall1Block = blockByUid(blocks, eventUid(changeEventKey("home", Q6, "2026-10-25", 2)))
        assertTrue(fall1Block.contains("DTSTART:20261025T005000Z"))
        assertTrue(fall1Block.contains("DTEND:20261025T010500Z"))

        val fall2Block = blockByUid(blocks, eventUid(changeEventKey("home", Q6, "2026-10-25", 3)))
        assertTrue(fall2Block.contains("DTSTART:20261025T015000Z"))
        assertTrue(fall2Block.contains("DTEND:20261025T020500Z"))

        val springBlock = blockByUid(blocks, eventUid(changeEventKey("home", Q6, "2026-03-29", 5)))
        assertTrue(springBlock.contains("DTSTART:20260329T005000Z"))
        assertTrue(springBlock.contains("DTEND:20260329T010500Z"))

        val markerEvent = calendarEventsForMarkers(
            listOf(
                CalendarChangeMarker(
                    key = "change|home|6|2026-10-25|aaaabbbbcccc",
                    profileId = "home",
                    profileName = "Дім",
                    queueId = Q6,
                    queueName = "6.2",
                    date = "2026-10-25",
                    occurredAtMs = fallFirst,
                    description = "d",
                ),
            ),
            strings(),
        ).single()
        assertEquals(fallFirst, markerEvent.startInstantMs)
        assertEquals(fallFirst + 15 * 60_000L, markerEvent.endInstantMs)
        assertEquals(LocalDateTime.of(2026, 10, 25, 3, 50), markerEvent.startLocalDateTime)
        assertEquals(LocalDateTime.of(2026, 10, 25, 3, 5), markerEvent.endLocalDateTime)
    }

    @Test
    fun eventUid_preservesLegacyUidForUuidProfileIds() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        assertEquals(
            "energymk-outage-$uuid-$D1-4-7@energymk.local",
            eventUid(outageEventKey(uuid, D1, 4, 7)),
        )
        assertEquals(
            "energymk-restore-$uuid-$D1-7@energymk.local",
            eventUid(restoreEventKey(uuid, D1, 7)),
        )
        assertEquals(
            "energymk-change-$uuid-6-$D1-2@energymk.local",
            eventUid(changeEventKey(uuid, Q6, D1, 2)),
        )
    }

    @Test
    fun statusFormatIsExact_onlyForNetworkOrExactCachePaths() {
        assertFalse(statusFormatIsExact(fromCache = true, transport = "direct", dataTransport = "direct"))
        assertFalse(statusFormatIsExact(fromCache = false, transport = "cache", dataTransport = "direct"))
        assertFalse(statusFormatIsExact(fromCache = false, transport = "direct", dataTransport = "cache"))
        assertTrue(statusFormatIsExact(fromCache = false, transport = "direct", dataTransport = "direct"))
        assertTrue(statusFormatIsExact(fromCache = false, transport = "relay", dataTransport = "relay"))
    }

    @Test
    fun calendarSync_validatesLegacyEventKeys() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        assertTrue(CalendarSyncManager.isValidEventKey(outageEventKey(uuid, D1, 4, 7)))
        assertTrue(CalendarSyncManager.isValidEventKey(restoreEventKey(uuid, D1, 7)))
        assertTrue(CalendarSyncManager.isValidEventKey(changeEventKey(uuid, Q6, D1, 2)))
        assertTrue(
            CalendarSyncManager.isValidEventKey(
                "change|$uuid|$Q6|$D1|abcdef123456",
            ),
        )
        assertFalse(CalendarSyncManager.isValidEventKey(""))
        assertFalse(CalendarSyncManager.isValidEventKey("outage|home|$D1|7|4"))
        assertFalse(CalendarSyncManager.isValidEventKey("outage|home|not-a-date|4|7"))
        assertFalse(CalendarSyncManager.isValidEventKey("outage|home|$D1|4"))
        assertFalse(CalendarSyncManager.isValidEventKey("change|home|not-a-queue|$D1|2"))
        assertFalse(CalendarSyncManager.isValidEventKey("change|home|$Q6|$D1|zzzzzzzzzzzz"))
        assertFalse(CalendarSyncManager.isValidEventKey("foreign|home|$D1|4|7"))
    }

    @Test
    fun backup_parse_truncatesWithoutSplittingSurrogatePairs() {
        val emoji = "\uD83D\uDE00"
        val raw = """
            {
              "schemaVersion": 1,
              "profiles": [{"id": "home", "name": "Home", "queueName": "6.2", "queueId": 6}],
              "compareQueues": ["${"Q".repeat(31) + emoji + "x"}", "3.1"],
              "recentAddresses": [
                {"label": "${"L".repeat(159) + emoji + "x"}", "queueName": "6.2", "queueId": 6}
              ]
            }
        """.trimIndent()
        val parsed = BackupManager.parse(raw)!!
        val queue = parsed.compareQueues[0]
        val label = parsed.recentAddresses[0].label
        assertEquals(31, queue.length)
        assertEquals(159, label.length)
        assertFalse(Character.isHighSurrogate(queue.last()))
        assertFalse(Character.isHighSurrogate(label.last()))
    }

    @Test
    fun eventUid_preventsCollisionsForNonAsciiPunctuationAndSeparators() {
        assertEquals(
            "energymk-outage-home-2026-12-17-4-7@energymk.local",
            eventUid(outageEventKey("home", D1, 4, 7)),
        )
        val pairs = listOf(
            outageEventKey("Київ", D1, 4, 7) to outageEventKey("Львів", D1, 4, 7),
            outageEventKey("a!b", D1, 4, 7) to outageEventKey("a?b", D1, 4, 7),
            outageEventKey("a--b", D1, 4, 7) to outageEventKey("a-b", D1, 4, 7),
            outageEventKey("a-b", D1, 4, 7) to outageEventKey("a|b", D1, 4, 7),
            outageEventKey("long_" + "a".repeat(220) + "1", D1, 4, 7) to
                outageEventKey("long_" + "a".repeat(220) + "2", D1, 4, 7),
        )
        for ((k1, k2) in pairs) {
            val u1 = eventUid(k1)
            val u2 = eventUid(k2)
            assertTrue("UID collision for $k1 and $k2: $u1", u1 != u2)
            assertTrue(u1.all { it.code in 0x21..0x7E } && u1.length <= 255)
            assertTrue(u2.all { it.code in 0x21..0x7E } && u2.length <= 255)
        }
    }

    @Test
    fun calendarEventBuilder_suppressesMidnightRestoreWhenNextPublishedDayStartsOff() {
        val prof = profile("home", "Дім", Q6, "6.2")
        val endOff = slots(46 to OFF, 47 to OFF)
        val consecutive = appData(
            days = listOf(
                dayData(D1, Q6, "6.2", endOff),
                dayData(D2, Q6, "6.2", slots(0 to SURE_OFF, 1 to Statuses.ON)),
            ),
        )
        val consecutiveEvents = CalendarEventBuilder.build(generatedAt, strings(), listOf(prof), consecutive)
        assertTrue(consecutiveEvents.none { it.key == restoreEventKey("home", D1, 48) })
        assertTrue(consecutiveEvents.any { it.key == outageEventKey("home", D1, 46, 48) })

        val nextUnpublished = appData(
            days = listOf(
                dayData(D1, Q6, "6.2", endOff),
                dayData(D2, Q6, "6.2", slots(0 to OFF), hasSchedule = false),
            ),
        )
        val unpublishedEvents = CalendarEventBuilder.build(generatedAt, strings(), listOf(prof), nextUnpublished)
        assertTrue(unpublishedEvents.any { it.key == restoreEventKey("home", D1, 48) })

        val nextProbably = appData(
            days = listOf(
                dayData(D1, Q6, "6.2", endOff),
                dayData(D2, Q6, "6.2", slots(0 to PROBABLY)),
            ),
        )
        val probablyEvents = CalendarEventBuilder.build(generatedAt, strings(), listOf(prof), nextProbably)
        assertTrue(probablyEvents.any { it.key == restoreEventKey("home", D1, 48) })
    }

    @Test
    fun resolveProfileQueues_ignoresNonSubQueues() {
        val queues = listOf(
            QueueInfo(id = 50L, name = "6", typeId = 2, type = "main", enabled = true),
            QueueInfo(id = Q6, name = "6.2", typeId = 1, type = "sub", enabled = true),
        )
        val data = appData(
            queues = queues,
            days = listOf(
                DayData(
                    date = D1,
                    dateLabel = D1,
                    hasSchedule = true,
                    queues = listOf(
                        DayQueue(queueId = 50L, queueName = "6", statuses = slots(4 to OFF)),
                        DayQueue(queueId = Q6, queueName = "6.2", statuses = slots(8 to OFF)),
                    ),
                ),
            ),
        )
        val viaNameFallback = resolveProfileQueues(
            listOf(profile("p1", "Fallback", 50L, "6.2")),
            data,
            strings(),
        )
        assertEquals(listOf(Q6), viaNameFallback.map { it.queueId })

        val onlyNonSub = resolveProfileQueues(
            listOf(profile("p2", "Main", 50L, "6")),
            data,
            strings(),
        )
        assertTrue(onlyNonSub.isEmpty())
    }

    @Test
    fun icsBuilder_foldsSmallLimitsAndSanitizesControlChars() {
        assertEquals("🎉\r\n a", IcsBuilder.foldIcsLine("🎉a", limit = 2))
        assertEquals("a\r\n 🎉", IcsBuilder.foldIcsLine("a🎉", limit = 2))
        assertEquals("🎉\r\n 🎉", IcsBuilder.foldIcsLine("🎉🎉", limit = 3))

        val dirty = "a\u0000\u0008\tb\u000B\u000Cc\u000E\u001F\u007Fd\r\ne\nf\rg;h,i\\j"
        assertEquals("a\tbcd\\ne\\nf\\ng\\;h\\,i\\\\j", IcsBuilder.escapeIcsText(dirty))

        val ics = IcsBuilder.build(
            IcsBuildInput(
                appVersion = "1.1.0\r\nX-EVIL:1\u0000\u0007",
                generatedAtMs = generatedAt,
                strings = strings(),
                profiles = listOf(profile("home", "Дім", Q6, "6.2")),
                data = appData(days = emptyList()),
            ),
        )
        val logical = unfoldIcs(ics)
        assertTrue(logical.contains("PRODID:-//Energy MK//Outage Calendar 1.1.0X-EVIL:1//EN"))
        assertTrue(logical.none { it.startsWith("X-EVIL:") })

        val blankVersionIcs = IcsBuilder.build(
            IcsBuildInput(
                appVersion = " \r\n\u0000 ",
                generatedAtMs = generatedAt,
                strings = strings(),
                profiles = listOf(profile("home", "Дім", Q6, "6.2")),
                data = appData(days = emptyList()),
            ),
        )
        assertTrue(unfoldIcs(blankVersionIcs).contains("PRODID:-//Energy MK//Outage Calendar//EN"))
    }

    @Test
    fun calendarEventBuilder_ordersHistoryVersionsByIdNotClock() {
        val prof = profile("home", "Дім", Q6, "6.2")
        val before = slots(4 to OFF, 5 to OFF)
        val after = slots(4 to OFF, 5 to OFF, 6 to OFF, 7 to OFF)
        // Simulate clock jumping backwards between id=1 and id=2.
        val v1 = version(1, Q6, "6.2", D1, before, capturedAtMs = 9_000_000_000L)
        val v2 = version(2, Q6, "6.2", D1, after, capturedAtMs = 1_000_000_000L)
        val events = CalendarEventBuilder.build(
            nowMs = generatedAt,
            strings = strings(),
            profiles = listOf(prof),
            data = appData(days = emptyList()),
            historyByQueue = mapOf(Q6 to listOf(v2, v1)),
        )
        val change = events.single()
        assertEquals("change|home|6|$D1|2", change.key)
        assertEquals("Графік на $D1 змінено\nДодано відключення: 03:00–04:00", change.description)
    }
}
