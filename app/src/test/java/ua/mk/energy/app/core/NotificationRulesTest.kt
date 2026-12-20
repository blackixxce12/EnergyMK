package ua.mk.energy.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests for notification rules, profile sanitization, background mode
 * normalization, palette colors and notification tags. No Android classes are
 * loaded or mocked here.
 */
class NotificationRulesTest {

    // -----------------------------------------------------------------------
    // NotificationRules.isQuietAt
    // -----------------------------------------------------------------------

    @Test
    fun quietHoursDisabled_neverQuiet() {
        val rules = NotificationRules(
            quietHoursEnabled = false,
            quietStartMinute = 23 * 60,
            quietEndMinute = 7 * 60,
        )
        assertFalse(rules.isQuietAt(0))
        assertFalse(rules.isQuietAt(23 * 60 + 30))
        assertFalse(rules.isQuietAt(7 * 60))
    }

    @Test
    fun quietHoursDayTime_inclusiveStart_exclusiveEnd() {
        val rules = NotificationRules(
            quietHoursEnabled = true,
            quietStartMinute = 9 * 60, // 09:00
            quietEndMinute = 17 * 60, // 17:00
        )
        assertFalse(rules.isQuietAt(8 * 60 + 59))
        assertTrue(rules.isQuietAt(9 * 60)) // inclusive start
        assertTrue(rules.isQuietAt(12 * 60))
        assertTrue(rules.isQuietAt(16 * 60 + 59))
        assertFalse(rules.isQuietAt(17 * 60)) // exclusive end
        assertFalse(rules.isQuietAt(17 * 60 + 1))
        assertFalse(rules.isQuietAt(23 * 60))
    }

    @Test
    fun quietHoursOvernight_wrapsPastMidnight() {
        val rules = NotificationRules(
            quietHoursEnabled = true,
            quietStartMinute = 23 * 60, // 23:00
            quietEndMinute = 7 * 60, // 07:00
        )
        assertFalse(rules.isQuietAt(22 * 60 + 59))
        assertTrue(rules.isQuietAt(23 * 60)) // inclusive start
        assertTrue(rules.isQuietAt(23 * 60 + 59))
        assertTrue(rules.isQuietAt(0)) // after midnight
        assertTrue(rules.isQuietAt(6 * 60 + 59))
        assertFalse(rules.isQuietAt(7 * 60)) // exclusive end
        assertFalse(rules.isQuietAt(12 * 60))
    }

    @Test
    fun quietHoursEqualBounds_meanOff() {
        val rules = NotificationRules(
            quietHoursEnabled = true,
            quietStartMinute = 10 * 60,
            quietEndMinute = 10 * 60,
        )
        for (minute in listOf(0, 10 * 60, 12 * 60, 1439)) {
            assertFalse("minute $minute must not be quiet", rules.isQuietAt(minute))
        }
    }

    @Test
    fun quietHoursClampsOutOfRangeBounds() {
        val rules = NotificationRules(
            quietHoursEnabled = true,
            quietStartMinute = -30,
            quietEndMinute = 5000,
        )
        // Clamped start = 0, end = 1439 -> quiet for [0, 1439).
        assertTrue(rules.isQuietAt(-5))
        assertTrue(rules.isQuietAt(0))
        assertTrue(rules.isQuietAt(1438))
        assertFalse(rules.isQuietAt(1439))
        assertFalse(rules.isQuietAt(5000))
    }

    @Test
    fun quietHoursClampsMinuteOfDay() {
        val rules = NotificationRules(
            quietHoursEnabled = true,
            quietStartMinute = 23 * 60,
            quietEndMinute = 7 * 60,
        )
        assertTrue(rules.isQuietAt(-5)) // clamps to 0 (quiet)
        assertTrue(rules.isQuietAt(5000)) // clamps to 1439 (>= 23:00, quiet)
    }

    // -----------------------------------------------------------------------
    // Allowed warn minutes & sanitized()
    // -----------------------------------------------------------------------

    @Test
    fun allowedWarnMinutes_list() {
        assertEquals(listOf(0, 5, 10, 15, 30), NotificationRules.ALLOWED_WARN_MINUTES)
        assertEquals(15, NotificationRules.DEFAULT_WARN_MINUTES)
    }

    @Test
    fun sanitized_keepsAllowedWarnMinutes() {
        for (allowed in NotificationRules.ALLOWED_WARN_MINUTES) {
            val sanitized = NotificationRules(warnMinutes = allowed).sanitized()
            assertEquals(allowed, sanitized.warnMinutes)
        }
    }

    @Test
    fun sanitized_replacesDisallowedWarnMinutesWithDefault() {
        for (invalid in listOf(-15, -1, 1, 7, 20, 45, 60, 1000)) {
            val sanitized = NotificationRules(warnMinutes = invalid).sanitized()
            assertEquals(
                "invalid warnMinutes=$invalid",
                NotificationRules.DEFAULT_WARN_MINUTES,
                sanitized.warnMinutes,
            )
        }
    }

    @Test
    fun sanitized_clampsQuietBoundsAndPreservesOtherFlags() {
        val rules = NotificationRules(
            enabled = false,
            warnMinutes = 30,
            notifyOutageStart = false,
            notifyRestore = false,
            notifyScheduleChange = false,
            notifyUncertainty = false,
            quietHoursEnabled = true,
            quietStartMinute = -100,
            quietEndMinute = 2000,
        ).sanitized()
        assertEquals(0, rules.quietStartMinute)
        assertEquals(1439, rules.quietEndMinute)
        assertEquals(30, rules.warnMinutes)
        assertFalse(rules.enabled)
        assertFalse(rules.notifyOutageStart)
        assertFalse(rules.notifyRestore)
        assertFalse(rules.notifyScheduleChange)
        assertFalse(rules.notifyUncertainty)
        assertTrue(rules.quietHoursEnabled)

        val upper = NotificationRules(quietStartMinute = 1440, quietEndMinute = -1).sanitized()
        assertEquals(1439, upper.quietStartMinute)
        assertEquals(0, upper.quietEndMinute)
    }

    // -----------------------------------------------------------------------
    // BackgroundModes.normalize
    // -----------------------------------------------------------------------

    @Test
    fun backgroundModesNormalize() {
        assertEquals("balanced", BackgroundModes.BALANCED)
        assertEquals("exact", BackgroundModes.EXACT)
        assertEquals("foreground", BackgroundModes.FOREGROUND)
        assertEquals(listOf("balanced", "exact", "foreground"), BackgroundModes.ALL)
        for (mode in BackgroundModes.ALL) {
            assertEquals(mode, BackgroundModes.normalize(mode))
        }
        assertEquals(BackgroundModes.BALANCED, BackgroundModes.normalize(null))
        assertEquals(BackgroundModes.BALANCED, BackgroundModes.normalize(""))
        assertEquals(BackgroundModes.BALANCED, BackgroundModes.normalize("unknown"))
        assertEquals(BackgroundModes.BALANCED, BackgroundModes.normalize("EXACT"))
        assertEquals(BackgroundModes.BALANCED, BackgroundModes.normalize(" balanced"))
    }

    // -----------------------------------------------------------------------
    // AddressProfile.sanitized()
    // -----------------------------------------------------------------------

    @Test
    fun addressProfileSanitized_capsTextFields() {
        val longName = "  " + "A".repeat(100) + "  "
        val longAddress = "  " + "B".repeat(300) + "  "
        val sanitized = AddressProfile(name = longName, addressLabel = longAddress).sanitized()
        assertEquals(40, AddressProfile.MAX_NAME_LENGTH)
        assertEquals(160, AddressProfile.MAX_ADDRESS_LENGTH)
        assertEquals(AddressProfile.MAX_NAME_LENGTH, sanitized.name.length)
        assertEquals("A".repeat(AddressProfile.MAX_NAME_LENGTH), sanitized.name)
        assertEquals(AddressProfile.MAX_ADDRESS_LENGTH, sanitized.addressLabel.length)
        assertEquals("B".repeat(AddressProfile.MAX_ADDRESS_LENGTH), sanitized.addressLabel)
    }

    @Test
    fun addressProfileSanitized_trimsAndFillsDefaults() {
        val sanitized = AddressProfile(
            id = "   ",
            name = "  Дім  ",
            addressLabel = "  вул. Хрещатик, 1  ",
            queueName = "   ",
            queueId = -5L,
        ).sanitized()
        assertEquals(AddressProfile.DEFAULT_ID, sanitized.id)
        assertEquals("Дім", sanitized.name)
        assertEquals("вул. Хрещатик, 1", sanitized.addressLabel)
        assertEquals("6.2", sanitized.queueName)
        assertEquals(0L, sanitized.queueId)
    }

    @Test
    fun addressProfileSanitized_clampsColorIndex() {
        assertEquals(0, AddressProfile(colorIndex = -1).sanitized().colorIndex)
        assertEquals(0, AddressProfile(colorIndex = -100).sanitized().colorIndex)
        assertEquals(
            ProfilePalette.SIZE - 1,
            AddressProfile(colorIndex = ProfilePalette.SIZE).sanitized().colorIndex,
        )
        assertEquals(
            ProfilePalette.SIZE - 1,
            AddressProfile(colorIndex = 999).sanitized().colorIndex,
        )
        for (index in 0 until ProfilePalette.SIZE) {
            assertEquals(index, AddressProfile(colorIndex = index).sanitized().colorIndex)
        }
    }

    @Test
    fun addressProfileSanitized_sanitizesNotifications() {
        val sanitized = AddressProfile(
            notifications = NotificationRules(
                warnMinutes = 7,
                quietStartMinute = -10,
                quietEndMinute = 9999,
            ),
        ).sanitized()
        assertEquals(NotificationRules.DEFAULT_WARN_MINUTES, sanitized.notifications.warnMinutes)
        assertEquals(0, sanitized.notifications.quietStartMinute)
        assertEquals(1439, sanitized.notifications.quietEndMinute)

        val valid = AddressProfile(
            notifications = NotificationRules(
                warnMinutes = 30,
                quietStartMinute = 600,
                quietEndMinute = 1200,
            ),
        ).sanitized()
        assertEquals(30, valid.notifications.warnMinutes)
        assertEquals(600, valid.notifications.quietStartMinute)
        assertEquals(1200, valid.notifications.quietEndMinute)
    }

    @Test
    fun addressProfileSanitized_trimsStripsDisallowedIdCharsAndCapsLength() {
        val uuid = "550e8400-e29b-41d4-a716-446655440000"
        assertEquals(uuid, AddressProfile(id = uuid).sanitized().id)
        assertEquals(AddressProfile.DEFAULT_ID, AddressProfile(id = AddressProfile.DEFAULT_ID).sanitized().id)
        assertEquals("a.b_c-1", AddressProfile(id = "  a.b_c-1  ").sanitized().id)
        assertEquals("idwithdelims", AddressProfile(id = "  id|with:delims  ").sanitized().id)
        assertEquals(AddressProfile.DEFAULT_ID, AddressProfile(id = "||::   ").sanitized().id)
        assertEquals(
            "x".repeat(AddressProfile.MAX_ID_LENGTH),
            AddressProfile(id = "x".repeat(AddressProfile.MAX_ID_LENGTH + 30)).sanitized().id,
        )
    }

    @Test
    fun addressProfileSanitized_stripsControlCharsAndCapsQueueName() {
        val sanitized = AddressProfile(
            name = "  Home\u0000\u001F\u007F!  ",
            addressLabel = "  Street\n1\u0007\t  ",
            queueName = " \u00006.2\u0007\n ",
        ).sanitized()
        assertEquals("Home!", sanitized.name)
        assertEquals("Street1", sanitized.addressLabel)
        assertEquals("6.2", sanitized.queueName)

        assertEquals("6.2", AddressProfile(queueName = "\u0000\t\r\n").sanitized().queueName)
        assertEquals(
            "Q".repeat(AddressProfile.MAX_QUEUE_NAME_LENGTH),
            AddressProfile(queueName = "Q".repeat(50)).sanitized().queueName,
        )
    }

    @Test
    fun addressProfileSanitized_truncatesWithoutSplittingSurrogatePairs() {
        val emoji = "\uD83D\uDE00"
        val sanitized = AddressProfile(
            name = "A" + emoji.repeat(20),
            addressLabel = "B" + emoji.repeat(80),
            queueName = "Q" + emoji.repeat(16),
        ).sanitized()
        assertEquals("A" + emoji.repeat(19), sanitized.name)
        assertEquals(AddressProfile.MAX_NAME_LENGTH - 1, sanitized.name.length)
        assertFalse(Character.isHighSurrogate(sanitized.name.last()))

        assertEquals("B" + emoji.repeat(79), sanitized.addressLabel)
        assertEquals(AddressProfile.MAX_ADDRESS_LENGTH - 1, sanitized.addressLabel.length)
        assertFalse(Character.isHighSurrogate(sanitized.addressLabel.last()))

        assertEquals("Q" + emoji.repeat(15), sanitized.queueName)
        assertEquals(AddressProfile.MAX_QUEUE_NAME_LENGTH - 1, sanitized.queueName.length)
        assertFalse(Character.isHighSurrogate(sanitized.queueName.last()))
    }

    @Test
    fun addressProfileSanitized_clampsCreatedAtBounds() {
        assertEquals(0L, AddressProfile(createdAt = Long.MIN_VALUE).sanitized().createdAt)
        assertEquals(0L, AddressProfile(createdAt = -10L).sanitized().createdAt)
        assertEquals(0L, AddressProfile(createdAt = 0L).sanitized().createdAt)
        assertEquals(
            1_760_000_000_000L,
            AddressProfile(createdAt = 1_760_000_000_000L).sanitized().createdAt,
        )
        assertEquals(
            MAX_REASONABLE_EPOCH_MS,
            AddressProfile(createdAt = MAX_REASONABLE_EPOCH_MS).sanitized().createdAt,
        )
        assertEquals(
            MAX_REASONABLE_EPOCH_MS,
            AddressProfile(createdAt = MAX_REASONABLE_EPOCH_MS + 1L).sanitized().createdAt,
        )
        assertEquals(
            MAX_REASONABLE_EPOCH_MS,
            AddressProfile(createdAt = Long.MAX_VALUE).sanitized().createdAt,
        )
    }

    // -----------------------------------------------------------------------
    // ProfilePalette.colorArgb bounds wrap
    // -----------------------------------------------------------------------

    @Test
    fun profilePaletteColorArgb_matchesKnownColorsAndWraps() {
        assertEquals(8, ProfilePalette.SIZE)
        assertEquals(0xFF3B82F6.toInt(), ProfilePalette.colorArgb(0))
        assertEquals(0xFF16A34A.toInt(), ProfilePalette.colorArgb(1))
        assertEquals(0xFF4F46E5.toInt(), ProfilePalette.colorArgb(ProfilePalette.SIZE - 1))

        // In-bounds indices are stable.
        for (i in 0 until ProfilePalette.SIZE) {
            assertEquals(
                ProfilePalette.colorArgb(i),
                ProfilePalette.colorArgb(i % ProfilePalette.SIZE),
            )
        }

        // Out-of-bounds indices wrap modulo the palette size (non-negative remainder).
        assertEquals(ProfilePalette.colorArgb(0), ProfilePalette.colorArgb(ProfilePalette.SIZE))
        assertEquals(
            ProfilePalette.colorArgb(2),
            ProfilePalette.colorArgb(ProfilePalette.SIZE + 2),
        )
        assertEquals(
            ProfilePalette.colorArgb(ProfilePalette.SIZE - 1),
            ProfilePalette.colorArgb(-1),
        )
        assertEquals(ProfilePalette.colorArgb(0), ProfilePalette.colorArgb(-ProfilePalette.SIZE))
        assertEquals(
            ProfilePalette.colorArgb(1),
            ProfilePalette.colorArgb(-ProfilePalette.SIZE * 3 + 1),
        )
    }

    // -----------------------------------------------------------------------
    // notificationTag
    // -----------------------------------------------------------------------

    @Test
    fun notificationTagFormatsWithAndWithoutSuffix() {
        assertEquals(
            "energy:p:schedule_change",
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE),
        )
        assertEquals(
            "energy:p:schedule_change",
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, null),
        )
        assertEquals(
            "energy:p:schedule_change",
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, ""),
        )
        assertEquals(
            "energy:p:schedule_change",
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "   "),
        )
        assertEquals(
            "energy:p:schedule_change:2026-12-17",
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
        )
    }

    @Test
    fun notificationTagKeepsDifferentDaysAndKindsSeparate() {
        val day1 = notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17")
        val day2 = notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-18")
        assertNotEquals(day1, day2)
        assertNotEquals(
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
            notificationTag("p", NotificationKinds.WARNING, "2026-12-17"),
        )
        assertNotEquals(
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
            notificationTag("q", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
        )
        // Same profile/kind/day always maps to the same tag so a repeat replaces it.
        assertEquals(
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
            notificationTag("p", NotificationKinds.SCHEDULE_CHANGE, "2026-12-17"),
        )
    }
}
