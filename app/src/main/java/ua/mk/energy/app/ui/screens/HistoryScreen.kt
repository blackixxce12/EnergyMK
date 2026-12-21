@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import ua.mk.energy.app.R
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.normalizedSlotStart
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.history.ScheduleVersion
import ua.mk.energy.app.history.SlotDiff
import ua.mk.energy.app.history.SlotDiffKind
import ua.mk.energy.app.history.VersionDiff
import ua.mk.energy.app.history.diffVersions
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.DayBlock
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.LoadingBlock
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.StatusLegend
import ua.mk.energy.app.ui.components.categoryVisual
import ua.mk.energy.app.ui.components.statusVisual
import ua.mk.energy.app.ui.components.dayBlocks
import ua.mk.energy.app.ui.components.rememberExpandedSheetState
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

// ---------------------------------------------------------------------------
// Pure helpers (no composition)
// ---------------------------------------------------------------------------

private val HISTORY_CAPTURE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM, HH:mm", Locale.ROOT)

/** "dd.MM, HH:mm" in Europe/Kyiv for a stored capture timestamp. */
private fun formatCaptured(ms: Long): String =
    HISTORY_CAPTURE_FMT.format(Instant.ofEpochMilli(ms).atZone(KyivTime.zone))

private fun slotStatusAt(version: ScheduleVersion, index: Int): String =
    version.statuses.getOrElse(index) { Statuses.ON }

/** Initial schedule label for index 0, otherwise "Change No. N". */
private fun versionKindLabel(s: AppStrings, index: Int): String =
    if (index <= 0) {
        s.raw(R.string.hist_version_initial)
    } else {
        s.raw(R.string.hist_version_change, index)
    }

private data class CategoryCounts(val lightMin: Int, val offMin: Int, val probablyMin: Int)

private fun categoryCounts(statuses: List<String>): CategoryCounts {
    var on = 0
    var off = 0
    var probably = 0
    for (index in 0 until Statuses.SLOT_COUNT) {
        when (statusCategory(statuses.getOrElse(index) { Statuses.ON })) {
            StatusCategory.ON -> on++
            StatusCategory.OFF -> off++
            StatusCategory.PROBABLY -> probably++
        }
    }
    return CategoryCounts(
        lightMin = on * Statuses.SLOT_MINUTES,
        offMin = off * Statuses.SLOT_MINUTES,
        probablyMin = probably * Statuses.SLOT_MINUTES,
    )
}

private data class DiffGroup(
    val kind: SlotDiffKind,
    val startIndex: Int,
    val endIndex: Int,
    val start: String,
    val end: String,
    val count: Int,
    val before: String,
    val after: String,
)

/** Groups consecutive changed slots of the same kind into time ranges. */
private fun groupDiffSlots(slots: List<SlotDiff>): List<DiffGroup> {
    val groups = mutableListOf<DiffGroup>()
    for (slot in slots) {
        if (!slot.changed) continue
        val last = groups.lastOrNull()
        if (last != null &&
            last.kind == slot.kind &&
            last.before == slot.before &&
            last.after == slot.after &&
            last.endIndex + 1 == slot.index
        ) {
            groups[groups.lastIndex] = last.copy(
                endIndex = slot.index,
                end = slot.end,
                count = last.count + 1,
            )
        } else {
            groups += DiffGroup(
                kind = slot.kind,
                startIndex = slot.index,
                endIndex = slot.index,
                start = slot.start,
                end = slot.end,
                count = 1,
                before = slot.before,
                after = slot.after,
            )
        }
    }
    return groups
}

private data class DiffKindStyle(
    val label: String,
    val icon: Int,
    val accent: Color,
    val container: Color,
)

@Composable
private fun diffKindStyle(kind: SlotDiffKind, s: AppStrings): DiffKindStyle {
    val onVisual = categoryVisual(Statuses.ON)
    val offVisual = categoryVisual(Statuses.OFF)
    val probablyVisual = categoryVisual(Statuses.PROBABLY_OFF)
    return when (kind) {
        SlotDiffKind.ADDED_OUTAGE -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_added_outage),
            icon = R.drawable.ic_ms_power_off,
            accent = offVisual.accent,
            container = offVisual.container,
        )
        SlotDiffKind.REMOVED_OUTAGE -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_removed_outage),
            icon = R.drawable.ic_ms_lightbulb_fill,
            accent = onVisual.accent,
            container = onVisual.container,
        )
        SlotDiffKind.ADDED_UNCERTAINTY -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_added_uncertainty),
            icon = R.drawable.ic_ms_question_mark,
            accent = probablyVisual.accent,
            container = probablyVisual.container,
        )
        SlotDiffKind.REMOVED_UNCERTAINTY -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_removed_uncertainty),
            icon = R.drawable.ic_ms_lightbulb_fill,
            accent = onVisual.accent,
            container = onVisual.container,
        )
        SlotDiffKind.UNCERTAINTY_TO_OUTAGE -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_uncertainty_to_outage),
            icon = R.drawable.ic_ms_power_off,
            accent = offVisual.accent,
            container = offVisual.container,
        )
        SlotDiffKind.OUTAGE_TO_UNCERTAINTY -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_outage_to_uncertainty),
            icon = R.drawable.ic_ms_question_mark,
            accent = probablyVisual.accent,
            container = probablyVisual.container,
        )
        SlotDiffKind.DETAIL_CHANGED -> DiffKindStyle(
            label = s.raw(R.string.hist_kind_detail_changed),
            icon = R.drawable.ic_ms_info,
            accent = MaterialTheme.colorScheme.onSecondaryContainer,
            container = MaterialTheme.colorScheme.secondaryContainer,
        )
        SlotDiffKind.SAME -> DiffKindStyle(
            label = s.raw(R.string.hist_legend_unchanged),
            icon = R.drawable.ic_ms_check,
            accent = MaterialTheme.colorScheme.onSurfaceVariant,
            container = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

@Composable
fun HistoryScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val historyState by viewModel.historyState.collectAsStateWithLifecycle()
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val selectedQueueName by viewModel.selectedQueueName.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)

    LaunchedEffect(Unit) { viewModel.reloadHistory() }

    // Cached history stays usable even when the live data snapshot is not loaded yet.
    val timeSeries = dataState.data?.timeSeries ?: emptyList()
    val active = prefs.activeProfile()
    val profileName = active.name.ifBlank { s.raw(R.string.prof_default_name) }
    val queueName = historyState.queueName.ifBlank { selectedQueueName }
    val dates = remember(historyState.dates) { historyState.dates.sorted() }
    val selectedDate = historyState.selectedDate
    val versions = historyState.versions

    var baseIndex by rememberSaveable { mutableIntStateOf(0) }
    var targetIndex by rememberSaveable { mutableIntStateOf(0) }
    var displayMode by rememberSaveable { mutableStateOf("after") }
    var pickerFor by rememberSaveable { mutableStateOf<String?>(null) }
    var lastSelectionKey by rememberSaveable { mutableStateOf("") }

    val selectionKey = "${historyState.queueId}|${selectedDate}|${versions.size}"
    // Every new date/queue/version set starts from the latest two versions; returning
    // to the tab keeps the user's saved comparison selection.
    LaunchedEffect(selectionKey) {
        val size = versions.size
        if (selectionKey != lastSelectionKey) {
            lastSelectionKey = selectionKey
            baseIndex = (size - 2).coerceAtLeast(0)
            targetIndex = (size - 1).coerceAtLeast(0)
            displayMode = if (size >= 2) "diff" else "after"
        }
        val lastIndex = (size - 1).coerceAtLeast(0)
        baseIndex = baseIndex.coerceIn(0, lastIndex)
        targetIndex = targetIndex.coerceIn(0, lastIndex)
    }

    Column(modifier = modifier.fillMaxSize()) {
        HistoryHeader(
            profileName = profileName,
            profileColorIndex = active.colorIndex,
            queueName = queueName,
            dates = dates,
            selectedDate = selectedDate,
            nowMs = coarseNow.epochMs,
            onSelectDate = { viewModel.selectHistoryDate(it) },
        )
        PullToRefreshBox(
            isRefreshing = dataState.refreshing,
            onRefresh = { viewModel.refresh(true) },
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            when {
                dates.isEmpty() && historyState.loading -> {
                    item(key = "loading") { LoadingBlock(s.raw(R.string.hist_loading)) }
                }
                dates.isEmpty() -> {
                    item(key = "empty") {
                        EmptyHistoryCard(
                            profileName = profileName,
                            profileColorIndex = active.colorIndex,
                            queueName = queueName,
                            refreshing = dataState.refreshing,
                            onRefresh = { viewModel.refresh(true) },
                        )
                    }
                    item(key = "footer") { HistoryFooterCard(nowMs = coarseNow.epochMs) }
                }
                selectedDate == null && historyState.loading -> {
                    item(key = "loading") { LoadingBlock(s.raw(R.string.hist_loading)) }
                }
                selectedDate == null -> {
                    item(key = "pick-date") {
                        InfoStateCard(
                            icon = R.drawable.ic_ms_calendar_month,
                            title = s.raw(R.string.hist_pick_date_title),
                            text = s.raw(R.string.hist_pick_date_text),
                        )
                    }
                    item(key = "footer") { HistoryFooterCard(nowMs = coarseNow.epochMs) }
                }
                versions.isEmpty() && historyState.loading -> {
                    item(key = "loading") { LoadingBlock(s.raw(R.string.hist_loading)) }
                    item(key = "footer") { HistoryFooterCard(nowMs = coarseNow.epochMs) }
                }
                versions.isEmpty() -> {
                    item(key = "no-versions") {
                        InfoStateCard(
                            icon = R.drawable.ic_ms_history,
                            title = s.raw(R.string.hist_date_empty_title),
                            text = s.raw(R.string.hist_date_empty_text),
                        )
                    }
                    item(key = "footer") { HistoryFooterCard(nowMs = coarseNow.epochMs) }
                }
                else -> {
                    val activeDate = selectedDate
                    val safeTarget = targetIndex.coerceIn(0, versions.lastIndex)
                    item(key = "summary") {
                        HistorySummaryCard(
                            selectedDate = activeDate,
                            versions = versions,
                            nowMs = coarseNow.epochMs,
                        )
                    }
                    item(key = "compare") {
                        VersionCompareCard(
                            versions = versions,
                            timeSeries = timeSeries,
                            baseIndex = baseIndex.coerceIn(0, versions.lastIndex),
                            targetIndex = safeTarget,
                            displayMode = displayMode,
                            pickerFor = pickerFor,
                            onSelectBase = { picked ->
                                baseIndex = picked
                                pickerFor = null
                            },
                            onSelectTarget = { picked ->
                                targetIndex = picked
                                pickerFor = null
                            },
                            onOpenPicker = { pickerFor = it },
                            onDismissPicker = { pickerFor = null },
                            onDisplayModeChange = { displayMode = it },
                        )
                    }
                    item(key = "timeline-header") {
                        SectionHeader(
                            title = s.raw(R.string.hist_timeline_title),
                            subtitle = s.raw(R.string.hist_timeline_subtitle),
                        )
                    }
                    items(
                        count = versions.size,
                        key = { position -> "version-${versions[versions.lastIndex - position].id}" },
                    ) { position ->
                        val index = versions.lastIndex - position
                        val version = versions[index]
                        val previous = if (index > 0) versions[index - 1] else null
                        VersionTimelineCard(
                            version = version,
                            index = index,
                            previous = previous,
                            timeSeries = timeSeries,
                            isTarget = index == safeTarget,
                            onClick = {
                                baseIndex = (index - 1).coerceAtLeast(0)
                                targetIndex = index
                                displayMode = "diff"
                            },
                        )
                    }
                    item(key = "footer") { HistoryFooterCard(nowMs = coarseNow.epochMs) }
                }
            }
        }
        }
    }
}

// ---------------------------------------------------------------------------
// Header (active profile + queue + date chips)
// ---------------------------------------------------------------------------

@Composable
private fun HistoryHeader(
    profileName: String,
    profileColorIndex: Int,
    queueName: String,
    dates: List<String>,
    selectedDate: String?,
    nowMs: Long,
    onSelectDate: (String) -> Unit,
) {
    val s = LocalAppStrings.current
    val dateListState = rememberLazyListState()
    LaunchedEffect(selectedDate, dates) {
        val selectedIndex = dates.indexOf(selectedDate)
        if (selectedIndex >= 0) {
            dateListState.animateScrollToItem(selectedIndex)
        }
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(Color(ProfilePalette.colorArgb(profileColorIndex))),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = profileName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = s.raw(R.string.hist_header_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    QueueBadge(name = queueName)
                }
                if (dates.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    LazyRow(
                        state = dateListState,
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(
                            count = dates.size,
                            key = { index -> dates[index] },
                        ) { index ->
                            val date = dates[index]
                            val isSelected = date == selectedDate
                            FilterChip(
                                selected = isSelected,
                                onClick = { onSelectDate(date) },
                                label = {
                                    Text(
                                        text = KyivTime.dateChipLabel(date, s, nowMs),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                },
                                leadingIcon = if (isSelected) {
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
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        }
    }
}

// ---------------------------------------------------------------------------
// Empty / edge state cards
// ---------------------------------------------------------------------------

@Composable
private fun EmptyHistoryCard(
    profileName: String,
    profileColorIndex: Int,
    queueName: String,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    val s = LocalAppStrings.current
    EnergyCard(contentPadding = PaddingValues(20.dp)) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_history,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = s.raw(R.string.hist_empty_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = s.raw(R.string.hist_empty_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(ProfilePalette.colorArgb(profileColorIndex))),
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            text = profileName,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = s.raw(R.string.hist_empty_scope, queueName),
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            FilledTonalButton(
                onClick = onRefresh,
                enabled = !refreshing,
                shape = RoundedCornerShape(50),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                } else {
                    MsIcon(R.drawable.ic_ms_refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (refreshing) {
                        s.raw(R.string.hist_refreshing)
                    } else {
                        s.raw(R.string.hist_empty_refresh)
                    },
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun InfoStateCard(icon: Int, title: String, text: String) {
    EnergyCard(contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Republish summary
// ---------------------------------------------------------------------------

@Composable
private fun HistorySummaryCard(
    selectedDate: String,
    versions: List<ScheduleVersion>,
    nowMs: Long,
) {
    val s = LocalAppStrings.current
    if (versions.isEmpty()) return
    val republishCount = (versions.size - 1).coerceAtLeast(0)
    val firstTime = formatCaptured(versions.first().capturedAtMs)
    val lastTime = formatCaptured(versions.last().capturedAtMs)

    EnergyCard(contentPadding = PaddingValues(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_history,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = KyivTime.dayTitle(selectedDate, KyivTime.formatDateLabel(selectedDate), s, nowMs),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = s.raw(R.string.hist_summary_kicker),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stacked = LocalDensity.current.fontScale >= 1.3f || maxWidth < 280.dp
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryMetricTile(
                        icon = R.drawable.ic_ms_update,
                        value = republishCount,
                        label = s.raw(R.string.hist_summary_republishes),
                        a11y = s.raw(R.string.hist_summary_republishes_a11y, republishCount),
                    )
                    SummaryMetricTile(
                        icon = R.drawable.ic_ms_history,
                        value = versions.size,
                        label = s.raw(R.string.hist_summary_versions),
                        a11y = s.raw(R.string.hist_summary_versions_a11y, versions.size),
                    )
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SummaryMetricTile(
                        icon = R.drawable.ic_ms_update,
                        value = republishCount,
                        label = s.raw(R.string.hist_summary_republishes),
                        a11y = s.raw(R.string.hist_summary_republishes_a11y, republishCount),
                        modifier = Modifier.weight(1f),
                    )
                    SummaryMetricTile(
                        icon = R.drawable.ic_ms_history,
                        value = versions.size,
                        label = s.raw(R.string.hist_summary_versions),
                        a11y = s.raw(R.string.hist_summary_versions_a11y, versions.size),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val noRepublishText = if (republishCount == 0) s.raw(R.string.hist_summary_no_republish) else null
        if (noRepublishText != null) {
            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = noRepublishText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
        Text(
            text = s.raw(R.string.hist_summary_times, versions.size, firstTime, lastTime),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (versions.any { it.legacyCollapsed }) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = s.raw(R.string.hist_legacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SummaryMetricTile(
    icon: Int,
    value: Int,
    label: String,
    a11y: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.clearAndSetSemantics { contentDescription = a11y },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MsIcon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = value.toString(),
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Version comparison card
// ---------------------------------------------------------------------------

@Composable
private fun VersionCompareCard(
    versions: List<ScheduleVersion>,
    timeSeries: List<TimeSlot>,
    baseIndex: Int,
    targetIndex: Int,
    displayMode: String,
    pickerFor: String?,
    onSelectBase: (Int) -> Unit,
    onSelectTarget: (Int) -> Unit,
    onOpenPicker: (String) -> Unit,
    onDismissPicker: () -> Unit,
    onDisplayModeChange: (String) -> Unit,
) {
    val s = LocalAppStrings.current
    if (versions.isEmpty()) return

    val safeBase = baseIndex.coerceIn(0, versions.lastIndex)
    val safeTarget = targetIndex.coerceIn(0, versions.lastIndex)
    val beforeVersion = versions[safeBase]
    val afterVersion = versions[safeTarget]
    val diff = remember(beforeVersion, afterVersion, timeSeries) {
        diffVersions(beforeVersion, afterVersion, timeSeries)
    }
    val changedIndices = remember(diff) { diff.changedIndices.toSet() }
    val highlightDiff = displayMode == "diff" && diff.hasChanges
    val displayedVersion = if (displayMode == "before") beforeVersion else afterVersion
    val displayedIndex = if (displayMode == "before") safeBase else safeTarget
    val displayedStatuses = remember(displayedVersion) {
        List(Statuses.SLOT_COUNT) { index -> slotStatusAt(displayedVersion, index) }
    }

    EnergyCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_compare_arrows,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.raw(R.string.hist_compare_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = s.raw(R.string.hist_compare_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        VersionSelectorRow(
            label = s.raw(R.string.hist_selector_base),
            kindLabel = versionKindLabel(s, safeBase),
            time = formatCaptured(beforeVersion.capturedAtMs),
            onClick = { onOpenPicker("base") },
        )
        Spacer(Modifier.height(8.dp))
        VersionSelectorRow(
            label = s.raw(R.string.hist_selector_target),
            kindLabel = versionKindLabel(s, safeTarget),
            time = formatCaptured(afterVersion.capturedAtMs),
            onClick = { onOpenPicker("target") },
        )
        Spacer(Modifier.height(12.dp))
        ModeControl(displayMode = displayMode, onSelect = onDisplayModeChange)

        if (versions.size == 1) {
            Spacer(Modifier.height(10.dp))
            NoticeBanner(
                text = s.raw(R.string.hist_single_version_note),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                icon = R.drawable.ic_ms_info,
            )
        }

        Spacer(Modifier.height(12.dp))
        val displayedTime = formatCaptured(displayedVersion.capturedAtMs)
        val caption = when (displayMode) {
            "before" -> s.raw(
                R.string.hist_display_before,
                versionKindLabel(s, displayedIndex),
                displayedTime,
            )
            "after" -> s.raw(
                R.string.hist_display_after,
                versionKindLabel(s, displayedIndex),
                displayedTime,
            )
            else -> s.raw(
                R.string.hist_display_diff,
                versionKindLabel(s, safeTarget),
                formatCaptured(afterVersion.capturedAtMs),
            )
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(15.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
        Spacer(Modifier.height(10.dp))

        HistoryGridCard(
            statuses = displayedStatuses,
            timeSeries = timeSeries,
            changedIndices = if (highlightDiff) changedIndices else emptySet(),
            dimUnchanged = highlightDiff,
        )

        Spacer(Modifier.height(12.dp))
        if (displayMode == "diff") {
            when {
                safeBase == safeTarget -> {
                    NoticeBanner(
                        text = s.raw(R.string.hist_diff_same_version),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        icon = R.drawable.ic_ms_info,
                    )
                    Spacer(Modifier.height(8.dp))
                    StatusLegend()
                }
                !diff.hasChanges -> {
                    NoticeBanner(
                        text = s.raw(R.string.hist_diff_no_changes),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        icon = R.drawable.ic_ms_check,
                    )
                    Spacer(Modifier.height(8.dp))
                    StatusLegend()
                }
                else -> {
                    DiffLegendRow()
                    Spacer(Modifier.height(8.dp))
                    StatusLegend()
                    Spacer(Modifier.height(12.dp))
                    DiffSummaryChips(diff = diff)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = s.raw(R.string.hist_diff_what_changed),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(6.dp))
                    val groups = remember(diff) { groupDiffSlots(diff.slots) }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { group -> DiffGroupRow(group = group) }
                    }
                }
            }
        } else {
            StatusLegend()
        }
    }

    val picker = pickerFor
    if (picker != null) {
        VersionPickerSheet(
            pickerFor = picker,
            versions = versions,
            selectedIndex = if (picker == "base") safeBase else safeTarget,
            onSelect = { picked ->
                if (picker == "base") onSelectBase(picked) else onSelectTarget(picked)
            },
            onDismiss = onDismissPicker,
        )
    }
}

@Composable
private fun VersionSelectorRow(
    label: String,
    kindLabel: String,
    time: String,
    onClick: () -> Unit,
) {
    val s = LocalAppStrings.current
    val a11y = s.raw(R.string.hist_selector_a11y, label, kindLabel, time)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics { role = Role.Button },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .clearAndSetSemantics { contentDescription = a11y },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$label · $kindLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = time,
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(8.dp))
            MsIcon(
                R.drawable.ic_ms_expand_more,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ModeControl(displayMode: String, onSelect: (String) -> Unit) {
    val s = LocalAppStrings.current
    val modes = listOf(
        "before" to s.raw(R.string.hist_mode_before),
        "after" to s.raw(R.string.hist_mode_after),
        "diff" to s.raw(R.string.hist_mode_diff),
    )
    val selectedIndex = modes.indexOfFirst { it.first == displayMode }.coerceAtLeast(0)
    // Segmented buttons clip at larger fonts; switch to wrapping chips instead.
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    if (largeFont) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            modes.forEachIndexed { _, (mode, label) ->
                val isSelected = mode == displayMode
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelect(mode) },
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        )
                    },
                    leadingIcon = if (isSelected) {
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
    } else {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            modes.forEachIndexed { index, (_, label) ->
                SegmentedButton(
                    selected = index == selectedIndex,
                    onClick = { onSelect(modes[index].first) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        activeBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        inactiveBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    ),
                    label = {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                        )
                    },
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Version picker sheet
// ---------------------------------------------------------------------------

@Composable
private fun VersionPickerSheet(
    pickerFor: String,
    versions: List<ScheduleVersion>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val isBase = pickerFor == "base"
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text(
                text = s.raw(if (isBase) R.string.hist_picker_base_title else R.string.hist_picker_target_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = s.raw(R.string.hist_picker_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(
                    items = versions,
                    key = { index, _ -> "picker-${versions[index].id}" },
                ) { index, version ->
                    VersionPickerRow(
                        version = version,
                        index = index,
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(s.raw(R.string.hist_picker_close))
            }
        }
    }
}

@Composable
private fun VersionPickerRow(
    version: ScheduleVersion,
    index: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val s = LocalAppStrings.current
    val label = versionKindLabel(s, index)
    val time = formatCaptured(version.capturedAtMs)
    val a11y = s.raw(R.string.hist_picker_row_a11y, label, time)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics {
                role = Role.Button
                this.selected = selected
            },
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        border = BorderStroke(
            1.dp,
            if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .clearAndSetSemantics { contentDescription = a11y },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = time,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (selected) {
                MsIcon(
                    R.drawable.ic_ms_check,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 48-slot status grid (4 six-hour blocks × 12 cells)
// ---------------------------------------------------------------------------

@Composable
private fun HistoryGridCard(
    statuses: List<String>,
    timeSeries: List<TimeSlot>,
    changedIndices: Set<Int>,
    dimUnchanged: Boolean,
) {
    val s = LocalAppStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        dayBlocks(s).forEach { block ->
            HistoryBlockCard(
                block = block,
                statuses = statuses,
                timeSeries = timeSeries,
                changedIndices = changedIndices,
                dimUnchanged = dimUnchanged,
            )
        }
    }
}

@Composable
private fun HistoryBlockCard(
    block: DayBlock,
    statuses: List<String>,
    timeSeries: List<TimeSlot>,
    changedIndices: Set<Int>,
    dimUnchanged: Boolean,
) {
    val s = LocalAppStrings.current
    val blockRange = block.startSlot until (block.startSlot + 12)
    val changedInBlock = blockRange.count { it in changedIndices }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        block.title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = block.range,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (changedInBlock > 0) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ) {
                        Text(
                            text = s.raw(R.string.hist_block_changed, changedInBlock),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            // Two columns at larger font sizes or narrow widths so labels never clip; four otherwise.
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columns = if (fontScale >= 1.25f || maxWidth < 260.dp) 2 else 4
                val rows = (0 until 12).toList().chunked(columns)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            row.forEach { offset ->
                                val index = block.startSlot + offset
                                val changed = index in changedIndices
                                HistorySlotCell(
                                    index = index,
                                    code = statuses.getOrElse(index) { Statuses.ON },
                                    timeSeries = timeSeries,
                                    changed = changed,
                                    dimmed = dimUnchanged && !changed,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistorySlotCell(
    index: Int,
    code: String,
    timeSeries: List<TimeSlot>,
    changed: Boolean,
    dimmed: Boolean,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val visual = statusVisual(code)
    val shape = RoundedCornerShape(10.dp)
    val slot = timeSeries.getOrNull(index)
    val start = normalizedSlotStart(index, slot?.start)
    val end = normalizedSlotEnd(index, slot?.end)
    val a11y = s.slotA11y(
        start,
        end,
        statusFullLabel(s, code),
        if (changed) s.raw(R.string.hist_changed_suffix) else "",
    )
    val containerColor = if (dimmed) MaterialTheme.colorScheme.surfaceContainerHigh else visual.container
    val contentColor = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else visual.onContainer
    val iconTint = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else visual.accent
    val borderColor = when {
        changed -> MaterialTheme.colorScheme.primary
        dimmed -> MaterialTheme.colorScheme.outlineVariant
        else -> visual.accent.copy(alpha = 0.45f)
    }
    val borderWidth = if (changed) 2.dp else 1.dp
    Surface(
        modifier = modifier
            .heightIn(min = 58.dp)
            .clearAndSetSemantics { contentDescription = a11y },
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(borderWidth, borderColor),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MsIcon(
                        visual.icon,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = iconTint,
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = start,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = visual.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center,
                )
            }
            if (changed) {
                // Non-colour cue for "changed": a ringed dot in the corner (plus the 2dp border).
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(3.dp)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun DiffLegendRow() {
    val s = LocalAppStrings.current
    val onVisual = categoryVisual(Statuses.ON)
    val offVisual = categoryVisual(Statuses.OFF)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier.size(width = 28.dp, height = 20.dp),
                shape = RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    MsIcon(
                        onVisual.icon,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = s.raw(R.string.hist_legend_unchanged),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                modifier = Modifier.size(width = 28.dp, height = 20.dp),
                shape = RoundedCornerShape(6.dp),
                color = offVisual.container,
                border = BorderStroke(2.dp, MaterialTheme.colorScheme.primary),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    MsIcon(
                        offVisual.icon,
                        contentDescription = null,
                        modifier = Modifier.align(Alignment.Center).size(12.dp),
                        tint = offVisual.accent,
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(2.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = s.raw(R.string.hist_legend_changed),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Diff summary + grouped change list
// ---------------------------------------------------------------------------

private data class DiffSummaryChip(val icon: Int, val text: String, val tint: Color)

@Composable
private fun DiffSummaryChips(diff: VersionDiff) {
    val s = LocalAppStrings.current
    val onAccent = categoryVisual(Statuses.ON).accent
    val offAccent = categoryVisual(Statuses.OFF).accent
    val probablyAccent = categoryVisual(Statuses.PROBABLY_OFF).accent
    val neutralAccent = MaterialTheme.colorScheme.onSurfaceVariant
    val chips = mutableListOf<DiffSummaryChip>()
    if (diff.addedOutageSlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_power_off,
            s.raw(
                R.string.hist_diff_added_outage,
                s.slotsCount(diff.addedOutageSlots),
                KyivTime.formatDuration(diff.addedOutageMinutes, s),
            ),
            offAccent,
        )
    }
    if (diff.removedOutageSlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_lightbulb_fill,
            s.raw(
                R.string.hist_diff_removed_outage,
                s.slotsCount(diff.removedOutageSlots),
                KyivTime.formatDuration(diff.removedOutageSlots * Statuses.SLOT_MINUTES, s),
            ),
            onAccent,
        )
    }
    if (diff.addedUncertaintySlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_question_mark,
            s.raw(
                R.string.hist_diff_added_uncertainty,
                s.slotsCount(diff.addedUncertaintySlots),
                KyivTime.formatDuration(diff.addedUncertaintySlots * Statuses.SLOT_MINUTES, s),
            ),
            probablyAccent,
        )
    }
    if (diff.removedUncertaintySlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_lightbulb_fill,
            s.raw(
                R.string.hist_diff_removed_uncertainty,
                s.slotsCount(diff.removedUncertaintySlots),
                KyivTime.formatDuration(diff.removedUncertaintySlots * Statuses.SLOT_MINUTES, s),
            ),
            onAccent,
        )
    }
    if (diff.uncertaintyToOutageSlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_power_off,
            s.raw(
                R.string.hist_diff_uncertainty_to_outage,
                s.slotsCount(diff.uncertaintyToOutageSlots),
                KyivTime.formatDuration(diff.uncertaintyToOutageSlots * Statuses.SLOT_MINUTES, s),
            ),
            offAccent,
        )
    }
    if (diff.outageToUncertaintySlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_question_mark,
            s.raw(
                R.string.hist_diff_outage_to_uncertainty,
                s.slotsCount(diff.outageToUncertaintySlots),
                KyivTime.formatDuration(diff.outageToUncertaintySlots * Statuses.SLOT_MINUTES, s),
            ),
            probablyAccent,
        )
    }
    if (diff.detailChangedSlots > 0) {
        chips += DiffSummaryChip(
            R.drawable.ic_ms_info,
            s.raw(
                R.string.hist_diff_detail_changed,
                s.slotsCount(diff.detailChangedSlots),
                KyivTime.formatDuration(diff.detailChangedSlots * Statuses.SLOT_MINUTES, s),
            ),
            neutralAccent,
        )
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { chip ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MsIcon(
                        chip.icon,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = chip.tint,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = chip.text,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }
    }
}

@Composable
private fun DiffGroupRow(group: DiffGroup) {
    val s = LocalAppStrings.current
    val style = diffKindStyle(group.kind, s)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(style.container),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    style.icon,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                    tint = style.accent,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = style.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = s.raw(
                        R.string.hist_diff_group_meta,
                        "${group.start}–${group.end}",
                        s.slotsCount(group.count),
                        KyivTime.formatDuration(group.count * Statuses.SLOT_MINUTES, s),
                    ),
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = s.raw(
                        R.string.hist_diff_before_after,
                        statusFullLabel(s, group.before),
                        statusFullLabel(s, group.after),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Publication timeline
// ---------------------------------------------------------------------------

@Composable
private fun VersionTimelineCard(
    version: ScheduleVersion,
    index: Int,
    previous: ScheduleVersion?,
    timeSeries: List<TimeSlot>,
    isTarget: Boolean,
    onClick: () -> Unit,
) {
    val s = LocalAppStrings.current
    val time = formatCaptured(version.capturedAtMs)
    val kindLabel = versionKindLabel(s, index)
    val counts = remember(version.statuses) { categoryCounts(version.statuses) }
    val diff = remember(version, previous, timeSeries) {
        if (previous != null) diffVersions(previous, version, timeSeries) else null
    }
    val groups = remember(diff) { diff?.let { groupDiffSlots(it.slots) }.orEmpty() }
    val onVisual = categoryVisual(Statuses.ON)
    val offVisual = categoryVisual(Statuses.OFF)
    val probablyVisual = categoryVisual(Statuses.PROBABLY_OFF)

    val countsText = buildString {
        append(s.raw(R.string.hist_counts_light, KyivTime.formatDuration(counts.lightMin, s)))
        append(" · ")
        append(s.raw(R.string.hist_counts_off, KyivTime.formatDuration(counts.offMin, s)))
        if (counts.probablyMin > 0) {
            append(" · ")
            append(s.raw(R.string.hist_counts_probably, KyivTime.formatDuration(counts.probablyMin, s)))
        }
    }
    val summaryText: String
    if (index == 0 || diff == null) {
        summaryText = s.raw(R.string.hist_timeline_initial_desc)
    } else if (!diff.hasChanges) {
        summaryText = s.raw(R.string.hist_timeline_no_changes)
    } else {
        val lines = mutableListOf<String>()
        for (group in groups) {
            val style = diffKindStyle(group.kind, s)
            lines += if (group.kind == SlotDiffKind.DETAIL_CHANGED) {
                s.raw(
                    R.string.hist_timeline_group_detail,
                    style.label,
                    "${group.start}–${group.end}",
                    s.slotsCount(group.count),
                    statusFullLabel(s, group.before),
                    statusFullLabel(s, group.after),
                )
            } else {
                s.raw(
                    R.string.hist_timeline_group,
                    style.label,
                    "${group.start}–${group.end}",
                    s.slotsCount(group.count),
                )
            }
        }
        summaryText = lines.joinToString("\n")
    }
    val isInitial = index == 0 || diff == null
    val a11yBody = if (isInitial) "$summaryText. $countsText" else summaryText.replace("\n", "; ")
    val a11y = s.raw(R.string.hist_timeline_a11y, time, kindLabel, a11yBody)

    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .semantics { role = Role.Button },
        shape = MaterialTheme.shapes.large,
        color = if (isTarget) {
            MaterialTheme.colorScheme.surfaceContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(
            if (isTarget) 2.dp else 1.dp,
            if (isTarget) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .padding(14.dp)
                .clearAndSetSemantics { contentDescription = a11y },
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        if (isTarget) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHighest
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    if (index == 0) R.drawable.ic_ms_schedule else R.drawable.ic_ms_update,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp),
                    tint = if (isTarget) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = time,
                        style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (index == 0) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        contentColor = if (index == 0) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    ) {
                        Text(
                            text = kindLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    if (isTarget) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Text(
                                text = s.raw(R.string.hist_timeline_selected),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (isInitial || !diff.hasChanges) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isInitial) {
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        CountLegendItem(
                            icon = R.drawable.ic_ms_lightbulb_fill,
                            tint = onVisual.accent,
                            text = s.raw(R.string.hist_counts_light, KyivTime.formatDuration(counts.lightMin, s)),
                        )
                        CountLegendItem(
                            icon = R.drawable.ic_ms_power_off,
                            tint = offVisual.accent,
                            text = s.raw(R.string.hist_counts_off, KyivTime.formatDuration(counts.offMin, s)),
                        )
                        if (counts.probablyMin > 0) {
                            CountLegendItem(
                                icon = R.drawable.ic_ms_question_mark,
                                tint = probablyVisual.accent,
                                text = s.raw(
                                    R.string.hist_counts_probably,
                                    KyivTime.formatDuration(counts.probablyMin, s),
                                ),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            MsIcon(
                R.drawable.ic_ms_compare_arrows,
                contentDescription = null,
                modifier = Modifier.padding(top = 8.dp).size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CountLegendItem(icon: Int, tint: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MsIcon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = tint)
        Spacer(Modifier.width(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Footer
// ---------------------------------------------------------------------------

@Composable
private fun HistoryFooterCard(nowMs: Long) {
    val s = LocalAppStrings.current
    EnergyCard(contentPadding = PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.raw(R.string.hist_footer_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = s.raw(R.string.hist_footer_local, KyivTime.utcOffsetLabel(nowMs)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = s.raw(R.string.hist_footer_snapshots),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = s.raw(R.string.hist_footer_retention),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
