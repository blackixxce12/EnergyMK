package ua.mk.energy.app.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.MAX_REASONABLE_EPOCH_MS
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.stripAsciiControlChars
import ua.mk.energy.app.core.truncateUtf16Safe
import ua.mk.energy.app.i18n.AppLanguage

private val Context.energyDataStore by preferencesDataStore(
    name = "energy_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class UserPrefs(
    val selectedQueue: String = DEFAULT_QUEUE,
    /** 0 means "not stored yet" — resolve by [selectedQueue] name (default 6.2). */
    val selectedQueueId: Long = 0L,
    val compareQueues: List<String> = DEFAULT_COMPARE,
    val themeMode: String = "system",
    val dynamicColor: Boolean = true,
    val recentAddresses: List<RecentAddress> = emptyList(),
    /** Interface language: "uk" (default) or "ru". */
    val language: String = AppLanguage.UK,
    val notificationsEnabled: Boolean = true,
    val notificationPromptShown: Boolean = false,
    /** Saved addresses. Never empty: the synthetic default mirrors 1.0.0 prefs. */
    val profiles: List<AddressProfile> = listOf(AddressProfile.default()),
    val activeProfileId: String = AddressProfile.DEFAULT_ID,
    /** One of [BackgroundModes.BALANCED], [BackgroundModes.EXACT], [BackgroundModes.FOREGROUND]. */
    val backgroundMode: String = BackgroundModes.BALANCED,
) {
    /** The active profile, falling back to the first stored profile. */
    fun activeProfile(): AddressProfile =
        profiles.firstOrNull { it.id == activeProfileId }
            ?: profiles.firstOrNull()
            ?: AddressProfile.default(selectedQueue, selectedQueueId)

    fun profileById(id: String?): AddressProfile? =
        if (id == null) null else profiles.firstOrNull { it.id == id }

    companion object {
        const val DEFAULT_QUEUE = "6.2"
        val DEFAULT_COMPARE = listOf("6.2", "3.1", "6.1")
    }
}

class UserPreferences(private val context: Context) {

    private object Keys {
        val selectedQueue = stringPreferencesKey("selected_queue")
        val selectedQueueId = longPreferencesKey("selected_queue_id")
        val compareQueues = stringPreferencesKey("compare_queues")
        val themeMode = stringPreferencesKey("theme_mode")
        val dynamicColor = booleanPreferencesKey("dynamic_color")
        val recentAddresses = stringPreferencesKey("recent_addresses")
        val language = stringPreferencesKey("language")
        val notificationsEnabled = booleanPreferencesKey("notifications_enabled")
        val notificationPromptShown = booleanPreferencesKey("notification_prompt_shown")
        val profiles = stringPreferencesKey("address_profiles")
        val activeProfileId = stringPreferencesKey("active_profile_id")
        val backgroundMode = stringPreferencesKey("background_mode")
    }

    val flow: Flow<UserPrefs> = context.energyDataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            val selectedQueue = normalizeQueueName(prefs[Keys.selectedQueue]) ?: UserPrefs.DEFAULT_QUEUE
            val selectedQueueId = (prefs[Keys.selectedQueueId] ?: 0L).coerceAtLeast(0L)
            val storedProfiles = prefs[Keys.profiles]?.let(::decodeProfiles)
            // Migration from 1.0.0: no stored profiles yet -> synthesize one that
            // mirrors the selected queue. It gets persisted on the first write.
            val profiles = storedProfiles?.takeIf { it.isNotEmpty() }
                ?: listOf(AddressProfile.default(selectedQueue, selectedQueueId).sanitized())
            val activeId = prefs[Keys.activeProfileId]
                ?.takeIf { id -> profiles.any { it.id == id } }
                ?: profiles.first().id
            UserPrefs(
                selectedQueue = selectedQueue,
                selectedQueueId = selectedQueueId,
                compareQueues = normalizeCompareQueues(prefs[Keys.compareQueues]?.let(::decodeStringList)),
                themeMode = normalizeThemeMode(prefs[Keys.themeMode]),
                dynamicColor = prefs[Keys.dynamicColor] ?: true,
                recentAddresses = sanitizeRecents(prefs[Keys.recentAddresses]?.let(::decodeRecents)),
                language = AppLanguage.normalize(prefs[Keys.language]),
                notificationsEnabled = prefs[Keys.notificationsEnabled] ?: true,
                notificationPromptShown = prefs[Keys.notificationPromptShown] ?: false,
                profiles = profiles,
                activeProfileId = activeId,
                backgroundMode = BackgroundModes.normalize(prefs[Keys.backgroundMode]),
            )
        }

    suspend fun setSelectedQueue(name: String, id: Long) {
        val cleanName = normalizeQueueName(name) ?: UserPrefs.DEFAULT_QUEUE
        val cleanId = id.coerceAtLeast(0L)
        // Update both the legacy queue keys and the active profile atomically so
        // the flow never emits a half-updated or desynced pair.
        context.energyDataStore.edit { prefs ->
            val existing = prefs[Keys.profiles]?.let(::decodeProfiles)?.takeIf { it.isNotEmpty() }
                ?: listOf(AddressProfile.default(cleanName, cleanId).sanitized())
            val activeId = prefs[Keys.activeProfileId]
                ?.takeIf { candidate -> existing.any { it.id == candidate } }
                ?: existing.first().id
            val updated = existing.map { profile ->
                if (profile.id == activeId) {
                    profile.copy(queueName = cleanName, queueId = cleanId).sanitized()
                } else {
                    profile
                }
            }
            prefs[Keys.profiles] = AppJson.encodeToString(ListSerializer(AddressProfile.serializer()), updated)
            prefs[Keys.activeProfileId] = activeId
            prefs[Keys.selectedQueue] = cleanName
            prefs[Keys.selectedQueueId] = cleanId
        }
    }

    /**
     * Atomically persists profiles together with the active profile and the
     * legacy single-queue selection. Blank input is rejected to keep at least
     * one profile.
     */
    suspend fun persistProfiles(
        profiles: List<AddressProfile>,
        activeProfileId: String,
        selectedQueue: String,
        selectedQueueId: Long,
    ) {
        val cleaned = profiles.map { it.sanitized() }.distinctBy { it.id }.take(AddressProfile.MAX_PROFILES)
        if (cleaned.isEmpty()) return
        val matched = cleaned.firstOrNull { it.id == activeProfileId }
        val active = matched ?: cleaned.first()
        val queueToWrite = if (matched == null) {
            active.queueName
        } else {
            normalizeQueueName(selectedQueue) ?: active.queueName
        }
        val queueIdToWrite = if (matched == null) {
            active.queueId
        } else {
            selectedQueueId.coerceAtLeast(0L)
        }
        val serialized = AppJson.encodeToString(ListSerializer(AddressProfile.serializer()), cleaned)
        context.energyDataStore.edit {
            it[Keys.profiles] = serialized
            it[Keys.activeProfileId] = active.id
            it[Keys.selectedQueue] = queueToWrite
            it[Keys.selectedQueueId] = queueIdToWrite
        }
    }

    suspend fun setBackgroundMode(mode: String) {
        context.energyDataStore.edit { it[Keys.backgroundMode] = BackgroundModes.normalize(mode) }
    }

    suspend fun setCompareQueues(names: List<String>) {
        val normalized = normalizeCompareQueues(names)
        val serialized = AppJson.encodeToString(ListSerializer(String.serializer()), normalized)
        context.energyDataStore.edit { it[Keys.compareQueues] = serialized }
    }

    suspend fun setThemeMode(mode: String) {
        context.energyDataStore.edit { it[Keys.themeMode] = normalizeThemeMode(mode) }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.energyDataStore.edit { it[Keys.dynamicColor] = enabled }
    }

    suspend fun setLanguage(language: String) {
        context.energyDataStore.edit { it[Keys.language] = AppLanguage.normalize(language) }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.energyDataStore.edit { it[Keys.notificationsEnabled] = enabled }
    }

    suspend fun setNotificationPromptShown(shown: Boolean) {
        context.energyDataStore.edit { it[Keys.notificationPromptShown] = shown }
    }

    suspend fun addRecentAddress(recent: RecentAddress) {
        val clean = sanitizeRecent(recent) ?: return
        // Read and write inside one edit to avoid losing concurrent updates.
        context.energyDataStore.edit { prefs ->
            val current = sanitizeRecents(prefs[Keys.recentAddresses]?.let(::decodeRecents))
            // Deduplicate by the full address + queue pair so a house mapped to
            // two queues keeps both entries, and keep up to 8 recent items.
            val updated = sanitizeRecents(listOf(clean) + current)
            prefs[Keys.recentAddresses] =
                AppJson.encodeToString(ListSerializer(RecentAddress.serializer()), updated)
        }
    }

    suspend fun clearRecentAddresses() {
        context.energyDataStore.edit { it.remove(Keys.recentAddresses) }
    }

    /**
     * Atomically replaces user settings from a validated backup. Notification
     * dedupe state is intentionally kept elsewhere and left untouched by a restore.
     */
    suspend fun restoreState(
        profiles: List<AddressProfile>,
        activeProfileId: String,
        compareQueues: List<String>,
        themeMode: String,
        dynamicColor: Boolean,
        language: String,
        notificationsEnabled: Boolean,
        backgroundMode: String,
        recentAddresses: List<RecentAddress>? = null,
    ) {
        val cleaned = profiles.map { it.sanitized() }.distinctBy { it.id }.take(AddressProfile.MAX_PROFILES)
        if (cleaned.isEmpty()) return
        val active = cleaned.firstOrNull { it.id == activeProfileId } ?: cleaned.first()
        val serializedProfiles = AppJson.encodeToString(ListSerializer(AddressProfile.serializer()), cleaned)
        val serializedCompare = AppJson.encodeToString(
            ListSerializer(String.serializer()),
            normalizeCompareQueues(compareQueues),
        )
        context.energyDataStore.edit { prefs ->
            prefs[Keys.profiles] = serializedProfiles
            prefs[Keys.activeProfileId] = active.id
            prefs[Keys.selectedQueue] = active.queueName
            prefs[Keys.selectedQueueId] = active.queueId
            prefs[Keys.compareQueues] = serializedCompare
            prefs[Keys.themeMode] = normalizeThemeMode(themeMode)
            prefs[Keys.dynamicColor] = dynamicColor
            prefs[Keys.language] = AppLanguage.normalize(language)
            prefs[Keys.notificationsEnabled] = notificationsEnabled
            prefs[Keys.backgroundMode] = BackgroundModes.normalize(backgroundMode)
            if (recentAddresses != null) {
                prefs[Keys.recentAddresses] =
                    AppJson.encodeToString(
                        ListSerializer(RecentAddress.serializer()),
                        sanitizeRecents(recentAddresses),
                    )
            }
        }
    }

    private fun decodeStringList(raw: String): List<String>? = try {
        AppJson.decodeFromString(ListSerializer(String.serializer()), raw)
    } catch (_: Throwable) {
        null
    }

    private fun decodeRecents(raw: String): List<RecentAddress>? = try {
        sanitizeRecents(AppJson.decodeFromString(ListSerializer(RecentAddress.serializer()), raw))
    } catch (_: Throwable) {
        null
    }

    private fun decodeProfiles(raw: String): List<AddressProfile>? = try {
        AppJson.decodeFromString(ListSerializer(AddressProfile.serializer()), raw)
            .map { it.sanitized() }
            .distinctBy { it.id }
            .take(AddressProfile.MAX_PROFILES)
    } catch (_: Throwable) {
        null
    }

    private companion object {
        const val MAX_COMPARE_QUEUES = 4
        const val MAX_RECENT_ADDRESSES = 8
        val ALLOWED_THEMES = setOf("system", "light", "dark")

        fun normalizeQueueName(raw: String?): String? =
            truncateUtf16Safe(stripAsciiControlChars(raw.orEmpty()).trim(), AddressProfile.MAX_QUEUE_NAME_LENGTH)
                .ifBlank { null }

        fun normalizeThemeMode(mode: String?): String {
            val normalized = mode?.trim()?.lowercase(Locale.ROOT)
            return if (normalized != null && normalized in ALLOWED_THEMES) normalized else "system"
        }

        fun normalizeCompareQueues(queues: List<String>?): List<String> {
            val cleaned = queues.orEmpty()
                .mapNotNull(::normalizeQueueName)
                .distinct()
                .take(MAX_COMPARE_QUEUES)
            return if (cleaned.size >= 2) cleaned else UserPrefs.DEFAULT_COMPARE
        }

        fun sanitizeRecent(recent: RecentAddress): RecentAddress? {
            val label = truncateUtf16Safe(
                stripAsciiControlChars(recent.label).trim(),
                AddressProfile.MAX_ADDRESS_LENGTH,
            )
            val queueName = normalizeQueueName(recent.queueName) ?: return null
            if (label.isEmpty()) return null
            return recent.copy(
                label = label,
                queueName = queueName,
                queueId = recent.queueId.coerceAtLeast(0L),
                savedAt = recent.savedAt.coerceIn(0L, MAX_REASONABLE_EPOCH_MS),
            )
        }

        fun sanitizeRecents(recents: List<RecentAddress>?): List<RecentAddress> = recents.orEmpty()
            .mapNotNull(::sanitizeRecent)
            .distinctBy { Triple(it.label, it.queueName, it.queueId) }
            .take(MAX_RECENT_ADDRESSES)
    }
}
