package ua.mk.energy.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.EnergyApp
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.EnergyTheme

class MainActivity : ComponentActivity() {
    private val viewModel: EnergyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        // Hold the splash until DataStore has emitted the stored language/theme,
        // so Russian-pref users never see a first frame of Ukrainian text.
        splash.setKeepOnScreenCondition { !viewModel.prefsLoaded.value }
        super.onCreate(savedInstanceState)
        // Process a notification/widget profile extra only for a fresh launch:
        // on rotation the Intent is redelivered and must not re-apply a stale profile.
        if (savedInstanceState == null) {
            viewModel.openProfileFromNotification(consumeProfileExtra(intent))
        }
        enableEdgeToEdge()
        setContent {
            val prefs by viewModel.prefs.collectAsStateWithLifecycle()
            // Ukrainian is the default; the chosen language is applied to all
            // Compose text immediately (no activity recreation needed).
            val strings = remember(prefs.language) {
                AppStrings.forLanguage(applicationContext, prefs.language)
            }
            CompositionLocalProvider(LocalAppStrings provides strings) {
                EnergyTheme(
                    themeMode = prefs.themeMode,
                    dynamicColor = prefs.dynamicColor,
                ) {
                    EnergyApp(viewModel)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.openProfileFromNotification(consumeProfileExtra(intent))
    }

    private fun consumeProfileExtra(intent: Intent?): String? {
        if (intent == null) return null
        val profileId = try {
            intent.getStringExtra(EnergyNotifications.EXTRA_PROFILE_ID)
        } catch (_: RuntimeException) {
            null
        }
        try {
            intent.removeExtra(EnergyNotifications.EXTRA_PROFILE_ID)
        } catch (_: RuntimeException) {
            // Malformed parcel extras must not crash launch/resume.
        }
        return profileId
    }
}
