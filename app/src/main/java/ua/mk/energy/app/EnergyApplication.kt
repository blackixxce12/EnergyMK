package ua.mk.energy.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ua.mk.energy.app.data.EnergyRepository
import ua.mk.energy.app.data.UserPreferences
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.work.BackgroundWork

class EnergyApplication : Application() {
    lateinit var repository: EnergyRepository
        private set
    lateinit var preferences: UserPreferences
        private set

    override fun onCreate() {
        super.onCreate()
        repository = EnergyRepository(filesDir.absolutePath)
        preferences = UserPreferences(this)
        // Create/update the notification channel using the stored interface
        // language once DataStore has been read (there is no synchronous access
        // to preferences during Application.onCreate). Never overwrite an
        // existing channel with the hard-coded default before that read.
        // Non-destructive: keeps the periodic worker and only creates a boundary
        // chain if none is pending/running (a cold process start for a pending
        // boundary job must not cancel that very job).
        BackgroundWork.ensureScheduled(this)
        CoroutineScope(Dispatchers.IO).launch {
            val language = runCatching { preferences.flow.first().language }
                .getOrDefault(AppLanguage.UK)
            EnergyNotifications.createChannels(
                this@EnergyApplication,
                AppStrings.forLanguage(this@EnergyApplication, language),
            )
            // Reconciles the selected background mode (WorkManager / exact
            // alarms / foreground service) without cancelling pending work.
            BackgroundWork.syncMode(this@EnergyApplication)
        }
    }
}
