@file:OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)

package ua.mk.energy.app.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.mk.energy.app.R
import ua.mk.energy.app.core.DayData
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusFullLabel
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusShortLabel
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.theme.LocalEnergyStatusColors
import ua.mk.energy.app.ui.util.KyivTime

@Composable
fun MsIcon(
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(
        painter = painterResource(icon),
        contentDescription = contentDescription,
        modifier = modifier,
        tint = tint,
    )
}

/** Fixed semantic visuals for a raw slot status (colour is never the only cue). */
data class StatusVisual(
    val accent: Color,
    val container: Color,
    val onContainer: Color,
    val onAccent: Color,
    @DrawableRes val icon: Int,
    val label: String,
    val shortLabel: String,
)

@Composable
@ReadOnlyComposable
fun statusVisual(code: String): StatusVisual {
    val c = LocalEnergyStatusColors.current
    val s = LocalAppStrings.current
    val key = statusKey(code)
    val label = statusFullLabel(s, key)
    val shortLabel = statusShortLabel(s, key)
    return when (key) {
        Statuses.ON -> StatusVisual(
            accent = c.on,
            container = c.onContainer,
            onContainer = c.onOnContainer,
            onAccent = c.onAccent,
            icon = R.drawable.ic_ms_lightbulb,
            label = label,
            shortLabel = shortLabel,
        )
        Statuses.POSSIBLE_OUTAGE -> StatusVisual(
            accent = c.possible,
            container = c.possibleContainer,
            onContainer = c.onPossibleContainer,
            onAccent = c.onAccent,
            icon = R.drawable.ic_ms_question_mark,
            label = label,
            shortLabel = shortLabel,
        )
        Statuses.PROBABLY_OFF -> StatusVisual(
            accent = c.probably,
            container = c.probablyContainer,
            onContainer = c.onProbablyContainer,
            onAccent = c.onAccent,
            icon = R.drawable.ic_ms_swap_horiz,
            label = label,
            shortLabel = shortLabel,
        )
        Statuses.SURE_OFF -> StatusVisual(
            accent = c.sureOff,
            container = c.sureOffContainer,
            onContainer = c.onSureOffContainer,
            onAccent = c.onAccent,
            icon = R.drawable.ic_ms_power_off,
            label = label,
            shortLabel = shortLabel,
        )
        else -> StatusVisual(
            accent = c.off,
            container = c.offContainer,
            onContainer = c.onOffContainer,
            onAccent = c.onAccent,
            icon = R.drawable.ic_ms_power_settings_new,
            label = label,
            shortLabel = shortLabel,
        )
    }
}

/**
 * Visual for a three-way aggregate category used by charts/summaries:
 * ON; PROBABLY (possible outage + switching); OFF (forecast + additional).
 */
@Composable
@ReadOnlyComposable
fun categoryVisual(code: String): StatusVisual {
    return when (statusCategory(code)) {
        ua.mk.energy.app.core.StatusCategory.ON -> statusVisual(Statuses.ON)
        ua.mk.energy.app.core.StatusCategory.PROBABLY -> statusVisual(Statuses.PROBABLY_OFF)
        ua.mk.energy.app.core.StatusCategory.OFF -> statusVisual(Statuses.OFF)
    }
}

@Composable
fun EnergyCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    val colors = CardDefaults.cardColors(containerColor = containerColor)
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            colors = colors,
            border = border,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun QueueBadge(
    name: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    large: Boolean = false,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(if (large) 10.dp else 8.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = name,
            style = (if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge)
                .copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(
                horizontal = if (large) 12.dp else 9.dp,
                vertical = if (large) 6.dp else 4.dp,
            ),
        )
    }
}

/** Status pill with icon + text label (not colour-only). */
@Composable
fun StatusBadge(
    code: String,
    modifier: Modifier = Modifier,
    short: Boolean = false,
    iconSize: Dp = 16.dp,
) {
    val visual = statusVisual(code)
    Surface(
        modifier = if (short) {
            modifier.clearAndSetSemantics { contentDescription = visual.label }
        } else {
            modifier
        },
        shape = RoundedCornerShape(9.dp),
        color = visual.container,
        contentColor = visual.onContainer,
        border = BorderStroke(1.dp, visual.accent.copy(alpha = 0.45f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        ) {
            MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(iconSize), tint = visual.accent)
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (short) visual.shortLabel else visual.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Queue + status chip used in comparison cards: "[6.2 · Свет]". */
@Composable
fun QueueStatusChip(
    queueName: String,
    code: String,
    modifier: Modifier = Modifier,
) {
    val visual = statusVisual(code)
    val description = "$queueName · ${visual.label}"
    Surface(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        shape = RoundedCornerShape(9.dp),
        color = visual.container,
        contentColor = visual.onContainer,
        border = BorderStroke(1.dp, visual.accent.copy(alpha = 0.45f)),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                text = "$queueName · ",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
            )
            MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = visual.accent)
            Spacer(Modifier.width(4.dp))
            Text(
                text = visual.shortLabel,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
fun StatusLegend(modifier: Modifier = Modifier, clockStyle: Boolean = false) {
    val s = LocalAppStrings.current
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        LegendItem(Statuses.ON, s.legendOn, clockStyle)
        LegendItem(Statuses.POSSIBLE_OUTAGE, s.legendPossible, clockStyle)
        LegendItem(Statuses.PROBABLY_OFF, s.legendProbably, clockStyle)
        LegendItem(Statuses.OFF, s.legendOff, clockStyle)
        LegendItem(Statuses.SURE_OFF, s.legendSureOff, clockStyle)
    }
}

@Composable
private fun LegendItem(code: String, label: String, clockStyle: Boolean = false) {
    val visual = statusVisual(code)
    val swatchColor = if (clockStyle) clockRayColor(code) else visual.container
    val swatchBorder = if (clockStyle) Color(0xFF6E7C8A) else visual.accent.copy(alpha = 0.5f)
    val iconTint = if (clockStyle) Color(0xFF14202B) else visual.accent
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = RoundedCornerShape(5.dp),
            color = swatchColor,
            border = BorderStroke(1.dp, swatchBorder),
            modifier = Modifier.size(18.dp),
        ) {
            androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                MsIcon(visual.icon, contentDescription = null, modifier = Modifier.size(12.dp), tint = iconTint)
            }
        }
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val fontScale = LocalDensity.current.fontScale
    val headerText: @Composable (Modifier) -> Unit = { colModifier ->
        Column(modifier = colModifier) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
    if (trailing != null && fontScale >= 1.5f) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            headerText(Modifier.fillMaxWidth())
            trailing()
        }
    } else {
        Row(
            modifier = modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            headerText(Modifier.weight(1f))
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
    }
}

@Composable
fun DateChipsRow(
    days: List<DayData>,
    selectedDate: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    nowMs: Long = System.currentTimeMillis(),
) {
    val s = LocalAppStrings.current
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        days.forEach { day ->
            val selected = day.date == selectedDate
            val label = KyivTime.dateChipLabel(day.date, s, nowMs)
            FilterChip(
                selected = selected,
                onClick = { onSelect(day.date) },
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
}

@Composable
fun QueueChipFlow(
    queues: List<QueueInfo>,
    selectedNames: Set<String>,
    onToggle: (QueueInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        queues.forEach { queue ->
            val selected = queue.name in selectedNames
            FilterChip(
                selected = selected,
                onClick = { onToggle(queue) },
                label = {
                    Text(
                        text = queue.name,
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
fun KyivChip(modifier: Modifier = Modifier, nowMs: Long = System.currentTimeMillis()) {
    val s = LocalAppStrings.current
    Surface(
        modifier = modifier.clearAndSetSemantics {
            contentDescription = s.kyivChipA11y(KyivTime.utcOffsetLabel(nowMs))
        },
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            MsIcon(R.drawable.ic_ms_schedule, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = KyivTime.kyivChipLabel(nowMs, s),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
fun ErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    retryLabel: String? = null,
    isRetrying: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    val s = LocalAppStrings.current
    val effectiveTitle = title ?: s.errorRefreshTitle
    val effectiveRetry = retryLabel ?: s.actionRetry
    val fontScale = LocalDensity.current.fontScale
    val retryButton: @Composable (() -> Unit, Modifier) -> Unit = { action, btnModifier ->
        TextButton(onClick = action, enabled = !isRetrying, modifier = btnModifier) {
            if (isRetrying) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(16.dp)
                        .semantics { stateDescription = s.actionLoading },
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            } else {
                Text(effectiveRetry, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        if (onRetry != null && fontScale >= 1.5f) {
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    MsIcon(
                        R.drawable.ic_ms_cloud_off,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(22.dp),
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(effectiveTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.size(2.dp))
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
                Spacer(Modifier.size(4.dp))
                retryButton(onRetry, Modifier.align(Alignment.End))
            }
        } else {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                MsIcon(
                    R.drawable.ic_ms_cloud_off,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(effectiveTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.size(2.dp))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                if (onRetry != null) {
                    retryButton(onRetry, Modifier)
                }
            }
        }
    }
}

@Composable
fun NoticeBanner(
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.tertiaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onTertiaryContainer,
    @DrawableRes icon: Int = R.drawable.ic_ms_info,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val fontScale = LocalDensity.current.fontScale
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        contentColor = contentColor,
    ) {
        if (actionLabel != null && onAction != null && fontScale >= 1.5f) {
            Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 6.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    MsIcon(icon, contentDescription = null, modifier = Modifier.padding(top = 2.dp).size(20.dp), tint = contentColor)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.size(4.dp))
                TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End)) {
                    Text(actionLabel, color = contentColor, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MsIcon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = contentColor)
                Spacer(Modifier.width(10.dp))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                if (actionLabel != null && onAction != null) {
                    TextButton(onClick = onAction) {
                        Text(actionLabel, color = contentColor, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun LoadingBlock(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
        Spacer(Modifier.size(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Material 3 1.5 sheet state: hidden → fully expanded (no half-open stop). */
@Composable
fun rememberExpandedSheetState(): SheetState = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
)

@Composable
fun SelectableRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val base = if (onClick != null) {
        modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
    } else {
        modifier.fillMaxWidth()
    }
    Row(
        modifier = base
            .heightIn(min = if (subtitle != null) 72.dp else 56.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}
