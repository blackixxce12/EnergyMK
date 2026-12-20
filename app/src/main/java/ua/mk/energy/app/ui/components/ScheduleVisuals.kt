@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package ua.mk.energy.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ua.mk.energy.app.R
import ua.mk.energy.app.core.CompareResult
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.StatusCategory
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime

data class StatusSpan(
    val startIndex: Int,
    val endIndex: Int,
    val start: String,
    val end: String,
    val category: StatusCategory,
    val rawCode: String,
    val minutes: Int,
)

/** Merges consecutive slots of the same category (ON / PROBABLY_OFF / OFF+SURE_OFF). */
fun spansFor(statuses: List<String>, timeSeries: List<TimeSlot>): List<StatusSpan> {
    if (statuses.isEmpty()) return emptyList()
    val result = mutableListOf<StatusSpan>()
    var start = 0
    var currentCategory = statusCategory(statuses[0])
    var rawCodes = mutableListOf(statuses[0])

    fun close(endExclusive: Int) {
        val lastIndex = endExclusive - 1
        val raw = when (currentCategory) {
            StatusCategory.ON -> Statuses.ON
            StatusCategory.PROBABLY -> Statuses.PROBABLY_OFF
            StatusCategory.OFF -> if (rawCodes.all { it == Statuses.SURE_OFF }) Statuses.SURE_OFF else Statuses.OFF
        }
        result += StatusSpan(
            startIndex = start,
            endIndex = lastIndex,
            start = timeSeries.getOrNull(start)?.start
                ?: KyivTime.formatSlotBoundaryMinutes(start * Statuses.SLOT_MINUTES),
            end = timeSeries.getOrNull(lastIndex)?.end
                ?: KyivTime.formatSlotBoundaryMinutes((lastIndex + 1) * Statuses.SLOT_MINUTES),
            category = currentCategory,
            rawCode = raw,
            minutes = (endExclusive - start) * Statuses.SLOT_MINUTES,
        )
    }

    for (i in 1..statuses.size) {
        val cat = if (i < statuses.size) statusCategory(statuses[i]) else null
        if (cat == null || cat != currentCategory) {
            close(i)
            if (cat != null) {
                start = i
                currentCategory = cat
                rawCodes = mutableListOf(statuses[i])
            }
        } else {
            rawCodes.add(statuses[i])
        }
    }
    return result
}

fun categoryLongLabel(s: AppStrings, category: StatusCategory): String = when (category) {
    StatusCategory.ON -> s.categoryLongOn
    StatusCategory.OFF -> s.categoryLongOff
    StatusCategory.PROBABLY -> s.categoryLongProbably
}

/** "light 00:00–02:00, outage 02:00–03:30…" (localized) for TalkBack summaries. */
fun describeStatuses(s: AppStrings, statuses: List<String>, timeSeries: List<TimeSlot>, from: Int = 0, to: Int = 48): String {
    val slice = statuses.subList(from.coerceIn(0, statuses.size), to.coerceIn(0, statuses.size))
    val shifted = timeSeries.drop(from.coerceIn(0, timeSeries.size))
    return spansFor(slice, shifted).joinToString(", ") {
        "${categoryLongLabel(s, it.category)} ${it.start}–${it.end}"
    }.ifBlank { s.describeNoData }
}

// ---------------------------------------------------------------------------
// Schedule screen: 4 blocks × 12 half-hour tiles
// ---------------------------------------------------------------------------

data class DayBlock(val title: String, val range: String, val startSlot: Int)

/** Localized four six-hour blocks of the day. Call inside composition, not from a cached value. */
fun dayBlocks(s: AppStrings): List<DayBlock> = listOf(
    DayBlock(s.dayBlockNight, "00:00–06:00", 0),
    DayBlock(s.dayBlockMorning, "06:00–12:00", 12),
    DayBlock(s.dayBlockDay, "12:00–18:00", 24),
    DayBlock(s.dayBlockEvening, "18:00–24:00", 36),
)

@Composable
fun DayBlockCard(
    block: DayBlock,
    queue: QueueInfo,
    statuses: List<String>,
    timeSeries: List<TimeSlot>,
    nowSlotIndex: Int?,
    onSlotClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val slots = (block.startSlot until block.startSlot + 12).toList()
    EnergyCard(modifier = modifier, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(block.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    block.range,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val blockSpans = spansFor(
                statuses.subList(block.startSlot, block.startSlot + 12),
                timeSeries.drop(block.startSlot),
            )
            val onMinutes = blockSpans.filter { it.category == StatusCategory.ON }.sumOf { it.minutes }
            Text(
                text = s.blockLight(KyivTime.formatHoursCompact(onMinutes, s)),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        // Fewer columns at large font sizes so time/status labels never clip.
        val fontScale = LocalDensity.current.fontScale
        val columns = when {
            fontScale >= 1.7f -> 2
            fontScale >= 1.3f -> 3
            else -> 4
        }
        val rows = slots.chunked(columns)
        rows.forEachIndexed { rowIndex, row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                row.forEach { index ->
                    DaySlotTile(
                        index = index,
                        code = statuses.getOrElse(index) { Statuses.ON },
                        timeSeries = timeSeries,
                        isNow = nowSlotIndex == index,
                        onClick = { onSlotClick(index) },
                        modifier = Modifier.weight(1f),
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
            if (rowIndex != rows.lastIndex) Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun DaySlotTile(
    index: Int,
    code: String,
    timeSeries: List<TimeSlot>,
    isNow: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val visual = statusVisual(code)
    val shape = RoundedCornerShape(10.dp)
    val slot = timeSeries.getOrNull(index)
    val start = slot?.start ?: KyivTime.formatSlotBoundaryMinutes(index * 30)
    val end = slot?.end ?: KyivTime.formatSlotBoundaryMinutes(index * 30 + 30)
    val borderColor = if (isNow) MaterialTheme.colorScheme.primary else visual.accent.copy(alpha = 0.45f)
    val borderWidth = if (isNow) 2.dp else 1.dp
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 58.dp)
            .semantics { role = Role.Button },
        shape = shape,
        color = visual.container,
        contentColor = visual.onContainer,
        border = BorderStroke(borderWidth, borderColor),
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 2.dp, vertical = 8.dp)
                .clearAndSetSemantics {
                    contentDescription = s.slotA11y(
                        start,
                        end,
                        statusFullLabel(s, code),
                        if (isNow) s.slotA11yNowSuffix else "",
                    )
                },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = visual.accent)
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
    }
}

// ---------------------------------------------------------------------------
// Compare screen: stacked bar + 4 half-hour timeline blocks
// ---------------------------------------------------------------------------

/** Horizontal stacked bar: ON → OFF → PROBABLY_OFF, with diagonal hatching for uncertain. */
@Composable
fun StackedStatusBar(
    onMinutes: Int,
    offMinutes: Int,
    probablyMinutes: Int,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 18.dp,
    contentDescription: String? = null,
) {
    val colors = LocalEnergyStatusColors.current
    val density = LocalDensity.current
    val total = (onMinutes + offMinutes + probablyMinutes).coerceAtLeast(1)
    val segments = buildList {
        if (onMinutes > 0) add(Triple(onMinutes, colors.on, false))
        if (offMinutes > 0) add(Triple(offMinutes, colors.off, false))
        if (probablyMinutes > 0) add(Triple(probablyMinutes, colors.probablyStripe, true))
    }
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(semanticsModifier),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        segments.forEach { (minutes, color, striped) ->
            val shape = RoundedCornerShape(6.dp)
            Box(
                modifier = Modifier
                    .weight(minutes.toFloat() / total.toFloat())
                    .height(height)
                    .clip(shape)
                    .background(color),
            ) {
                if (striped) {
                    val stripeColor = colors.onProbablyContainer.copy(alpha = 0.30f)
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val gap = with(density) { 5.dp.toPx() }
                        val step = gap * 2
                        var x = -height.toPx()
                        while (x < size.width + height.toPx()) {
                            drawLine(
                                color = stripeColor,
                                start = Offset(x, size.height),
                                end = Offset(x + size.height, 0f),
                                strokeWidth = with(density) { 1.6.dp.toPx() },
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
fun CompareTimelineBlocks(
    result: CompareResult,
    timeSeries: List<TimeSlot>,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    // queueId -> 48 statuses (from slot comparisons)
    val statusByQueue: Map<Long, List<String>> = result.queues.associate { q ->
        q.id to result.slots.map { slot ->
            slot.statuses.firstOrNull { it.queueId == q.id }?.status ?: Statuses.ON
        }
    }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        dayBlocks(s).forEach { block ->
            CompareBlockCard(
                block = block,
                result = result,
                statusByQueue = statusByQueue,
                timeSeries = timeSeries,
            )
        }
    }
}

@Composable
private fun CompareBlockCard(
    block: DayBlock,
    result: CompareResult,
    statusByQueue: Map<Long, List<String>>,
    timeSeries: List<TimeSlot>,
) {
    val s = LocalAppStrings.current
    val start = block.startSlot
    val endExclusive = start + 12
    val queueIds = result.queues.map { it.id }
    val agreeCount = (start until endExclusive).count { idx ->
        val cats = queueIds.map { qid -> statusCategory(statusByQueue[qid]?.getOrNull(idx) ?: Statuses.ON) }
        cats.all { it == cats.first() }
    }
    val agreeLabel = when (agreeCount) {
        12 -> s.compareBlockAllMatch
        0 -> s.compareBlockAllDiffer
        else -> s.compareBlockMatchCount(agreeCount)
    }

    val fontScale = LocalDensity.current.fontScale
    val stackBadge = fontScale >= 1.5f
    val badgeBoxWidth = (18f + 30f * fontScale).dp

    EnergyCard(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(block.title, style = MaterialTheme.typography.titleMedium)
                Text(
                    block.range,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    agreeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        // Hour axis: 6 hour columns aligned with the cells below.
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!stackBadge) {
                Spacer(Modifier.width(badgeBoxWidth + 8.dp))
            }
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val baseHour = block.startSlot / 2
                for (h in 0 until 6) {
                    Text(
                        text = "%02d".format(java.util.Locale.ROOT, baseHour + h),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))

        result.queues.forEachIndexed { qi, queue ->
            val statuses = statusByQueue[queue.id] ?: List(Statuses.SLOT_COUNT) { Statuses.ON }
            val blockStatuses = statuses.subList(start, endExclusive)
            val rowDescription = s.compareRowA11y(
                queue.name,
                block.title.lowercase(),
                block.range,
                describeStatuses(s, statuses, timeSeries, start, endExclusive),
            )
            if (stackBadge) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics { contentDescription = rowDescription },
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    QueueBadge(queue.name)
                    CompareSixHourBar(blockStatuses = blockStatuses, modifier = Modifier.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clearAndSetSemantics { contentDescription = rowDescription },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.width(badgeBoxWidth), contentAlignment = Alignment.CenterStart) {
                        QueueBadge(queue.name, modifier = Modifier.widthIn(max = badgeBoxWidth))
                    }
                    Spacer(Modifier.width(8.dp))
                    CompareSixHourBar(blockStatuses = blockStatuses, modifier = Modifier.weight(1f))
                }
            }
            if (qi != result.queues.lastIndex) Spacer(Modifier.height(if (stackBadge) 10.dp else 6.dp))
        }
    }
}

@Composable
private fun CompareSixHourBar(
    blockStatuses: List<String>,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for (h in 0 until 6) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                for (half in 0 until 2) {
                    val code = blockStatuses.getOrElse(h * 2 + half) { Statuses.ON }
                    CompareCell(code = code, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun CompareCell(code: String, modifier: Modifier = Modifier) {
    val visual = statusVisual(code)
    val shape = RoundedCornerShape(5.dp)
    val cat = statusCategory(code)
    val icon = when (cat) {
        StatusCategory.ON -> R.drawable.ic_ms_lightbulb_fill
        StatusCategory.PROBABLY -> R.drawable.ic_ms_question_mark
        StatusCategory.OFF -> R.drawable.ic_ms_power_off
    }
    Box(
        modifier = modifier
            .height(25.dp)
            .clip(shape)
            .background(visual.container)
            .border(1.dp, visual.accent.copy(alpha = 0.40f), shape),
        contentAlignment = Alignment.Center,
    ) {
        if (cat == StatusCategory.PROBABLY) {
            val stripeColor = visual.onContainer.copy(alpha = 0.18f)
            Canvas(modifier = Modifier.matchParentSize()) {
                val step = 5.dp.toPx()
                var x = -size.height
                while (x < size.width + size.height) {
                    drawLine(
                        color = stripeColor,
                        start = Offset(x, size.height),
                        end = Offset(x + size.height, 0f),
                        strokeWidth = 1.2.dp.toPx(),
                    )
                    x += step
                }
            }
        }
        MsIcon(
            icon = icon,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = visual.accent,
        )
    }
}
