package ua.mk.energy.app.core

/**
 * Notification tag shared by the notification engine and pure JVM tests:
 * `energy:<profileId>:<kind>` with an optional `:<tagSuffix>` appended when
 * non-blank. The suffix lets the same profile/kind keep separate notifications
 * (e.g. one per schedule date for schedule-change alerts) while a repeated
 * notification with the exact same tag still replaces the previous one.
 */
fun notificationTag(profileId: String, kind: String, tagSuffix: String? = null): String =
    "energy:$profileId:$kind" +
        (tagSuffix?.takeIf { it.isNotBlank() }?.let { ":$it" } ?: "")
