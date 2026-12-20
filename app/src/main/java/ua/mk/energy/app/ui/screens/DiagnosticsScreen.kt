@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import android.app.AlarmManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ua.mk.energy.app.EnergyApplication
import ua.mk.energy.app.R
import ua.mk.energy.app.core.BackgroundModes
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.core.transportLabel
import ua.mk.energy.app.data.RefreshAttempt
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.history.ScheduleHistoryStore
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.EnergyNotifications
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.DataState
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.ErrorBanner
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow
import ua.mk.energy.app.work.BackgroundWork

private val diagAttemptTimeFmt = DateTimeFormatter.ofPattern("dd.MM, HH:mm:ss", Locale.ROOT)
private val ACTIVE_WORK_STATES = setOf("ENQUEUED", "RUNNING", "BLOCKED")

private fun formatAttemptTimeKyiv(ms: Long): String =
    diagAttemptTimeFmt.format(Instant.ofEpochMilli(ms).atZone(KyivTime.zone))

@Composable
fun DiagnosticsScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val notificationHistory by viewModel.notificationHistory.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)
    val largeFont = LocalDensity.current.fontScale >= 1.25f

    var confirmClearLog by rememberSaveable { mutableStateOf(false) }
    var refreshNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        refreshNonce++
        viewModel.reloadDiagnostics()
        viewModel.reloadNotificationHistory()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshNonce++
        viewModel.reloadNotificationHistory()
    }

    val backgroundMode = BackgroundModes.normalize(prefs.backgroundMode)
    val exactAlarmAllowed = remember(refreshNonce, backgroundMode) { canScheduleExactAlarms(context) }
    val notificationsEffective = remember(refreshNonce, prefs.notificationsEnabled) {
        EnergyNotifications.effectivelyEnabled(context, prefs)
    }
    val batteryIgnoring = remember(refreshNonce) { isIgnoringBatteryOptimizations(context) }

    var workStates by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(backgroundMode, dataState.data, refreshNonce) {
        workStates = withContext(Dispatchers.IO) {
            runCatching { readWorkStates(context) }.getOrDefault(emptyMap())
        }
    }

    var historyDbBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(refreshNonce, dataState.data, diagnostics.size) {
        historyDbBytes = withContext(Dispatchers.IO) {
            runCatching {
                val app = context.applicationContext as? EnergyApplication
                if (app != null) {
                    app.historyStore.databaseSizeBytes()
                } else {
                    val store = ScheduleHistoryStore(context)
                    try {
                        store.databaseSizeBytes()
                    } finally {
                        store.close()
                    }
                }
            }.getOrNull()
        }
    }

    val data = dataState.data
    val activeProfile = prefs.activeProfile()
    val defaultProfileName = s.raw(R.string.prof_default_name)
    val activeProfileName = activeProfile.name.ifBlank { defaultProfileName }
    val activeQueueName = remember(data, activeProfile) {
        val sub = data?.subQueues().orEmpty()
        val resolved = sub.firstOrNull { it.id == activeProfile.queueId }
            ?: sub.firstOrNull { it.name == activeProfile.queueName }
        resolved?.name ?: activeProfile.queueName
    }
    val fetchedAtMs = remember(data?.fetchedAt) { KyivTime.parseIsoMillis(data?.fetchedAt) }
    val todayPublished = data?.days?.firstOrNull { it.date == coarseNow.date && it.hasSchedule } != null
    val attempts = remember(diagnostics) { diagnostics.sortedByDescending { it.timestampMs } }
    val keyedAttempts = remember(attempts) {
        val seen = HashMap<String, Int>()
        attempts.asReversed().map { attempt ->
            val base = "${attempt.timestampMs}-${attempt.trigger}-${attempt.durationMs}-${attempt.ok}"
            val occurrence = (seen[base] ?: 0) + 1
            seen[base] = occurrence
            "attempt-$base-$occurrence" to attempt
        }.asReversed()
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "hero") {
            DataStatusCard(
                s = s,
                dataState = dataState,
                fetchedAtMs = fetchedAtMs,
                nowMs = coarseNow.epochMs,
                todayPublished = todayPublished,
                profileName = activeProfileName,
                queueName = activeQueueName,
                refreshing = dataState.refreshing,
                largeFont = largeFont,
                onRefresh = { viewModel.refresh(true) },
                onCopyReport = {
                    val report = buildDiagnosticsReport(
                        context = context,
                        appVersion = viewModel.appVersion,
                        prefs = prefs,
                        dataState = dataState,
                        diagnostics = attempts,
                        exactAlarmAllowed = exactAlarmAllowed,
                        notificationsEffective = notificationsEffective,
                        batteryIgnoring = batteryIgnoring,
                        queueName = activeQueueName,
                        nowMs = System.currentTimeMillis(),
                    )
                    val copied = try {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        if (clipboard == null) {
                            false
                        } else {
                            clipboard.setPrimaryClip(ClipData.newPlainText("Energy MK diagnostics", report))
                            true
                        }
                    } catch (_: Throwable) {
                        false
                    }
                    viewModel.postMessage(s.raw(if (copied) R.string.diag_copied else R.string.diag_copy_failed))
                },
            )
        }

        item(key = "background") {
            BackgroundStatusCard(
                s = s,
                backgroundMode = backgroundMode,
                exactAlarmAllowed = exactAlarmAllowed,
                notificationsEffective = notificationsEffective,
                batteryIgnoring = batteryIgnoring,
                workStates = workStates,
                historyDbBytes = historyDbBytes,
                notificationHistoryCount = notificationHistory.size,
                onOpenBackground = { viewModel.openSubScreen(AppSubScreen.BACKGROUND_MODE) },
                onOpenNotificationHistory = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_HISTORY) },
                onOpenNotificationRules = { viewModel.openSubScreen(AppSubScreen.NOTIFICATION_SETTINGS) },
            )
        }

        item(key = "current-data") {
            CurrentDataCard(s = s, dataState = dataState, nowMs = coarseNow.epochMs)
        }

        item(key = "log-header") {
            SectionHeader(
                title = s.raw(R.string.diag_log_title),
                trailing = {
                    TextButton(
                        onClick = { confirmClearLog = true },
                        enabled = diagnostics.isNotEmpty(),
                    ) {
                        Text(s.actionClear)
                    }
                },
            )
        }

        if (attempts.isEmpty()) {
            item(key = "log-empty") {
                EnergyCard {
                    Row(verticalAlignment = Alignment.Top) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                            contentAlignment = Alignment.Center,
                        ) {
                            MsIcon(
                                R.drawable.ic_ms_history,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = s.raw(R.string.diag_log_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = s.raw(R.string.diag_log_empty_text),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        } else {
            items(
                items = keyedAttempts,
                key = { (stableKey, _) -> stableKey },
            ) { (stableKey, attempt) ->
                AttemptCard(attempt = attempt, stableKey = stableKey)
            }
        }
    }

    if (confirmClearLog) {
        AlertDialog(
            onDismissRequest = { confirmClearLog = false },
            title = { Text(s.raw(R.string.diag_clear_title)) },
            text = {
                Text(
                    text = s.raw(R.string.diag_clear_text),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearLog = false
                    viewModel.clearDiagnostics()
                }) {
                    Text(s.actionClear, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearLog = false }) { Text(s.actionCancel) }
            },
        )
    }
}

@Composable
private fun DataStatusCard(
    s: AppStrings,
    dataState: DataState,
    fetchedAtMs: Long?,
    nowMs: Long,
    todayPublished: Boolean,
    profileName: String,
    queueName: String,
    refreshing: Boolean,
    largeFont: Boolean,
    onRefresh: () -> Unit,
    onCopyReport: () -> Unit,
) {
    val data = dataState.data
    val channel = channelChip(s, dataState.transport)
    val statusColors = LocalEnergyStatusColors.current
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
                        text = s.raw(R.string.diag_data_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    ChannelChip(
                        label = channel.first,
                        containerColor = channel.second,
                        contentColor = channel.third,
                    )
                }
                Text(
                    text = relativeUpdatedLabel(s, fetchedAtMs, nowMs),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MsIcon(
                icon = if (todayPublished) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_info,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (todayPublished) statusColors.on else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = s.raw(
                    if (todayPublished) R.string.diag_published_today else R.string.diag_not_published_today,
                ),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(6.dp))
        DiagInfoRow(
            label = s.raw(R.string.diag_last_attempt),
            value = if (dataState.lastAttemptAtMs > 0L) {
                formatAttemptTimeKyiv(dataState.lastAttemptAtMs)
            } else {
                s.noDataDash
            },
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_fetched_label),
            value = data?.let { s.byKyivTime(KyivTime.formatTimeShort(it.fetchedAt)) } ?: s.noDataDash,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_reference_label),
            value = data?.let {
                s.byKyivTime(KyivTime.formatTimeShort(it.referenceFetchedAt.ifBlank { it.fetchedAt }))
            } ?: s.noDataDash,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_revision_label),
            value = data?.revisionAt?.let { s.byKyivTime(KyivTime.formatTimeShort(it)) } ?: s.noDataDash,
        )

        Spacer(Modifier.height(6.dp))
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = s.raw(R.string.diag_active_profile),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = profileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                    )
                }
                Spacer(Modifier.width(8.dp))
                QueueBadge(
                    name = queueName,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        val errorText = dataState.error
        if (!errorText.isNullOrBlank()) {
            Spacer(Modifier.height(10.dp))
            val translatedCode = dataState.errorCode?.takeIf { it.isNotBlank() }?.let { s.tr(it) }
            val message = if (translatedCode != null && !errorText.contains(translatedCode)) {
                "$errorText\n$translatedCode"
            } else {
                errorText
            }
            ErrorBanner(message = message, title = s.errorRefreshTitle)
        }

        Spacer(Modifier.height(12.dp))
        if (largeFont) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RefreshNowButton(
                    refreshing = refreshing,
                    onClick = onRefresh,
                    modifier = Modifier.fillMaxWidth(),
                )
                CopyReportButton(
                    onClick = onCopyReport,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RefreshNowButton(
                    refreshing = refreshing,
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f),
                )
                CopyReportButton(
                    onClick = onCopyReport,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RefreshNowButton(
    refreshing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    FilledTonalButton(
        onClick = onClick,
        enabled = !refreshing,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (refreshing) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
        } else {
            MsIcon(R.drawable.ic_ms_refresh, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = s.raw(R.string.diag_refresh_now),
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun CopyReportButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        MsIcon(R.drawable.ic_ms_list_alt, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = s.raw(R.string.diag_copy_report),
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Composable
private fun BackgroundStatusCard(
    s: AppStrings,
    backgroundMode: String,
    exactAlarmAllowed: Boolean,
    notificationsEffective: Boolean,
    batteryIgnoring: Boolean,
    workStates: Map<String, String>,
    historyDbBytes: Long?,
    notificationHistoryCount: Int,
    onOpenBackground: () -> Unit,
    onOpenNotificationHistory: () -> Unit,
    onOpenNotificationRules: () -> Unit,
) {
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
                    R.drawable.ic_ms_tune,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = s.raw(R.string.diag_background_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
        }
        Spacer(Modifier.height(8.dp))

        val modeValue = when (backgroundMode) {
            BackgroundModes.EXACT -> s.raw(R.string.diag_mode_exact)
            BackgroundModes.FOREGROUND -> s.raw(R.string.diag_mode_foreground)
            else -> s.raw(R.string.diag_mode_balanced)
        }
        DiagStatusRow(
            icon = R.drawable.ic_ms_tune,
            label = s.raw(R.string.diag_row_mode),
            value = modeValue,
        )

        val exactNeeded = backgroundMode == BackgroundModes.EXACT
        val exactValue = when {
            !exactNeeded -> s.raw(R.string.diag_exact_not_needed)
            exactAlarmAllowed -> s.raw(R.string.diag_exact_allowed)
            else -> s.raw(R.string.diag_exact_denied)
        }
        DiagStatusRow(
            icon = R.drawable.ic_ms_schedule,
            label = s.raw(R.string.diag_row_exact),
            value = exactValue,
            valueColor = if (exactNeeded && !exactAlarmAllowed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_notifications,
            label = s.raw(R.string.diag_row_notifications),
            value = s.raw(
                if (notificationsEffective) R.string.diag_notifications_allowed
                else R.string.diag_notifications_disabled,
            ),
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_bolt_fill,
            label = s.raw(R.string.diag_row_battery),
            value = s.raw(
                if (batteryIgnoring) R.string.diag_battery_unrestricted
                else R.string.diag_battery_optimized,
            ),
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
        )

        DiagStatusRow(
            icon = R.drawable.ic_ms_refresh,
            label = s.raw(R.string.diag_row_work_periodic),
            value = workStateLabel(s, workStates[BackgroundWork.UNIQUE_PERIODIC]),
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_schedule,
            label = s.raw(R.string.diag_row_work_boundary),
            value = workStateLabel(s, boundaryWorkState(workStates)),
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_warning,
            label = s.raw(R.string.diag_row_work_alert),
            value = workStateLabel(s, workStates[BackgroundWork.UNIQUE_NEXT_ALERT]),
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_open_in_new,
            label = s.raw(R.string.diag_row_work_immediate),
            value = workStateLabel(s, workStates[BackgroundWork.UNIQUE_IMMEDIATE]),
        )

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
        )

        DiagStatusRow(
            icon = R.drawable.ic_ms_history,
            label = s.raw(R.string.diag_row_history_db),
            value = historyDbBytes?.let { s.raw(R.string.diag_history_size_kb, formatKilobytes(it)) }
                ?: s.noDataDash,
        )
        DiagStatusRow(
            icon = R.drawable.ic_ms_notifications,
            label = s.raw(R.string.diag_row_notifications_history),
            value = notificationHistoryCount.toString(),
        )

        Spacer(Modifier.height(4.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = onOpenBackground) {
                Text(s.raw(R.string.diag_open_background), textAlign = TextAlign.Center)
            }
            TextButton(onClick = onOpenNotificationHistory) {
                Text(s.raw(R.string.diag_open_notification_history), textAlign = TextAlign.Center)
            }
            TextButton(onClick = onOpenNotificationRules) {
                Text(s.raw(R.string.diag_open_notification_rules), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun CurrentDataCard(s: AppStrings, dataState: DataState, nowMs: Long) {
    val data = dataState.data
    val transport = dataState.transport
    val channelText = if (transport == "cache") {
        s.dataChannelCache(transportLabel(s, data?.transport ?: "none"))
    } else {
        transportLabel(s, transport)
    }
    val publishedDates = data?.days
        ?.filter { it.hasSchedule }
        ?.joinToString(", ") { it.dateLabel }
        .orEmpty()
    val warnings = data?.warnings.orEmpty()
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
            Text(
                text = s.raw(R.string.diag_current_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
        }
        Spacer(Modifier.height(6.dp))
        DiagInfoRow(
            label = s.raw(R.string.diag_source_label),
            value = data?.source?.takeIf { it.isNotBlank() } ?: "off.energy.mk.ua",
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_channel_label),
            value = channelText,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_fetched_label),
            value = data?.let { s.byKyivTime(KyivTime.formatTimeShort(it.fetchedAt)) } ?: s.noDataDash,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_reference_label),
            value = data?.let {
                s.byKyivTime(KyivTime.formatTimeShort(it.referenceFetchedAt.ifBlank { it.fetchedAt }))
            } ?: s.noDataDash,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_revision_label),
            value = data?.revisionAt?.let { s.byKyivTime(KyivTime.formatTimeShort(it)) } ?: s.noDataDash,
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_dates_label),
            value = publishedDates.ifBlank { s.infoNoPublished },
        )
        DiagInfoRow(
            label = s.raw(R.string.diag_timezone_label),
            value = "Europe/Kyiv · ${KyivTime.utcOffsetLabel(nowMs)}",
        )
        if (warnings.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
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
                        Text(
                            text = s.raw(R.string.diag_warnings_title),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    warnings.forEach { warning ->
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
private fun AttemptCard(attempt: RefreshAttempt, stableKey: String) {
    val s = LocalAppStrings.current
    val statusColors = LocalEnergyStatusColors.current
    var expanded by rememberSaveable(stableKey) { mutableStateOf(false) }
    val rawDetails = attempt.errorRaw?.takeIf { it.isNotBlank() }
    EnergyCard(contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(
                        if (attempt.ok) statusColors.onContainer else MaterialTheme.colorScheme.errorContainer,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    icon = if (attempt.ok) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_cloud_off,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = if (attempt.ok) statusColors.onOnContainer else MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = triggerLabel(s, attempt.trigger),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = formatAttemptTimeKyiv(attempt.timestampMs),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(3.dp))
                val metaParts = buildList {
                    add(transportLabel(s, attempt.transport))
                    add(s.raw(R.string.diag_duration_ms, attempt.durationMs))
                    if (attempt.fromCache) add(s.raw(R.string.diag_from_cache_suffix))
                    if (attempt.warningsCount > 0) {
                        add(s.raw(R.string.diag_warnings_suffix, attempt.warningsCount))
                    }
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!attempt.ok) {
                    Spacer(Modifier.height(3.dp))
                    val errorLabel = attempt.errorCode?.takeIf { it.isNotBlank() }?.let { s.tr(it) }
                        ?: s.raw(R.string.diag_error_unknown)
                    Text(
                        text = errorLabel,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else if (!attempt.fetchedAt.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = s.raw(R.string.diag_attempt_fetched, KyivTime.formatTimeShort(attempt.fetchedAt)),
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!attempt.ok && rawDetails != null) {
                    Spacer(Modifier.height(4.dp))
                    val detailsLabel = s.raw(
                        if (expanded) R.string.diag_hide_details else R.string.diag_show_details,
                    )
                    val detailsState = s.raw(
                        if (expanded) R.string.diag_state_expanded else R.string.diag_state_collapsed,
                    )
                    val chevronRotation by animateFloatAsState(
                        targetValue = if (expanded) 180f else 0f,
                        label = "diag_details_chevron",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = { expanded = !expanded })
                            .semantics { stateDescription = detailsState }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = detailsLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        MsIcon(
                            R.drawable.ic_ms_expand_more,
                            contentDescription = null,
                            modifier = Modifier
                                .size(18.dp)
                                .rotate(chevronRotation),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    AnimatedVisibility(visible = expanded) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = rawDetails,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagInfoRow(label: String, value: String) {
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    if (largeFont) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    } else {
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
}

@Composable
private fun DiagStatusRow(
    @DrawableRes icon: Int,
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (largeFont) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = valueColor,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.46f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = valueColor,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(0.54f),
            )
        }
    }
}

@Composable
private fun ChannelChip(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun channelChip(s: AppStrings, transport: String): Triple<String, Color, Color> = when (transport) {
    "cache" -> Triple(
        s.raw(R.string.diag_channel_cache),
        MaterialTheme.colorScheme.surfaceContainerHigh,
        MaterialTheme.colorScheme.onSurfaceVariant,
    )
    "direct" -> Triple(
        s.raw(R.string.diag_channel_direct),
        MaterialTheme.colorScheme.primaryContainer,
        MaterialTheme.colorScheme.onPrimaryContainer,
    )
    "relay" -> Triple(
        s.raw(R.string.diag_channel_relay),
        MaterialTheme.colorScheme.tertiaryContainer,
        MaterialTheme.colorScheme.onTertiaryContainer,
    )
    else -> Triple(
        s.raw(R.string.diag_channel_none),
        MaterialTheme.colorScheme.surfaceContainerHigh,
        MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun relativeUpdatedLabel(s: AppStrings, fetchedAtMs: Long?, nowMs: Long): String {
    if (fetchedAtMs == null) return s.raw(R.string.diag_updated_unknown)
    val diff = (nowMs - fetchedAtMs).coerceAtLeast(0L)
    val relative = when {
        diff < 60_000L -> s.raw(R.string.diag_relative_now)
        diff < 3_600_000L -> s.raw(R.string.diag_relative_minutes, (diff / 60_000L).toInt())
        diff < 86_400_000L -> s.raw(R.string.diag_relative_hours, (diff / 3_600_000L).toInt())
        else -> s.raw(R.string.diag_relative_days, (diff / 86_400_000L).toInt())
    }
    return s.raw(R.string.diag_updated_relative, relative)
}

private fun triggerLabel(s: AppStrings, trigger: String): String = when (trigger) {
    "manual" -> s.raw(R.string.diag_trigger_manual)
    "app_start" -> s.raw(R.string.diag_trigger_app_start)
    "resume" -> s.raw(R.string.diag_trigger_resume)
    "auto" -> s.raw(R.string.diag_trigger_auto)
    "worker_periodic" -> s.raw(R.string.diag_trigger_worker_periodic)
    "worker_boundary" -> s.raw(R.string.diag_trigger_worker_boundary)
    "worker_immediate" -> s.raw(R.string.diag_trigger_worker_immediate)
    "worker_alert" -> s.raw(R.string.diag_trigger_worker_alert)
    "exact_alarm" -> s.raw(R.string.diag_trigger_exact_alarm)
    "foreground_service" -> s.raw(R.string.diag_trigger_foreground_service)
    else -> trigger
}

private fun workStateLabel(s: AppStrings, state: String?): String {
    val normalized = state?.trim()?.uppercase(Locale.ROOT).orEmpty()
    return when (normalized) {
        "" -> s.raw(R.string.diag_work_state_none)
        "ENQUEUED" -> s.raw(R.string.diag_work_state_enqueued)
        "RUNNING" -> s.raw(R.string.diag_work_state_running)
        "FAILED" -> s.raw(R.string.diag_work_state_failed)
        "CANCELLED" -> s.raw(R.string.diag_work_state_cancelled)
        "SUCCEEDED" -> s.raw(R.string.diag_work_state_succeeded)
        "BLOCKED" -> s.raw(R.string.diag_work_state_blocked)
        else -> state?.trim()?.takeIf { it.isNotBlank() } ?: s.raw(R.string.diag_work_state_none)
    }
}

private fun boundaryWorkState(states: Map<String, String>): String? {
    val a = states[BackgroundWork.UNIQUE_NEXT_CHECK_A]?.takeIf { it.isNotBlank() }
    val b = states[BackgroundWork.UNIQUE_NEXT_CHECK_B]?.takeIf { it.isNotBlank() }
    val combined = listOfNotNull(a, b)
    return combined.firstOrNull { it in ACTIVE_WORK_STATES } ?: combined.firstOrNull()
}

private fun readWorkStates(context: Context): Map<String, String> {
    val appContext = context.applicationContext ?: context
    val manager = WorkManager.getInstance(appContext)
    val names = listOf(
        BackgroundWork.UNIQUE_PERIODIC,
        BackgroundWork.UNIQUE_NEXT_CHECK_A,
        BackgroundWork.UNIQUE_NEXT_CHECK_B,
        BackgroundWork.UNIQUE_NEXT_ALERT,
        BackgroundWork.UNIQUE_IMMEDIATE,
    )
    val result = LinkedHashMap<String, String>()
    for (name in names) {
        result[name] = try {
            val infos = manager.getWorkInfosForUniqueWork(name).get()
            val active = infos.firstOrNull {
                it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.BLOCKED
            }
            (active ?: infos.lastOrNull())?.state?.name.orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }
    return result
}

private fun formatKilobytes(bytes: Long): String {
    if (bytes <= 0L) return "0"
    val kb = bytes / 1024.0
    return if (kb < 10.0) {
        String.format(Locale.ROOT, "%.1f", kb).replace('.', ',')
    } else {
        String.format(Locale.ROOT, "%.0f", kb)
    }
}

private fun canScheduleExactAlarms(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
    return try {
        alarmManager.canScheduleExactAlarms()
    } catch (_: Throwable) {
        false
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    return try {
        powerManager.isIgnoringBatteryOptimizations(context.packageName)
    } catch (_: Throwable) {
        false
    }
}

private fun oneLine(value: String): String = value.replace('\n', ' ').replace('\r', ' ').trim()

private fun buildDiagnosticsReport(
    context: Context,
    appVersion: String,
    prefs: UserPrefs,
    dataState: DataState,
    diagnostics: List<RefreshAttempt>,
    exactAlarmAllowed: Boolean,
    notificationsEffective: Boolean,
    batteryIgnoring: Boolean,
    queueName: String,
    nowMs: Long,
): String {
    val sb = StringBuilder()
    sb.append("Energy MK diagnostics\n")
    sb.append("app=").append(oneLine(appVersion)).append('\n')
    sb.append("android=").append(Build.VERSION.RELEASE).append(" sdk=").append(Build.VERSION.SDK_INT).append('\n')
    sb.append("device=").append(oneLine("${Build.MANUFACTURER} ${Build.MODEL}")).append('\n')
    val profileKind = if (prefs.activeProfile().name.isBlank()) "default" else "custom"
    sb.append("profile=").append(profileKind).append(" queue=").append(oneLine(queueName)).append('\n')
    sb.append("mode=").append(BackgroundModes.normalize(prefs.backgroundMode)).append('\n')
    sb.append("notifications=").append(notificationsEffective).append('\n')
    sb.append("exact_alarm=").append(exactAlarmAllowed).append('\n')
    sb.append("battery_ignoring=").append(batteryIgnoring).append('\n')
    val data = dataState.data
    val fetchedAt = data?.fetchedAt?.takeIf { it.isNotBlank() } ?: "none"
    sb.append("data_fetched=").append(oneLine(fetchedAt))
        .append(" transport=").append(dataState.transport)
        .append(" from_cache=").append(dataState.fromCache)
        .append(" refreshing=").append(dataState.refreshing)
        .append('\n')
    val errorParts = buildList {
        dataState.errorCode?.takeIf { it.isNotBlank() }?.let { add("code=${oneLine(it)}") }
        dataState.errorRaw?.takeIf { it.isNotBlank() }?.let { add("raw=${oneLine(it).take(500)}") }
        dataState.error?.takeIf { it.isNotBlank() }?.let { add("message=${oneLine(it)}") }
    }
    sb.append("error=").append(errorParts.joinToString(" | ").ifBlank { "none" }).append('\n')
    sb.append("copied_at=").append(Instant.ofEpochMilli(nowMs)).append(" epoch_ms=").append(nowMs).append('\n')
    sb.append("--- last attempts ---\n")
    diagnostics.take(10).forEach { attempt ->
        sb.append(Instant.ofEpochMilli(attempt.timestampMs))
            .append(" (").append(attempt.timestampMs).append(")")
            .append(" trigger=").append(oneLine(attempt.trigger))
            .append(" ok=").append(attempt.ok)
            .append(" transport=").append(attempt.transport)
            .append(" from_cache=").append(attempt.fromCache)
            .append(" duration_ms=").append(attempt.durationMs)
            .append(" fetched_at=").append(attempt.fetchedAt?.let(::oneLine) ?: "-")
            .append(" error_code=").append(attempt.errorCode?.let(::oneLine) ?: "-")
            .append(" error_raw=").append(attempt.errorRaw?.let { oneLine(it).take(500) } ?: "-")
            .append('\n')
    }
    return sb.toString().trimEnd()
}
