package ua.mk.energy.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.i18n.AppLanguage

private val Context.energyDataStore by preferencesDataStore(name = "energy_prefs")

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
) {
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
    }

    val flow: Flow<UserPrefs> = context.energyDataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { prefs ->
            UserPrefs(
                selectedQueue = prefs[Keys.selectedQueue]?.takeIf { it.isNotBlank() } ?: UserPrefs.DEFAULT_QUEUE,
                selectedQueueId = prefs[Keys.selectedQueueId] ?: 0L,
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
        val current = flow.first().recentAddresses
        // Deduplicate by the full address + queue pair so a house mapped to
        // two queues keeps both entries, and keep up to 8 recent items.
        val updated = (
            listOf(recent) + current.filterNot {
                it.label == recent.label && it.queueName == recent.queueName && it.queueId == recent.queueId
            }
        ).take(8)
        val serialized = AppJson.encodeToString(ListSerializer(RecentAddress.serializer()), updated)
        context.energyDataStore.edit { it[Keys.recentAddresses] = serialized }
    }

    suspend fun clearRecentAddresses() {
        context.energyDataStore.edit { it.remove(Keys.recentAddresses) }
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
}
