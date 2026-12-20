@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.queueTypeLabel
import ua.mk.energy.app.core.queueTypeSectionTitle
import ua.mk.energy.app.core.transportLabel
import ua.mk.energy.app.i18n.AppLanguage
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.AppTab
import ua.mk.energy.app.ui.DataState
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.ProfileColorDot
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

private fun notificationsAllowedBySystem(context: Context): Boolean {
    val permissionGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    return permissionGranted &&
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        !EnergyNotifications.isChannelBlocked(context)
}

private fun moreOpenAppNotificationSettings(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Throwable) {
        try {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:${context.packageName}".toUri()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        } catch (_: Throwable) {
            // No settings activity available; the warning text stays visible.
        }
    }
}

@Composable
fun MoreScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val latestStrings = rememberUpdatedState(s)
    val context = LocalContext.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val data = dataState.data ?: return
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val selectedQueueName by viewModel.selectedQueueName.collectAsStateWithLifecycle()
    val selectedQueueId by viewModel.selectedQueueId.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)
    val uriHandler = LocalUriHandler.current
    var unavailableQueue by remember { mutableStateOf<QueueInfo?>(null) }

    var systemNotificationsAllowed by remember { mutableStateOf(notificationsAllowedBySystem(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        systemNotificationsAllowed = notificationsAllowedBySystem(context)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        systemNotificationsAllowed = notificationsAllowedBySystem(context)
        if (systemNotificationsAllowed) {
            viewModel.setNotificationsEnabled(true)
        } else {
            viewModel.postMessage(latestStrings.value.notificationsPermissionDenied)
        }
    }
    val notificationsEffective = prefs.notificationsEnabled && systemNotificationsAllowed

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "profiles") {
            ProfilesHubCard(
                prefs = prefs,
                onOpen = { viewModel.openSubScreen(AppSubScreen.PROFILES) },
            )
        }
        item(key = "appearance") {
            AppearanceCard(
                themeMode = prefs.themeMode,
                dynamicColor = prefs.dynamicColor,
                onThemeMode = { viewModel.setThemeMode(it) },
                onDynamicColor = { viewModel.setDynamicColor(it) },
            )
        }
        item(key = "language") {
            LanguageCard(
                language = prefs.language,
                onLanguage = { viewModel.setLanguage(it) },
            )
        }
        item(key = "notifications") {
            NotificationsCard(
                checked = notificationsEffective,
                permissionGranted = systemNotificationsAllowed,
                onToggle = { enable ->
                    if (!enable) {
                        viewModel.setNotificationsEnabled(false)
                    } else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.POST_NOTIFICATIONS,
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else if (!NotificationManagerCompat.from(context).areNotificationsEnabled() ||
                        EnergyNotifications.isChannelBlocked(context)
                    ) {
                        viewModel.postMessage(s.notificationsPermissionDenied)
                    } else {
                        viewModel.setNotificationsEnabled(true)
                    }
                },
                onTest = { viewModel.sendTestNotification() },
                onOpenRules = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_SETTINGS) },
                onOpenHistory = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_HISTORY) },
                onOpenSystemSettings = { moreOpenAppNotificationSettings(context) },
            )
        }
        item(key = "background") {
            HubCard(
                icon = R.drawable.ic_ms_schedule,
                iconContainer = MaterialTheme.colorScheme.secondaryContainer,
                iconTint = MaterialTheme.colorScheme.onSecondaryContainer,
                title = s.raw(R.string.more_background_title),
                subtitle = s.raw(R.string.more_background_subtitle),
                onClick = { viewModel.openSubScreen(AppSubScreen.BACKGROUND_MODE) },
            )
        }
        item(key = "export") {
            HubCard(
                icon = R.drawable.ic_ms_calendar_month,
                iconContainer = MaterialTheme.colorScheme.tertiaryContainer,
                iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                title = s.raw(R.string.more_export_title),
                subtitle = s.raw(R.string.more_export_subtitle),
                onClick = { viewModel.openSubScreen(AppSubScreen.EXPORT_BACKUP) },
            )
        }
        item(key = "widgets") {
            WidgetsHintCard()
        }
        item(key = "data") {
            DataCard(
                data = data,
                dataState = dataState,
                nowMs = coarseNow.epochMs,
                onRefresh = { viewModel.refresh(true) },
                onOpenDiagnostics = { viewModel.openSubScreen(AppSubScreen.DIAGNOSTICS) },
                onOpenSite = {
                    try {
                        uriHandler.openUri("https://off.energy.mk.ua/")
                    } catch (_: Throwable) {
                        // No browser available — the source URL is also shown as text above.
                    }
                },
            )
        }
        item(key = "directory") {
            QueueDirectoryCard(
                queues = data.queues,
                selectedQueueId = selectedQueueId,
                selectedQueueName = selectedQueueName,
                onOpenQueue = { queue ->
                    viewModel.selectQueueById(queue.id)
                    viewModel.selectTab(AppTab.SCHEDULE)
                },
                onUnavailableQueue = { queue -> unavailableQueue = queue },
            )
        }
        item(key = "about") {
            AboutCard(appVersion = viewModel.appVersion, queueName = selectedQueueName)
        }
        item(key = "more-footer") {
            Text(
                text = s.moreFooter,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }
    }

    val blocked = unavailableQueue
    if (blocked != null) {
        AlertDialog(
            onDismissRequest = { unavailableQueue = null },
            title = { Text(s.addrUnavailableTitle) },
            text = {
                Text(
                    text = s.moreUnavailableText(blocked.name, queueTypeLabel(s, blocked.type)),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { unavailableQueue = null }) { Text(s.actionOk) }
            },
        )
    }
}

@Composable
private fun AppearanceCard(
    themeMode: String,
    dynamicColor: Boolean,
    onThemeMode: (String) -> Unit,
    onDynamicColor: (Boolean) -> Unit,
) {
    val s = LocalAppStrings.current
    val modes = listOf("system" to s.themeSystem, "light" to s.themeLight, "dark" to s.themeDark)
    val selectedIndex = modes.indexOfFirst { it.first == themeMode }.coerceAtLeast(0)
    // Radio rows kick in at 125% so three segments never clip their labels.
    val largeFont = LocalDensity.current.fontScale >= 1.25f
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
                    R.drawable.ic_ms_palette,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.appearanceTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.appearanceSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (largeFont) {
            // At large font scales three segments cannot fit on a phone width;
            // switch to full-width radio rows with no truncation.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            ) {
                modes.forEachIndexed { index, (modeKey, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = index == selectedIndex,
                                onClick = { onThemeMode(modeKey) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = index == selectedIndex, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                modes.forEachIndexed { index, (_, label) ->
                    SegmentedButton(
                        selected = index == selectedIndex,
                        onClick = { onThemeMode(modes[index].first) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = dynamicColor && dynamicSupported,
                    enabled = dynamicSupported,
                    role = Role.Switch,
                    onValueChange = onDynamicColor,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.dynamicColorsTitle,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (dynamicSupported) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (dynamicSupported) {
                        s.dynamicColorsText
                    } else {
                        s.dynamicColorsUnavailable
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (dynamicSupported) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
                    },
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = dynamicColor && dynamicSupported,
                onCheckedChange = null,
                enabled = dynamicSupported,
            )
        }
    }
}

@Composable
private fun LanguageCard(
    language: String,
    onLanguage: (String) -> Unit,
) {
    val s = LocalAppStrings.current
    val options = listOf(AppLanguage.UK to s.languageUk, AppLanguage.RU to s.languageRu)
    val normalized = AppLanguage.normalize(language)
    val selectedIndex = options.indexOfFirst { it.first == normalized }.coerceAtLeast(0)
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_language,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.languageTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.languageSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (largeFont) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
            ) {
                options.forEachIndexed { index, (langKey, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = index == selectedIndex,
                                onClick = { onLanguage(langKey) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = index == selectedIndex, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                options.forEachIndexed { index, (langKey, label) ->
                    SegmentedButton(
                        selected = index == selectedIndex,
                        onClick = { onLanguage(langKey) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationsCard(
    checked: Boolean,
    permissionGranted: Boolean,
    onToggle: (Boolean) -> Unit,
    onTest: () -> Unit,
    onOpenRules: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSystemSettings: () -> Unit,
) {
    val s = LocalAppStrings.current
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_notifications,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.notificationsTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.notificationsSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = checked,
                    role = Role.Switch,
                    onValueChange = onToggle,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = s.notificationsToggleText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = checked,
                onCheckedChange = null,
            )
        }
        if (!permissionGranted) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = s.notificationsPermissionDenied,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onOpenSystemSettings,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(s.raw(R.string.exp_open_settings))
            }
        }
        Spacer(Modifier.height(10.dp))
        FilledTonalButton(
            onClick = onTest,
            enabled = checked,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MsIcon(R.drawable.ic_ms_notifications, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = s.notificationsTest,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenRules,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(R.drawable.ic_ms_tune, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.more_notif_rules_button),
                    maxLines = 3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            OutlinedButton(
                onClick = onOpenHistory,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(R.drawable.ic_ms_history, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.more_notif_history_button),
                    maxLines = 3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

@Composable
private fun ProfilesHubCard(
    prefs: ua.mk.energy.app.data.UserPrefs,
    onOpen: () -> Unit,
) {
    val s = LocalAppStrings.current
    val active = prefs.activeProfile()
    val activeName = active.name.ifBlank { s.raw(R.string.prof_default_name) }
    EnergyCard(onClick = onOpen) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_location_on_fill,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.raw(R.string.more_profiles_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.raw(R.string.more_profiles_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MsIcon(
                R.drawable.ic_ms_chevron_right,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            prefs.profiles.take(5).forEach { profile ->
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (profile.id == active.id) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (profile.id == active.id) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        ProfileColorDot(profile.colorIndex, size = 9.dp)
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = profile.name.ifBlank { s.raw(R.string.prof_default_name) } + " · " + profile.queueName,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            fontWeight = if (profile.id == active.id) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = s.raw(R.string.more_active_profile, activeName) + " · " + s.raw(R.string.more_profiles_count, prefs.profiles.size),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HubCard(
    icon: Int,
    iconContainer: androidx.compose.ui.graphics.Color,
    iconTint: androidx.compose.ui.graphics.Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    EnergyCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(iconContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = iconTint)
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(6.dp))
            MsIcon(
                R.drawable.ic_ms_chevron_right,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WidgetsHintCard() {
    val s = LocalAppStrings.current
    EnergyCard {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_calendar_month,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.widgetsTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    s.raw(R.string.more_widgets_v11),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DataCard(
    data: AppData,
    dataState: DataState,
    nowMs: Long,
    onRefresh: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSite: () -> Unit,
) {
    val s = LocalAppStrings.current
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    val viaChip: Triple<String, androidx.compose.ui.graphics.Color, androidx.compose.ui.graphics.Color> = when {
        dataState.transport == "cache" -> Triple(
            s.chipCache,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        data.transport == "direct" -> Triple(
            s.chipDirect,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        else -> Triple(
            s.chipRelay,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_cloud_done,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        s.dataTitle,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = viaChip.second,
                        contentColor = viaChip.third,
                    ) {
                        Text(
                            viaChip.first,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    s.dataSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        val channelText = if (dataState.transport == "cache") {
            s.dataChannelCache(transportLabel(s, data.transport))
        } else {
            transportLabel(s, dataState.transport)
        }
        val publishedDates = data.days.filter { it.hasSchedule }.joinToString(", ") { it.dateLabel }
        InfoRow(s.infoSource, "off.energy.mk.ua")
        InfoRow(s.infoChannel, channelText)
        InfoRow(s.infoUpdated, s.byKyivTime(KyivTime.formatTimeShort(data.fetchedAt)))
        InfoRow(
            s.infoReference,
            s.byKyivTime(KyivTime.formatTimeShort(data.referenceFetchedAt.ifBlank { data.fetchedAt })),
        )
        InfoRow(
            s.infoRevision,
            data.revisionAt?.let { s.byKyivTime(KyivTime.formatTimeShort(it)) } ?: s.noDataDash,
        )
        InfoRow(s.infoDates, publishedDates.ifBlank { s.infoNoPublished })
        InfoRow(s.infoTimezone, "Europe/Kyiv · ${KyivTime.utcOffsetLabel(nowMs)}")
        val deviceZone = java.time.ZoneId.systemDefault()
        InfoRow(s.infoDevice, "${deviceZone.id} · ${KyivTime.utcOffsetLabel(nowMs, deviceZone)}")

        Spacer(Modifier.height(10.dp))
        val refreshButton: @Composable (Modifier) -> Unit = { btnModifier ->
            FilledTonalButton(
                onClick = onRefresh,
                enabled = !dataState.refreshing,
                modifier = btnModifier,
            ) {
                if (dataState.refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                } else {
                    MsIcon(R.drawable.ic_ms_refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (dataState.refreshing) s.actionRefreshing else s.actionUpdate,
                    maxLines = if (largeFont) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
        val siteButton: @Composable (Modifier) -> Unit = { btnModifier ->
            OutlinedButton(onClick = onOpenSite, modifier = btnModifier) {
                MsIcon(R.drawable.ic_ms_open_in_new, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.actionSite, textAlign = TextAlign.Center)
            }
        }
        if (largeFont) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                refreshButton(Modifier.fillMaxWidth())
                siteButton(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                refreshButton(Modifier.weight(1f))
                siteButton(Modifier)
            }
        }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onOpenDiagnostics,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MsIcon(R.drawable.ic_ms_info, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(s.raw(R.string.more_diag_title), fontWeight = FontWeight.SemiBold)
        }

        if (data.warnings.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MsIcon(
                            R.drawable.ic_ms_info,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(s.dataNotesTitle, style = MaterialTheme.typography.titleSmall)
                    }
                    Spacer(Modifier.height(4.dp))
                    data.warnings.forEach { warning ->
                        Text(
                            text = "• ${s.localizeDataWarning(warning)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.40f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.60f),
        )
    }
}

@Composable
private fun QueueDirectoryCard(
    queues: List<QueueInfo>,
    selectedQueueId: Long,
    selectedQueueName: String,
    onOpenQueue: (QueueInfo) -> Unit,
    onUnavailableQueue: (QueueInfo) -> Unit,
) {
    val s = LocalAppStrings.current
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
                    R.drawable.ic_ms_list_alt,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.directoryTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.directorySubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        val groups = remember(queues) {
            listOf("sub", "city", "district", "other").mapNotNull { type ->
                val list = queues.filter { it.type == type }
                if (list.isEmpty()) null else type to list
            }
        }
        groups.forEachIndexed { index, (type, list) ->
            if (index > 0) Spacer(Modifier.height(12.dp))
            Text(
                text = "${queueTypeSectionTitle(s, type)} · ${list.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                list.forEach { q ->
                    val isSelected = if (q.type == "sub") {
                        q.id == selectedQueueId || (selectedQueueId <= 0L && q.name == selectedQueueName)
                    } else {
                        false
                    }
                    Surface(
                        onClick = {
                            if (q.type == "sub") onOpenQueue(q) else onUnavailableQueue(q)
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .widthIn(min = 48.dp)
                            .semantics {
                                role = Role.Button
                                selected = isSelected
                                contentDescription = if (q.type == "sub") {
                                    s.directoryA11yOpen(q.name)
                                } else {
                                    s.directoryA11yUnavailable(q.name)
                                }
                            },
                    ) {
                        Text(
                            text = q.name,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutCard(appVersion: String, queueName: String) {
    val s = LocalAppStrings.current
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_bolt_fill,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Energy MK",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.aboutVersion(appVersion),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            QueueBadge(name = queueName, containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Text(
            s.aboutText1,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            s.aboutText2,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            s.aboutText3,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
