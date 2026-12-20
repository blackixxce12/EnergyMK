@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import ua.mk.energy.app.R
import ua.mk.energy.app.core.NotificationKinds
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.notifications.NotificationDelivery
import ua.mk.energy.app.notifications.NotificationRecord
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime

private const val NHIST_FILTER_ALL = "all"
private const val NHIST_FILTER_POSTED = "posted"
private const val NHIST_FILTER_MISSED = "missed"

private val NhistTimeFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM, HH:mm", Locale.ROOT)

/** "dd.MM, HH:mm" in Kyiv time; falls back to fixed UTC+2 if the time zone database is unusable. */
private fun nhistFormatTime(timestampMs: Long): String = try {
    NhistTimeFormatter.format(Instant.ofEpochMilli(timestampMs).atZone(KyivTime.zone))
} catch (_: Throwable) {
    try {
        NhistTimeFormatter.format(Instant.ofEpochMilli(timestampMs).atOffset(ZoneOffset.ofHours(2)))
    } catch (_: Throwable) {
        "—"
    }
}

@Composable
fun NotificationHistoryScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val history by viewModel.notificationHistory.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.reloadNotificationHistory() }

    var filter by rememberSaveable { mutableStateOf(NHIST_FILTER_ALL) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    // The store keeps records newest-first, but sort defensively so the UI never depends on it.
    val sorted = remember(history) { history.sortedByDescending { it.timestampMs } }
    val total = sorted.size
    val posted = remember(sorted) { sorted.count { !NotificationDelivery.isMissed(it.delivery) } }
    val missed = total - posted
    val filtered = remember(sorted, filter) {
        when (filter) {
            NHIST_FILTER_POSTED -> sorted.filter { !NotificationDelivery.isMissed(it.delivery) }
            NHIST_FILTER_MISSED -> sorted.filter { NotificationDelivery.isMissed(it.delivery) }
            else -> sorted
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "nhist-summary") {
            HistorySummaryCard(
                total = total,
                posted = posted,
                missed = missed,
                filter = filter,
                onFilter = { filter = it },
                onClear = { confirmClear = true },
            )
        }
        if (total == 0) {
            item(key = "nhist-empty") {
                HistoryEmptyCard(onTest = { viewModel.sendTestNotification() })
            }
        } else if (filtered.isEmpty()) {
            item(key = "nhist-filter-empty") {
                EnergyCard {
                    Text(
                        text = s.raw(R.string.nhist_filter_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = s.raw(R.string.nhist_filter_empty_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { filter = NHIST_FILTER_ALL }) {
                        Text(s.raw(R.string.nhist_show_all))
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { record ->
                NotificationRecordCard(record = record)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(s.raw(R.string.nhist_clear_title)) },
            text = {
                Text(
                    text = s.raw(R.string.nhist_clear_text),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clearNotificationHistory()
                }) {
                    Text(
                        text = s.raw(R.string.nhist_clear_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(s.actionCancel)
                }
            },
        )
    }
}

@Composable
private fun HistorySummaryCard(
    total: Int,
    posted: Int,
    missed: Int,
    filter: String,
    onFilter: (String) -> Unit,
    onClear: () -> Unit,
) {
    val s = LocalAppStrings.current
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
                    R.drawable.ic_ms_history,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    s.raw(R.string.nhist_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    s.raw(R.string.nhist_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (largeFont) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HistoryStatTile(
                    count = total,
                    label = s.raw(R.string.nhist_stat_total),
                    modifier = Modifier.fillMaxWidth(),
                )
                HistoryStatTile(
                    count = posted,
                    label = s.raw(R.string.nhist_stat_posted),
                    modifier = Modifier.fillMaxWidth(),
                )
                HistoryStatTile(
                    count = missed,
                    label = s.raw(R.string.nhist_stat_missed),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HistoryStatTile(
                    count = total,
                    label = s.raw(R.string.nhist_stat_total),
                    modifier = Modifier.weight(1f),
                )
                HistoryStatTile(
                    count = posted,
                    label = s.raw(R.string.nhist_stat_posted),
                    modifier = Modifier.weight(1f),
                )
                HistoryStatTile(
                    count = missed,
                    label = s.raw(R.string.nhist_stat_missed),
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        val filters = listOf(
            NHIST_FILTER_ALL to s.raw(R.string.nhist_filter_all, total),
            NHIST_FILTER_POSTED to s.raw(R.string.nhist_filter_posted, posted),
            NHIST_FILTER_MISSED to s.raw(R.string.nhist_filter_missed, missed),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            filters.forEach { (key, label) ->
                val selected = filter == key
                FilterChip(
                    selected = selected,
                    onClick = { onFilter(key) },
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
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
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onClear,
            enabled = total > 0,
            modifier = Modifier.align(Alignment.End),
        ) {
            MsIcon(
                R.drawable.ic_ms_close,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(s.raw(R.string.nhist_clear))
        }
    }
}

@Composable
private fun HistoryStatTile(count: Int, label: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun HistoryEmptyCard(onTest: () -> Unit) {
    val s = LocalAppStrings.current
    EnergyCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_notifications,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = s.raw(R.string.nhist_empty_title),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = s.raw(R.string.nhist_empty_text),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onTest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    R.drawable.ic_ms_notifications,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(R.string.nhist_test_button),
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = s.raw(R.string.nhist_empty_limit),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private data class HistoryKindVisual(
    @DrawableRes val icon: Int,
    val container: Color,
    val content: Color,
)

@Composable
private fun historyKindVisual(kind: String): HistoryKindVisual {
    val c = LocalEnergyStatusColors.current
    val scheme = MaterialTheme.colorScheme
    return when (kind) {
        NotificationKinds.WARNING -> HistoryKindVisual(
            icon = R.drawable.ic_ms_warning,
            container = c.probablyContainer,
            content = c.onProbablyContainer,
        )
        NotificationKinds.OUTAGE_START -> HistoryKindVisual(
            icon = R.drawable.ic_ms_power_off,
            container = c.offContainer,
            content = c.onOffContainer,
        )
        NotificationKinds.RESTORE -> HistoryKindVisual(
            icon = R.drawable.ic_ms_lightbulb,
            container = c.onContainer,
            content = c.onOnContainer,
        )
        NotificationKinds.UNCERTAINTY -> HistoryKindVisual(
            icon = R.drawable.ic_ms_question_mark,
            container = c.probablyContainer,
            content = c.onProbablyContainer,
        )
        NotificationKinds.SCHEDULE_CHANGE -> HistoryKindVisual(
            icon = R.drawable.ic_ms_update,
            container = scheme.secondaryContainer,
            content = scheme.onSecondaryContainer,
        )
        NotificationKinds.TEST -> HistoryKindVisual(
            icon = R.drawable.ic_ms_notifications,
            container = scheme.primaryContainer,
            content = scheme.onPrimaryContainer,
        )
        else -> HistoryKindVisual(
            icon = R.drawable.ic_ms_notifications,
            container = scheme.surfaceContainerHighest,
            content = scheme.onSurfaceVariant,
        )
    }
}

private data class HistoryDeliveryVisual(
    @DrawableRes val icon: Int,
    val label: String,
    val container: Color,
    val content: Color,
)

@Composable
private fun historyDeliveryVisual(delivery: String, s: AppStrings): HistoryDeliveryVisual {
    val c = LocalEnergyStatusColors.current
    val scheme = MaterialTheme.colorScheme
    return when (delivery) {
        NotificationDelivery.POSTED -> HistoryDeliveryVisual(
            icon = R.drawable.ic_ms_check,
            label = s.raw(R.string.nhist_delivery_posted),
            container = c.onContainer,
            content = c.onOnContainer,
        )
        NotificationDelivery.SUPPRESSED_QUIET -> HistoryDeliveryVisual(
            icon = R.drawable.ic_ms_info,
            label = s.raw(R.string.nhist_delivery_quiet),
            container = scheme.tertiaryContainer,
            content = scheme.onTertiaryContainer,
        )
        NotificationDelivery.SUPPRESSED_SYSTEM -> HistoryDeliveryVisual(
            icon = R.drawable.ic_ms_cloud_off,
            label = s.raw(R.string.nhist_delivery_system),
            container = scheme.errorContainer,
            content = scheme.onErrorContainer,
        )
        NotificationDelivery.FAILED -> HistoryDeliveryVisual(
            icon = R.drawable.ic_ms_warning,
            label = s.raw(R.string.nhist_delivery_failed),
            container = scheme.errorContainer,
            content = scheme.onErrorContainer,
        )
        else -> HistoryDeliveryVisual(
            icon = R.drawable.ic_ms_warning,
            label = s.raw(R.string.nhist_delivery_failed),
            container = scheme.errorContainer,
            content = scheme.onErrorContainer,
        )
    }
}

@Composable
private fun NotificationRecordCard(record: NotificationRecord) {
    val s = LocalAppStrings.current
    val kindVisual = historyKindVisual(record.kind)
    val deliveryVisual = historyDeliveryVisual(record.delivery, s)
    val profileName = record.profileName.trim().ifBlank { s.raw(R.string.prof_default_name) }
    val queueName = record.queueName.trim().ifBlank { "—" }
    val meta = s.raw(
        R.string.nhist_meta,
        nhistFormatTime(record.timestampMs),
        profileName,
        queueName,
    )
    EnergyCard(contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(kindVisual.container),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    kindVisual.icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = kindVisual.content,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = deliveryVisual.container,
                    contentColor = deliveryVisual.content,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MsIcon(
                            deliveryVisual.icon,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = deliveryVisual.content,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = deliveryVisual.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        val body = record.body.trim()
        if (body.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            RecordBody(body = body, recordId = record.id)
        }
        val detail = record.deliveryDetail?.trim().orEmpty()
        if (record.delivery == NotificationDelivery.FAILED && detail.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = s.raw(R.string.nhist_failed_detail, detail),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RecordBody(body: String, recordId: String) {
    val s = LocalAppStrings.current
    var expanded by remember(recordId) { mutableStateOf(false) }
    var hasOverflow by remember(recordId, body) { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result ->
                if (!expanded) {
                    hasOverflow = result.hasVisualOverflow
                }
            },
        )
        if (hasOverflow || expanded) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
            ) {
                Text(
                    text = s.raw(if (expanded) R.string.nhist_show_less else R.string.nhist_show_more),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}
