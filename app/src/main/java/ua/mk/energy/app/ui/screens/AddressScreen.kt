@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package ua.mk.energy.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import ua.mk.energy.app.ui.components.rememberExpandedSheetState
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AddrItem
import ua.mk.energy.app.core.ProfilePalette
import ua.mk.energy.app.core.RecentAddress
import ua.mk.energy.app.core.ResolvedQueue
import ua.mk.energy.app.core.queueTypeLabel
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.AddressState
import ua.mk.energy.app.ui.EnergyViewModel
import ua.mk.energy.app.ui.components.EnergyCard
import ua.mk.energy.app.ui.components.ErrorBanner
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.components.NoticeBanner
import ua.mk.energy.app.ui.components.ProfileColorDot
import ua.mk.energy.app.ui.components.QueueBadge
import ua.mk.energy.app.ui.components.SectionHeader
import ua.mk.energy.app.ui.components.SelectableRow
import ua.mk.energy.app.ui.components.profileColorNameRes
import ua.mk.energy.app.ui.i18n.LocalAppStrings

private data class AddressStep(
    val key: String,
    val number: Int,
    val title: String,
    val selectedName: String?,
    val placeholder: String,
    val enabled: Boolean,
    val loading: Boolean,
    val selectedId: Long?,
)

@Composable
fun AddressScreen(viewModel: EnergyViewModel, modifier: Modifier = Modifier) {
    val addressState by viewModel.addressState.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val s = LocalAppStrings.current

    LaunchedEffect(Unit) { viewModel.ensureAddressLoaded() }

    var pickerStep by rememberSaveable { mutableStateOf<String?>(null) }
    var unavailableQueue by remember { mutableStateOf<ResolvedQueue?>(null) }
    var confirmClearRecents by rememberSaveable { mutableStateOf(false) }
    var saveCandidate by remember { mutableStateOf<ResolvedQueue?>(null) }

    val steps = remember(addressState, s) { buildSteps(s, addressState) }
    val hasAnySelection = addressState.selectedFilii != null
    val distinctResult = remember(addressState.result) {
        addressState.result?.distinctBy { it.queueId to it.queueName }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "intro") {
            EnergyCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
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
                            s.addrIntroTitle,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            s.addrIntroText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    s.addrIntroNote,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "stepper") {
            EnergyCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        s.addrSectionTitle,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                    )
                    if (hasAnySelection) {
                        TextButton(onClick = { viewModel.resetAddress() }) {
                            Text(s.actionReset)
                        }
                    }
                }
                steps.forEachIndexed { index, step ->
                    AddressStepRow(
                        step = step,
                        onClick = { pickerStep = step.key },
                    )
                    if (index != steps.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    }
                }
            }
        }

        val error = addressState.error
        if (error != null) {
            item(key = "error") {
                ErrorBanner(
                    title = errorTitle(s, addressState.failedStep),
                    message = error,
                    onRetry = { viewModel.retryAddress() },
                )
            }
        } else if (addressState.filiiLoaded && !addressState.filiiLoading && addressState.filii.isEmpty()) {
            item(key = "empty-directory") {
                NoticeBanner(
                    text = s.addrDirectoryEmpty,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    icon = R.drawable.ic_ms_cloud_off,
                    actionLabel = s.actionRetry,
                    onAction = { viewModel.retryAddress() },
                )
            }
        }

        if (addressState.resolving) {
            item(key = "resolving") {
                EnergyCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 3.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(s.addrResolvingTitle, style = MaterialTheme.typography.titleMedium)
                            Text(
                                s.addrResolvingText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        val result = addressState.result
        if (result != null && !addressState.resolving) {
            val label = addressState.addressLabel
            item(key = "result-header") {
                SectionHeader(
                    title = if (result.isEmpty()) s.addrResult else s.addrYourQueue,
                    subtitle = label.ifBlank { null },
                )
            }
            if (result.isEmpty()) {
                item(key = "result-empty") {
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
                                    R.drawable.ic_ms_info,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    s.addrNotFoundTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.semantics { heading() },
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    s.addrNotFoundText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else {
                items(distinctResult.orEmpty(), key = { "resolved-${it.queueId}-${it.queueName}" }) { queue ->
                    ResolvedQueueCard(
                        queue = queue,
                        onOpenSchedule = {
                            // Queue id disambiguates city/district queues with the same name.
                            viewModel.openQueueFromAddress(queue.queueId, queue.queueName)
                        },
                        onUnavailable = { unavailableQueue = queue },
                        onSaveProfile = { saveCandidate = queue },
                    )
                }
            }
        }

        val warning = addressState.warning?.let(s::localizeAddressWarning)
        if (!warning.isNullOrBlank()) {
            item(key = "address-warning") {
                NoticeBanner(
                    text = warning,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    icon = R.drawable.ic_ms_cloud_off,
                )
            }
        }

        if (prefs.recentAddresses.isNotEmpty()) {
            item(key = "recent-header") {
                SectionHeader(
                    title = s.addrRecentTitle,
                    subtitle = s.addrRecentSubtitle,
                    trailing = {
                        TextButton(onClick = { confirmClearRecents = true }) {
                            Text(s.actionClear)
                        }
                    },
                )
            }
            item(key = "recent-list") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    prefs.recentAddresses.forEach { recent ->
                        RecentAddressRow(
                            recent = recent,
                            onClick = { viewModel.openQueueFromAddress(recent.queueId, recent.queueName) },
                        )
                    }
                }
            }
        }
    }

    val blocked = unavailableQueue
    if (blocked != null) {
        AlertDialog(
            onDismissRequest = { unavailableQueue = null },
            title = { Text(s.addrUnavailableTitle) },
            text = {
                Text(
                    s.addrUnavailableText(blocked.queueName, queueTypeLabel(s, blocked.queueType)),
                )
            },
            confirmButton = {
                TextButton(onClick = { unavailableQueue = null }) { Text(s.actionOk) }
            },
        )
    }

    if (confirmClearRecents) {
        AlertDialog(
            onDismissRequest = { confirmClearRecents = false },
            title = { Text(s.addrClearTitle) },
            text = { Text(s.addrClearText) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClearRecents = false
                    viewModel.clearRecentAddresses()
                }) {
                    Text(s.actionClear, color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearRecents = false }) { Text(s.actionCancel) }
            },
        )
    }

    val candidate = saveCandidate
    if (candidate != null) {
        SaveProfileFromAddressDialog(
            queue = candidate,
            addressLabel = addressState.addressLabel,
            initialColorIndex = prefs.profiles.size % ProfilePalette.SIZE,
            onConfirm = { name, colorIndex ->
                viewModel.createProfileFromAddress(
                    addressLabel = addressState.addressLabel,
                    queueId = candidate.queueId,
                    queueName = candidate.queueName,
                    name = name,
                    colorIndex = colorIndex,
                )
                saveCandidate = null
            },
            onDismiss = { saveCandidate = null },
        )
    }

    val stepKey = pickerStep
    if (stepKey != null) {
        val step = steps.firstOrNull { it.key == stepKey }
        val itemsForStep: List<AddrItem> = when (stepKey) {
            "filii" -> addressState.filii
            "ns" -> addressState.ns
            "street" -> addressState.streets
            "dom" -> addressState.doms
            else -> emptyList()
        }
        AddressPickerSheet(
            title = step?.title ?: s.addrPickerDefault,
            items = itemsForStep,
            selectedId = step?.selectedId,
            onSelect = { item ->
                when (stepKey) {
                    "filii" -> viewModel.selectFilii(item)
                    "ns" -> viewModel.selectNs(item)
                    "street" -> viewModel.selectStreet(item)
                    "dom" -> viewModel.selectDom(item)
                }
                pickerStep = null
            },
            onDismiss = { pickerStep = null },
        )
    }
}

private fun buildSteps(s: AppStrings, state: AddressState): List<AddressStep> {
    val needParent = s.addrNeedParent
    return listOf(
        AddressStep(
            key = "filii",
            number = 1,
            title = s.addrStepFilii,
            selectedName = state.selectedFilii?.name,
            placeholder = if (state.filiiLoading) s.addrLoading else s.addrPlaceholderFilii,
            enabled = !state.filiiLoading && state.filii.isNotEmpty(),
            loading = state.filiiLoading,
            selectedId = state.selectedFilii?.id,
        ),
        AddressStep(
            key = "ns",
            number = 2,
            title = s.addrStepNs,
            selectedName = state.selectedNs?.name,
            placeholder = when {
                state.selectedFilii == null -> needParent
                state.nsLoading -> s.addrLoading
                state.failedStep == "ns" -> s.addrLoadErrorRetry
                state.ns.isEmpty() -> s.addrNoNs
                else -> s.addrPlaceholderNs
            },
            enabled = state.selectedFilii != null && !state.nsLoading && state.ns.isNotEmpty(),
            loading = state.nsLoading,
            selectedId = state.selectedNs?.id,
        ),
        AddressStep(
            key = "street",
            number = 3,
            title = s.addrStepStreet,
            selectedName = state.selectedStreet?.name,
            placeholder = when {
                state.selectedNs == null -> needParent
                state.streetsLoading -> s.addrLoading
                state.failedStep == "street" -> s.addrLoadErrorRetry
                state.streets.isEmpty() -> s.addrNoStreets
                else -> s.addrPlaceholderStreet
            },
            enabled = state.selectedNs != null && !state.streetsLoading && state.streets.isNotEmpty(),
            loading = state.streetsLoading,
            selectedId = state.selectedStreet?.id,
        ),
        AddressStep(
            key = "dom",
            number = 4,
            title = s.addrStepDom,
            selectedName = state.selectedDom?.name?.let { s.addrDomSelected(it) },
            placeholder = when {
                state.selectedStreet == null -> needParent
                state.domsLoading -> s.addrLoading
                state.failedStep == "dom" -> s.addrLoadErrorRetry
                state.doms.isEmpty() -> s.addrNoDoms
                else -> s.addrPlaceholderDom
            },
            enabled = state.selectedStreet != null && !state.domsLoading && state.doms.isNotEmpty(),
            loading = state.domsLoading,
            selectedId = state.selectedDom?.id,
        ),
    )
}

private fun errorTitle(s: AppStrings, step: String?): String = when (step) {
    "filii" -> s.errorTitleFilii
    "ns" -> s.errorTitleNs
    "street" -> s.errorTitleStreet
    "dom" -> s.errorTitleDom
    "resolve" -> s.errorTitleResolve
    else -> s.errorTitleDirectory
}

@Composable
private fun AddressStepRow(step: AddressStep, onClick: () -> Unit) {
    val selected = step.selectedName != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = step.enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(
                    when {
                        selected -> MaterialTheme.colorScheme.primary
                        step.enabled -> MaterialTheme.colorScheme.surfaceContainerHighest
                        else -> MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                MsIcon(
                    R.drawable.ic_ms_check,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            } else {
                Text(
                    text = step.number.toString(),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Bold,
                    color = if (step.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = step.title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = step.selectedName ?: step.placeholder,
                style = if (selected) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                color = when {
                    selected -> MaterialTheme.colorScheme.onSurface
                    step.enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                },
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        when {
            step.loading -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            step.enabled || selected -> MsIcon(
                R.drawable.ic_ms_chevron_right,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> MsIcon(
                R.drawable.ic_ms_chevron_right,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
            )
        }
    }
}

@Composable
private fun ResolvedQueueCard(
    queue: ResolvedQueue,
    onOpenSchedule: () -> Unit,
    onUnavailable: () -> Unit,
    onSaveProfile: () -> Unit,
) {
    val s = LocalAppStrings.current
    val largeFont = LocalDensity.current.fontScale >= 1.25f
    val queueBadge: @Composable () -> Unit = {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ) {
            Text(
                queue.queueName,
                style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            if (largeFont) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            MsIcon(
                                R.drawable.ic_ms_bolt_fill,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                s.addrQueueLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                queue.outageType?.takeIf { it.isNotBlank() } ?: queueTypeLabel(s, queue.queueType),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                    }
                    queueBadge()
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        MsIcon(
                            R.drawable.ic_ms_bolt_fill,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            s.addrQueueLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            queue.outageType?.takeIf { it.isNotBlank() } ?: queueTypeLabel(s, queue.queueType),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    queueBadge()
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = s.addrKyivTimeNote(queueTypeLabel(s, queue.queueType)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = if (queue.queueType == "sub") onOpenSchedule else onUnavailable,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth(),
            ) {
                MsIcon(
                    if (queue.queueType == "sub") R.drawable.ic_ms_schedule else R.drawable.ic_ms_info,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (queue.queueType == "sub") s.addrOpenSchedule(queue.queueName) else s.addrWhyNoSchedule,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
            }
            if (queue.queueType == "sub") {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onSaveProfile,
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MsIcon(
                        R.drawable.ic_ms_location_on,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = s.raw(R.string.core_addr_save_profile),
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun SaveProfileFromAddressDialog(
    queue: ResolvedQueue,
    addressLabel: String,
    initialColorIndex: Int,
    onConfirm: (name: String, colorIndex: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    val suggestedName = remember(addressLabel, queue.queueName) {
        addressLabel.split("•").lastOrNull()?.trim()?.takeIf { it.isNotBlank() }
            ?: queue.queueName
    }
    var name by remember(queue.queueId, queue.queueName) { mutableStateOf(suggestedName.take(AddressProfileNameMax)) }
    var colorIndex by remember { mutableIntStateOf(initialColorIndex.coerceIn(0, ProfilePalette.SIZE - 1)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                s.raw(R.string.core_addr_save_title),
                modifier = Modifier.semantics { heading() },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = s.raw(R.string.core_addr_save_text) + " · " + s.queueLabel(queue.queueName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(AddressProfileNameMax) },
                    label = { Text(s.raw(R.string.core_addr_save_name_label)) },
                    placeholder = { Text(s.raw(R.string.core_addr_save_name_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = s.raw(R.string.core_addr_save_color),
                    style = MaterialTheme.typography.labelLarge,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(ProfilePalette.SIZE) { index ->
                        val selected = index == colorIndex
                        val colorLabel = s.raw(profileColorNameRes(index))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(
                                if (selected) 2.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .selectable(
                                    selected = selected,
                                    onClick = { colorIndex = index },
                                    role = Role.RadioButton,
                                )
                                .semantics { contentDescription = colorLabel },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                ProfileColorDot(index, size = 24.dp)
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
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim(), colorIndex) }) {
                Text(s.raw(R.string.core_addr_save_confirm), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(s.actionCancel) }
        },
    )
}

private const val AddressProfileNameMax = 40

@Composable
private fun RecentAddressRow(recent: RecentAddress, onClick: () -> Unit) {
    val s = LocalAppStrings.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
    ) {
        SelectableRow(
            title = s.addrRecentQueue(recent.queueName),
            subtitle = recent.label,
            onClick = onClick,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
            leading = {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    MsIcon(
                        R.drawable.ic_ms_history,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            trailing = {
                MsIcon(
                    R.drawable.ic_ms_chevron_right,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        )
    }
}

@Composable
private fun AddressPickerSheet(
    title: String,
    items: List<AddrItem>,
    selectedId: Long?,
    onSelect: (AddrItem) -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    var query by rememberSaveable { mutableStateOf("") }
    val distinctItems = remember(items) { items.distinctBy { it.id } }
    val filtered = remember(distinctItems, query) {
        val q = query.trim()
        if (q.isEmpty()) distinctItems else distinctItems.filter { it.name.contains(q, ignoreCase = true) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberExpandedSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = s.addrFoundCount(filtered.size, distinctItems.size),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(s.addrSearchPlaceholder) },
                leadingIcon = {
                    MsIcon(R.drawable.ic_ms_search, contentDescription = null, modifier = Modifier.size(20.dp))
                },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            MsIcon(R.drawable.ic_ms_close, contentDescription = s.addrSearchClear, modifier = Modifier.size(20.dp))
                        }
                    }
                } else {
                    null
                },
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(Modifier.height(8.dp))
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            s.addrNothingFound,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        if (query.isNotEmpty()) {
                            TextButton(onClick = { query = "" }) {
                                Text(s.addrSearchClear)
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .selectableGroup(),
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val selected = item.id == selectedId
                        SelectableRow(
                            title = item.name,
                            modifier = Modifier.selectable(
                                selected = selected,
                                onClick = { onSelect(item) },
                                role = Role.RadioButton,
                            ),
                            leading = {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surfaceContainerHighest
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    MsIcon(
                                        if (selected) R.drawable.ic_ms_check else R.drawable.ic_ms_chevron_right,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                            trailing = if (selected) {
                                {
                                    Text(
                                        s.addrSelected,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            } else {
                                null
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
            }
        }
    }
}
