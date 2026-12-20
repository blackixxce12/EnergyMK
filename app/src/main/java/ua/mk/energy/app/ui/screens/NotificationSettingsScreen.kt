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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.NotificationRules
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.notifications.NotificationDelivery
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.ProfileColorDot
import ua.mk.energy.app.ui.components.ProfileNotificationRulesEditor
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.rememberExpandedSheetState
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime

/** Same system-level check as on the More tab: runtime permission, app switch and channel block. */
private fun nsetSystemNotificationsAllowed(context: Context): Boolean {
    val permissionGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    return permissionGranted &&
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        !EnergyNotifications.isChannelBlocked(context)
}

private fun nsetOpenAppNotificationSettings(context: Context) {
    val permissionGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    val appEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    if (permissionGranted &&
        appEnabled &&
        EnergyNotifications.isChannelBlocked(context)
    ) {
        try {
            val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                putExtra(Settings.EXTRA_CHANNEL_ID, EnergyNotifications.CHANNEL_ID)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(channelIntent)
            return
        } catch (_: Throwable) {
            // Fall through to app notification settings below.
        }
    }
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
            // No system settings activity available; the in-app banner stays visible.
        }
    }
}

private fun nsetProfileDisplayName(profile: AddressProfile, s: AppStrings): String =
    profile.name.trim().ifBlank { s.raw(R.string.prof_default_name) }

/** Keeps an unsaved rules draft across configuration changes without touching ViewModel state. */
private val NsetRulesSaver = listSaver<NotificationRules, Any>(
    save = { rules ->
        listOf(
            rules.enabled,
            rules.warnMinutes,
            rules.notifyOutageStart,
            rules.notifyRestore,
            rules.notifyScheduleChange,
            rules.notifyUncertainty,
            rules.quietHoursEnabled,
            rules.quietStartMinute,
            rules.quietEndMinute,
        )
    },
    restore = { values ->
        NotificationRules(
            enabled = values[0] as Boolean,
            warnMinutes = values[1] as Int,
            notifyOutageStart = values[2] as Boolean,
            notifyRestore = values[3] as Boolean,
            notifyScheduleChange = values[4] as Boolean,
            notifyUncertainty = values[5] as Boolean,
            quietHoursEnabled = values[6] as Boolean,
            quietStartMinute = values[7] as Int,
            quietEndMinute = values[8] as Int,
        )
    },
)

@Composable
fun NotificationSettingsScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val latestStrings = rememberUpdatedState(s)
    val context = LocalContext.current
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val history by viewModel.notificationHistory.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { viewModel.reloadNotificationHistory() }

    var systemAllowed by remember { mutableStateOf(nsetSystemNotificationsAllowed(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        systemAllowed = nsetSystemNotificationsAllowed(context)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        val allowed = nsetSystemNotificationsAllowed(context)
        systemAllowed = allowed
        if (allowed) {
            viewModel.setNotificationsEnabled(true)
        } else {
            viewModel.postMessage(latestStrings.value.raw(R.string.nset_permission_denied))
        }
    }

    // Independent from prefs emissions while the sheet is open.
    var rulesProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable(stateSaver = NsetRulesSaver) { mutableStateOf(NotificationRules()) }
    val sheetProfile = rulesProfileId?.let { id -> prefs.profiles.firstOrNull { it.id == id } }
    LaunchedEffect(rulesProfileId, sheetProfile) {
        if (rulesProfileId != null && sheetProfile == null) rulesProfileId = null
    }

    val missedCount = history.count { NotificationDelivery.isMissed(it.delivery) }
    val effectiveEnabled = prefs.notificationsEnabled && systemAllowed
    val largeFont = LocalDensity.current.fontScale >= 1.25f

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "nset-master") {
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
                            s.raw(R.string.nset_title),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            s.raw(R.string.nset_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.size(10.dp))
                val onToggleMaster: (Boolean) -> Unit = { enable ->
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
                        viewModel.postMessage(s.raw(R.string.nset_notifications_blocked))
                    } else {
                        viewModel.setNotificationsEnabled(true)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = effectiveEnabled,
                            role = Role.Switch,
                            onValueChange = onToggleMaster,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = s.raw(R.string.nset_master_toggle_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = effectiveEnabled,
                        onCheckedChange = null,
                    )
                }
                if (!systemAllowed) {
                    Spacer(Modifier.size(8.dp))
                    NoticeBanner(
                        text = s.raw(R.string.nset_system_blocked_text),
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        icon = R.drawable.ic_ms_warning,
                        actionLabel = s.raw(R.string.nset_open_system_settings),
                        onAction = { nsetOpenAppNotificationSettings(context) },
                    )
                }
                Spacer(Modifier.size(12.dp))
                FilledTonalButton(
                    onClick = { viewModel.sendTestNotification() },
                    enabled = effectiveEnabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_notifications,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.nset_test_button),
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.size(8.dp))
                OutlinedButton(
                    onClick = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_HISTORY) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_history,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.nset_history_button),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (missedCount > 0) {
                        Spacer(Modifier.width(8.dp))
                        val badgeDescription = s.raw(R.string.nset_missed_badge, missedCount)
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.clearAndSetSemantics {
                                contentDescription = badgeDescription
                            },
                        ) {
                            Text(
                                text = missedCount.toString(),
                                style = MaterialTheme.typography.labelSmall
                                    .copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.size(8.dp))
                OutlinedButton(
                    onClick = { viewModel.openSubScreen(AppSubScreen.BACKGROUND_MODE) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.nset_background_button),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }

        item(key = "nset-how") {
            HowRulesWorkCard()
        }

        item(key = "nset-profiles-header") {
            val activeName = nsetProfileDisplayName(prefs.activeProfile(), s)
            SectionHeader(
                title = s.raw(R.string.nset_profiles_section),
                subtitle = s.raw(R.string.nset_profiles_subtitle, prefs.profiles.size, activeName),
            )
        }

        items(prefs.profiles, key = { "nset-profile-${it.id}" }) { profile ->
            ProfileRulesCard(
                profile = profile,
                isActive = profile.id == prefs.activeProfileId,
                masterEnabled = prefs.notificationsEnabled,
                onEdit = {
                    draft = profile.notifications
                    rulesProfileId = profile.id
                },
            )
        }

        item(key = "nset-footer") {
            Text(
                text = s.raw(R.string.nset_footer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }
    }

    if (rulesProfileId != null && sheetProfile != null) {
        val displayName = nsetProfileDisplayName(sheetProfile, s)
        ModalBottomSheet(
            onDismissRequest = { rulesProfileId = null },
            sheetState = rememberExpandedSheetState(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = s.raw(R.string.nset_sheet_title, displayName),
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.size(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProfileColorDot(sheetProfile.colorIndex, size = 14.dp)
                        Spacer(Modifier.width(8.dp))
                        QueueBadge(name = sheetProfile.queueName)
                        if (sheetProfile.addressLabel.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = sheetProfile.addressLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Spacer(Modifier.size(14.dp))
                    ProfileNotificationRulesEditor(
                        rules = draft,
                        onChange = { draft = it },
                        showEnabledToggle = true,
                    )
                }
                Spacer(Modifier.size(12.dp))
                HorizontalDivider()
                Spacer(Modifier.size(12.dp))
                val cancelButton: @Composable (Modifier) -> Unit = { btnModifier ->
                    TextButton(
                        onClick = { rulesProfileId = null },
                        modifier = btnModifier,
                    ) {
                        Text(s.actionCancel)
                    }
                }
                val saveButton: @Composable (Modifier) -> Unit = { btnModifier ->
                    Button(
                        onClick = {
                            viewModel.updateProfileRules(sheetProfile.id, draft.sanitized())
                            rulesProfileId = null
                        },
                        modifier = btnModifier,
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_check,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = s.raw(R.string.nset_save),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (largeFont) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        saveButton(Modifier.fillMaxWidth())
                        cancelButton(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        cancelButton(Modifier.weight(1f))
                        saveButton(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HowRulesWorkCard() {
    val s = LocalAppStrings.current
    val bullets = listOf(
        R.string.nset_how_bullet_warn,
        R.string.nset_how_bullet_start,
        R.string.nset_how_bullet_restore,
        R.string.nset_how_bullet_schedule,
        R.string.nset_how_bullet_uncertainty,
        R.string.nset_how_bullet_quiet,
        R.string.nset_how_bullet_profiles,
    )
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
                    R.drawable.ic_ms_tune,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = s.raw(R.string.nset_how_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
        }
        Spacer(Modifier.size(10.dp))
        bullets.forEach { bulletRes ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = s.raw(bulletRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.size(8.dp))
        HorizontalDivider()
        Spacer(Modifier.size(8.dp))
        Row(verticalAlignment = Alignment.Top) {
            MsIcon(
                R.drawable.ic_ms_info,
                contentDescription = null,
                modifier = Modifier.padding(top = 1.dp).size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = s.raw(R.string.nset_how_note_battery),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ProfileRulesCard(
    profile: AddressProfile,
    isActive: Boolean,
    masterEnabled: Boolean,
    onEdit: () -> Unit,
) {
    val s = LocalAppStrings.current
    val displayName = nsetProfileDisplayName(profile, s)
    val editLabel = s.raw(R.string.nset_edit_rules)
    EnergyCard {
        Row(verticalAlignment = Alignment.Top) {
            ProfileColorDot(
                colorIndex = profile.colorIndex,
                size = 14.dp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.size(5.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    QueueBadge(name = profile.queueName)
                    if (isActive) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                            ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MsIcon(
                                    R.drawable.ic_ms_check,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = s.raw(R.string.nset_active_badge),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
                if (profile.addressLabel.isNotBlank()) {
                    Spacer(Modifier.size(5.dp))
                    Text(
                        text = profile.addressLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.size(10.dp))
        RulesSummary(rules = profile.notifications, masterEnabled = masterEnabled)
        Spacer(Modifier.size(10.dp))
        OutlinedButton(
            onClick = onEdit,
            modifier = Modifier.semantics {
                contentDescription = "$editLabel: $displayName"
            },
        ) {
            MsIcon(
                R.drawable.ic_ms_tune,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(editLabel)
        }
    }
}

@Composable
private fun RulesSummary(rules: NotificationRules, masterEnabled: Boolean) {
    val s = LocalAppStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (rules.enabled) {
            Text(
                text = if (rules.warnMinutes > 0) {
                    s.raw(R.string.nset_summary_warn, rules.warnMinutes)
                } else {
                    s.raw(R.string.nset_summary_no_warn)
                },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val flags = buildList {
                if (rules.notifyOutageStart) add(s.raw(R.string.nset_flag_start))
                if (rules.notifyRestore) add(s.raw(R.string.nset_flag_restore))
                if (rules.notifyScheduleChange) add(s.raw(R.string.nset_flag_schedule))
                if (rules.notifyUncertainty) add(s.raw(R.string.nset_flag_uncertainty))
            }
            if (flags.isEmpty()) {
                Text(
                    text = s.raw(R.string.nset_summary_no_events),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    flags.forEach { flag ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = flag,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
            if (rules.quietHoursEnabled && rules.quietStartMinute != rules.quietEndMinute) {
                Text(
                    text = s.raw(
                        R.string.nset_summary_quiet,
                        KyivTime.formatMinutesOfDay(rules.quietStartMinute),
                        KyivTime.formatMinutesOfDay(rules.quietEndMinute),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text(
                text = s.raw(R.string.nset_summary_profile_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!masterEnabled) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.nset_summary_master_off),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
