@file:OptIn(ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlin.math.cos
import kotlin.math.sin
import ua.mk.energy.app.R
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.TimeSlot
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime

enum class ScheduleClockStyle { LIGHT, DARK }

/**
 * The contiguous same-status interval that contains [referenceSlot]. Used by
 * the clock summary line ("За графіком: HH:mm–HH:mm · status") and by JVM tests.
 */
fun clockFocusSpan(
    statuses: List<String>,
    referenceSlot: Int,
    timeSeries: List<TimeSlot>,
): StatusSpan? {
    if (statuses.isEmpty()) return null
    val slot = referenceSlot.coerceIn(0, statuses.lastIndex)
    return spansFor(statuses, timeSeries).firstOrNull { slot in it.startIndex..it.endIndex }
}

/** Official site clock ray colors (pastel fills readable on light and dark faces). */
internal fun clockRayColor(code: String): Color = when (statusKey(code)) {
    Statuses.ON -> Color(0xFFA0F08B)
    Statuses.POSSIBLE_OUTAGE -> Color(0xFFFAFEB9)
    Statuses.PROBABLY_OFF -> Color(0xFFFFFF80)
    Statuses.SURE_OFF -> Color(0xFFFF7878)
    else -> Color(0xFFFC9AA5) // OFF
}

private data class ClockPalette(
    val background: Color,
    val border: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val hourLabel: Color,
    val dialBorder: Color,
    val innerDialBorder: Color,
    val hand: Color,
    val queuePlate: Color,
    val queueText: Color,
    val rayOutline: Color,
    val divider: Color,
    val rowBackground: Color,
)

private val LightClockPalette = ClockPalette(
    background = Color(0xFFFFFFFF),
    border = Color(0xFFDCE2E8),
    textPrimary = Color(0xFF14202B),
    textSecondary = Color(0xFF4B5A67),
    hourLabel = Color(0xFF5D6670),
    dialBorder = Color(0xFFB9C2CB),
    innerDialBorder = Color(0xFFCED6DD),
    hand = Color(0xFF104C8C),
    queuePlate = Color(0xFFFFFFFF),
    queueText = Color(0xFF14202B),
    // 4.27:1 against white so pale official ray fills keep a visible boundary.
    rayOutline = Color(0xFF6E7C8A),
    divider = Color(0xFFDCE2E8),
    rowBackground = Color(0xFFF4F6F9),
)

private val DarkClockPalette = ClockPalette(
    background = Color(0xFF142B43),
    border = Color(0xFF526B85),
    textPrimary = Color(0xFFF5F8FC),
    textSecondary = Color(0xFFCED4DA),
    hourLabel = Color(0xFFE6EEF7),
    dialBorder = Color(0xFF526B85),
    innerDialBorder = Color(0xFF3F5872),
    hand = Color(0xFFF5F8FC),
    queuePlate = Color(0xFF142B43),
    queueText = Color(0xFFF5F8FC),
    rayOutline = Color(0x4033414F),
    divider = Color(0xFF526B85),
    rowBackground = Color(0xFF1E3A57),
)

/**
 * Native version of the official "Годинники" / "Темні годинники" view: a radial
 * 48-slot day dial with 24 hour labels, current-time hand, focus interval line
 * and an expandable interval list. Every non-decorative piece of information is
 * also present as text for accessibility.
 */
@Composable
fun ScheduleClockCard(
    day: DayData?,
    queue: QueueInfo,
    dateLabel: String,
    timeSeries: List<TimeSlot>,
    now: KyivTime.Now,
    style: ScheduleClockStyle,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val palette = if (style == ScheduleClockStyle.DARK) DarkClockPalette else LightClockPalette
    if (day == null || !day.hasSchedule) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.background,
            contentColor = palette.textPrimary,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Text(
                text = s.clockNoSchedule,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(20.dp),
            )
        }
        return
    }
    if (queue.type != "sub") {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            color = palette.background,
            contentColor = palette.textPrimary,
            border = BorderStroke(1.dp, palette.border),
        ) {
            Text(
                text = s.nonsubNoScheduleText,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(18.dp),
            )
        }
        return
    }

    val statuses = remember(day, queue.id) { day.statusesFor(queue.id) }
    val spans = remember(statuses, timeSeries) { spansFor(statuses, timeSeries) }
    val referenceSlot = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
    val focus = remember(statuses, timeSeries, referenceSlot) {
        clockFocusSpan(statuses, referenceSlot, timeSeries)
    }
    val focusStatus = focus?.rawCode ?: statusKey(statuses.getOrElse(referenceSlot) { Statuses.ON })
    val focusText = focus?.let { s.clockCurrentInterval(it.start, it.end, statusFullLabel(s, it.rawCode)) }
    val focusRange = focus?.let { it.startIndex..it.endIndex }
    val queueLabel = s.clockQueueLabel(queue.name)
    val a11y = s.clockA11y(
        queueLabel,
        dateLabel,
        focus?.let { "${it.start}–${it.end}" } ?: now.currentSlotRange,
        statusFullLabel(s, focusStatus),
    )
    var intervalsExpanded by rememberSaveable { mutableStateOf(false) }
    val textMeasurer = rememberTextMeasurer()
    val hourFontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val zdt = remember(now.epochMs) { Instant.ofEpochMilli(now.epochMs).atZone(KyivTime.zone) }
    val minuteOfDay = zdt.hour * 60 + zdt.minute + zdt.second / 60f
    val isToday = day.date == now.date

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = palette.background,
        contentColor = palette.textPrimary,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val dialSize = minOf(maxWidth, 320.dp)
                Box(modifier = Modifier.size(dialSize), contentAlignment = Alignment.Center) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .clearAndSetSemantics { contentDescription = a11y },
                    ) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val outer = size.minDimension / 2f * 0.98f
                        val innerDial = outer * 0.48f
                        val rayInner = outer * 0.56f
                        val rayOuter = outer * 0.78f
                        val hourRadius = outer * 0.90f
                        val rayWidth = outer * 0.075f
                        val rayOutlineWidth = rayWidth + 1.4.dp.toPx()

                        drawCircle(
                            color = palette.dialBorder,
                            radius = outer,
                            center = center,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawCircle(
                            color = palette.innerDialBorder,
                            radius = innerDial,
                            center = center,
                            style = Stroke(width = 1.dp.toPx()),
                        )
                        drawCircle(
                            color = palette.innerDialBorder.copy(alpha = 0.55f),
                            radius = outer * 0.40f,
                            center = center,
                            style = Stroke(width = 1.dp.toPx()),
                        )

                        for (i in 0 until Statuses.SLOT_COUNT) {
                            val angle = Math.toRadians(i * (360.0 / Statuses.SLOT_COUNT) - 90.0)
                            val cosA = cos(angle).toFloat()
                            val sinA = sin(angle).toFloat()
                            val start = Offset(center.x + rayInner * cosA, center.y + rayInner * sinA)
                            val end = Offset(center.x + rayOuter * cosA, center.y + rayOuter * sinA)
                            val focused = focusRange?.contains(i) == true
                            drawLine(
                                color = if (focused) palette.hand else palette.rayOutline,
                                start = start,
                                end = end,
                                strokeWidth = if (focused) rayOutlineWidth + 1.2.dp.toPx() else rayOutlineWidth,
                                cap = StrokeCap.Round,
                            )
                            drawLine(
                                color = clockRayColor(statuses.getOrElse(i) { Statuses.ON }),
                                start = start,
                                end = end,
                                strokeWidth = rayWidth,
                                cap = StrokeCap.Round,
                            )
                        }

                        // Keep the physical glyph size tied to fontScale (px -> sp
                        // roundtrip in drawText cancels density unless scaled here).
                        val hourFontSize = (outer * 0.068f * hourFontScale).toSp()
                        for (hour in 0..23) {
                            val angle = Math.toRadians(hour * 15.0 - 90.0)
                            val position = Offset(
                                center.x + hourRadius * cos(angle).toFloat(),
                                center.y + hourRadius * sin(angle).toFloat(),
                            )
                            val layout = textMeasurer.measure(
                                text = hour.toString().padStart(2, '0'),
                                style = TextStyle(
                                    color = palette.hourLabel,
                                    fontSize = hourFontSize,
                                    fontWeight = if (hour % 3 == 0) FontWeight.Bold else FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                            drawText(
                                textLayoutResult = layout,
                                topLeft = Offset(
                                    position.x - layout.size.width / 2f,
                                    position.y - layout.size.height / 2f,
                                ),
                            )
                        }

                        val handAngle = Math.toRadians((minuteOfDay / 1440f * 360f - 90f).toDouble())
                        val handEnd = Offset(
                            center.x + outer * 0.53f * cos(handAngle).toFloat(),
                            center.y + outer * 0.53f * sin(handAngle).toFloat(),
                        )
                        val handWidth = (outer * 0.026f).coerceAtLeast(2.dp.toPx())
                        drawLine(
                            color = palette.hand,
                            start = center,
                            end = handEnd,
                            strokeWidth = handWidth,
                            cap = StrokeCap.Round,
                        )
                        drawCircle(color = palette.hand, radius = handWidth * 0.9f, center = center)
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = palette.queuePlate,
                        contentColor = palette.queueText,
                        border = BorderStroke(1.dp, palette.dialBorder.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .widthIn(max = dialSize * 0.44f)
                            .clearAndSetSemantics { },
                    ) {
                        Text(
                            text = queueLabel,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            if (!isToday) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = s.raw(R.string.clock_other_day_note, dateLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { heading() },
                )
            }
            if (focusText != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = focusText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.textPrimary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { heading() },
                )
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = palette.divider)
            Surface(
                onClick = { intervalsExpanded = !intervalsExpanded },
                color = Color.Transparent,
                contentColor = palette.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics {
                        role = Role.Button
                        contentDescription = s.clockIntervalsTitle
                        stateDescription = if (intervalsExpanded) {
                            s.raw(R.string.clock_intervals_expanded)
                        } else {
                            s.raw(R.string.clock_intervals_collapsed)
                        }
                    },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(vertical = 6.dp),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_expand_more,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp).rotate(if (intervalsExpanded) 180f else 0f),
                        tint = palette.textPrimary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = s.clockIntervalsTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = if (intervalsExpanded) s.clockIntervalsHide else s.clockIntervalsShow,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }
            }
            if (intervalsExpanded) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    spans.forEach { span ->
                        ClockIntervalRow(span = span, palette = palette)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClockIntervalRow(span: StatusSpan, palette: ClockPalette) {
    val s = LocalAppStrings.current
    val visual = statusVisual(span.rawCode)
    val rayColor = clockRayColor(span.rawCode)
    val statusLabel = statusFullLabel(s, span.rawCode)
    val durationLabel = KyivTime.formatDuration(span.minutes, s)
    val intervalRange = "${span.start}–${span.end}"
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = palette.rowBackground,
        contentColor = palette.textPrimary,
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = s.raw(
                    R.string.clock_interval_a11y,
                    intervalRange,
                    statusLabel,
                    durationLabel,
                )
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 26.dp, height = 20.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(rayColor)
                    .border(1.dp, palette.rayOutline, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    visual.icon,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = Color(0xFF14202B),
                )
            }
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = intervalRange,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Text(
                        text = durationLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                    )
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textPrimary,
                )
            }
        }
    }
}
