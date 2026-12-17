@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.R
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors

/** Same system-level check as on the More tab: runtime permission, app switch and channel block. */
private fun bgNotificationsAllowedBySystem(context: Context): Boolean {
    val permissionGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS,
    ) == PackageManager.PERMISSION_GRANTED
    return permissionGranted &&
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        !EnergyNotifications.isChannelBlocked(context)
}

/** True when exact alarms may be scheduled; always true before Android 12. */
private fun bgCanScheduleExactAlarms(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    return try {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        alarmManager?.canScheduleExactAlarms() ?: false
    } catch (_: Throwable) {
        false
    }
}

/** True when the app is exempt from battery optimizations (or the check is unavailable). */
private fun bgIsIgnoringBatteryOptimizations(context: Context): Boolean {
    return try {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    } catch (_: Throwable) {
        false
    }
}

private fun bgOpenExactAlarmSettings(context: Context) {
    val packageUri = "package:${context.packageName}".toUri()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        } catch (_: Throwable) {
            // Fall through to the app-details screen below.
        }
    }
    try {
        val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(fallback)
    } catch (_: Throwable) {
        // No settings activity available; the warning banner stays visible.
    }
}

private fun bgOpenBatterySettings(context: Context) {
    try {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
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
            // No settings activity available; the hint stays visible.
        }
    }
}

private data class BgModeSpec(
    val key: String,
    @DrawableRes val icon: Int,
    @StringRes val titleRes: Int,
    @StringRes val descRes: Int,
    val prosRes: List<Int>,
    val consRes: List<Int>,
)

private val BgModeSpecs = listOf(
    BgModeSpec(
        key = BackgroundModes.BALANCED,
        icon = R.drawable.ic_ms_schedule,
        titleRes = R.string.bg_mode_balanced_title,
        descRes = R.string.bg_mode_balanced_desc,
        prosRes = listOf(R.string.bg_mode_balanced_pro),
        consRes = listOf(R.string.bg_mode_balanced_con),
    ),
    BgModeSpec(
        key = BackgroundModes.EXACT,
        icon = R.drawable.ic_ms_check_circle,
        titleRes = R.string.bg_mode_exact_title,
        descRes = R.string.bg_mode_exact_desc,
        prosRes = listOf(R.string.bg_mode_exact_pro),
        consRes = listOf(R.string.bg_mode_exact_con, R.string.bg_mode_exact_con2),
    ),
    BgModeSpec(
        key = BackgroundModes.FOREGROUND,
        icon = R.drawable.ic_ms_bolt_fill,
        titleRes = R.string.bg_mode_foreground_title,
        descRes = R.string.bg_mode_foreground_desc,
        prosRes = listOf(R.string.bg_mode_foreground_pro),
        consRes = listOf(R.string.bg_mode_foreground_con, R.string.bg_mode_foreground_con2),
    ),
)

private val BgLimitBullets = listOf(
    R.string.bg_limits_force_stop,
    R.string.bg_limits_service,
    R.string.bg_limits_switch,
)

@Composable
fun BackgroundSettingsScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val mode = BackgroundModes.normalize(prefs.backgroundMode)
    val exactSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    var exactAllowed by remember { mutableStateOf(bgCanScheduleExactAlarms(context)) }
    var notificationsAllowed by remember { mutableStateOf(bgNotificationsAllowedBySystem(context)) }
    var batteryUnrestricted by remember { mutableStateOf(bgIsIgnoringBatteryOptimizations(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        exactAllowed = bgCanScheduleExactAlarms(context)
        notificationsAllowed = bgNotificationsAllowedBySystem(context)
        batteryUnrestricted = bgIsIgnoringBatteryOptimizations(context)
        // Access to exact alarms may have just been granted/revoked in system
        // settings; reconcile the scheduler immediately instead of waiting for
        // the next manual mode change.
        viewModel.rescheduleBackground()
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "bg-intro") {
            EnergyCard {
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_schedule,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.raw(R.string.bg_intro_title),
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = s.raw(R.string.bg_intro_text),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                val currentSpec = BgModeSpecs.firstOrNull { it.key == mode } ?: BgModeSpecs.first()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MsIcon(
                            currentSpec.icon,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = s.raw(R.string.bg_current_mode, s.raw(currentSpec.titleRes)),
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item(key = "bg-modes-header") {
            SectionHeader(title = s.raw(R.string.bg_section_title))
        }

        items(BgModeSpecs, key = { "bg-mode-${it.key}" }) { spec ->
            BgModeCard(
                spec = spec,
                selected = mode == spec.key,
                onSelect = { viewModel.setBackgroundMode(spec.key) },
            )
        }

        item(key = "bg-status") {
            BgStatusCard(
                mode = mode,
                exactSupported = exactSupported,
                exactAllowed = exactAllowed,
                notificationsAllowed = notificationsAllowed,
                batteryUnrestricted = batteryUnrestricted,
                onRequestExact = { bgOpenExactAlarmSettings(context) },
                onOpenNotifications = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_SETTINGS) },
                onOpenBattery = { bgOpenBatterySettings(context) },
                onOpenDiagnostics = { viewModel.openSubScreen(AppSubScreen.DIAGNOSTICS) },
                onOpenRules = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_SETTINGS) },
            )
        }

        item(key = "bg-limits") {
            EnergyCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_info,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = s.raw(R.string.bg_limits_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                BgLimitBullets.forEach { bulletRes ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(
                            modifier = Modifier
                                .padding(top = 6.dp)
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.onSurfaceVariant),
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
            }
        }
    }
}

@Composable
private fun BgModeCard(
    spec: BgModeSpec,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val s = LocalAppStrings.current
    val statusColors = LocalEnergyStatusColors.current
    val shape = MaterialTheme.shapes.large
    val titleColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val bodyColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.88f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val proIconTint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else statusColors.on
    val conIconTint = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
    } else {
        MaterialTheme.colorScheme.tertiary
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .selectable(
                selected = selected,
                onClick = onSelect,
                role = Role.RadioButton,
            ),
        shape = shape,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = titleColor,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.secondaryContainer
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(
                        spec.icon,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = s.raw(spec.titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = titleColor,
                    )
                }
                Spacer(Modifier.width(8.dp))
                RadioButton(selected = selected, onClick = null)
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = s.raw(spec.descRes),
                style = MaterialTheme.typography.bodySmall,
                color = bodyColor,
            )
            Spacer(Modifier.height(8.dp))
            spec.prosRes.forEach { res ->
                BgBulletLine(
                    text = s.raw(res),
                    icon = R.drawable.ic_ms_check_circle,
                    iconTint = proIconTint,
                    textColor = bodyColor,
                )
            }
            spec.consRes.forEach { res ->
                BgBulletLine(
                    text = s.raw(res),
                    icon = R.drawable.ic_ms_info,
                    iconTint = conIconTint,
                    textColor = bodyColor,
                )
            }
        }
    }
}

@Composable
private fun BgBulletLine(
    text: String,
    @DrawableRes icon: Int,
    iconTint: Color,
    textColor: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.Top,
    ) {
        MsIcon(
            icon,
            contentDescription = null,
            modifier = Modifier.padding(top = 1.dp).size(15.dp),
            tint = iconTint,
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun BgStatusCard(
    mode: String,
    exactSupported: Boolean,
    exactAllowed: Boolean,
    notificationsAllowed: Boolean,
    batteryUnrestricted: Boolean,
    onRequestExact: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenRules: () -> Unit,
) {
    val s = LocalAppStrings.current
    val statusColors = LocalEnergyStatusColors.current
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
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
                text = s.raw(R.string.bg_status_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(12.dp))

        // Exact alarms
        val exactOk = !exactSupported || exactAllowed
        BgStatusRow(
            ok = exactOk,
            text = when {
                !exactSupported -> s.raw(R.string.bg_exact_status_not_needed)
                exactAllowed -> s.raw(R.string.bg_exact_status_allowed)
                else -> s.raw(R.string.bg_exact_status_denied)
            },
            detail = if (exactSupported && mode == BackgroundModes.EXACT && exactAllowed) {
                s.raw(R.string.bg_exact_active_line)
            } else {
                null
            },
        )
        if (exactSupported && mode == BackgroundModes.EXACT && !exactAllowed) {
            Spacer(Modifier.height(8.dp))
            NoticeBanner(
                text = s.raw(R.string.bg_exact_missing_banner),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                icon = R.drawable.ic_ms_warning,
            )
            Spacer(Modifier.height(8.dp))
            FilledTonalButton(
                onClick = onRequestExact,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    R.drawable.ic_ms_check_circle,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(R.string.bg_exact_grant),
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = dividerColor)
        Spacer(Modifier.height(12.dp))

        // Notification permission and channel
        BgStatusRow(
            ok = notificationsAllowed,
            text = if (notificationsAllowed) {
                s.raw(R.string.bg_notif_status_allowed)
            } else {
                s.raw(R.string.bg_notif_status_denied)
            },
            detail = if (notificationsAllowed) null else s.raw(R.string.bg_notif_denied_hint),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenNotifications,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MsIcon(
                R.drawable.ic_ms_notifications,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = s.raw(R.string.bg_notif_open),
                textAlign = TextAlign.Center,
            )
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = dividerColor)
        Spacer(Modifier.height(12.dp))

        // Battery optimization
        BgStatusRow(
            ok = batteryUnrestricted,
            text = if (batteryUnrestricted) {
                s.raw(R.string.bg_battery_status_ok)
            } else {
                s.raw(R.string.bg_battery_status_optimized)
            },
            detail = if (batteryUnrestricted) null else s.raw(R.string.bg_battery_hint),
        )
        if (!batteryUnrestricted) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenBattery,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    R.drawable.ic_ms_tune,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(R.string.bg_battery_open),
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = dividerColor)
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onOpenDiagnostics,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                MsIcon(
                    R.drawable.ic_ms_list_alt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.bg_link_diagnostics),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            OutlinedButton(
                onClick = onOpenRules,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f),
            ) {
                MsIcon(
                    R.drawable.ic_ms_tune,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.bg_link_rules),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
        }
    }
}

@Composable
private fun BgStatusRow(
    ok: Boolean,
    text: String,
    detail: String?,
) {
    val statusColors = LocalEnergyStatusColors.current
    Row(verticalAlignment = Alignment.Top) {
        MsIcon(
            icon = if (ok) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_warning,
            contentDescription = null,
            modifier = Modifier.padding(top = 1.dp).size(20.dp),
            tint = if (ok) statusColors.on else statusColors.probably,
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (detail != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
