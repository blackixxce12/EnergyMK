@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.UUID
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddressProfile
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.NotificationRules
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.QueueInfo
import ua.mk.energy.app.core.Statuses
import ua.mk.energy.app.core.normalizedSlotEnd
import ua.mk.energy.app.core.normalizedSlotStart
import ua.mk.energy.app.core.statusCategory
import ua.mk.energy.app.core.statusKey
import ua.mk.energy.app.core.statusNextLabel
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.data.UserPrefs
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.AppSubScreen
import ua.mk.energy.app.ui.AppTab
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.ProfileColorDot
import ua.mk.energy.app.ui.components.ProfileNotificationRulesEditor
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.StatusBadge
import ua.mk.energy.app.ui.components.profileColor
import ua.mk.energy.app.ui.components.profileColorNameRes
import ua.mk.energy.app.ui.components.profileDisplayName
import ua.mk.energy.app.ui.components.quietHoursRange
import ua.mk.energy.app.ui.components.rememberExpandedSheetState
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

/** Snapshot captured when the editor sheet opens so flow updates never reset the draft. */
private data class EditorRequest(
    val profile: AddressProfile,
    val isNew: Boolean,
)

@Composable
fun ProfilesScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val data = dataState.data
    val now by rememberKyivNow(30_000L)

    val subQueues = remember(data?.queues) { data?.subQueues().orEmpty() }
    val activeId = prefs.activeProfile().id
    // Active address on top, all other addresses keep their saved order.
    val orderedProfiles = remember(prefs.profiles, activeId) {
        prefs.profiles.sortedBy { profile -> if (profile.id == activeId) 0 else 1 }
    }
    val profileCount = prefs.profiles.size
    val canAdd = profileCount < AddressProfile.MAX_PROFILES
    val canDelete = profileCount > 1

    var editorRequest by remember { mutableStateOf<EditorRequest?>(null) }
    var rulesRequest by remember { mutableStateOf<AddressProfile?>(null) }
    var deleteRequest by remember { mutableStateOf<AddressProfile?>(null) }

    val openNewEditor: () -> Unit = {
        if (canAdd) {
            val chosen = subQueues.firstOrNull { it.name == UserPrefs.DEFAULT_QUEUE } ?: subQueues.firstOrNull()
            val draft = AddressProfile(
                id = UUID.randomUUID().toString(),
                name = "",
                addressLabel = "",
                queueName = chosen?.name ?: UserPrefs.DEFAULT_QUEUE,
                queueId = chosen?.id ?: 0L,
                colorIndex = profileCount % ProfilePalette.SIZE,
                notifications = NotificationRules(),
                createdAt = System.currentTimeMillis(),
            )
            editorRequest = EditorRequest(profile = draft, isNew = true)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "profiles-intro") {
            ProfilesIntroCard(
                canAdd = canAdd,
                profileCount = profileCount,
                onAdd = openNewEditor,
            )
        }
        items(orderedProfiles, key = { it.id }) { profile ->
            val isActive = profile.id == activeId
            ProfileCard(
                profile = profile,
                isActive = isActive,
                canDelete = canDelete,
                masterNotificationsEnabled = prefs.notificationsEnabled,
                data = data,
                subQueues = subQueues,
                now = now,
                onActivate = { viewModel.selectProfile(profile.id) },
                onOpenSchedule = {
                    viewModel.selectProfile(profile.id)
                    viewModel.selectTab(AppTab.SCHEDULE)
                },
                onEdit = { editorRequest = EditorRequest(profile = profile, isNew = false) },
                onNotifications = { rulesRequest = profile },
                onDelete = { deleteRequest = profile },
            )
        }
    }

    val pendingDelete = deleteRequest
    if (pendingDelete != null) {
        val displayName = profileDisplayName(pendingDelete, s)
        AlertDialog(
            onDismissRequest = { deleteRequest = null },
            title = { Text(s.raw(R.string.prof_delete_title, displayName)) },
            text = { Text(s.raw(R.string.prof_delete_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteRequest = null
                        viewModel.deleteProfile(pendingDelete.id)
                    },
                ) {
                    Text(
                        text = s.raw(R.string.prof_action_delete),
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteRequest = null }) {
                    Text(s.raw(R.string.prof_action_cancel))
                }
            },
        )
    }

    val editing = editorRequest
    if (editing != null) {
        ProfileEditorSheet(
            initial = editing.profile,
            isNew = editing.isNew,
            isCurrentlyActive = !editing.isNew && editing.profile.id == activeId,
            subQueues = subQueues,
            onSave = { profile, makeActive -> viewModel.saveProfile(profile, makeActive = makeActive) },
            onFindByAddress = { viewModel.openSubScreen(AppSubScreen.ADDRESS_SEARCH) },
            onClose = { editorRequest = null },
        )
    }

    val rulesProfile = rulesRequest
    if (rulesProfile != null) {
        ProfileRulesSheet(
            profile = rulesProfile,
            masterNotificationsEnabled = prefs.notificationsEnabled,
            onSave = { updated -> viewModel.updateProfileRules(rulesProfile.id, updated) },
            onClose = { rulesRequest = null },
        )
    }
}

@Composable
private fun ProfilesIntroCard(
    canAdd: Boolean,
    profileCount: Int,
    onAdd: () -> Unit,
) {
    val s = LocalAppStrings.current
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
                    R.drawable.ic_ms_location_on_fill,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = s.raw(R.string.prof_header_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = s.raw(R.string.prof_header_text),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        FilledTonalButton(
            onClick = onAdd,
            enabled = canAdd,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MsIcon(
                R.drawable.ic_prof_add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = s.raw(R.string.prof_add_address),
                fontWeight = FontWeight.Bold,
            )
        }
        if (profileCount >= AddressProfile.MAX_PROFILES) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = s.raw(R.string.prof_limit_reached, AddressProfile.MAX_PROFILES),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProfileCard(
    profile: AddressProfile,
    isActive: Boolean,
    canDelete: Boolean,
    masterNotificationsEnabled: Boolean,
    data: AppData?,
    subQueues: List<QueueInfo>,
    now: KyivTime.Now,
    onActivate: () -> Unit,
    onOpenSchedule: () -> Unit,
    onEdit: () -> Unit,
    onNotifications: () -> Unit,
    onDelete: () -> Unit,
) {
    val s = LocalAppStrings.current
    val displayName = profileDisplayName(profile, s)
    val accent = profileColor(profile.colorIndex)
    val activeBorder = Modifier.border(
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        shape = MaterialTheme.shapes.large,
    )
    EnergyCard(
        modifier = (if (isActive) activeBorder else Modifier).semantics { selected = isActive },
        containerColor = if (isActive) {
            MaterialTheme.colorScheme.surfaceContainerHigh
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentPadding = PaddingValues(start = 0.dp, end = 10.dp, top = 14.dp, bottom = 8.dp),
        onClick = onActivate,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    val barWidth = 4.dp.toPx()
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(x = 3.dp.toPx(), y = 0f),
                        size = Size(width = barWidth, height = size.height),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }
                .padding(start = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileColorDot(colorIndex = profile.colorIndex, size = 14.dp)
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        if (isActive) {
                            ActivePill()
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                QueueBadge(
                    name = profile.queueName,
                    containerColor = if (isActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (isActive) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                )
            }

            if (!isActive) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MsIcon(
                        R.drawable.ic_ms_check_circle,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = s.raw(R.string.prof_tap_to_activate),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            if (profile.addressLabel.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = profile.addressLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(10.dp))
            ProfileLiveStatus(
                profile = profile,
                data = data,
                subQueues = subQueues,
                now = now,
            )

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Spacer(Modifier.height(8.dp))

            Row(verticalAlignment = Alignment.Top) {
                MsIcon(
                    R.drawable.ic_ms_notifications,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(15.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = notificationRulesSummary(profile.notifications, masterNotificationsEnabled, s),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                TextButton(onClick = onOpenSchedule) {
                    MsIcon(
                        R.drawable.ic_ms_schedule,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = s.raw(R.string.prof_action_open_schedule),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                TextButton(
                    onClick = onEdit,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    MsIcon(
                        R.drawable.ic_prof_edit,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(s.raw(R.string.prof_action_edit))
                }
                TextButton(
                    onClick = onNotifications,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_notifications,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(s.raw(R.string.prof_action_notifications))
                }
                IconButton(
                    onClick = onDelete,
                    enabled = canDelete,
                ) {
                    MsIcon(
                        R.drawable.ic_prof_delete,
                        contentDescription = s.raw(R.string.prof_action_delete_a11y, displayName),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ActivePill(modifier: Modifier = Modifier) {
    val s = LocalAppStrings.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MsIcon(
                R.drawable.ic_ms_check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = s.raw(R.string.prof_active_badge),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun ProfileLiveStatus(
    profile: AddressProfile,
    data: AppData?,
    subQueues: List<QueueInfo>,
    now: KyivTime.Now,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val queue = remember(profile.queueId, profile.queueName, subQueues) {
        (if (profile.queueId > 0L) subQueues.firstOrNull { it.id == profile.queueId } else null)
            ?: subQueues.firstOrNull { it.name == profile.queueName }
    }
    when {
        data == null -> {
            StatusNotePill(
                icon = R.drawable.ic_ms_info,
                text = s.raw(R.string.prof_status_no_data),
                modifier = modifier,
            )
        }
        queue == null -> {
            StatusNotePill(
                icon = R.drawable.ic_ms_info,
                text = s.raw(R.string.prof_status_queue_no_schedule),
                modifier = modifier,
            )
        }
        else -> {
            val today = remember(data.days, now.date) { data.days.firstOrNull { it.date == now.date } }
            if (today == null || !today.hasSchedule) {
                StatusNotePill(
                    icon = R.drawable.ic_ms_schedule,
                    text = s.raw(R.string.prof_status_schedule_not_published),
                    modifier = modifier,
                )
            } else {
                val statuses = remember(today, queue.id) { today.statusesFor(queue.id) }
                val slotIndex = now.slotIndex.coerceIn(0, Statuses.SLOT_COUNT - 1)
                val code = statuses.getOrElse(slotIndex) { Statuses.ON }
                val slot = data.timeSeries.getOrNull(slotIndex)
                val slotRange = if (slot != null) {
                    "${normalizedSlotStart(slotIndex, slot.start)}–${normalizedSlotEnd(slotIndex, slot.end)}"
                } else {
                    now.currentSlotRange
                }
                val nextText = remember(statuses, slotIndex, data.timeSeries, s) {
                    val currentStatus = statusKey(statuses.getOrElse(slotIndex) { Statuses.ON })
                    var nextIndex = -1
                    for (i in slotIndex + 1 until statuses.size) {
                        if (statusKey(statuses[i]) != currentStatus) {
                            nextIndex = i
                            break
                        }
                    }
                    if (nextIndex < 0) {
                        s.raw(R.string.prof_status_no_more_changes)
                    } else {
                        val nextStart = normalizedSlotStart(nextIndex, data.timeSeries.getOrNull(nextIndex)?.start)
                        s.raw(
                            R.string.prof_status_next,
                            nextStart,
                            statusNextLabel(s, statuses[nextIndex]),
                        )
                    }
                }
                Column(
                    modifier = modifier,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(code = code, short = true, iconSize = 14.dp)
                        Text(
                            text = s.raw(R.string.prof_status_now_slot, slotRange),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = nextText,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusNotePill(
    icon: Int,
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MsIcon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun notificationRulesSummary(
    rules: NotificationRules,
    masterEnabled: Boolean,
    s: AppStrings,
): String {
    if (!masterEnabled) return s.raw(R.string.prof_notif_global_off)
    if (!rules.enabled) return s.raw(R.string.prof_notif_profile_off)
    val safe = rules.sanitized()
    val parts = buildList {
        if (safe.warnMinutes > 0) {
            add(s.raw(R.string.prof_summary_warn, safe.warnMinutes))
        } else {
            add(s.raw(R.string.prof_summary_no_warn))
        }
        if (safe.notifyOutageStart) add(s.raw(R.string.prof_summary_outage_start))
        if (safe.notifyRestore) add(s.raw(R.string.prof_summary_restore))
        if (safe.notifyScheduleChange) add(s.raw(R.string.prof_summary_schedule))
        if (safe.notifyUncertainty) add(s.raw(R.string.prof_summary_uncertainty))
        if (safe.quietHoursEnabled && safe.quietStartMinute != safe.quietEndMinute) {
            add(s.raw(R.string.prof_summary_quiet, quietHoursRange(safe)))
        }
    }
    return parts.joinToString(" · ")
}

@Composable
private fun ProfileEditorSheet(
    initial: AddressProfile,
    isNew: Boolean,
    isCurrentlyActive: Boolean,
    subQueues: List<QueueInfo>,
    onSave: (AddressProfile, Boolean) -> Unit,
    onFindByAddress: () -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalAppStrings.current
    // The sheet is composed only while open and `initial` is a snapshot taken at
    // open time, so plain remember initializes the draft once and never resets
    // it while background preference emissions recompose the parent screen.
    var name by remember { mutableStateOf(initial.name) }
    var addressLabel by remember { mutableStateOf(initial.addressLabel) }
    var selectedQueueId by remember { mutableLongStateOf(initial.queueId) }
    var selectedQueueName by remember { mutableStateOf(initial.queueName) }
    var colorIndex by remember {
        mutableIntStateOf(initial.colorIndex.coerceIn(0, ProfilePalette.SIZE - 1))
    }
    var rules by remember { mutableStateOf(initial.notifications.sanitized()) }
    val canChooseActive = isNew || !isCurrentlyActive
    var makeActive by remember { mutableStateOf(isNew) }
    var showQueueError by remember { mutableStateOf(false) }

    val selectedQueue = remember(subQueues, selectedQueueId, selectedQueueName) {
        (if (selectedQueueId > 0L) subQueues.firstOrNull { it.id == selectedQueueId } else null)
            ?: subQueues.firstOrNull { it.name == selectedQueueName }
    }

    val saveProfile: () -> Unit = {
        val queue = selectedQueue
        if (queue == null) {
            showQueueError = true
        } else {
            val updated = initial.copy(
                name = name.trim().take(AddressProfile.MAX_NAME_LENGTH),
                addressLabel = addressLabel.trim().take(AddressProfile.MAX_ADDRESS_LENGTH),
                queueName = queue.name,
                queueId = queue.id,
                colorIndex = colorIndex.coerceIn(0, ProfilePalette.SIZE - 1),
                notifications = rules.sanitized(),
                createdAt = if (initial.createdAt > 0L) initial.createdAt else System.currentTimeMillis(),
            ).sanitized()
            onSave(updated, if (canChooseActive) makeActive else true)
            onClose()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text(
                text = s.raw(if (isNew) R.string.prof_editor_title_new else R.string.prof_editor_title_edit),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(AddressProfile.MAX_NAME_LENGTH) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.raw(R.string.prof_editor_name_label)) },
                placeholder = { Text(s.raw(R.string.prof_editor_name_placeholder)) },
                supportingText = {
                    Text(s.raw(R.string.prof_editor_name_helper, s.raw(R.string.prof_default_name)))
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = addressLabel,
                onValueChange = { addressLabel = it.take(AddressProfile.MAX_ADDRESS_LENGTH) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(s.raw(R.string.prof_editor_address_label)) },
                placeholder = { Text(s.raw(R.string.prof_editor_address_placeholder)) },
                maxLines = 2,
                shape = RoundedCornerShape(16.dp),
            )

            Spacer(Modifier.height(14.dp))
            Text(
                text = s.raw(R.string.prof_editor_section_queue),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            if (subQueues.isEmpty()) {
                Text(
                    text = s.raw(R.string.prof_editor_no_queues),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    subQueues.forEach { queue ->
                        val selected = queue.id == selectedQueue?.id
                        FilterChip(
                            selected = selected,
                            onClick = {
                                selectedQueueId = queue.id
                                selectedQueueName = queue.name
                                showQueueError = false
                            },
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
            if (showQueueError) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = s.raw(R.string.prof_editor_queue_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            Spacer(Modifier.height(14.dp))
            Text(
                text = s.raw(R.string.prof_editor_section_color),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            FlowRow(
                modifier = Modifier.selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (index in 0 until ProfilePalette.SIZE) {
                    val selected = index == colorIndex
                    val colorLabel = s.raw(
                        R.string.prof_editor_color_a11y,
                        s.raw(profileColorNameRes(index)),
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .selectable(
                                selected = selected,
                                onClick = { colorIndex = index },
                                role = Role.RadioButton,
                            )
                            .semantics { contentDescription = colorLabel }
                            .border(
                                width = 2.dp,
                                color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                shape = CircleShape,
                            )
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(profileColor(index)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.24f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                MsIcon(
                                    R.drawable.ic_ms_check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                }
            }

            if (canChooseActive) {
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = makeActive,
                            onValueChange = { makeActive = it },
                            role = Role.Switch,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.raw(R.string.prof_editor_make_active),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = s.raw(R.string.prof_editor_make_active_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = makeActive,
                        onCheckedChange = null,
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            Spacer(Modifier.height(12.dp))

            ProfileNotificationRulesEditor(
                rules = rules,
                onChange = { rules = it },
                showEnabledToggle = true,
            )

            Spacer(Modifier.height(18.dp))
            Button(
                onClick = saveProfile,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    R.drawable.ic_ms_check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(R.string.prof_action_save),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onClose()
                        onFindByAddress()
                    },
                ) {
                    MsIcon(
                        R.drawable.ic_ms_location_on,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(s.raw(R.string.prof_editor_find_by_address))
                }
                TextButton(onClick = onClose) {
                    Text(s.raw(R.string.prof_action_cancel))
                }
            }
        }
    }
}

@Composable
private fun ProfileRulesSheet(
    profile: AddressProfile,
    masterNotificationsEnabled: Boolean,
    onSave: (NotificationRules) -> Unit,
    onClose: () -> Unit,
) {
    val s = LocalAppStrings.current
    var localRules by remember(profile.id) { mutableStateOf(profile.notifications.sanitized()) }
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
        ) {
            Text(
                text = s.raw(R.string.prof_rules_sheet_title, profileDisplayName(profile, s)),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            if (!masterNotificationsEnabled) {
                Spacer(Modifier.height(8.dp))
                NoticeBanner(
                    text = s.raw(R.string.prof_rules_master_off),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    icon = R.drawable.ic_ms_warning,
                )
            }
            Spacer(Modifier.height(14.dp))
            ProfileNotificationRulesEditor(
                rules = localRules,
                onChange = { localRules = it },
                showEnabledToggle = true,
            )
            Spacer(Modifier.height(18.dp))
            Button(
                onClick = {
                    onSave(localRules.sanitized())
                    onClose()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    R.drawable.ic_ms_check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = s.raw(R.string.prof_action_save),
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(s.raw(R.string.prof_action_cancel))
            }
        }
    }
}
