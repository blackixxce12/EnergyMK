package ua.mk.energy.app.core

import kotlinx.serialization.Serializable

/**
 * Per-address notification rules. The global master switch still lives in
 * [ua.mk.energy.app.data.UserPrefs.notificationsEnabled]; a profile only
 * receives notifications when both the master switch and [enabled] are on.
 */
@Serializable
data class NotificationRules(
    val enabled: Boolean = true,
    /** Minutes before a planned outage; 0 disables the advance warning. */
    val warnMinutes: Int = 15,
    val notifyOutageStart: Boolean = true,
    val notifyRestore: Boolean = true,
    val notifyScheduleChange: Boolean = true,
    val notifyUncertainty: Boolean = true,
    val quietHoursEnabled: Boolean = false,
    /** Minutes from Kyiv midnight, 0..1439. */
    val quietStartMinute: Int = 23 * 60,
    /** Minutes from Kyiv midnight, 0..1439. */
    val quietEndMinute: Int = 7 * 60,
) {
    fun sanitized(): NotificationRules = copy(
        warnMinutes = if (warnMinutes in ALLOWED_WARN_MINUTES) warnMinutes else DEFAULT_WARN_MINUTES,
        quietStartMinute = quietStartMinute.coerceIn(0, 1439),
        quietEndMinute = quietEndMinute.coerceIn(0, 1439),
    )

    /** True when [minuteOfDay] falls inside quiet hours; equal bounds mean "off". */
    fun isQuietAt(minuteOfDay: Int): Boolean {
        if (!quietHoursEnabled) return false
        val start = quietStartMinute.coerceIn(0, 1439)
        val end = quietEndMinute.coerceIn(0, 1439)
        if (start == end) return false
        val minute = minuteOfDay.coerceIn(0, 1439)
        return if (start < end) {
            minute in start until end
        } else {
            minute >= start || minute < end
        }
    }

    companion object {
        val ALLOWED_WARN_MINUTES = listOf(0, 5, 10, 15, 30)
        const val DEFAULT_WARN_MINUTES = 15
    }
}

/**
 * A saved address profile: a user-facing name, an optional human-readable
 * address label, the GPV sub-queue it resolves to, a palette colour and its
 * own notification rules. The synthetic default profile uses [DEFAULT_ID] and
 * a blank name so the UI can localize the fallback title.
 */
@Serializable
data class AddressProfile(
    val id: String = DEFAULT_ID,
    val name: String = "",
    val addressLabel: String = "",
    val queueName: String = "6.2",
    val queueId: Long = 0L,
    val colorIndex: Int = 0,
    val notifications: NotificationRules = NotificationRules(),
    val createdAt: Long = 0L,
) {
    fun sanitized(): AddressProfile = copy(
        id = id.trim()
            .replace(DISALLOWED_ID_CHARS, "")
            .take(MAX_ID_LENGTH)
            .ifBlank { DEFAULT_ID },
        name = truncateUtf16Safe(stripAsciiControlChars(name).trim(), MAX_NAME_LENGTH),
        addressLabel = truncateUtf16Safe(stripAsciiControlChars(addressLabel).trim(), MAX_ADDRESS_LENGTH),
        queueName = truncateUtf16Safe(stripAsciiControlChars(queueName).trim(), MAX_QUEUE_NAME_LENGTH)
            .ifBlank { "6.2" },
        queueId = queueId.coerceAtLeast(0L),
        colorIndex = colorIndex.coerceIn(0, ProfilePalette.SIZE - 1),
        notifications = notifications.sanitized(),
        createdAt = createdAt.coerceIn(0L, MAX_REASONABLE_EPOCH_MS),
    )

    companion object {
        const val DEFAULT_ID = "default"
        const val MAX_ID_LENGTH = 64
        const val MAX_NAME_LENGTH = 40
        const val MAX_ADDRESS_LENGTH = 160
        const val MAX_QUEUE_NAME_LENGTH = 32
        const val MAX_PROFILES = 12

        private val DISALLOWED_ID_CHARS = Regex("[^A-Za-z0-9._-]")

        fun default(queueName: String = "6.2", queueId: Long = 0L): AddressProfile =
            AddressProfile(queueName = queueName, queueId = queueId)
    }
}

/** Upper bound for persisted client timestamps (2100-01-01T00:00:00Z). */
internal const val MAX_REASONABLE_EPOCH_MS = 4_102_444_800_000L

/** Removes ASCII control characters (`0x00..0x1F` and `0x7F`). */
internal fun stripAsciiControlChars(value: String): String =
    if (value.any { it.code < 0x20 || it.code == 0x7F }) {
        buildString(value.length) {
            for (ch in value) {
                if (ch.code >= 0x20 && ch.code != 0x7F) append(ch)
            }
        }
    } else {
        value
    }

/** Truncates [value] to at most [maxChars] UTF-16 code units without splitting a surrogate pair. */
internal fun truncateUtf16Safe(value: String, maxChars: Int): String {
    if (maxChars <= 0) return ""
    if (value.length <= maxChars) return value
    val end = if (Character.isHighSurrogate(value[maxChars - 1]) &&
        Character.isLowSurrogate(value[maxChars])
    ) {
        maxChars - 1
    } else {
        maxChars
    }
    return value.substring(0, end)
}

/** Fixed profile palette shared by Compose UI, widgets and calendar accents. */
object ProfilePalette {
    /** ARGB colours chosen to stay legible on both light and dark surfaces. */
    private val colors: LongArray = longArrayOf(
        0xFF3B82F6L, // blue
        0xFF16A34AL, // green
        0xFFF59E0BL, // amber
        0xFF8B5CF6L, // violet
        0xFFEC4899L, // rose
        0xFF0D9488L, // teal
        0xFFF97316L, // orange
        0xFF4F46E5L, // indigo
    )

    val SIZE: Int get() = colors.size

    fun colorArgb(index: Int): Int = colors[index.mod(colors.size)].toInt()
}

/** User-selectable reliability / battery trade-off for background updates. */
object BackgroundModes {
    const val BALANCED = "balanced"
    const val EXACT = "exact"
    const val FOREGROUND = "foreground"

    val ALL = listOf(BALANCED, EXACT, FOREGROUND)

    fun normalize(mode: String?): String = if (mode in ALL) mode!! else BALANCED
}

/** Stable keys used by diagnostics and notification history records. */
object NotificationKinds {
    const val WARNING = "warning"
    const val OUTAGE_START = "outage_start"
    const val RESTORE = "restore"
    const val UNCERTAINTY = "uncertainty"
    const val SCHEDULE_CHANGE = "schedule_change"
    const val TEST = "test"
}
