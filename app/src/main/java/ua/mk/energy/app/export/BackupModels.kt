package ua.mk.energy.app.export

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.truncateUtf16Safe
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppLanguage

/**
 * Portable snapshot of the user's settings (addresses, active profile and UI /
 * background preferences).
 *
 * Deliberately contains no runtime state: notification dedupe markers,
 * prompt flags and cached schedule data live outside the backup and are never
 * exported or restored.
 */
@Serializable
data class BackupPayload(
    val schemaVersion: Int = 1,
    val appVersion: String = "",
    val createdAtMs: Long = 0L,
    val profiles: List<AddressProfile> = emptyList(),
    val activeProfileId: String = AddressProfile.DEFAULT_ID,
    val compareQueues: List<String> = listOf("6.2", "3.1", "6.1"),
    val themeMode: String = "system",
    val dynamicColor: Boolean = true,
    val language: String = "uk",
    val notificationsEnabled: Boolean = true,
    val backgroundMode: String = BackgroundModes.BALANCED,
    val recentAddresses: List<RecentAddress> = emptyList(),
)

/**
 * Pure-JVM encoder/decoder for backup files. Encoding uses pretty-printed JSON
 * with defaults included; parsing is strict about the schema version and
 * sanitizes every restored value so a hand-edited or corrupted file can never
 * put preferences into an invalid state.
 */
object BackupManager {
    const val CURRENT_SCHEMA = 1
    const val DEFAULT_APP_VERSION = ""
    const val MAX_RECENT_ADDRESSES = 8
    const val MAX_COMPARE_QUEUES = 4
    const val MAX_APP_VERSION_LENGTH = 32
    const val MAX_QUEUE_NAME_LENGTH = 32
    const val MAX_RECENT_LABEL_LENGTH = AddressProfile.MAX_ADDRESS_LENGTH
    /** 2100-01-01T00:00:00Z; timestamps outside `0..MAX_REASONABLE_EPOCH_MS` normalize to `0L`. */
    const val MAX_REASONABLE_EPOCH_MS = 4_102_444_800_000L

    private val DEFAULT_COMPARE_QUEUES = listOf("6.2", "3.1", "6.1")
    private val ALLOWED_THEMES = setOf("system", "light", "dark")

    private val encodeJson: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }

    /** Strict parser used only to inspect the raw JSON shape before decoding. */
    private val strictJson: Json = Json

    /** Serializes [prefs] as a pretty-printed backup JSON document. */
    fun encode(
        prefs: UserPrefs,
        appVersion: String = DEFAULT_APP_VERSION,
        nowMs: Long = System.currentTimeMillis(),
    ): String = encodeJson.encodeToString(
        BackupPayload.serializer(),
        payloadFromPrefs(prefs, appVersion, nowMs),
    )

    /** Builds a sanitized [BackupPayload] snapshot from live preferences. */
    fun payloadFromPrefs(
        prefs: UserPrefs,
        appVersion: String = DEFAULT_APP_VERSION,
        nowMs: Long = System.currentTimeMillis(),
    ): BackupPayload {
        val sanitized = sanitizeProfiles(prefs.profiles)
        val profiles = sanitized.ifEmpty { listOf(prefs.activeProfile().sanitized()) }
        val active = profiles.firstOrNull { it.id == prefs.activeProfileId } ?: profiles.first()
        return BackupPayload(
            schemaVersion = CURRENT_SCHEMA,
            appVersion = sanitizeText(appVersion, MAX_APP_VERSION_LENGTH),
            createdAtMs = sanitizeTimestamp(nowMs),
            profiles = profiles,
            activeProfileId = active.id,
            compareQueues = sanitizeCompareQueues(prefs.compareQueues),
            themeMode = normalizeTheme(prefs.themeMode),
            dynamicColor = prefs.dynamicColor,
            language = AppLanguage.normalize(prefs.language),
            notificationsEnabled = prefs.notificationsEnabled,
            backgroundMode = BackgroundModes.normalize(prefs.backgroundMode),
            recentAddresses = sanitizeRecents(prefs.recentAddresses),
        )
    }

    /**
     * Parses and validates a backup document.
     *
     * Returns `null` when the input is not valid JSON, is not a JSON object,
     * has no explicit `schemaVersion == 1`, cannot be decoded, or contains no
     * usable profiles. All other fields are sanitized and filled with defaults
     * when missing or invalid.
     */
    fun parse(raw: String): BackupPayload? {
        val text = raw.trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return null
        val element = try {
            strictJson.parseToJsonElement(text)
        } catch (_: Throwable) {
            return null
        }
        if (element !is JsonObject) return null
        val schema = element["schemaVersion"] as? JsonPrimitive ?: return null
        if (schema.isString || schema.intOrNull != CURRENT_SCHEMA) return null
        val decoded = try {
            AppJson.decodeFromJsonElement(BackupPayload.serializer(), element)
        } catch (_: Throwable) {
            return null
        }
        if (decoded.schemaVersion != CURRENT_SCHEMA) return null
        val profiles = sanitizeProfiles(decoded.profiles)
        if (profiles.isEmpty()) return null
        val active = profiles.firstOrNull { it.id == decoded.activeProfileId } ?: profiles.first()
        return BackupPayload(
            schemaVersion = CURRENT_SCHEMA,
            appVersion = sanitizeText(decoded.appVersion, MAX_APP_VERSION_LENGTH),
            createdAtMs = sanitizeTimestamp(decoded.createdAtMs),
            profiles = profiles,
            activeProfileId = active.id,
            compareQueues = sanitizeCompareQueues(decoded.compareQueues),
            themeMode = normalizeTheme(decoded.themeMode),
            dynamicColor = decoded.dynamicColor,
            language = AppLanguage.normalize(decoded.language),
            notificationsEnabled = decoded.notificationsEnabled,
            backgroundMode = BackgroundModes.normalize(decoded.backgroundMode),
            recentAddresses = sanitizeRecents(decoded.recentAddresses),
        )
    }

    // -----------------------------------------------------------------------
    // Internal sanitizers (also keep encode() and parse() symmetric)
    // -----------------------------------------------------------------------

    private fun sanitizeProfiles(profiles: List<AddressProfile>): List<AddressProfile> =
        profiles.map { it.sanitized() }
            .distinctBy { it.id }
            .take(AddressProfile.MAX_PROFILES)

    private fun sanitizeCompareQueues(queues: List<String>): List<String> {
        val cleaned = queues.map { sanitizeText(it, MAX_QUEUE_NAME_LENGTH) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_COMPARE_QUEUES)
        return if (cleaned.size >= 2) cleaned else DEFAULT_COMPARE_QUEUES
    }

    private fun sanitizeRecents(recents: List<RecentAddress>): List<RecentAddress> = recents
        .map {
            it.copy(
                label = sanitizeText(it.label, MAX_RECENT_LABEL_LENGTH),
                queueName = sanitizeText(it.queueName, MAX_QUEUE_NAME_LENGTH),
                queueId = it.queueId.coerceAtLeast(0L),
                savedAt = sanitizeTimestamp(it.savedAt),
            )
        }
        .filter { it.label.isNotEmpty() && it.queueName.isNotEmpty() }
        .distinctBy { Triple(it.label, it.queueName, it.queueId) }
        .take(MAX_RECENT_ADDRESSES)

    private fun sanitizeText(value: String, maxLength: Int): String = truncateUtf16Safe(
        value
            .filter { ch -> ch.code >= 0x20 && ch.code != 0x7F }
            .trim(),
        maxLength,
    ).trimEnd()

    private fun sanitizeTimestamp(ms: Long): Long =
        if (ms in 0L..MAX_REASONABLE_EPOCH_MS) ms else 0L

    private fun normalizeTheme(mode: String): String {
        val normalized = mode.trim().lowercase(Locale.ROOT)
        return if (normalized in ALLOWED_THEMES) normalized else "system"
    }
}
