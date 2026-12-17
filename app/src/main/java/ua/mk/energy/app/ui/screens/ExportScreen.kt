@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import ua.mk.energy.app.R
import ua.mk.energy.app.export.BackupPayload
import ua.mk.energy.app.export.ExportManager
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime

private val exportDayTimeFmt = DateTimeFormatter.ofPattern("dd.MM, HH:mm", Locale.ROOT)
private val exportDateTimeFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.ROOT)

private fun formatKyivDayTime(ms: Long): String =
    exportDayTimeFmt.format(Instant.ofEpochMilli(ms).atZone(KyivTime.zone))

private fun formatKyivDateTime(ms: Long): String =
    exportDateTimeFmt.format(Instant.ofEpochMilli(ms).atZone(KyivTime.zone))

private fun calendarErrorMessage(s: AppStrings, code: String?): String = when (code) {
    "permission" -> s.raw(R.string.exp_calendar_error_permission)
    "no_calendar" -> s.raw(R.string.exp_calendar_error_no_calendar)
    else -> s.raw(R.string.exp_calendar_error_failed)
}

@Composable
fun ExportScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val latestStrings = rememberUpdatedState(s)
    val context = LocalContext.current
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val calendarState by viewModel.calendarState.collectAsStateWithLifecycle()
    val pendingBackup by viewModel.pendingBackup.collectAsStateWithLifecycle()
    val largeFont = LocalDensity.current.fontScale >= 1.25f

    val icsLauncher = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument(ExportManager.MIME_ICS) },
    ) { uri -> if (uri != null) viewModel.exportIcs(uri) }

    val csvLauncher = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument(ExportManager.MIME_CSV) },
    ) { uri -> if (uri != null) viewModel.exportCsv(uri) }

    val jsonLauncher = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument(ExportManager.MIME_JSON) },
    ) { uri -> if (uri != null) viewModel.exportJson(uri) }

    val backupCreateLauncher = rememberLauncherForActivityResult(
        remember { ActivityResultContracts.CreateDocument(ExportManager.MIME_BACKUP) },
    ) { uri -> if (uri != null) viewModel.writeBackup(uri) }

    val backupOpenLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.previewBackup(uri) }

    val calendarPermissions = remember {
        arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val granted = calendarPermissions.all { permission ->
            result[permission] == true ||
                ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) {
            viewModel.syncCalendar()
        } else {
            viewModel.postMessage(latestStrings.value.raw(R.string.exp_calendar_permission_denied))
        }
    }
    val startCalendarSync: () -> Unit = {
        val allGranted = calendarPermissions.all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            viewModel.syncCalendar()
        } else {
            permissionLauncher.launch(calendarPermissions)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "intro") {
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
                            R.drawable.ic_ms_bolt_fill,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.raw(R.string.exp_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = s.raw(R.string.exp_intro_text),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item(key = "calendar") {
            EnergyCard {
                ExportCardHeader(
                    icon = R.drawable.ic_ms_calendar_month,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    title = s.raw(R.string.exp_calendar_title),
                    description = s.raw(R.string.exp_calendar_desc),
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = startCalendarSync,
                    enabled = !calendarState.syncing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (calendarState.syncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = LocalContentColor.current,
                        )
                    } else {
                        MsIcon(
                            R.drawable.ic_ms_calendar_month,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.exp_calendar_sync),
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        icsLauncher.launch(ExportManager.icsFileName(System.currentTimeMillis()))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.exp_calendar_export_ics),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                Spacer(Modifier.height(10.dp))
                val errorCode = calendarState.errorCode?.takeIf { it.isNotBlank() }
                when {
                    calendarState.syncing -> Text(
                        text = s.raw(R.string.exp_calendar_syncing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    errorCode != null -> Text(
                        text = calendarErrorMessage(s, errorCode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    calendarState.lastSyncedAtMs > 0L -> Text(
                        text = s.raw(
                            R.string.exp_calendar_synced,
                            calendarState.lastEventCount,
                            calendarState.calendarName.ifBlank { s.noDataDash },
                            formatKyivDayTime(calendarState.lastSyncedAtMs),
                        ),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Medium,
                        color = LocalEnergyStatusColors.current.on,
                    )
                    else -> Text(
                        text = s.raw(R.string.exp_calendar_not_synced),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = s.raw(R.string.exp_calendar_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "data-export") {
            EnergyCard {
                ExportCardHeader(
                    icon = R.drawable.ic_ms_list_alt,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    title = s.raw(R.string.exp_data_title),
                    description = s.raw(R.string.exp_data_desc),
                )
                Spacer(Modifier.height(12.dp))
                val exportCsv: () -> Unit = {
                    csvLauncher.launch(ExportManager.csvFileName(System.currentTimeMillis()))
                }
                val exportJson: () -> Unit = {
                    jsonLauncher.launch(ExportManager.jsonFileName(System.currentTimeMillis()))
                }
                if (largeFont) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ExportOutlinedAction(
                            onClick = exportCsv,
                            icon = R.drawable.ic_ms_list_alt,
                            label = s.raw(R.string.exp_csv_button),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        ExportOutlinedAction(
                            onClick = exportJson,
                            icon = R.drawable.ic_ms_cloud_done,
                            label = s.raw(R.string.exp_json_button),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ExportTextOutlinedButton(
                            onClick = exportCsv,
                            label = s.raw(R.string.exp_csv_button),
                            modifier = Modifier.weight(1f),
                        )
                        ExportTextOutlinedButton(
                            onClick = exportJson,
                            label = s.raw(R.string.exp_json_button),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        item(key = "backup") {
            EnergyCard {
                ExportCardHeader(
                    icon = R.drawable.ic_ms_cloud_done,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    title = s.raw(R.string.exp_backup_title),
                    description = s.raw(R.string.exp_backup_desc),
                )
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = {
                        backupCreateLauncher.launch(ExportManager.backupFileName(System.currentTimeMillis()))
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_cloud_done,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.exp_backup_create),
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { backupOpenLauncher.launch(arrayOf("application/json", "*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_history,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.exp_backup_restore),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
            }
        }

        item(key = "footer") {
            Text(
                text = s.raw(R.string.exp_footer),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }

    val payload = pendingBackup
    if (payload != null) {
        RestoreBackupDialog(
            payload = payload,
            onConfirm = { viewModel.confirmRestoreBackup() },
            onDismiss = { viewModel.cancelRestoreBackup() },
        )
    }
}

@Composable
private fun ExportCardHeader(
    @DrawableRes icon: Int,
    containerColor: Color,
    contentColor: Color,
    title: String,
    description: String,
) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = contentColor,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ExportOutlinedAction(
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(onClick = onClick, modifier = modifier) {
        MsIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = label,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun ExportTextOutlinedButton(
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun RestoreBackupDialog(
    payload: BackupPayload,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val defaultProfileName = s.raw(R.string.prof_default_name)
    val activeProfile = payload.profiles.firstOrNull { it.id == payload.activeProfileId }
    val activeProfileName = activeProfile?.name?.takeIf { it.isNotBlank() } ?: defaultProfileName
    val created = if (payload.createdAtMs > 0L) formatKyivDateTime(payload.createdAtMs) else s.noDataDash
    val version = payload.appVersion.ifBlank { s.noDataDash }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(s.raw(R.string.exp_restore_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                BackupSummaryRow(s.raw(R.string.exp_restore_profiles_label), payload.profiles.size.toString())
                BackupSummaryRow(s.raw(R.string.exp_restore_active_label), activeProfileName)
                BackupSummaryRow(s.raw(R.string.exp_restore_created_label), created)
                BackupSummaryRow(s.raw(R.string.exp_restore_version_label), version)
                BackupSummaryRow(s.raw(R.string.exp_restore_schema_label), payload.schemaVersion.toString())
                Spacer(Modifier.height(10.dp))
                Text(
                    text = s.raw(R.string.exp_restore_warning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(s.raw(R.string.exp_restore_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(s.actionCancel) }
        },
    )
}

@Composable
private fun BackupSummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.45f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(0.55f),
        )
    }
}
