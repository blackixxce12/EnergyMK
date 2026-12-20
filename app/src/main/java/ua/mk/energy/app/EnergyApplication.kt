package ua.mk.energy.app

import android.app.Application
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.mk.energy.app.data.EnergyRepository
import ua.mk.energy.app.data.UserPreferences
import ua.mk.energy.app.history.ScheduleHistoryStore
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.work.BackgroundWork

class EnergyApplication : Application() {
    lateinit var repository: EnergyRepository
        private set
    lateinit var preferences: UserPreferences
        private set
    val historyStore: ScheduleHistoryStore by lazy { ScheduleHistoryStore(this) }

    private val appScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> },
    )

    override fun onCreate() {
        super.onCreate()
        repository = EnergyRepository(filesDir.absolutePath)
        preferences = UserPreferences(this)
        // Create/update the notification channel using the stored interface
        // language once DataStore has been read (there is no synchronous access
        // to preferences during Application.onCreate). Never overwrite an
        // existing channel with the hard-coded default before that read.
        appScope.launch {
            val language = try {
                preferences.flow.first().language
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                AppLanguage.UK
            }
            val strings = try {
                AppStrings.forLanguage(this@EnergyApplication, language)
            } catch (_: Throwable) {
                null
            }
            if (strings != null) {
                EnergyNotifications.createChannels(this@EnergyApplication, strings)
            }
            // Single startup entry point: reconciles the selected background mode
            // (WorkManager / exact alarms / foreground service) without cancelling
            // pending work or double-scheduling the boundary chain on cold start.
            BackgroundWork.syncMode(this@EnergyApplication)
        }
    }
}
