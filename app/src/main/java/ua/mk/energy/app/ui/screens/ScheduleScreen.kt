@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selectableGroup
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.kyivSlotDelayMs
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.normalizedSlotStart
import ua.mk.energy.app.core.queueById
import ua.mk.energy.app.core.queueTypeLabel
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.statusDescription
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusNextLabel
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.core.transportLabel
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.DataState
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.DateChipsRow
import ua.mk.energy.app.ui.components.DayBlockCard
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.KyivChip
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.ProfileColorDot
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.QueueChipFlow
import ua.mk.energy.app.ui.components.ScheduleClockCard
import ua.mk.energy.app.ui.components.ScheduleClockStyle
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.StatusBadge
import ua.mk.energy.app.ui.components.StatusLegend
import ua.mk.energy.app.ui.components.StatusSpan
import ua.mk.energy.app.ui.components.dayBlocks
import ua.mk.energy.app.ui.components.spansFor
import ua.mk.energy.app.ui.components.statusVisual
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

private enum class ScheduleContentView { TABLE, CLOCKS, DARK_CLOCKS }

@Composable
fun ScheduleScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val data = dataState.data ?: return
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val selectedQueueName by viewModel.selectedQueueName.collectAsStateWithLifecycle()
    val selectedQueueId by viewModel.selectedQueueId.collectAsStateWithLifecycle()
    val scheduleDate by viewModel.scheduleDate.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)

    val sub = remember(data.queues) { data.subQueues() }
    // Resolve strictly by id first: city/district queues share names ("1".."3").
    val selectedQueue = (if (selectedQueueId > 0) data.queueById(selectedQueueId) else null)
        ?: sub.firstOrNull { it.name == selectedQueueName }
        ?: sub.firstOrNull { it.name == "6.2" }
        ?: sub.firstOrNull()
        ?: data.queues.firstOrNull()
        ?: return
    val selectableQueues = sub
    val liveToday = coarseNow.date
    val selectedDate = scheduleDate ?: liveToday
    // Never silently fall back to another day: if "today" is not in a stale
    // snapshot, the hero shows an honest "no data for today" state.
    val selectedDay = data.days.firstOrNull { it.date == selectedDate }
    // Chips always include today (even if absent from a stale cache) and the
    // currently selected date (so its chip stays highlighted).
    val chipDays = remember(data.days, liveToday, selectedDate) {
        val list = data.days.toMutableList()
        if (list.none { it.date == liveToday }) {
            list.add(DayData(date = liveToday, dateLabel = KyivTime.formatDateLabel(liveToday), hasSchedule = false))
        }
        if (list.none { it.date == selectedDate }) {
            list.add(DayData(date = selectedDate, dateLabel = KyivTime.formatDateLabel(selectedDate), hasSchedule = false))
        }
        list.sortedBy { it.date }
    }
    val mismatchNote = remember(coarseNow.epochMs, s) {
        KyivTime.deviceDateMismatchNote(coarseNow.epochMs, s)
    }
    val tomorrowMissing = remember(data.days, coarseNow.date) {
        val tomorrowIso = KyivTime.tomorrow(coarseNow.epochMs).toString()
        data.days.none { it.date == tomorrowIso && it.hasSchedule }
    }

    var showQueueSheet by rememberSaveable { mutableStateOf(false) }
    var detailSlot by rememberSaveable { mutableStateOf<Int?>(null) }
    var viewMode by rememberSaveable { mutableStateOf(ScheduleContentView.TABLE) }

    // Derived day data is computed in the composable scope (LazyListScope is not @Composable).
    val statuses = remember(selectedDay, selectedQueue.id) {
        if (selectedDay != null && selectedDay.hasSchedule) selectedDay.statusesFor(selectedQueue.id) else emptyList()
    }
    val spans = remember(statuses, data.timeSeries) { spansFor(statuses, data.timeSeries) }
    val minutesByStatus = remember(statuses) {
        val counts = HashMap<String, Int>(5)
        for (code in statuses) {
            val key = statusKey(code)
            counts[key] = (counts[key] ?: 0) + Statuses.SLOT_MINUTES
        }
        counts
    }
    val onMinutes = minutesByStatus[Statuses.ON] ?: 0
    val possibleMinutes = minutesByStatus[Statuses.POSSIBLE_OUTAGE] ?: 0
    val probablyMinutes = minutesByStatus[Statuses.PROBABLY_OFF] ?: 0
    val offMinutes = minutesByStatus[Statuses.OFF] ?: 0
    val sureOffMinutes = minutesByStatus[Statuses.SURE_OFF] ?: 0
    val uncertainMinutes = possibleMinutes + probablyMinutes
    val listState = rememberLazyListState()
    val isSubQueue = selectedQueue.type == "sub"
    val hasSubSchedule = isSubQueue && selectedDay != null && selectedDay.hasSchedule
    LaunchedEffect(viewMode, selectedQueue.id, selectedDate) {
        listState.scrollToItem(0)
    }

    Column(modifier = modifier.fillMaxSize()) {
        ScheduleControlBar(
            days = chipDays,
            selectedDate = selectedDate,
            onSelectDate = { viewModel.selectScheduleDate(it) },
            profiles = prefs.profiles,
            activeProfileId = prefs.activeProfileId,
            onSelectProfile = { viewModel.selectProfile(it) },
            onManageProfiles = { viewModel.openSubScreen(AppSubScreen.PROFILES) },
            selectedQueueName = selectedQueue.name,
            onOpenQueuePicker = { showQueueSheet = true },
            mismatchNote = mismatchNote,
            tomorrowMissing = tomorrowMissing,
            nowMs = coarseNow.epochMs,
        )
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
                if (prefs.profiles.size > 1) {
                    item(key = "profiles-overview") {
                        ProfileOverviewRow(
                            profiles = prefs.profiles,
                            activeProfileId = prefs.activeProfileId,
                            data = data,
                            now = coarseNow,
                            onSelect = { viewModel.selectProfile(it) },
                        )
                    }
                }
                if (isSubQueue) {
                    item(key = "view-switch") {
                        ScheduleViewSwitch(
                            selected = viewMode,
                            onSelect = { viewMode = it },
                        )
                    }
                }
                if (isSubQueue && viewMode != ScheduleContentView.TABLE) {
                    val day = selectedDay
                    item(key = "clock") {
                        ScheduleClockCard(
                            day = day,
                            queue = selectedQueue,
                            dateLabel = day?.dateLabel ?: "",
                            timeSeries = data.timeSeries,
                            now = coarseNow,
                            style = if (viewMode == ScheduleContentView.DARK_CLOCKS) {
                                ScheduleClockStyle.DARK
                            } else {
                                ScheduleClockStyle.LIGHT
                            },
                        )
                    }
                    if (day != null && day.hasSchedule) {
                        item(key = "clock-legend") {
                            StatusLegend(clockStyle = true)
                        }
                    }
                } else {
                    item(key = "hero") {
                        ScheduleHero(
                            data = data,
                            queue = selectedQueue,
                            selectedDate = selectedDate,
                            liveToday = liveToday,
                            selectedDay = selectedDay,
                        )
                    }

                    if (selectedQueue.type != "sub") {
                        item(key = "non-sub-queue") {
                            NonSubQueueCard(
                                queue = selectedQueue,
                                onPickSubQueue = { showQueueSheet = true },
                            )
                        }
                    } else if (selectedDay != null && selectedDay.hasSchedule) {
                        val isLiveToday = selectedDay.date == liveToday
                        item(key = "day-summary") {
                            DaySummaryCard(
                                day = selectedDay,
                                onMinutes = onMinutes,
                                possibleMinutes = possibleMinutes,
                                probablyMinutes = probablyMinutes,
                                offMinutes = offMinutes,
                                sureOffMinutes = sureOffMinutes,
                                uncertainMinutes = uncertainMinutes,
                            )
                        }
                        item(key = "windows-header") {
                            SectionHeader(
                                title = s.windowsTitle,
                                subtitle = s.windowsSubtitle,
                            )
                        }
                        item(key = "windows") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                spans.forEach { span ->
                                    WindowRow(
                                        span = span,
                                        isNow = isLiveToday && coarseNow.slotIndex in span.startIndex..span.endIndex,
                                    )
                                }
                            }
                        }
                        item(key = "legend") {
                            StatusLegend()
                        }
                        item(key = "grid-header") {
                            SectionHeader(
                                title = s.gridTitle,
                                subtitle = s.gridSubtitle,
                            )
                        }
                        item(key = "grid") {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                dayBlocks(s).forEach { block ->
                                    DayBlockCard(
                                        block = block,
                                        queue = selectedQueue,
                                        statuses = statuses,
                                        timeSeries = data.timeSeries,
                                        nowSlotIndex = if (isLiveToday) coarseNow.slotIndex else null,
                                        onSlotClick = { detailSlot = it },
                                    )
                                }
                            }
                        }
                    }
                }
                if (hasSubSchedule) {
                    item(key = "footer") {
                        Text(
                            text = s.scheduleFooter(KyivTime.utcOffsetLabel(coarseNow.epochMs)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }

    if (showQueueSheet) {
        QueuePickerSheet(
            queues = selectableQueues,
            selectedQueueName = selectedQueue.name,
            onSelect = { picked ->
                viewModel.selectQueueById(picked.id)
                showQueueSheet = false
            },
            onOpenAddresses = {
                showQueueSheet = false
                viewModel.openSubScreen(AppSubScreen.ADDRESS_SEARCH)
            },
            onDismiss = { showQueueSheet = false },
        )
    }

    val slot = detailSlot
    if (slot != null && selectedDay != null && selectedDay.hasSchedule) {
        SlotDetailSheet(
            day = selectedDay,
            queue = selectedQueue,
            statuses = selectedDay.statusesFor(selectedQueue.id),
            timeSeries = data.timeSeries,
            slotIndex = slot,
            isLiveToday = selectedDay.date == liveToday,
            onDismiss = { detailSlot = null },
        )
    }
}

@Composable
private fun ScheduleViewSwitch(
    selected: ScheduleContentView,
    onSelect: (ScheduleContentView) -> Unit,
) {
    val s = LocalAppStrings.current
    val options = listOf(
        ScheduleContentView.TABLE to s.scheduleViewTable,
        ScheduleContentView.CLOCKS to s.scheduleViewClocks,
        ScheduleContentView.DARK_CLOCKS to s.scheduleViewDarkClocks,
    )
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = s.raw(R.string.schedule_view_switch_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        if (largeFont) {
            // Segmented buttons clip long labels at large font scales; wrapping
            // filter chips keep every option fully readable.
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { selectableGroup() },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                options.forEach { (mode, label) ->
                    val isSelected = selected == mode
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
                        modifier = Modifier.semantics { role = Role.Tab },
                    )
                }
            }
        } else {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { selectableGroup() },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    options.forEach { (mode, label) ->
                        val isSelected = selected == mode
                        Surface(
                            onClick = { onSelect(mode) },
                            shape = RoundedCornerShape(11.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            contentColor = if (isSelected) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .semantics {
                                    role = Role.Tab
                                    this.selected = isSelected
                                },
                        ) {
                            Box(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleControlBar(
    days: List<DayData>,
    selectedDate: String?,
    onSelectDate: (String) -> Unit,
    profiles: List<AddressProfile>,
    activeProfileId: String,
    onSelectProfile: (String) -> Unit,
    onManageProfiles: () -> Unit,
    selectedQueueName: String,
    onOpenQueuePicker: () -> Unit,
    mismatchNote: String?,
    tomorrowMissing: Boolean,
    nowMs: Long,
) {
    val s = LocalAppStrings.current
    Surface(color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    profiles.forEach { profile ->
                        val selected = profile.id == activeProfileId
                        Surface(
                            onClick = { onSelectProfile(profile.id) },
                            modifier = Modifier.semantics { this.selected = selected },
                            shape = RoundedCornerShape(50),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                            ),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                ProfileColorDot(profile.colorIndex, size = 10.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = profile.name.ifBlank { s.raw(R.string.prof_default_name) } + " · " + profile.queueName,
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Surface(
                        onClick = onManageProfiles,
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            MsIcon(R.drawable.ic_ms_tune, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = s.raw(R.string.more_profiles_title),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                DateChipsRow(
                    days = days,
                    selectedDate = selectedDate,
                    onSelect = onSelectDate,
                    nowMs = nowMs,
                )
                if (tomorrowMissing) {
                    Text(
                        text = s.tomorrowNotPublished,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(
                        onClick = onOpenQueuePicker,
                        modifier = Modifier.padding(end = 8.dp),
                        shape = RoundedCornerShape(50),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        MsIcon(R.drawable.ic_ms_bolt_fill, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = s.queueLabel(selectedQueueName),
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(4.dp))
                        MsIcon(R.drawable.ic_ms_expand_more, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    KyivChip(nowMs = nowMs)
                }
                if (mismatchNote != null) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        MsIcon(
                            R.drawable.ic_ms_info,
                            contentDescription = null,
                            modifier = Modifier.padding(top = 1.dp).size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = mismatchNote,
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

@Composable
private fun ProfileOverviewRow(
    profiles: List<AddressProfile>,
    activeProfileId: String,
    data: AppData,
    now: KyivTime.Now,
    onSelect: (String) -> Unit,
) {
    val s = LocalAppStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = s.raw(R.string.more_profiles_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 2.dp).semantics { heading() },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            profiles.forEach { profile ->
                ProfileOverviewCard(
                    profile = profile,
                    active = profile.id == activeProfileId,
                    data = data,
                    now = now,
                    onClick = { onSelect(profile.id) },
                )
            }
        }
    }
}

@Composable
private fun ProfileOverviewCard(
    profile: AddressProfile,
    active: Boolean,
    data: AppData,
    now: KyivTime.Now,
    onClick: () -> Unit,
) {
    val s = LocalAppStrings.current
    val sub = remember(data.queues) { data.subQueues() }
    val queue = sub.firstOrNull { it.id == profile.queueId }
        ?: sub.firstOrNull { it.name == profile.queueName }
    val todayDay = data.days.firstOrNull { it.date == now.date && it.hasSchedule }
    val statuses = remember(todayDay, queue?.id) {
        if (todayDay != null && queue != null) todayDay.statusesFor(queue.id) else null
    }
    val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .widthIn(min = 214.dp, max = 300.dp)
            .semantics { selected = active },
        shape = MaterialTheme.shapes.large,
        color = if (active) MaterialTheme.colorScheme.surfaceContainerHigh
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            if (active) 1.5.dp else 1.dp,
            if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileColorDot(profile.colorIndex, size = 11.dp)
                Spacer(Modifier.width(7.dp))
                Text(
                    text = profile.name.ifBlank { s.raw(R.string.prof_default_name) },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (queue != null) {
                    Spacer(Modifier.width(8.dp))
                    QueueBadge(
                        name = queue.name,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            if (queue == null) {
                Text(
                    text = s.queueLabel(profile.queueName) + " · " + s.queueTypeOther,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            } else if (statuses == null) {
                Text(
                    text = s.widgetNoScheduleToday,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            } else {
                val code = statuses.getOrNull(slotIndex) ?: Statuses.ON
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(code = code, short = true, iconSize = 14.dp)
                    if (active) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = s.windowNow,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = overviewNextChangeText(s, statuses, data.timeSeries, slotIndex),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun overviewNextChangeText(
    s: AppStrings,
    statuses: List<String>,
    timeSeries: List<TimeSlot>,
    slotIndex: Int,
): String {
    val currentKey = statusKey(statuses.getOrElse(slotIndex) { Statuses.ON })
    val nextIndex = ((slotIndex + 1) until Statuses.SLOT_COUNT).firstOrNull { index ->
        statusKey(statuses.getOrElse(index) { Statuses.ON }) != currentKey
    } ?: return s.widgetNoMoreChanges
    val nextTime = timeSeries.getOrNull(nextIndex)?.start?.takeIf { it.isNotBlank() }
        ?: KyivTime.formatMinutesOfDay(nextIndex * Statuses.SLOT_MINUTES)
    val nextLabel = statusNextLabel(s, statuses.getOrNull(nextIndex) ?: Statuses.ON)
    return s.widgetNext("$nextTime — $nextLabel")
}

/**
 * Hero for the selected date: live "now" for Kyiv today, a day overview for
 * another published date, or an explicit unpublished/no-data state. This keeps
 * the hero and the content below it on the same day at all times.
 */
@Composable
private fun ScheduleHero(
    data: AppData,
    queue: QueueInfo,
    selectedDate: String,
    liveToday: String,
    selectedDay: DayData?,
) {
    if (queue.type != "sub") {
        NonSubQueueHero(queue)
        return
    }
    if (selectedDate != liveToday) {
        if (selectedDay != null && selectedDay.hasSchedule) {
            SelectedDayHero(day = selectedDay, queue = queue)
        } else {
            NoScheduleOtherDayHero(selectedDate)
        }
        return
    }
    CurrentStatusHero(data = data, queue = queue)
}

@Composable
private fun SelectedDayHero(day: DayData, queue: QueueInfo) {
    val s = LocalAppStrings.current
    val statuses = remember(day, queue.id) { day.statusesFor(queue.id) }
    val onMinutes = statuses.count { statusCategory(it) == StatusCategory.ON } * Statuses.SLOT_MINUTES
    val offMinutes = statuses.count { statusCategory(it) == StatusCategory.OFF } * Statuses.SLOT_MINUTES
    val probablyMinutes = statuses.count { statusCategory(it) == StatusCategory.PROBABLY } * Statuses.SLOT_MINUTES
    val shape = MaterialTheme.shapes.extraLarge
    val container = MaterialTheme.colorScheme.primaryContainer

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(container, MaterialTheme.colorScheme.surfaceContainerLow),
                )
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape),
    ) {
        MsIcon(
            R.drawable.ic_ms_calendar_month,
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 8.dp, end = 6.dp)
                .size(124.dp)
                .alpha(0.07f),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_calendar_month,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = s.selectedDayChip(day.dateLabel),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                QueueBadge(
                    name = queue.name,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(
                        R.drawable.ic_ms_calendar_month,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = KyivTime.dayTitle(day.date, day.dateLabel, s),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = s.selectedDaySummary(
                            KyivTime.formatDuration(onMinutes, s),
                            KyivTime.formatDuration(offMinutes, s),
                            KyivTime.formatDuration(probablyMinutes, s),
                        ),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_schedule,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = s.selectedDayNote(KyivTime.utcOffsetLabelForDate(day.date)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
private fun NoScheduleOtherDayHero(dateIso: String) {
    val s = LocalAppStrings.current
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
                    R.drawable.ic_ms_calendar_month,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.otherDayNoScheduleTitle(KyivTime.formatDateLabel(dateIso)),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = s.otherDayNoScheduleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun CurrentStatusHero(data: AppData, queue: QueueInfo) {
    if (queue.type != "sub") {
        NonSubQueueHero(queue)
        return
    }
    val s = LocalAppStrings.current
    val now by rememberKyivNow(1000L)
    val todayDay = data.days.firstOrNull { it.date == now.date }
    if (todayDay == null || !todayDay.hasSchedule) {
        NoScheduleHero(hasAnyTodayPlaceholder = todayDay != null)
        return
    }
    val statuses = remember(todayDay, queue.id) { todayDay.statusesFor(queue.id) }
    val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
    val code = statuses.getOrElse(slotIndex) { Statuses.ON }
    val visual = statusVisual(code)
    val shape = MaterialTheme.shapes.extraLarge

    // Next change uses the five official states, so every visible change
    // (including POSSIBLE_OUTAGE ↔ PROBABLY_OFF and OFF ↔ SURE_OFF) is announced.
    val currentKey = statusKey(code)
    val nextIndex = remember(statuses, slotIndex, code) {
        ((slotIndex + 1) until Statuses.SLOT_COUNT).firstOrNull {
            statusKey(statuses.getOrNull(it) ?: Statuses.ON) != currentKey
        }
    }
    val nextText = if (nextIndex == null) {
        s.heroNoChange
    } else {
        val millis = kyivSlotDelayMs(now.date, nextIndex, now.epochMs)
        val nextTime = data.timeSeries.getOrNull(nextIndex)?.start ?: KyivTime.formatMinutesOfDay(nextIndex * 30)
        val nextLabel = statusNextLabel(s, statuses.getOrNull(nextIndex) ?: Statuses.ON)
        s.heroNextChange(nextTime, nextLabel, KyivTime.formatCountdownMillis(millis, s))
    }
    val minutesLeft = KyivTime.minutesLeftInSlot(now.secondsIntoSlot)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(visual.container, MaterialTheme.colorScheme.surfaceContainerLow),
                )
            )
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape),
    ) {
        MsIcon(
            R.drawable.ic_ms_bolt_fill,
            contentDescription = null,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 6.dp, end = 4.dp)
                .size(132.dp)
                .alpha(0.07f),
            tint = MaterialTheme.colorScheme.onSurface,
        )
        Column(modifier = Modifier.padding(20.dp)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.padding(end = 8.dp),
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(visual.accent),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = s.heroNowLabel(now.time),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                QueueBadge(
                    name = queue.name,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(visual.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(32.dp), tint = visual.onAccent)
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = statusFullLabel(s, code),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = visual.onContainer,
                        modifier = Modifier.semantics { heading() },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = s.heroSlotLeft(now.currentSlotRange, minutesLeft),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = visual.onContainer,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(
                progress = { now.slotProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(50)),
                color = visual.accent,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_update,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 1.dp).size(16.dp),
                    tint = visual.onContainer,
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = nextText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = visual.onContainer,
                )
            }
        }
    }
}

@Composable
private fun NoScheduleHero(hasAnyTodayPlaceholder: Boolean) {
    val s = LocalAppStrings.current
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
                    R.drawable.ic_ms_calendar_month,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (hasAnyTodayPlaceholder) s.todayNotPublished else s.todayNoData,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = s.todayNoDataText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NonSubQueueHero(queue: QueueInfo) {
    val s = LocalAppStrings.current
    EnergyCard(contentPadding = PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    if (queue.type == "city") R.drawable.ic_ms_home else R.drawable.ic_ms_apartment,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.queueLabel(queue.name),
                    style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = queueTypeLabel(s, queue.type),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NonSubQueueCard(queue: QueueInfo, onPickSubQueue: () -> Unit) {
    val s = LocalAppStrings.current
    EnergyCard {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.nonsubNoScheduleTitle,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = s.nonsubNoScheduleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        MsIcon(
                            if (queue.enabled) R.drawable.ic_ms_warning else R.drawable.ic_ms_info,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = if (queue.enabled) s.queueFlagActive else s.queueFlagInactive,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = onPickSubQueue, shape = RoundedCornerShape(50)) {
                    MsIcon(R.drawable.ic_ms_bolt_fill, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(s.actionPickSubqueue, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun FreshnessRow(data: AppData, dataState: DataState) {
    val s = LocalAppStrings.current
    val via = when {
        dataState.transport == "cache" -> s.freshnessCacheChannel(transportLabel(s, data.transport))
        dataState.fromCache -> s.freshnessCache
        else -> transportLabel(s, dataState.transport)
    }
    val cached = dataState.fromCache || dataState.transport == "cache"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MsIcon(
            if (cached) R.drawable.ic_ms_cloud_off else R.drawable.ic_ms_cloud_done,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = s.freshnessUpdated(KyivTime.formatTimeShort(data.fetchedAt), via),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DaySummaryCard(
    day: DayData,
    onMinutes: Int,
    possibleMinutes: Int,
    probablyMinutes: Int,
    offMinutes: Int,
    sureOffMinutes: Int,
    uncertainMinutes: Int,
) {
    val s = LocalAppStrings.current
    EnergyCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    KyivTime.dayTitle(day.date, day.dateLabel, s),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = s.summarySlotsNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (day.scheduleIds.isNotEmpty()) {
                Text(
                    text = "ID ${day.scheduleIds.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val stackMetrics = LocalDensity.current.fontScale >= 1.15f || maxWidth < 290.dp
            val metrics = listOf(
                Triple(statusFullLabel(s, Statuses.ON), onMinutes, Statuses.ON),
                Triple(statusFullLabel(s, Statuses.POSSIBLE_OUTAGE), possibleMinutes, Statuses.POSSIBLE_OUTAGE),
                Triple(statusFullLabel(s, Statuses.PROBABLY_OFF), probablyMinutes, Statuses.PROBABLY_OFF),
                Triple(statusFullLabel(s, Statuses.OFF), offMinutes, Statuses.OFF),
                Triple(statusFullLabel(s, Statuses.SURE_OFF), sureOffMinutes, Statuses.SURE_OFF),
            )
            if (stackMetrics) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    metrics.forEach { (label, minutes, code) ->
                        SummaryMetricRow(label, minutes, code)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    metrics.chunked(2).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (label, minutes, code) ->
                                SummaryMetric(
                                    label = label,
                                    minutes = minutes,
                                    code = code,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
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
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MsIcon(R.drawable.ic_ms_info, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    text = if (uncertainMinutes > 0) {
                        s.summaryRange(
                            KyivTime.formatDuration(onMinutes, s),
                            KyivTime.formatDuration(onMinutes + uncertainMinutes, s),
                        )
                    } else {
                        s.summaryNoUncertainty(KyivTime.formatDuration(onMinutes, s))
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun SummaryMetricRow(label: String, minutes: Int, code: String) {
    val s = LocalAppStrings.current
    val visual = statusVisual(code)
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(visual.container),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(15.dp), tint = visual.accent)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = KyivTime.formatDuration(minutes, s),
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 34.dp),
        )
    }
}

@Composable
private fun SummaryMetric(label: String, minutes: Int, code: String, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val visual = statusVisual(code)
    Column(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(visual.container),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = visual.accent)
            }
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = KyivTime.formatDuration(minutes, s),
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun windowLabel(s: AppStrings, span: StatusSpan): String = statusFullLabel(s, span.rawCode)

@Composable
private fun WindowRow(span: StatusSpan, isNow: Boolean) {
    val s = LocalAppStrings.current
    val visual = statusVisual(span.rawCode)
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            if (isNow) 1.5.dp else 1.dp,
            if (isNow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = if (largeFont) Alignment.Top else Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(visual.container),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = visual.accent)
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${span.start}–${span.end}",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.Bold,
                    )
                    if (isNow) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Text(
                                s.windowNow,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${windowLabel(s, span)} · ${KyivTime.formatDuration(span.minutes, s)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (largeFont) {
                    Spacer(Modifier.height(6.dp))
                    StatusBadge(code = span.rawCode, short = true, iconSize = 14.dp)
                }
            }
            if (!largeFont) {
                Spacer(Modifier.width(8.dp))
                StatusBadge(code = span.rawCode, short = true, iconSize = 14.dp)
            }
        }
    }
}

@Composable
private fun QueuePickerSheet(
    queues: List<QueueInfo>,
    selectedQueueName: String,
    onSelect: (QueueInfo) -> Unit,
    onOpenAddresses: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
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
                s.pickerQueueTitle,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = s.pickerQueueSubtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            QueueChipFlow(
                queues = queues,
                selectedNames = setOf(selectedQueueName),
                onToggle = onSelect,
            )
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onOpenAddresses) {
                MsIcon(R.drawable.ic_ms_location_on, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(s.pickerQueueAddress)
            }
        }
    }
}

@Composable
private fun SlotDetailSheet(
    day: DayData,
    queue: QueueInfo,
    statuses: List<String>,
    timeSeries: List<TimeSlot>,
    slotIndex: Int,
    isLiveToday: Boolean,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val now by rememberKyivNow(1000L)
    val code = statuses.getOrElse(slotIndex) { Statuses.ON }
    val visual = statusVisual(code)
    val slot = timeSeries.getOrNull(slotIndex)
    val start = normalizedSlotStart(slotIndex, slot?.start)
    val end = normalizedSlotEnd(slotIndex, slot?.end)
    val isNow = isLiveToday && now.date == day.date && now.slotIndex == slotIndex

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
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueBadge(queue.name, large = true)
                Spacer(Modifier.width(10.dp))
                StatusBadge(code)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "$start–$end",
                style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = s.slotDetailKyiv(
                    KyivTime.dayTitle(day.date, day.dateLabel, s),
                    KyivTime.utcOffsetLabelForDate(day.date, now.epochMs),
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Surface(
                shape = MaterialTheme.shapes.large,
                color = visual.container,
                contentColor = visual.onContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(visual.accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = visual.onAccent)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(statusFullLabel(s, code), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(statusDescription(s, code), style = MaterialTheme.typography.bodySmall, color = visual.onContainer)
                    }
                }
            }
            if (isNow) {
                Spacer(Modifier.height(10.dp))
                NoticeBanner(
                    text = s.slotGoingNow(KyivTime.minutesLeftInSlot(now.secondsIntoSlot)),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    icon = R.drawable.ic_ms_schedule,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = s.slotDetailMeta(
                    KyivTime.formatDuration(Statuses.SLOT_MINUTES, s),
                    queue.name,
                    // "ГПВ" is a technical abbreviation identical in Ukrainian and Russian.
                    if (queue.type == "sub") "ГПВ" else queueTypeLabel(s, queue.type),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
