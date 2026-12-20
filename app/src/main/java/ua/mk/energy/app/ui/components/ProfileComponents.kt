@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.content.res.Configuration
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDialog
import androidx.compose.material3.TimePickerDialogDefaults
import androidx.compose.material3.TimePickerDisplayMode
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.NotificationRules
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime

private const val QUIET_PICK_START = "start"
private const val QUIET_PICK_END = "end"

/** Localized palette colour for a saved address. */
@Composable
fun profileColor(index: Int): Color = Color(ProfilePalette.colorArgb(index))

/** Small coloured dot identifying a saved address; purely decorative. */
@Composable
fun ProfileColorDot(colorIndex: Int, modifier: Modifier = Modifier, size: Dp = 12.dp) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(profileColor(colorIndex))
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                shape = CircleShape,
            ),
    )
}

/** Display title of a profile, falling back to the localized default name. */
fun profileDisplayName(profile: AddressProfile, s: AppStrings): String =
    profile.name.trim().ifBlank { s.raw(R.string.prof_default_name) }

/** Localized name resource for a palette colour index. */
@StringRes
fun profileColorNameRes(colorIndex: Int): Int = when (colorIndex.mod(ProfilePalette.SIZE)) {
    0 -> R.string.prof_color_blue
    1 -> R.string.prof_color_green
    2 -> R.string.prof_color_amber
    3 -> R.string.prof_color_violet
    4 -> R.string.prof_color_rose
    5 -> R.string.prof_color_teal
    6 -> R.string.prof_color_orange
    else -> R.string.prof_color_indigo
}

/** "23:00–07:00" quiet-hours range in 24-hour Kyiv time. */
fun quietHoursRange(rules: NotificationRules): String {
    val start = KyivTime.formatMinutesOfDay(rules.quietStartMinute.coerceIn(0, 1439))
    val end = KyivTime.formatMinutesOfDay(rules.quietEndMinute.coerceIn(0, 1439))
    return "$start–$end"
}

/**
 * Fully controlled editor for per-address [NotificationRules]. It never keeps
 * its own copy of the rules: every change emits `onChange(rules.copy(...).sanitized())`
 * so callers can persist or stage the value however they need.
 */
@Composable
fun ProfileNotificationRulesEditor(
    rules: NotificationRules,
    onChange: (NotificationRules) -> Unit,
    modifier: Modifier = Modifier,
    showEnabledToggle: Boolean = true,
) {
    val s = LocalAppStrings.current
    // Transient dialog target: plain remember keeps it scoped to this editor instance.
    var pickerTarget by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showEnabledToggle) {
            RulesSwitchRow(
                title = s.raw(R.string.prof_rules_title),
                subtitle = s.raw(R.string.prof_rules_subtitle),
                checked = rules.enabled,
                titleWeight = FontWeight.SemiBold,
                onCheckedChange = { enabled ->
                    onChange(rules.copy(enabled = enabled).sanitized())
                },
            )
            HorizontalDivider()
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = s.raw(R.string.prof_rules_warn_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NotificationRules.ALLOWED_WARN_MINUTES.forEach { minutes ->
                    val selected = rules.warnMinutes == minutes
                    val label = if (minutes == 0) {
                        s.raw(R.string.prof_rules_warn_off)
                    } else {
                        s.raw(R.string.prof_rules_warn_minutes, minutes)
                    }
                    FilterChip(
                        selected = selected,
                        onClick = { onChange(rules.copy(warnMinutes = minutes).sanitized()) },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        },
                        leadingIcon = if (selected) {
                            {
                                MsIcon(
                                    R.drawable.ic_ms_check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }
            Text(
                text = s.raw(R.string.prof_rules_warn_helper),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        HorizontalDivider()

        RulesSwitchRow(
            title = s.raw(R.string.prof_rules_outage_start_title),
            subtitle = s.raw(R.string.prof_rules_outage_start_sub),
            checked = rules.notifyOutageStart,
            onCheckedChange = { value -> onChange(rules.copy(notifyOutageStart = value).sanitized()) },
        )
        RulesSwitchRow(
            title = s.raw(R.string.prof_rules_restore_title),
            subtitle = s.raw(R.string.prof_rules_restore_sub),
            checked = rules.notifyRestore,
            onCheckedChange = { value -> onChange(rules.copy(notifyRestore = value).sanitized()) },
        )
        RulesSwitchRow(
            title = s.raw(R.string.prof_rules_schedule_title),
            subtitle = s.raw(R.string.prof_rules_schedule_sub),
            checked = rules.notifyScheduleChange,
            onCheckedChange = { value -> onChange(rules.copy(notifyScheduleChange = value).sanitized()) },
        )
        RulesSwitchRow(
            title = s.raw(R.string.prof_rules_uncertainty_title),
            subtitle = s.raw(R.string.prof_rules_uncertainty_sub),
            checked = rules.notifyUncertainty,
            onCheckedChange = { value -> onChange(rules.copy(notifyUncertainty = value).sanitized()) },
        )

        HorizontalDivider()

        RulesSwitchRow(
            title = s.raw(R.string.prof_rules_quiet_title),
            subtitle = s.raw(R.string.prof_rules_quiet_subtitle),
            checked = rules.quietHoursEnabled,
            onCheckedChange = { value -> onChange(rules.copy(quietHoursEnabled = value).sanitized()) },
        )

        if (rules.quietHoursEnabled) {
            val startMinute = rules.quietStartMinute.coerceIn(0, 1439)
            val endMinute = rules.quietEndMinute.coerceIn(0, 1439)
            val startLabel = KyivTime.formatMinutesOfDay(startMinute)
            val endLabel = KyivTime.formatMinutesOfDay(endMinute)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedButton(
                        onClick = { pickerTarget = QUIET_PICK_START },
                        modifier = Modifier.semantics {
                            contentDescription = s.raw(R.string.prof_rules_quiet_from_a11y, startLabel)
                        },
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_schedule,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = s.raw(R.string.prof_rules_quiet_from, startLabel),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    OutlinedButton(
                        onClick = { pickerTarget = QUIET_PICK_END },
                        modifier = Modifier.semantics {
                            contentDescription = s.raw(R.string.prof_rules_quiet_to_a11y, endLabel)
                        },
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_schedule,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = s.raw(R.string.prof_rules_quiet_to, endLabel),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
                Text(
                    text = s.raw(R.string.prof_rules_quiet_period, startLabel, endLabel),
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                when {
                    startMinute == endMinute -> {
                        Text(
                            text = s.raw(R.string.prof_rules_quiet_equal),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    startMinute > endMinute -> {
                        Text(
                            text = s.raw(R.string.prof_rules_quiet_overnight),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    val target = pickerTarget
    if (target != null) {
        val isStart = target == QUIET_PICK_START
        QuietTimePickerDialog(
            title = s.raw(
                if (isStart) R.string.prof_rules_quiet_pick_start else R.string.prof_rules_quiet_pick_end,
            ),
            initialMinute = if (isStart) rules.quietStartMinute else rules.quietEndMinute,
            onConfirm = { minute ->
                if (isStart) {
                    onChange(rules.copy(quietStartMinute = minute).sanitized())
                } else {
                    onChange(rules.copy(quietEndMinute = minute).sanitized())
                }
                pickerTarget = null
            },
            onDismiss = { pickerTarget = null },
        )
    }
}

@Composable
private fun RulesSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    titleWeight: FontWeight = FontWeight.Normal,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                onValueChange = onCheckedChange,
                role = Role.Switch,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = titleWeight,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            thumbContent = if (checked) {
                {
                    MsIcon(
                        R.drawable.ic_ms_check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                }
            } else {
                null
            },
        )
    }
}

@Composable
private fun QuietTimePickerDialog(
    title: String,
    initialMinute: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val baseContext = LocalContext.current
    val baseConfiguration = LocalConfiguration.current
    // Material3's TimePicker reads its own accessibility labels/dial strings
    // from the local Context resources. Without a localized context they would
    // follow the system locale instead of the in-app language.
    val localizedContext = remember(s.languageTag, baseConfiguration) {
        val config = Configuration(baseConfiguration)
        config.setLocale(Locale.forLanguageTag(s.languageTag))
        baseContext.createConfigurationContext(config)
    }
    val clamped = initialMinute.coerceIn(0, 1439)
    val pickerState = rememberTimePickerState(
        initialHour = clamped / 60,
        initialMinute = clamped % 60,
        is24Hour = true,
    )
    var showDial by rememberSaveable { mutableStateOf(true) }
    val displayMode = if (showDial) TimePickerDisplayMode.Picker else TimePickerDisplayMode.Input

    CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedContext.resources.configuration,
    ) {
        TimePickerDialog(
            onDismissRequest = onDismiss,
            title = { Text(title, style = MaterialTheme.typography.titleLarge) },
            modeToggleButton = {
                // Dialog content gets its own window context; provide the localized
                // context inside the dialog slots so Material3 TimePicker strings
                // follow the in-app language instead of the system locale.
                CompositionLocalProvider(
                    LocalContext provides localizedContext,
                    LocalConfiguration provides localizedContext.resources.configuration,
                ) {
                    TimePickerDialogDefaults.DisplayModeToggle(
                        onDisplayModeChange = { showDial = !showDial },
                        displayMode = displayMode,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val minute = (pickerState.hour * 60 + pickerState.minute).coerceIn(0, 1439)
                        onConfirm(minute)
                    },
                ) {
                    Text(s.raw(R.string.prof_action_done))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text(s.raw(R.string.prof_action_cancel))
                }
            },
        ) {
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedContext.resources.configuration,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showDial) {
                        TimePicker(state = pickerState)
                    } else {
                        TimeInput(state = pickerState)
                    }
                }
            }
        }
    }
}
