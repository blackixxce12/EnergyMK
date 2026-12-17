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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.RecentAddress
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
            val selectedQueue = prefs[Keys.selectedQueue]?.takeIf { it.isNotBlank() } ?: UserPrefs.DEFAULT_QUEUE
            val selectedQueueId = prefs[Keys.selectedQueueId] ?: 0L
            val storedProfiles = prefs[Keys.profiles]?.let(::decodeProfiles)
            // Migration from 1.0.0: no stored profiles yet -> synthesize one that
            // mirrors the selected queue. It gets persisted on the first write.
            val profiles = storedProfiles?.takeIf { it.isNotEmpty() }
                ?: listOf(AddressProfile.default(selectedQueue, selectedQueueId))
            val activeId = prefs[Keys.activeProfileId]
                ?.takeIf { id -> profiles.any { it.id == id } }
                ?: profiles.first().id
            UserPrefs(
                selectedQueue = selectedQueue,
                selectedQueueId = selectedQueueId,
                compareQueues = prefs[Keys.compareQueues]
                    ?.let(::decodeStringList)
                    ?.takeIf { it.size >= 2 }
                    ?: UserPrefs.DEFAULT_COMPARE,
                themeMode = prefs[Keys.themeMode] ?: "system",
                dynamicColor = prefs[Keys.dynamicColor] ?: true,
                recentAddresses = prefs[Keys.recentAddresses]
                    ?.let(::decodeRecents)
                    ?: emptyList(),
                language = AppLanguage.normalize(prefs[Keys.language]),
                notificationsEnabled = prefs[Keys.notificationsEnabled] ?: true,
                notificationPromptShown = prefs[Keys.notificationPromptShown] ?: false,
                profiles = profiles,
                activeProfileId = activeId,
                backgroundMode = BackgroundModes.normalize(prefs[Keys.backgroundMode]),
            )
        }

    suspend fun setSelectedQueue(name: String, id: Long) {
        // Both keys are written in one transaction so the flow never emits a
        // half-updated (old id, new name) pair.
        context.energyDataStore.edit {
            it[Keys.selectedQueue] = name
            it[Keys.selectedQueueId] = id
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
        val active = cleaned.firstOrNull { it.id == activeProfileId } ?: cleaned.first()
        val serialized = AppJson.encodeToString(ListSerializer(AddressProfile.serializer()), cleaned)
        context.energyDataStore.edit {
            it[Keys.profiles] = serialized
            it[Keys.activeProfileId] = active.id
            it[Keys.selectedQueue] = selectedQueue
            it[Keys.selectedQueueId] = selectedQueueId
        }
    }

    suspend fun setBackgroundMode(mode: String) {
        context.energyDataStore.edit { it[Keys.backgroundMode] = BackgroundModes.normalize(mode) }
    }

    suspend fun setCompareQueues(names: List<String>) {
        val serialized = AppJson.encodeToString(ListSerializer(String.serializer()), names)
        context.energyDataStore.edit { it[Keys.compareQueues] = serialized }
    }

    suspend fun setThemeMode(mode: String) {
        context.energyDataStore.edit { it[Keys.themeMode] = mode }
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
        // Read and write inside one edit to avoid losing concurrent updates.
        context.energyDataStore.edit { prefs ->
            val current = prefs[Keys.recentAddresses]?.let(::decodeRecents) ?: emptyList()
            // Deduplicate by the full address + queue pair so a house mapped to
            // two queues keeps both entries, and keep up to 8 recent items.
            val updated = (
                listOf(recent) + current.filterNot {
                    it.label == recent.label && it.queueName == recent.queueName && it.queueId == recent.queueId
                }
            ).take(8)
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
            compareQueues.distinct().take(4).ifEmpty { UserPrefs.DEFAULT_COMPARE },
        )
        context.energyDataStore.edit { prefs ->
            prefs[Keys.profiles] = serializedProfiles
            prefs[Keys.activeProfileId] = active.id
            prefs[Keys.selectedQueue] = active.queueName
            prefs[Keys.selectedQueueId] = active.queueId
            prefs[Keys.compareQueues] = serializedCompare
            prefs[Keys.themeMode] = if (themeMode in setOf("system", "light", "dark")) themeMode else "system"
            prefs[Keys.dynamicColor] = dynamicColor
            prefs[Keys.language] = AppLanguage.normalize(language)
            prefs[Keys.notificationsEnabled] = notificationsEnabled
            prefs[Keys.backgroundMode] = BackgroundModes.normalize(backgroundMode)
            if (recentAddresses != null) {
                prefs[Keys.recentAddresses] =
                    AppJson.encodeToString(ListSerializer(RecentAddress.serializer()), recentAddresses.take(8))
            }
        }
    }

    private fun decodeStringList(raw: String): List<String>? = try {
        AppJson.decodeFromString(ListSerializer(String.serializer()), raw)
    } catch (_: Throwable) {
        null
    }

    private fun decodeRecents(raw: String): List<RecentAddress>? = try {
        AppJson.decodeFromString(ListSerializer(RecentAddress.serializer()), raw)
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
}
