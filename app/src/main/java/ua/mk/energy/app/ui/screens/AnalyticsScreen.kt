@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import ua.mk.energy.app.R
import ua.mk.energy.app.analytics.ApplianceWindow
import ua.mk.energy.app.analytics.ComfortMetrics
import ua.mk.energy.app.analytics.DayScheduleAnalytics
import ua.mk.energy.app.analytics.WeekAnalytics
import ua.mk.energy.app.analytics.analyzeComfort
import ua.mk.energy.app.analytics.analyzeWeek
import ua.mk.energy.app.analytics.bestApplianceWindow
import ua.mk.energy.app.analytics.slotRangesLabel
import ua.mk.energy.app.analytics.timeLabel
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.queueById
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.AppTab
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.DateChipsRow
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.StatusSpan
import ua.mk.energy.app.ui.components.spansFor
import ua.mk.energy.app.ui.components.statusVisual
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

private val CYCLE_OPTIONS = listOf(60, 120, 180)

/**
 * Personal statistics, a smart schedule analyzer and a queue comfort comparison.
 *
 * Everything on this screen is derived from the published schedule snapshot in
 * [EnergyViewModel.dataState]; it is explicitly not metered consumption data.
 */
@Composable
fun AnalyticsScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val data = dataState.data ?: return
    val selectedQueueId by viewModel.selectedQueueId.collectAsStateWithLifecycle()
    val selectedQueueName by viewModel.selectedQueueName.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val compareQueueNames by viewModel.compareQueueNames.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)

    // Resolve the active queue strictly by id first (city/district queues share names),
    // then by name, then the default "6.2", then the first sub-queue.
    val sub = remember(data.queues) { data.subQueues() }
    val queue = (if (selectedQueueId > 0) data.queueById(selectedQueueId) else null)
        ?: sub.firstOrNull { it.name == selectedQueueName }
        ?: sub.firstOrNull { it.name == "6.2" }
        ?: sub.firstOrNull()
        ?: data.queues.firstOrNull()
        ?: return

    val activeProfile = prefs.activeProfile()
    val profileName = activeProfile.name.ifBlank { s.raw(R.string.prof_default_name) }
    val profileColor = Color(ProfilePalette.colorArgb(activeProfile.colorIndex))

    val analytics = remember(data, queue.id) { analyzeWeek(data.days, queue.id, data.timeSeries) }
    val publishedDays = remember(data.days) { data.days.filter { it.hasSchedule }.sortedBy { it.date } }

    // Kyiv "today" follows the periodic clock tick so the default analyzer day stays fresh.
    val todayIso = coarseNow.date
    val todayKyiv = data.todayKyiv.takeIf { it.isNotBlank() }
    val defaultDate = when {
        publishedDays.any { it.date == todayIso } -> todayIso
        todayKyiv != null && publishedDays.any { it.date == todayKyiv } -> todayKyiv
        else -> publishedDays.firstOrNull { it.date >= todayIso }?.date
            ?: publishedDays.lastOrNull()?.date
            ?: todayIso
    }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var pickedDate by rememberSaveable { mutableStateOf("") }
    var cycleMinutes by rememberSaveable { mutableIntStateOf(120) }
    val activeDate = if (publishedDays.any { it.date == pickedDate }) pickedDate else defaultDate
    val selectedDay = publishedDays.firstOrNull { it.date == activeDate }

    val dayStatuses = remember(selectedDay, queue.id) {
        if (selectedDay != null) selectedDay.statusesFor(queue.id) else emptyList()
    }
    val onSpans = remember(dayStatuses, data.timeSeries) {
        if (dayStatuses.isEmpty()) {
            emptyList()
        } else {
            spansFor(dayStatuses, data.timeSeries).filter { it.category == StatusCategory.ON }
        }
    }
    val dayAnalytics = analytics.days.firstOrNull { it.date == activeDate }
    val bestRun = remember(selectedDay, queue.id, cycleMinutes, data.timeSeries) {
        if (selectedDay != null) {
            bestApplianceWindow(selectedDay, queue.id, cycleMinutes, data.timeSeries)
        } else {
            null
        }
    }

    val compareNames = remember(compareQueueNames, data.queues) {
        val available = data.subQueues().map { it.name }.toSet()
        compareQueueNames.filter { it in available }.distinct()
    }
    val comfortQueues = remember(data.queues, compareNames) {
        data.queues.filter { it.type == "sub" && it.name in compareNames }.distinctBy { it.name }
    }
    val comfort = remember(selectedDay, comfortQueues) {
        if (selectedDay != null && selectedDay.hasSchedule) analyzeComfort(selectedDay, comfortQueues) else emptyList()
    }

    val statsRange: String = analytics.days.let { days ->
        val first = days.firstOrNull()?.date
        val last = days.lastOrNull()?.date
        when {
            first == null || last == null -> s.noDataDash
            first == last -> KyivTime.shortDate(first)
            else -> "${KyivTime.shortDate(first)}–${KyivTime.shortDate(last)}"
        }
    }

    val statsListState = rememberLazyListState()
    val analyzerListState = rememberLazyListState()
    val listState = if (tabIndex == 0) statsListState else analyzerListState

    Column(modifier = modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp),
                ) {
                    val tabLabels = listOf(s.raw(R.string.an_tab_stats), s.raw(R.string.an_tab_analyzer))
                    // Segmented buttons clip at larger fonts; switch to wrapping chips instead.
                    val largeFont = LocalDensity.current.fontScale >= 1.25f
                    if (largeFont) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            tabLabels.forEachIndexed { index, label ->
                                val isSelected = tabIndex == index
                                FilterChip(
                                    selected = isSelected,
                                    onClick = { tabIndex = index },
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
                            tabLabels.forEachIndexed { index, label ->
                                SegmentedButton(
                                    selected = tabIndex == index,
                                    onClick = { tabIndex = index },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = tabLabels.size),
                                    label = {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = if (tabIndex == index) FontWeight.Bold else FontWeight.Medium,
                                            textAlign = TextAlign.Center,
                                            maxLines = 2,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            }
        }

        PullToRefreshBox(
            isRefreshing = dataState.refreshing,
            onRefresh = { viewModel.refresh(true) },
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
            item(key = "address-header") {
                ActiveAddressHeader(
                    profileName = profileName,
                    profileColor = profileColor,
                    queueName = queue.name,
                )
            }

            if (tabIndex == 0) {
                // ---------------------------------------------------------------
                // Statistics
                // ---------------------------------------------------------------
                if (analytics.isEmpty) {
                    item(key = "stats-empty") {
                        AnalyticsEmptyCard(
                            icon = R.drawable.ic_ms_calendar_month,
                            title = s.raw(R.string.an_stats_empty_title),
                            text = s.raw(R.string.an_stats_empty_text),
                        )
                    }
                } else {
                    item(key = "stats-header") {
                        SectionHeader(
                            title = s.raw(R.string.an_stats_header_title),
                            subtitle = s.raw(
                                R.string.an_stats_header_subtitle,
                                statsRange,
                                analytics.totalDays,
                                KyivTime.formatHoursCompact(analytics.totalMinutes, s),
                            ),
                        )
                    }
                    item(key = "stats-metrics") {
                        StatsMetricsGrid(analytics = analytics, timeSeries = data.timeSeries)
                    }
                    item(key = "stats-dynamics-header") {
                        SectionHeader(
                            title = s.raw(R.string.an_dynamics_title),
                            subtitle = s.raw(R.string.an_dynamics_subtitle),
                        )
                    }
                    item(key = "stats-dynamics") {
                        OutageDynamicsCard(days = analytics.days)
                    }
                }
                item(key = "stats-disclaimer") {
                    ScheduleDisclaimerCard()
                }
            } else {
                // ---------------------------------------------------------------
                // Smart schedule analyzer
                // ---------------------------------------------------------------
                if (publishedDays.isEmpty()) {
                    item(key = "analyzer-empty") {
                        AnalyticsEmptyCard(
                            icon = R.drawable.ic_ms_calendar_month,
                            title = s.raw(R.string.an_analyzer_empty_title),
                            text = s.raw(R.string.an_analyzer_empty_text),
                        )
                    }
                    item(key = "analyzer-final-disclaimer") {
                        FinalDisclaimer()
                    }
                } else {
                    item(key = "analyzer-date") {
                        AnalyzerDayPicker(
                            days = publishedDays,
                            selectedDate = activeDate,
                            nowMs = coarseNow.epochMs,
                            onSelect = { pickedDate = it },
                        )
                    }
                    if (selectedDay == null) {
                        item(key = "analyzer-missing-day") {
                            AnalyticsEmptyCard(
                                icon = R.drawable.ic_ms_info,
                                title = s.raw(R.string.an_analyzer_empty_title),
                                text = s.raw(R.string.an_analyzer_empty_text),
                            )
                        }
                    } else {
                        item(key = "analyzer-hero") {
                            val bestDay = analytics.bestDay
                            HeroSummaryCard(
                                activeDate = activeDate,
                                dayAnalytics = dayAnalytics,
                                bestDay = bestDay,
                                bestDayTied = bestDay != null &&
                                    analytics.days.count { it.onMinutes == bestDay.onMinutes } > 1,
                                bestRun = bestRun,
                                cycleMinutes = cycleMinutes,
                                onSelectCycle = { cycleMinutes = it },
                                timeSeries = data.timeSeries,
                            )
                        }
                        item(key = "analyzer-windows-header") {
                            SectionHeader(
                                title = s.raw(R.string.an_windows_title),
                                subtitle = s.raw(R.string.an_windows_subtitle, KyivTime.shortDate(activeDate)),
                            )
                        }
                        item(key = "analyzer-windows") {
                            OnWindowsCard(
                                onSpans = onSpans,
                                timeSeries = data.timeSeries,
                                morningOnMinutes = dayAnalytics?.morningOnMinutes ?: 0,
                                eveningOnMinutes = dayAnalytics?.eveningOnMinutes ?: 0,
                            )
                        }
                        item(key = "analyzer-comfort-header") {
                            SectionHeader(
                                title = s.raw(R.string.an_comfort_title),
                                subtitle = s.raw(R.string.an_comfort_subtitle, KyivTime.shortDate(activeDate)),
                            )
                        }
                        if (comfort.size >= 2) {
                            item(key = "analyzer-comfort-list") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    comfort.sortedBy { it.rank }.forEach { metrics ->
                                        ComfortCard(metrics = metrics)
                                    }
                                }
                            }
                        } else {
                            item(key = "analyzer-comfort-need") {
                                ComfortNeedsQueues(onOpenCompare = { viewModel.selectTab(AppTab.COMPARE) })
                            }
                        }
                        item(key = "analyzer-formula") {
                            ComfortFormulaCard(
                                showChangeQueues = comfort.size >= 2,
                                onOpenCompare = { viewModel.selectTab(AppTab.COMPARE) },
                            )
                        }
                        item(key = "analyzer-final-disclaimer") {
                            FinalDisclaimer()
                        }
                    }
                }
            }
        }
        }
    }
}

// ---------------------------------------------------------------------------
// Shared header / small building blocks
// ---------------------------------------------------------------------------

@Composable
private fun ActiveAddressHeader(profileName: String, profileColor: Color, queueName: String) {
    val s = LocalAppStrings.current
    EnergyCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(profileColor),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = profileName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
            QueueBadge(name = queueName)
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MsIcon(
                R.drawable.ic_ms_schedule,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = s.raw(R.string.an_source_note),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AnalyticsEmptyCard(icon: Int, title: String, text: String) {
    EnergyCard(contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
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
// Statistics tab
// ---------------------------------------------------------------------------

@Composable
private fun StatsMetricsGrid(analytics: WeekAnalytics, timeSeries: List<TimeSlot>) {
    val s = LocalAppStrings.current
    val colorScheme = MaterialTheme.colorScheme
    val onVisual = statusVisual(Statuses.ON)
    val offVisual = statusVisual(Statuses.OFF)
    val probablyVisual = statusVisual(Statuses.PROBABLY_OFF)

    val longest = analytics.longestOn
    val longestSupport = when {
        longest == null -> s.raw(R.string.an_insight_no_light_value)
        longest.startDate == longest.endDate ->
            slotRangesLabel(longest.startSlot, longest.endSlotExclusive, timeSeries)
        else -> {
            val endSlot = if (longest.endSlotExclusive == Statuses.SLOT_COUNT) {
                Statuses.SLOT_COUNT
            } else {
                longest.endSlotExclusive % Statuses.SLOT_COUNT
            }
            s.raw(
                R.string.an_longest_cross,
                timeLabel(longest.startSlot, timeSeries),
                KyivTime.shortDate(longest.startDate),
                timeLabel(endSlot, timeSeries),
                KyivTime.shortDate(longest.endDate),
            )
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val twoColumns = maxWidth >= 300.dp && LocalDensity.current.fontScale < 1.3f
        val guaranteed: @Composable (Modifier) -> Unit = { cardModifier ->
            MetricCard(
                title = s.raw(R.string.an_metric_guaranteed),
                value = KyivTime.formatHoursCompact(analytics.onMinutes, s),
                icon = R.drawable.ic_ms_lightbulb,
                container = onVisual.container,
                content = onVisual.onContainer,
                accent = onVisual.accent,
                onAccent = onVisual.onAccent,
                supporting = null,
                modifier = cardModifier,
            )
        }
        val outage: @Composable (Modifier) -> Unit = { cardModifier ->
            MetricCard(
                title = s.raw(R.string.an_metric_outage),
                value = KyivTime.formatHoursCompact(analytics.offMinutes, s),
                icon = R.drawable.ic_ms_power_off,
                container = offVisual.container,
                content = offVisual.onContainer,
                accent = offVisual.accent,
                onAccent = offVisual.onAccent,
                supporting = null,
                modifier = cardModifier,
            )
        }
        val uncertainty: @Composable (Modifier) -> Unit = { cardModifier ->
            MetricCard(
                title = s.raw(R.string.an_metric_uncertain),
                value = KyivTime.formatHoursCompact(analytics.probablyMinutes, s),
                icon = R.drawable.ic_ms_question_mark,
                container = probablyVisual.container,
                content = probablyVisual.onContainer,
                accent = probablyVisual.accent,
                onAccent = probablyVisual.onAccent,
                supporting = null,
                modifier = cardModifier,
            )
        }
        val longestCard: @Composable (Modifier) -> Unit = { cardModifier ->
            MetricCard(
                title = s.raw(R.string.an_metric_longest),
                value = KyivTime.formatHoursCompact(longest?.minutes ?: 0, s),
                icon = R.drawable.ic_ms_schedule,
                container = colorScheme.primaryContainer,
                content = colorScheme.onPrimaryContainer,
                accent = colorScheme.primary,
                onAccent = colorScheme.onPrimary,
                supporting = longestSupport,
                modifier = cardModifier,
            )
        }

        if (twoColumns) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    guaranteed(Modifier.weight(1f).fillMaxHeight())
                    outage(Modifier.weight(1f).fillMaxHeight())
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    uncertainty(Modifier.weight(1f).fillMaxHeight())
                    longestCard(Modifier.weight(1f).fillMaxHeight())
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                guaranteed(Modifier.fillMaxWidth())
                outage(Modifier.fillMaxWidth())
                uncertainty(Modifier.fillMaxWidth())
                longestCard(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MetricCard(
    title: String,
    value: String,
    icon: Int,
    container: Color,
    content: Color,
    accent: Color,
    onAccent: Color,
    supporting: String?,
    modifier: Modifier = Modifier,
) {
    EnergyCard(
        modifier = modifier,
        containerColor = container,
        contentPadding = PaddingValues(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(accent),
            contentAlignment = Alignment.Center,
        ) {
            MsIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = onAccent)
        }
        Spacer(Modifier.height(9.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = content,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            color = content,
        )
        if (!supporting.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = supporting,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = content,
            )
        }
    }
}

@Composable
private fun OutageDynamicsCard(days: List<DayScheduleAnalytics>) {
    val s = LocalAppStrings.current
    val colors = LocalEnergyStatusColors.current
    val sorted = remember(days) { days.sortedBy { it.date } }
    val maxOff = remember(sorted) { sorted.maxOfOrNull { it.offMinutes } ?: 0 }
    EnergyCard {
        sorted.forEachIndexed { index, day ->
            if (index > 0) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Spacer(Modifier.height(12.dp))
            }
            OutageDynamicsRow(day = day, maxOff = maxOff, barColor = colors.off)
        }
        if (sorted.size > 1) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = s.raw(R.string.an_dynamics_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun OutageDynamicsRow(day: DayScheduleAnalytics, maxOff: Int, barColor: Color) {
    val s = LocalAppStrings.current
    val fraction = if (maxOff > 0) {
        (day.offMinutes.toFloat() / maxOff.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val animatedFraction by animateFloatAsState(targetValue = fraction, label = "outage_bar")
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = analysisDayLabel(day.date, s),
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = KyivTime.formatHoursCompact(day.offMinutes, s),
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            if (animatedFraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedFraction)
                        .height(8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(barColor),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = s.rawQuantity(R.plurals.an_dynamics_windows, day.outageWindows, day.outageWindows),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = s.raw(
                    R.string.an_dynamics_light,
                    KyivTime.formatHoursCompact(day.onMinutes, s),
                    KyivTime.formatHoursCompact(day.probablyMinutes, s),
                ),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ScheduleDisclaimerCard() {
    val s = LocalAppStrings.current
    EnergyCard(contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(34.dp)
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
                    text = s.raw(R.string.an_disclaimer_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = s.raw(R.string.an_disclaimer_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Analyzer tab
// ---------------------------------------------------------------------------

@Composable
private fun AnalyzerDayPicker(
    days: List<DayData>,
    selectedDate: String,
    nowMs: Long,
    onSelect: (String) -> Unit,
) {
    val s = LocalAppStrings.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = s.raw(R.string.an_day_picker_label),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        DateChipsRow(
            days = days,
            selectedDate = selectedDate,
            onSelect = onSelect,
            nowMs = nowMs,
        )
    }
}

@Composable
private fun HeroSummaryCard(
    activeDate: String,
    dayAnalytics: DayScheduleAnalytics?,
    bestDay: DayScheduleAnalytics?,
    bestDayTied: Boolean,
    bestRun: ApplianceWindow?,
    cycleMinutes: Int,
    onSelectCycle: (Int) -> Unit,
    timeSeries: List<TimeSlot>,
) {
    val s = LocalAppStrings.current
    val colorScheme = MaterialTheme.colorScheme
    val onVisual = statusVisual(Statuses.ON)

    val longestStart = dayAnalytics?.longestOnStartSlot
    val longestEnd = dayAnalytics?.longestOnEndSlotExclusive
    val longestMinutes = dayAnalytics?.longestOnMinutes ?: 0
    val longestValue: String
    val longestExpl: String
    if (longestStart != null && longestEnd != null && longestMinutes > 0) {
        longestValue = "${
            slotRangesLabel(longestStart, longestEnd, timeSeries)
        } · ${KyivTime.formatHoursCompact(longestMinutes, s)}"
        longestExpl = s.raw(R.string.an_insight_longest_expl)
    } else {
        longestValue = s.raw(R.string.an_insight_no_light_value)
        longestExpl = s.raw(R.string.an_insight_no_light_expl)
    }

    val bestDayValue: String = bestDay?.let { day ->
        val weekday = analysisWeekdayTitle(day.date, s)
        if (weekday != null) "$weekday, ${KyivTime.shortDate(day.date)}" else KyivTime.shortDate(day.date)
    } ?: s.noDataDash
    val bestDayExpl: String = bestDay?.let { day ->
        val hours = KyivTime.formatHoursCompact(day.onMinutes, s)
        if (bestDayTied) {
            s.raw(R.string.an_insight_bestday_tie_expl, hours)
        } else {
            s.raw(R.string.an_insight_bestday_expl, hours)
        }
    } ?: s.noDataDash

    val laundryValue: String
    val laundryExpl: String
    if (bestRun != null) {
        val cycleSlots = ((bestRun.cycleMinutes.coerceAtLeast(1) + Statuses.SLOT_MINUTES - 1) / Statuses.SLOT_MINUTES)
            .coerceAtLeast(1)
        val cycleEndSlot = (bestRun.startSlot + cycleSlots).coerceAtMost(Statuses.SLOT_COUNT)
        laundryValue = slotRangesLabel(bestRun.startSlot, cycleEndSlot, timeSeries)
        laundryExpl = s.raw(
            R.string.an_laundry_in_window,
            slotRangesLabel(bestRun.runStartSlot, bestRun.runEndSlotExclusive, timeSeries),
            KyivTime.formatHoursCompact(bestRun.runMinutes, s),
        )
    } else {
        laundryValue = s.raw(R.string.an_laundry_no_window, KyivTime.formatHoursCompact(cycleMinutes, s))
        laundryExpl = s.raw(R.string.an_laundry_no_window_expl)
    }

    EnergyCard(contentPadding = PaddingValues(18.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_verified,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = s.raw(R.string.an_hero_title, KyivTime.formatDateLabel(activeDate)),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        Spacer(Modifier.height(12.dp))

        InsightBlock(
            icon = R.drawable.ic_ms_lightbulb,
            accent = onVisual.accent,
            onAccent = onVisual.onAccent,
            title = s.raw(R.string.an_insight_longest_title),
            value = longestValue,
            explanation = longestExpl,
        )
        Spacer(Modifier.height(10.dp))
        InsightBlock(
            icon = R.drawable.ic_ms_calendar_month,
            accent = colorScheme.primary,
            onAccent = colorScheme.onPrimary,
            title = s.raw(R.string.an_insight_bestday_title),
            value = bestDayValue,
            explanation = bestDayExpl,
        )
        Spacer(Modifier.height(10.dp))
        InsightBlock(
            icon = R.drawable.ic_ms_schedule,
            accent = colorScheme.tertiary,
            onAccent = colorScheme.onTertiary,
            title = s.raw(R.string.an_insight_laundry_title),
            value = laundryValue,
            explanation = laundryExpl,
        ) {
            CycleChooser(cycleMinutes = cycleMinutes, onSelect = onSelectCycle)
        }
    }
}

@Composable
private fun InsightBlock(
    icon: Int,
    accent: Color,
    onAccent: Color,
    title: String,
    value: String,
    explanation: String,
    modifier: Modifier = Modifier,
    extra: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(accent),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = onAccent)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
            if (extra != null) {
                Spacer(Modifier.height(8.dp))
                extra()
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CycleChooser(cycleMinutes: Int, onSelect: (Int) -> Unit) {
    val s = LocalAppStrings.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        CYCLE_OPTIONS.forEach { minutes ->
            val selected = minutes == cycleMinutes
            FilterChip(
                selected = selected,
                onClick = { onSelect(minutes) },
                label = {
                    Text(
                        text = KyivTime.formatHoursCompact(minutes, s),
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
}

@Composable
private fun OnWindowsCard(
    onSpans: List<StatusSpan>,
    timeSeries: List<TimeSlot>,
    morningOnMinutes: Int,
    eveningOnMinutes: Int,
) {
    val s = LocalAppStrings.current
    val onVisual = statusVisual(Statuses.ON)
    val maxMinutes = onSpans.maxOfOrNull { it.minutes } ?: 0
    EnergyCard {
        if (onSpans.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(
                        R.drawable.ic_ms_power_off,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = s.raw(R.string.an_windows_none),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = s.raw(R.string.an_windows_none_expl),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            onSpans.forEachIndexed { index, span ->
                if (index > 0) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Spacer(Modifier.height(10.dp))
                }
                val isLongest = span.minutes == maxMinutes
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(onVisual.container),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(
                            onVisual.icon,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp),
                            tint = onVisual.accent,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = slotRangesLabel(span.startIndex, span.endIndex + 1, timeSeries),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(3.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = KyivTime.formatDuration(span.minutes, s),
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (isLongest) LongestBadge()
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AvailabilityChip(
                text = s.raw(R.string.an_morning_chip, KyivTime.formatHoursCompact(morningOnMinutes, s)),
            )
            AvailabilityChip(
                text = s.raw(R.string.an_evening_chip, KyivTime.formatHoursCompact(eveningOnMinutes, s)),
            )
        }
    }
}

@Composable
private fun LongestBadge() {
    val s = LocalAppStrings.current
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            MsIcon(
                R.drawable.ic_ms_verified,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = s.raw(R.string.an_longest_badge),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun AvailabilityChip(text: String) {
    val onVisual = statusVisual(Statuses.ON)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
        ) {
            MsIcon(
                R.drawable.ic_ms_lightbulb,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = onVisual.accent,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
private fun ComfortCard(metrics: ComfortMetrics) {
    val s = LocalAppStrings.current
    val colorScheme = MaterialTheme.colorScheme
    val onVisual = statusVisual(Statuses.ON)
    val offVisual = statusVisual(Statuses.OFF)
    val probablyVisual = statusVisual(Statuses.PROBABLY_OFF)
    val isTop = metrics.rank == 1
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow),
        border = BorderStroke(
            if (isTop) 1.5.dp else 1.dp,
            if (isTop) colorScheme.primary else colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackedHeader = LocalDensity.current.fontScale >= 1.25f || maxWidth < 300.dp
            Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                if (stackedHeader) {
                    Column {
                        ComfortIdentity(metrics)
                        Spacer(Modifier.height(6.dp))
                        ComfortScore(metrics.comfortScore)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ComfortIdentity(metrics, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(8.dp))
                        ComfortScore(metrics.comfortScore)
                    }
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { metrics.comfortScore.coerceIn(0, 100) / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(50)),
                    color = colorScheme.primary,
                    trackColor = colorScheme.surfaceContainerHighest,
                )
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MetricChip(
                        icon = R.drawable.ic_ms_schedule,
                        text = s.raw(
                            R.string.an_comfort_longest_window,
                            KyivTime.formatHoursCompact(metrics.longestOnMinutes, s),
                        ),
                        tint = colorScheme.primary,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_lightbulb,
                        text = s.raw(R.string.an_comfort_on_windows, metrics.onWindows),
                        tint = onVisual.accent,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_bolt,
                        text = s.raw(R.string.an_comfort_short_windows, metrics.shortOnWindows),
                        tint = colorScheme.onSurfaceVariant,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_swap_horiz,
                        text = s.raw(R.string.an_comfort_transitions, metrics.transitions),
                        tint = colorScheme.onSurfaceVariant,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_lightbulb,
                        text = s.raw(
                            R.string.an_comfort_morning,
                            KyivTime.formatHoursCompact(metrics.morningOnMinutes, s),
                        ),
                        tint = onVisual.accent,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_lightbulb,
                        text = s.raw(
                            R.string.an_comfort_evening,
                            KyivTime.formatHoursCompact(metrics.eveningOnMinutes, s),
                        ),
                        tint = onVisual.accent,
                    )
                    MetricChip(
                        icon = R.drawable.ic_ms_power_off,
                        text = s.raw(
                            R.string.an_comfort_no_light,
                            KyivTime.formatHoursCompact(metrics.offMinutes, s),
                        ),
                        tint = offVisual.accent,
                    )
                    if (metrics.probablyMinutes > 0) {
                        MetricChip(
                            icon = R.drawable.ic_ms_question_mark,
                            text = s.raw(
                                R.string.an_comfort_probably,
                                KyivTime.formatHoursCompact(metrics.probablyMinutes, s),
                            ),
                            tint = probablyVisual.accent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComfortIdentity(metrics: ComfortMetrics, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val colorScheme = MaterialTheme.colorScheme
    val isTop = metrics.rank == 1
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(if (isTop) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh)
                .clearAndSetSemantics { contentDescription = s.raw(R.string.an_rank_a11y, metrics.rank) },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = metrics.rank.toString(),
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = if (isTop) colorScheme.onPrimaryContainer else colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(10.dp))
        QueueBadge(name = metrics.queueName, large = true)
    }
}

@Composable
private fun ComfortScore(score: Int) {
    val s = LocalAppStrings.current
    Text(
        text = s.raw(R.string.cmp_comfort_score, score),
        style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Bold,
        maxLines = 1,
    )
}

@Composable
private fun MetricChip(icon: Int, text: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            MsIcon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = tint)
            Spacer(Modifier.width(5.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
private fun ComfortNeedsQueues(onOpenCompare: () -> Unit) {
    val s = LocalAppStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NoticeBanner(
            text = s.raw(R.string.an_comfort_need_two),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            icon = R.drawable.ic_ms_compare_arrows,
        )
        TextButton(onClick = onOpenCompare) {
            MsIcon(R.drawable.ic_ms_compare_arrows, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(s.raw(R.string.an_open_compare))
        }
    }
}

@Composable
private fun ComfortFormulaCard(showChangeQueues: Boolean, onOpenCompare: () -> Unit) {
    val s = LocalAppStrings.current
    val weights = listOf(
        35 to R.string.an_formula_on,
        25 to R.string.an_formula_continuity,
        15 to R.string.an_formula_fragmentation,
        10 to R.string.an_formula_morning,
        10 to R.string.an_formula_evening,
        5 to R.string.an_formula_short,
    )
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = s.raw(R.string.an_formula_title),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = s.raw(R.string.an_formula_intro),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        weights.forEach { (percent, labelRes) ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(labelRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = s.raw(R.string.an_formula_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showChangeQueues) {
            Spacer(Modifier.height(6.dp))
            TextButton(
                onClick = onOpenCompare,
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) {
                MsIcon(R.drawable.ic_ms_tune, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(s.raw(R.string.an_change_compare))
            }
        }
    }
}

@Composable
private fun FinalDisclaimer() {
    val s = LocalAppStrings.current
    Text(
        text = s.raw(R.string.an_final_disclaimer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
    )
}

// ---------------------------------------------------------------------------
// Label helpers
// ---------------------------------------------------------------------------

/** Short localized weekday + short date, e.g. "Fri, 18.12", falling back to the short date. */
private fun analysisDayLabel(dateIso: String, s: AppStrings): String {
    val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return KyivTime.shortDate(dateIso)
    return "${KyivTime.weekdayShort(date, s)}, ${KyivTime.shortDate(dateIso)}"
}

/** Full localized weekday with a capital first letter, or null for invalid dates. */
private fun analysisWeekdayTitle(dateIso: String, s: AppStrings): String? {
    val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return null
    return KyivTime.weekdayFull(date, s).replaceFirstChar { it.uppercase() }
}
