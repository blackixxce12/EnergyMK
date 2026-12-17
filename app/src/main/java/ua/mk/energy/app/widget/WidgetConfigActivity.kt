@file:OptIn(ExperimentalMaterial3Api::class)

package ua.mk.energy.app.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.EnergyTheme

/**
 * Configuration screen shown when a widget is added or reconfigured (long-press
 * → Reconfigure). Lets the user pin an address profile (or follow the active
 * one), pick one of three colour schemes and choose a regular or compact size.
 *
 * The result is always RESULT_CANCELED unless the user taps Save, so back press
 * and up navigation leave the previous configuration untouched.
 */
class WidgetConfigActivity : ComponentActivity() {

    private var appWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.getIntExtra(
            AppWidgetManager.EXTRA_APPWIDGET_ID,
            AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        appWidgetId = widgetId
        // Default outcome for back press / process death before saving.
        setResult(RESULT_CANCELED)
        enableEdgeToEdge()

        val initialConfig = WidgetConfigStore.load(applicationContext, widgetId)
        setContent {
            WidgetConfigHost(
                app = application as? EnergyApplication,
                initialConfig = initialConfig,
                onSave = ::saveAndFinish,
                onCancel = { finish() },
            )
        }
    }

    private fun saveAndFinish(config: WidgetConfig) {
        val id = appWidgetId
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        WidgetConfigStore.save(applicationContext, id, config)
        WidgetUpdater.updateAll(applicationContext)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_OK, result)
        finish()
    }
}

@Composable
private fun WidgetConfigHost(
    app: EnergyApplication?,
    initialConfig: WidgetConfig,
    onSave: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    // While preferences are loading (or if the application class is unexpected)
    // show a small, theme-neutral loading indicator.
    if (app == null) {
        val fallback = remember { AppStrings.forLanguage(context, AppLanguage.UK) }
        CompositionLocalProvider(LocalAppStrings provides fallback) {
            EnergyTheme(themeMode = "system", dynamicColor = false) {
                ConfigLoadingScreen()
            }
        }
        return
    }
    val prefs by app.preferences.flow.collectAsStateWithLifecycle(initialValue = null)
    val current = prefs
    if (current == null) {
        val fallback = remember { AppStrings.forLanguage(context, AppLanguage.UK) }
        CompositionLocalProvider(LocalAppStrings provides fallback) {
            EnergyTheme(themeMode = "system", dynamicColor = false) {
                ConfigLoadingScreen()
            }
        }
        return
    }
    val strings = remember(current.language) {
        AppStrings.forLanguage(context.applicationContext ?: context, current.language)
    }
    CompositionLocalProvider(LocalAppStrings provides strings) {
        EnergyTheme(
            themeMode = current.themeMode,
            dynamicColor = current.dynamicColor,
        ) {
            WidgetConfigScreen(
                prefs = current,
                initialConfig = initialConfig,
                onSave = onSave,
                onCancel = onCancel,
            )
        }
    }
}

@Composable
private fun ConfigLoadingScreen() {
    val s = LocalAppStrings.current
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(36.dp)
                    .semantics { contentDescription = s.raw(R.string.widget_cfg_loading) },
                strokeWidth = 3.dp,
            )
        }
    }
}

@Composable
private fun WidgetConfigScreen(
    prefs: UserPrefs,
    initialConfig: WidgetConfig,
    onSave: (WidgetConfig) -> Unit,
    onCancel: () -> Unit,
) {
    val s = LocalAppStrings.current
    // "" means "follow the active address profile" (targetProfileId = null).
    var selectedProfileKey by rememberSaveable {
        mutableStateOf(
            initialConfig.targetProfileId
                ?.takeIf { id -> prefs.profiles.any { it.id == id } }
                .orEmpty(),
        )
    }
    var colorScheme by rememberSaveable {
        mutableStateOf(WidgetConfig.normalizeColorScheme(initialConfig.colorScheme))
    }
    var size by rememberSaveable {
        mutableStateOf(WidgetConfig.normalizeSize(initialConfig.size))
    }

    val activeProfile = prefs.activeProfile()
    val activeName = profileDisplayName(activeProfile, s)

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = s.raw(R.string.widget_cfg_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        MsIcon(
                            R.drawable.ic_ms_close,
                            contentDescription = s.raw(R.string.widget_cfg_close),
                            modifier = Modifier.size(24.dp),
                        )
                    }
                },
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Button(
                        onClick = {
                            onSave(
                                WidgetConfig(
                                    targetProfileId = selectedProfileKey.takeIf { it.isNotEmpty() },
                                    colorScheme = colorScheme,
                                    size = size,
                                ).sanitized(),
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = s.raw(R.string.widget_cfg_save),
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = s.actionCancel,
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "subtitle") {
                Text(
                    text = s.raw(R.string.widget_cfg_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item(key = "address") {
                ConfigSection(
                    icon = R.drawable.ic_ms_home,
                    title = s.raw(R.string.widget_cfg_section_address),
                    subtitle = s.raw(R.string.widget_cfg_section_address_hint),
                ) {
                    OptionRow(
                        selected = selectedProfileKey.isEmpty(),
                        onClick = { selectedProfileKey = "" },
                        title = s.raw(R.string.widget_cfg_follow_active),
                        subtitle = s.raw(R.string.widget_cfg_follow_active_subtitle, activeName),
                        leading = {
                            LeadingSlot {
                                MsIcon(
                                    R.drawable.ic_ms_home,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )
                    prefs.profiles.forEach { profile ->
                        val displayName = profileDisplayName(profile, s)
                        OptionRow(
                            selected = selectedProfileKey == profile.id,
                            onClick = { selectedProfileKey = profile.id },
                            title = "$displayName · " + s.raw(
                                R.string.widget_cfg_queue_option,
                                profile.queueName,
                            ),
                            subtitle = profile.addressLabel.takeIf { it.isNotBlank() },
                            leading = {
                                LeadingSlot {
                                    Box(
                                        modifier = Modifier
                                            .size(12.dp)
                                            .clip(CircleShape)
                                            .background(Color(ProfilePalette.colorArgb(profile.colorIndex))),
                                    )
                                }
                            },
                        )
                    }
                }
            }

            item(key = "color") {
                ConfigSection(
                    icon = R.drawable.ic_ms_palette,
                    title = s.raw(R.string.widget_cfg_section_color),
                    subtitle = s.raw(R.string.widget_cfg_section_color_hint),
                ) {
                    val colorOptions = listOf(
                        Triple(
                            WidgetConfig.COLOR_NAVY,
                            R.string.widget_cfg_color_navy,
                            R.string.widget_cfg_color_navy_desc,
                        ),
                        Triple(
                            WidgetConfig.COLOR_LIGHT,
                            R.string.widget_cfg_color_light,
                            R.string.widget_cfg_color_light_desc,
                        ),
                        Triple(
                            WidgetConfig.COLOR_ACCENT,
                            R.string.widget_cfg_color_accent,
                            R.string.widget_cfg_color_accent_desc,
                        ),
                    )
                    colorOptions.forEach { (key, titleRes, descRes) ->
                        OptionRow(
                            selected = colorScheme == key,
                            onClick = { colorScheme = key },
                            title = s.raw(titleRes),
                            subtitle = s.raw(descRes),
                        )
                    }
                }
            }

            item(key = "size") {
                ConfigSection(
                    icon = R.drawable.ic_ms_tune,
                    title = s.raw(R.string.widget_cfg_section_size),
                    subtitle = s.raw(R.string.widget_cfg_section_size_hint),
                ) {
                    OptionRow(
                        selected = size == WidgetConfig.SIZE_REGULAR,
                        onClick = { size = WidgetConfig.SIZE_REGULAR },
                        title = s.raw(R.string.widget_cfg_size_regular),
                        subtitle = s.raw(R.string.widget_cfg_size_regular_desc),
                    )
                    OptionRow(
                        selected = size == WidgetConfig.SIZE_COMPACT,
                        onClick = { size = WidgetConfig.SIZE_COMPACT },
                        title = s.raw(R.string.widget_cfg_size_compact),
                        subtitle = s.raw(R.string.widget_cfg_size_compact_desc),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = s.raw(R.string.widget_cfg_size_helper),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfigSection(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun OptionRow(
    selected: Boolean,
    onClick: () -> Unit,
    title: String,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.RadioButton,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        if (leading != null) {
            Spacer(Modifier.width(4.dp))
            leading()
            Spacer(Modifier.width(8.dp))
        } else {
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
    }
}

/** Fixed-width leading slot so profile dots and icons align with plain rows. */
@Composable
private fun LeadingSlot(content: @Composable () -> Unit) {
    Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        content()
    }
}

private fun profileDisplayName(profile: AddressProfile, s: AppStrings): String =
    profile.name.trim().ifBlank { s.raw(R.string.widget_cfg_default_profile_name) }
