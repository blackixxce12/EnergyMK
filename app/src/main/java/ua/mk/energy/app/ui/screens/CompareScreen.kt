@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import ua.mk.energy.app.ui.components.rememberExpandedSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.roundToInt
import ua.mk.energy.app.R
import ua.mk.energy.app.analytics.ComfortMetrics
import ua.mk.energy.app.analytics.analyzeComfort
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.CompareResult
import ua.mk.energy.app.core.CompareWindow
import ua.mk.energy.app.core.PairwiseStats
import ua.mk.energy.app.core.QueueStats
import ua.mk.energy.app.core.SlotComparison
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.components.CompareTimelineBlocks
import ua.mk.energy.app.ui.components.DateChipsRow
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.ErrorBanner
import ua.mk.energy.app.ui.components.LoadingBlock
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.QueueChipFlow
import ua.mk.energy.app.ui.components.QueueStatusChip
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.StackedStatusBar
import ua.mk.energy.app.ui.components.StatusLegend
import ua.mk.energy.app.ui.components.categoryVisual
import ua.mk.energy.app.ui.components.statusVisual
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

@Composable
fun CompareScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val data = dataState.data ?: return
    val compareState by viewModel.compareState.collectAsStateWithLifecycle()
    val compareDate by viewModel.compareDate.collectAsStateWithLifecycle()
    val compareQueueNames by viewModel.compareQueueNames.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)

    val sub = remember(data.queues) { data.subQueues() }
    val publishedDays = remember(data.days) { data.days.filter { it.hasSchedule } }
    val mismatchNote = remember(coarseNow.epochMs, s) { KyivTime.deviceDateMismatchNote(coarseNow.epochMs, s) }

    var showPicker by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        CompareControlBar(
            publishedDays = publishedDays,
            selectedDate = compareDate,
            onSelectDate = { viewModel.selectCompareDate(it) },
            selectedQueues = compareQueueNames,
            onToggleQueue = { viewModel.toggleCompareQueue(it) },
            onOpenPicker = { showPicker = true },
            mismatchNote = mismatchNote,
            nowMs = coarseNow.epochMs,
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
                if (compareState.loading && compareState.result != null) {
                    item(key = "refreshing") {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(50)))
                    }
                }
                val result = compareState.result
                if (result == null) {
                    item(key = "compare-state") {
                        when {
                            compareState.loading -> LoadingBlock(s.compareLoading)
                            compareState.error != null -> ErrorBanner(
                                title = s.compareUnavailable,
                                message = compareState.error ?: "",
                                onRetry = { viewModel.retryCompare() },
                            )
                            publishedDays.isEmpty() -> NoticeBanner(
                                text = s.errorCompareNoPublished,
                            )
                            else -> EnergyCard(contentPadding = PaddingValues(20.dp)) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        MsIcon(
                                            R.drawable.ic_ms_compare_arrows,
                                            contentDescription = null,
                                            modifier = Modifier.size(26.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        text = s.compareChooseQueues,
                                        style = MaterialTheme.typography.titleMedium,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.semantics { heading() },
                                    )
                                    Spacer(Modifier.height(14.dp))
                                    FilledTonalButton(
                                        onClick = { showPicker = true },
                                        shape = RoundedCornerShape(50),
                                    ) {
                                        MsIcon(
                                            R.drawable.ic_ms_tune,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(s.actionCompare, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    compareResultItems(result = result, data = data, nowMs = coarseNow.epochMs)
                }
            }
        }
    }

    if (showPicker) {
        CompareQueuePickerSheet(
            allQueues = sub,
            initialSelection = compareQueueNames,
            onApply = { selected ->
                viewModel.setCompareQueues(selected)
                showPicker = false
            },
            onDismiss = { showPicker = false },
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.compareResultItems(
    result: CompareResult,
    data: AppData,
    nowMs: Long,
) {
    item(key = "leaders") { LeaderCards(result) }
    item(key = "structure-header") {
        val s = LocalAppStrings.current
        SectionHeader(
            title = s.compareStructureTitle,
            subtitle = s.compareStructureSubtitle,
        )
    }
    item(key = "structure") { StructureCard(result) }
    item(key = "comfort-header") {
        val s = LocalAppStrings.current
        SectionHeader(
            title = s.raw(R.string.cmp_comfort_title),
            subtitle = s.raw(R.string.cmp_comfort_subtitle),
        )
    }
    item(key = "comfort") { ComfortCard(data = data, result = result) }
    item(key = "timeline-header") {
        val s = LocalAppStrings.current
        Column {
            SectionHeader(
                title = s.compareTimelineTitle,
                subtitle = s.compareTimelineSubtitle,
            )
            Spacer(Modifier.height(8.dp))
            StatusLegend()
        }
    }
    item(key = "timeline") {
        CompareTimelineBlocks(result = result, timeSeries = data.timeSeries)
    }
    item(key = "pairs-header") {
        val s = LocalAppStrings.current
        SectionHeader(
            title = s.comparePairsTitle,
            subtitle = s.comparePairsSubtitle,
        )
    }
    item(key = "pairs") { PairsSection(result) }
    item(key = "diff-header") {
        val s = LocalAppStrings.current
        SectionHeader(
            title = s.compareDiffTitle,
            subtitle = s.compareDiffSubtitle,
        )
    }
    item(key = "differences") { DifferencesSection(result) }
    item(key = "methodology") { MethodologyCard() }
    item(key = "compare-footer") {
        val s = LocalAppStrings.current
        Text(
            text = s.compareFooter(KyivTime.utcOffsetLabelForDate(result.date, nowMs)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
    }
}

@Composable
private fun ComfortCard(data: AppData, result: CompareResult) {
    val s = LocalAppStrings.current
    val day = remember(data.days, result.date) {
        data.days.firstOrNull { it.date == result.date && it.hasSchedule }
    }
    val selectedIds = remember(result.queues) { result.queues.map { it.id }.toSet() }
    val metrics: List<ComfortMetrics> = remember(day, data.queues, selectedIds) {
        if (day == null) emptyList() else {
            val queues = data.queues.filter { it.type == "sub" && it.id in selectedIds }
            analyzeComfort(day, queues)
        }
    }
    EnergyCard {
        if (metrics.isEmpty()) {
            Text(
                text = s.raw(R.string.cmp_comfort_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            metrics.forEachIndexed { index, metric ->
                if (index > 0) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Spacer(Modifier.height(10.dp))
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(
                                    if (metrics.first().rank == metric.rank) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHigh
                                )
                                .clearAndSetSemantics { contentDescription = s.raw(R.string.an_rank_a11y, metric.rank) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = metric.rank.toString(),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.Bold,
                                color = if (metrics.first().rank == metric.rank) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        QueueBadge(name = metric.queueName, large = false)
                    }
                    Text(
                        text = s.raw(R.string.cmp_comfort_score, metric.comfortScore),
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                        color = if (metrics.first().rank == metric.rank) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { metric.comfortScore / 100f },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)),
                    color = if (metrics.first().rank == metric.rank) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.secondary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ComfortMetricChip(
                        s.raw(
                            R.string.cmp_comfort_longest_on,
                            KyivTime.formatDuration(metric.longestOnMinutes, s),
                        ),
                        emphasized = true,
                    )
                    ComfortMetricChip(s.raw(R.string.cmp_comfort_on_windows, metric.onWindows))
                    ComfortMetricChip(s.raw(R.string.cmp_comfort_short_windows, metric.shortOnWindows))
                    ComfortMetricChip(s.raw(R.string.cmp_comfort_transitions, metric.transitions))
                    ComfortMetricChip(
                        s.raw(R.string.cmp_comfort_morning, KyivTime.formatDuration(metric.morningOnMinutes, s)),
                    )
                    ComfortMetricChip(
                        s.raw(R.string.cmp_comfort_evening, KyivTime.formatDuration(metric.eveningOnMinutes, s)),
                    )
                    ComfortMetricChip(s.raw(R.string.cmp_comfort_off_windows, metric.offWindows))
                    ComfortMetricChip(
                        s.raw(R.string.cmp_comfort_longest_off, KyivTime.formatDuration(metric.longestOffMinutes, s)),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    MsIcon(
                        R.drawable.ic_ms_info,
                        contentDescription = null,
                        modifier = Modifier.padding(top = 1.dp).size(15.dp),
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = s.raw(R.string.cmp_comfort_formula),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ComfortMetricChip(text: String, emphasized: Boolean = false) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (emphasized) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun CompareControlBar(
    publishedDays: List<ua.mk.energy.app.core.DayData>,
    selectedDate: String?,
    onSelectDate: (String) -> Unit,
    selectedQueues: List<String>,
    onToggleQueue: (String) -> Unit,
    onOpenPicker: () -> Unit,
    mismatchNote: String?,
    nowMs: Long,
) {
    val s = LocalAppStrings.current
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp)) {
                DateChipsRow(
                    days = publishedDays,
                    selectedDate = selectedDate,
                    onSelect = onSelectDate,
                    nowMs = nowMs,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    selectedQueues.forEach { name ->
                        FilterChip(
                            selected = true,
                            onClick = { onToggleQueue(name) },
                            label = {
                                Text(
                                    name,
                                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = FontWeight.Bold,
                                )
                            },
                            trailingIcon = {
                                MsIcon(
                                    R.drawable.ic_ms_close,
                                    contentDescription = s.compareRemoveQueue(name),
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                selectedTrailingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                        )
                    }
                    FilterChip(
                        selected = false,
                        onClick = onOpenPicker,
                        label = {
                            Text(s.actionEdit, style = MaterialTheme.typography.labelLarge)
                        },
                        leadingIcon = {
                            MsIcon(
                                R.drawable.ic_ms_tune,
                                contentDescription = null,
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                    )
                }
                if (mismatchNote != null) {
                    Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 4.dp)) {
                        MsIcon(
                            R.drawable.ic_ms_info,
                            contentDescription = null,
                            modifier = Modifier.padding(top = 1.dp).size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            mismatchNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        }
    }
}

// ---------------------------------------------------------------------------
// Leader cards
// ---------------------------------------------------------------------------

@Composable
private fun LeaderCards(result: CompareResult) {
    val s = LocalAppStrings.current
    val stats = result.stats
    val byId = remember(stats) { stats.associateBy { it.queueId } }
    val leaders = result.leaders

    val maxOn = stats.maxOfOrNull { it.onMinutes } ?: 0
    val minOn = stats.minOfOrNull { it.onMinutes } ?: 0
    val maxProb = stats.maxOfOrNull { it.probablyMinutes } ?: 0
    val allTied = leaders.mostLightIds.size == result.queues.size

    fun nameOf(id: Long): String = byId[id]?.queueName ?: result.queues.firstOrNull { it.id == id }?.name ?: "ID $id"

    val mostLightNames = leaders.mostLightIds.map(::nameOf)
    val leastLightNames = leaders.leastLightIds.map(::nameOf)
    val uncertainNames = leaders.mostUncertainIds.map(::nameOf)

    val mostSupport = when {
        allTied && maxOn == 0 -> s.supportNoGuaranteed
        allTied -> s.supportAllSameLight(KyivTime.formatDuration(maxOn, s))
        else -> {
            val second = stats.map { it.onMinutes }.filter { it < maxOn }.maxOrNull() ?: 0
            val secondNames = stats.filter { it.onMinutes == second }.map { it.queueName }
            val prefix = if (mostLightNames.size > 1) s.supportMostLeaderShare + " " else ""
            prefix + s.supportMostMoreThan(
                KyivTime.formatDuration(maxOn - second, s),
                secondNames.joinToString(", "),
            )
        }
    }
    val leastSupport = when {
        allTied && minOn == 0 -> s.supportNoGuaranteed
        allTied -> s.supportAllSameLightShort
        else -> {
            val leaderNames = mostLightNames.joinToString(", ")
            s.supportLeastLessThan(KyivTime.formatDuration(maxOn - minOn, s), leaderNames)
        }
    }
    val uncertainSupport = if (leaders.mostUncertainIds.isEmpty()) {
        s.supportNoProbably
    } else {
        val slots = maxProb / Statuses.SLOT_MINUTES
        val base = s.supportProbablySlots(s.slotsCount(slots))
        if (uncertainNames.size > 1) s.supportProbablyTie(base) else base
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Big card: most guaranteed light.
        EnergyCard(contentPadding = PaddingValues(20.dp)) {
            val visual = statusVisual(Statuses.ON)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(visual.container),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = visual.accent)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    s.leadersMostLight,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    modifier = Modifier.padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    mostLightNames.forEach { name ->
                        QueueBadge(
                            name = name,
                            large = true,
                            containerColor = visual.container,
                            contentColor = visual.onContainer,
                        )
                    }
                }
                Text(
                    text = KyivTime.formatDuration(maxOn, s),
                    style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = mostSupport,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        // Compact cards: least light + most uncertainty. Stack when narrow or large font.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale
            // Stacked layout when the two compact cards would be too narrow for
            // the long uncertainty label (around 1.15x font scale).
            val stacked = maxWidth < 300.dp || fontScale >= 1.15f
            val leastVisual = statusVisual(Statuses.OFF)
            val uncertainVisual = if (uncertainNames.isEmpty()) {
                statusVisual(Statuses.ON)
            } else {
                statusVisual(Statuses.PROBABLY_OFF)
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CompactLeaderCard(
                        title = s.leadersLeastLight,
                        icon = leastVisual.icon,
                        iconTint = if (leastLightNames.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else leastVisual.accent,
                        iconContainer = if (leastLightNames.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHighest else leastVisual.container,
                        names = leastLightNames,
                        value = KyivTime.formatDuration(minOn, s),
                        supporting = leastSupport,
                    )
                    CompactLeaderCard(
                        title = s.leadersMostUncertain,
                        icon = if (uncertainNames.isEmpty()) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_question_mark,
                        iconTint = if (uncertainNames.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else uncertainVisual.accent,
                        iconContainer = if (uncertainNames.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHighest else uncertainVisual.container,
                        names = uncertainNames,
                        value = if (uncertainNames.isEmpty()) s.leadersNone else KyivTime.formatDuration(maxProb, s),
                        supporting = uncertainSupport,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CompactLeaderCard(
                        title = s.leadersLeastLight,
                        icon = leastVisual.icon,
                        iconTint = if (leastLightNames.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else leastVisual.accent,
                        iconContainer = if (leastLightNames.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHighest else leastVisual.container,
                        names = leastLightNames,
                        value = KyivTime.formatDuration(minOn, s),
                        supporting = leastSupport,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    CompactLeaderCard(
                        title = s.leadersMostUncertain,
                        icon = if (uncertainNames.isEmpty()) R.drawable.ic_ms_check_circle else R.drawable.ic_ms_question_mark,
                        iconTint = if (uncertainNames.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else uncertainVisual.accent,
                        iconContainer = if (uncertainNames.isEmpty()) MaterialTheme.colorScheme.surfaceContainerHighest else uncertainVisual.container,
                        names = uncertainNames,
                        value = if (uncertainNames.isEmpty()) s.leadersNone else KyivTime.formatDuration(maxProb, s),
                        supporting = uncertainSupport,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactLeaderCard(
    title: String,
    icon: Int,
    iconTint: Color,
    iconContainer: Color,
    names: List<String>,
    value: String,
    supporting: String,
    modifier: Modifier = Modifier,
) {
    EnergyCard(modifier = modifier, contentPadding = PaddingValues(14.dp)) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(iconContainer),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(icon, contentDescription = null, modifier = Modifier.size(17.dp), tint = iconTint)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            names.forEach { QueueBadge(it, large = false) }
        }
        if (names.isNotEmpty()) Spacer(Modifier.height(6.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = supporting,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Structure of the day
// ---------------------------------------------------------------------------

@Composable
private fun StructureCard(result: CompareResult) {
    val s = LocalAppStrings.current
    val sorted = remember(result.stats) {
        result.stats.sortedWith(
            compareByDescending<QueueStats> { it.onMinutes }
                .thenBy { it.probablyMinutes }
                .thenBy { it.queueId }
        )
    }
    val leaderIds = result.leaders.mostLightIds.toSet()
    val allTied = leaderIds.size == result.stats.size

    EnergyCard {
        sorted.forEachIndexed { index, stat ->
            val description = s.structureA11y(
                stat.queueName,
                KyivTime.formatDuration(stat.onMinutes, s),
                KyivTime.formatDuration(stat.offMinutes, s),
                KyivTime.formatDuration(stat.probablyMinutes, s),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clearAndSetSemantics { contentDescription = description },
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        QueueBadge(stat.queueName)
                        Spacer(Modifier.width(8.dp))
                        val onVisual = statusVisual(Statuses.ON)
                        MsIcon(onVisual.icon, contentDescription = null, modifier = Modifier.size(15.dp), tint = onVisual.accent)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = KyivTime.formatDuration(stat.onMinutes, s),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (!allTied && stat.queueId in leaderIds) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Text(
                                s.leaderBadge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(7.dp))
                StackedStatusBar(
                    onMinutes = stat.onMinutes,
                    offMinutes = stat.offMinutes,
                    probablyMinutes = stat.probablyMinutes,
                )
                Spacer(Modifier.height(7.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    MetricLegend(R.drawable.ic_ms_lightbulb, s.structureLight(KyivTime.formatDuration(stat.onMinutes, s)), statusVisual(Statuses.ON).accent)
                    MetricLegend(R.drawable.ic_ms_power_off, s.structureOff(KyivTime.formatDuration(stat.offMinutes, s)), statusVisual(Statuses.OFF).accent)
                    MetricLegend(R.drawable.ic_ms_question_mark, s.structureProbably(KyivTime.formatDuration(stat.probablyMinutes, s)), statusVisual(Statuses.PROBABLY_OFF).accent)
                }
            }
            if (index != sorted.lastIndex) {
                Spacer(Modifier.height(14.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Spacer(Modifier.height(14.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = s.structureNote,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MetricLegend(icon: Int, text: String, tint: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MsIcon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = tint)
        Spacer(Modifier.width(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Pairs
// ---------------------------------------------------------------------------

@Composable
private fun PairsSection(result: CompareResult) {
    val s = LocalAppStrings.current
    val sorted = remember(result.pairwise) {
        result.pairwise.sortedWith(
            compareByDescending<PairwiseStats> { abs(it.deltaWorstMinutes) }
                .thenByDescending { abs(it.deltaBestMinutes) }
                .thenBy { it.aName }
        )
    }
    var showAll by rememberSaveable(result.date) { mutableStateOf(false) }
    val visible = if (showAll) sorted else sorted.take(3)
    val statsById = remember(result.stats) { result.stats.associateBy { it.queueId } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        visible.forEach { pair ->
            PairCard(pair = pair, statsById = statsById)
        }
        if (sorted.size > 3) {
            TextButton(
                onClick = { showAll = !showAll },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text(if (showAll) s.pairsCollapse else s.pairsShowAll(sorted.size))
            }
        }
    }
}

@Composable
private fun PairCard(pair: PairwiseStats, statsById: Map<Long, QueueStats>) {
    val s = LocalAppStrings.current
    val aStats = statsById[pair.aId]
    val bStats = statsById[pair.bId]
    val onA = aStats?.onMinutes ?: 0
    val onB = bStats?.onMinutes ?: 0
    val bestA = aStats?.bestLightMinutes ?: 0
    val bestB = bStats?.bestLightMinutes ?: 0

    val mainText: String
    val badgeText: String
    val badgeIcon: Int
    val badgeContainer: Color
    val badgeContent: Color
    val accent = statusVisual(Statuses.PROBABLY_OFF)
    when (pair.dominance) {
        "a", "b" -> {
            val winner = if (pair.dominance == "a") pair.aName else pair.bName
            val loser = if (pair.dominance == "a") pair.bName else pair.aName
            mainText = s.pairBetter(winner)
            badgeText = s.pairBadgeBetter
            badgeIcon = R.drawable.ic_ms_verified
            badgeContainer = MaterialTheme.colorScheme.primaryContainer
            badgeContent = MaterialTheme.colorScheme.onPrimaryContainer
        }
        "a_weak", "b_weak" -> {
            val first = if (pair.dominance == "a_weak") pair.aName else pair.bName
            val second = if (pair.dominance == "a_weak") pair.bName else pair.aName
            mainText = s.pairNotWorse(first, second)
            badgeText = s.pairBadgeNotWorse
            badgeIcon = R.drawable.ic_ms_check_circle
            badgeContainer = MaterialTheme.colorScheme.secondaryContainer
            badgeContent = MaterialTheme.colorScheme.onSecondaryContainer
        }
        "equal" -> {
            mainText = s.pairEqualMain
            badgeText = s.pairBadgeEqual
            badgeIcon = R.drawable.ic_ms_check_circle
            badgeContainer = MaterialTheme.colorScheme.surfaceContainerHigh
            badgeContent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        else -> {
            mainText = s.pairDependsMain
            badgeText = s.pairBadgeDepends
            badgeIcon = R.drawable.ic_ms_question_mark
            badgeContainer = accent.container
            badgeContent = accent.onContainer
        }
    }

    val explanation: String = when (pair.dominance) {
        "a" -> s.pairExplDominates(
            pair.aName,
            KyivTime.formatDuration(onA, s),
            KyivTime.formatDuration(onB, s),
            KyivTime.formatDuration(bestA, s),
            KyivTime.formatDuration(bestB, s),
        )
        "b" -> s.pairExplDominates(
            pair.bName,
            KyivTime.formatDuration(onB, s),
            KyivTime.formatDuration(onA, s),
            KyivTime.formatDuration(bestB, s),
            KyivTime.formatDuration(bestA, s),
        )
        "a_weak" -> s.pairExplNotWorse(
            pair.aName,
            pair.bName,
            KyivTime.formatDuration(onA, s),
            KyivTime.formatDuration(onB, s),
            KyivTime.formatDuration(bestA, s),
            KyivTime.formatDuration(bestB, s),
        )
        "b_weak" -> s.pairExplNotWorse(
            pair.bName,
            pair.aName,
            KyivTime.formatDuration(onB, s),
            KyivTime.formatDuration(onA, s),
            KyivTime.formatDuration(bestB, s),
            KyivTime.formatDuration(bestA, s),
        )
        "equal" -> s.pairExplEqual(
            KyivTime.formatDuration(onA, s),
            KyivTime.formatDuration(bestA, s),
        )
        else -> {
            val qPercent = ((pair.qStar ?: 0.0) * 100).roundToInt()
            if (pair.deltaWorstMinutes > 0) {
                s.pairExplDependsA(
                    pair.aName,
                    KyivTime.formatDuration(pair.deltaWorstMinutes, s),
                    pair.bName,
                    KyivTime.formatDuration(abs(pair.deltaBestMinutes), s),
                    qPercent,
                )
            } else {
                s.pairExplDependsB(
                    pair.bName,
                    KyivTime.formatDuration(abs(pair.deltaWorstMinutes), s),
                    pair.aName,
                    KyivTime.formatDuration(pair.deltaBestMinutes, s),
                    qPercent,
                )
            }
        }
    }

    val detailParts = buildList {
        add(
            s.pairDetailsMatch(
                KyivTime.formatDuration(pair.commonOnMinutes, s),
                KyivTime.formatDuration(pair.commonOffMinutes, s),
            )
        )
        if (pair.clearAMinutes > 0 || pair.clearBMinutes > 0) {
            val clear = buildList {
                if (pair.clearAMinutes > 0) add("${pair.aName} +${KyivTime.formatDuration(pair.clearAMinutes, s)}")
                if (pair.clearBMinutes > 0) add("${pair.bName} +${KyivTime.formatDuration(pair.clearBMinutes, s)}")
            }
            add(s.pairDetailsClear(clear.joinToString(", ")))
        }
        if (pair.weakAMinutes > 0 || pair.weakBMinutes > 0) {
            val weak = buildList {
                if (pair.weakAMinutes > 0) add("${pair.aName} +${KyivTime.formatDuration(pair.weakAMinutes, s)}")
                if (pair.weakBMinutes > 0) add("${pair.bName} +${KyivTime.formatDuration(pair.weakBMinutes, s)}")
            }
            add(s.pairDetailsWeak(weak.joinToString(", ")))
        }
        add(s.pairDetailsUncertain(KyivTime.formatDuration(pair.uncertainMinutes, s)))
        if (pair.tieRawDiffSlots > 0) {
            add(s.pairDetailsRawDiff(s.slotsCount(pair.tieRawDiffSlots)))
        }
    }

    EnergyCard(contentPadding = PaddingValues(14.dp)) {
        // FlowRow lets the verdict badge wrap onto its own line at large font sizes.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueBadge(pair.aName)
                Spacer(Modifier.width(6.dp))
                MsIcon(
                    R.drawable.ic_ms_compare_arrows,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                QueueBadge(pair.bName)
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeContainer,
                contentColor = badgeContent,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    MsIcon(badgeIcon, contentDescription = null, modifier = Modifier.size(13.dp), tint = badgeContent)
                    Spacer(Modifier.width(4.dp))
                    Text(badgeText, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(mainText, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(3.dp))
        Text(
            explanation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        val colors = LocalEnergyStatusColors.current
        ComparisonSegmentBar(
            totalMinutes = pair.commonOnMinutes + pair.commonOffMinutes + pair.clearAMinutes +
                pair.clearBMinutes + pair.uncertainMinutes,
            segments = buildList {
                add(BarSegment(s.pairLegBothOn, pair.commonOnMinutes, colors.on, false))
                add(BarSegment(s.pairLegABetter(pair.aName), pair.clearAMinutes, colors.pairA, false))
                add(BarSegment(s.pairLegBBetter(pair.bName), pair.clearBMinutes, colors.pairB, false))
                add(BarSegment(s.pairLegUncertain, pair.uncertainMinutes, colors.probablyStripe, true))
                add(BarSegment(s.pairLegBothOff, pair.commonOffMinutes, colors.off, false))
            },
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (pair.commonOnMinutes > 0) PairLegendDot(colors.on, s.pairLegBothOnDur(KyivTime.formatDuration(pair.commonOnMinutes, s)))
            if (pair.clearAMinutes > 0) PairLegendDot(colors.pairA, s.pairLegABetterDur(pair.aName, KyivTime.formatDuration(pair.clearAMinutes, s)))
            if (pair.clearBMinutes > 0) PairLegendDot(colors.pairB, s.pairLegBBetterDur(pair.bName, KyivTime.formatDuration(pair.clearBMinutes, s)))
            if (pair.uncertainMinutes > 0) PairLegendDot(colors.probablyStripe, s.pairLegUncertainDur(KyivTime.formatDuration(pair.uncertainMinutes, s)))
            if (pair.commonOffMinutes > 0) PairLegendDot(colors.off, s.pairLegBothOffDur(KyivTime.formatDuration(pair.commonOffMinutes, s)))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = detailParts.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private data class BarSegment(val label: String, val minutes: Int, val color: Color, val striped: Boolean)

@Composable
private fun ComparisonSegmentBar(totalMinutes: Int, segments: List<BarSegment>) {
    val total = totalMinutes.coerceAtLeast(1)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        segments.filter { it.minutes > 0 }.forEach { seg ->
            Box(
                modifier = Modifier
                    .weight(seg.minutes.toFloat() / total.toFloat())
                    .height(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(seg.color),
            ) {
                if (seg.striped) {
                    val stripe = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.35f)
                    androidx.compose.foundation.Canvas(modifier = Modifier.matchParentSize()) {
                        val step = 5.dp.toPx()
                        var x = -size.height
                        while (x < size.width + size.height) {
                            drawLine(
                                color = stripe,
                                start = androidx.compose.ui.geometry.Offset(x, size.height),
                                end = androidx.compose.ui.geometry.Offset(x + size.height, 0f),
                                strokeWidth = 1.4.dp.toPx(),
                            )
                            x += step
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairLegendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// ---------------------------------------------------------------------------
// Differences and uncertainty
// ---------------------------------------------------------------------------

private fun slotRawMatches(slot: SlotComparison): Boolean =
    slot.statuses.map { statusKey(it.status) }.distinct().size <= 1

private fun windowRawMatches(window: CompareWindow, result: CompareResult): Boolean {
    if (window.slotCount <= 0) return true
    val end = minOf(window.endIndex, result.slots.lastIndex)
    if (window.startIndex > end) return true
    for (index in window.startIndex..end) {
        if (!slotRawMatches(result.slots[index])) return false
    }
    return true
}

@Composable
private fun DifferencesSection(result: CompareResult) {
    val s = LocalAppStrings.current
    val notable = remember(result.windows, result.slots) {
        result.windows.filter { !windowRawMatches(it, result) }
    }
    val matches = remember(result.windows, result.slots) {
        result.windows.filter { windowRawMatches(it, result) }
    }
    val agreeSlots = remember(result.slots) { result.slots.count { slotRawMatches(it) } }
    val agreePercent = if (result.slots.isNotEmpty()) (agreeSlots * 100.0 / result.slots.size).roundToInt() else 0
    var showMatches by rememberSaveable(result.date) { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (notable.isEmpty()) {
            EnergyCard {
                val okVisual = statusVisual(Statuses.ON)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(okVisual.container),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(R.drawable.ic_ms_check_circle, contentDescription = null, modifier = Modifier.size(24.dp), tint = okVisual.accent)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            s.diffAllMatchTitle,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(2.dp))
                        val onMin = result.stats.firstOrNull()?.onMinutes ?: 0
                        val offMin = result.stats.firstOrNull()?.offMinutes ?: 0
                        Text(
                            text = s.diffAllMatchText(
                                KyivTime.formatDuration(onMin, s),
                                KyivTime.formatDuration(offMin, s),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            notable.forEach { window ->
                DifferenceCard(window = window, result = result)
            }
        }

        Text(
            text = s.diffAgreeSummary(agreeSlots, result.slots.size, agreePercent),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (matches.isNotEmpty()) {
            TextButton(
                onClick = { showMatches = !showMatches },
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) {
                Text(
                    if (showMatches) s.diffHideMatches else s.diffShowMatches(matches.size),
                )
            }
            if (showMatches) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    matches.forEach { w ->
                        val matchCode = when (w.kind) {
                            "all_on" -> Statuses.ON
                            "all_probably" -> Statuses.PROBABLY_OFF
                            else -> Statuses.OFF
                        }
                        val matchLabel = when (w.kind) {
                            "all_on" -> s.categoryLongOn
                            "all_probably" -> s.categoryLongProbably
                            else -> s.categoryLongOff
                        }
                        val visual = categoryVisual(matchCode)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(visual.container),
                                contentAlignment = Alignment.Center,
                            ) {
                                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = visual.accent)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = s.diffMatchRow(
                                    w.start,
                                    w.end,
                                    s.slotsCount(w.slotCount),
                                    matchLabel,
                                ),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DifferenceCard(window: CompareWindow, result: CompareResult) {
    val s = LocalAppStrings.current
    val slot = result.slots.getOrNull(window.startIndex)
    val statusByQueue = slot?.statuses?.associate { it.queueId to it.status } ?: emptyMap()
    val colors = LocalEnergyStatusColors.current
    val kindLabel: String
    val kindIcon: Int
    val kindContainer: Color
    val kindContent: Color
    when (window.kind) {
        "clear_split" -> {
            kindLabel = s.kindDifference
            kindIcon = R.drawable.ic_ms_swap_horiz
            kindContainer = MaterialTheme.colorScheme.surfaceContainerHigh
            kindContent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        "all_probably" -> {
            kindLabel = s.kindAllProbably
            kindIcon = R.drawable.ic_ms_question_mark
            kindContainer = colors.probablyContainer
            kindContent = colors.onProbablyContainer
        }
        "all_off" -> {
            kindLabel = s.categoryLongOff
            kindIcon = R.drawable.ic_ms_power_off
            kindContainer = colors.offContainer
            kindContent = colors.onOffContainer
        }
        else -> {
            kindLabel = s.kindUncertainty
            kindIcon = R.drawable.ic_ms_question_mark
            kindContainer = colors.probablyContainer
            kindContent = colors.onProbablyContainer
        }
    }
    val minutes = window.slotCount * Statuses.SLOT_MINUTES
    EnergyCard(contentPadding = PaddingValues(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "${window.start}–${window.end}",
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = kindContainer,
                contentColor = kindContent,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    MsIcon(kindIcon, contentDescription = null, modifier = Modifier.size(13.dp), tint = kindContent)
                    Spacer(Modifier.width(4.dp))
                    Text(kindLabel, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = "${s.slotsCount(window.slotCount)} · ${KyivTime.formatDuration(minutes, s)}",
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            result.queues.forEach { q ->
                QueueStatusChip(
                    queueName = q.name,
                    code = statusByQueue[q.id] ?: Statuses.ON,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Methodology
// ---------------------------------------------------------------------------

@Composable
private fun MethodologyCard() {
    val s = LocalAppStrings.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "methodology_chevron",
    )
    EnergyCard(
        modifier = Modifier.semantics {
            stateDescription = s.raw(
                if (expanded) R.string.diag_state_expanded else R.string.diag_state_collapsed,
            )
        },
        onClick = { expanded = !expanded },
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MsIcon(
                R.drawable.ic_ms_info,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = s.methodologyTitle,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            MsIcon(
                R.drawable.ic_ms_expand_more,
                contentDescription = null,
                modifier = Modifier.size(22.dp).rotate(chevronRotation),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    s.methodology1,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    s.methodology2,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    s.methodology3,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    s.methodology4,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    s.methodology5,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Queue picker sheet (draft selection)
// ---------------------------------------------------------------------------

@Composable
private fun CompareQueuePickerSheet(
    allQueues: List<ua.mk.energy.app.core.QueueInfo>,
    initialSelection: List<String>,
    onApply: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val availableNames = remember(allQueues) { allQueues.map { it.name } }
    var draft by remember { mutableStateOf(initialSelection.filter { it in availableNames }) }
    var errorKey by remember { mutableStateOf<String?>(null) }

    fun toggle(name: String) {
        errorKey = null
        draft = if (name in draft) {
            if (draft.size <= 2) {
                errorKey = "min_two"
                draft
            } else {
                draft - name
            }
        } else {
            if (draft.size >= 4) {
                errorKey = "max_four"
                draft
            } else {
                draft + name
            }
        }
    }

    val errorText = when (errorKey) {
        "min_two" -> s.compareErrorMinTwo
        "max_four" -> s.compareErrorMaxFour
        else -> null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text(
                s.pickerCompareTitle,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                s.pickerCompareSubtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = s.pickerCompareSelected(draft.size),
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = if (draft.size == 4) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            QueueChipFlow(
                queues = allQueues,
                selectedNames = draft.toSet(),
                onToggle = { queue -> toggle(queue.name) },
            )
            if (errorText != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Spacer(Modifier.height(14.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    modifier = Modifier.padding(end = 8.dp),
                    onClick = {
                        val defaults = listOf("6.2", "3.1", "6.1").filter { it in availableNames }.toMutableList()
                        for (name in availableNames) {
                            if (defaults.size >= 3) break
                            if (name !in defaults) defaults.add(name)
                        }
                        draft = defaults.take(4)
                        errorKey = null
                    },
                ) {
                    Text(s.actionReset)
                }
                Button(
                    onClick = { onApply(draft) },
                    enabled = draft.size in 2..4,
                ) {
                    Text(s.actionCompare)
                }
            }
        }
    }
}
