@file:OptIn(ExperimentalMaterial3Api::class)

package ua.mk.energy.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import ua.mk.energy.app.R
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.queueById
import ua.mk.energy.app.core.subQueues
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.components.ErrorBanner
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.screens.AddressScreen
import ua.mk.energy.app.ui.screens.AnalyticsScreen
import ua.mk.energy.app.ui.screens.BackgroundSettingsScreen
import ua.mk.energy.app.ui.screens.CompareScreen
import ua.mk.energy.app.ui.screens.DiagnosticsScreen
import ua.mk.energy.app.ui.screens.ExportScreen
import ua.mk.energy.app.ui.screens.HistoryScreen
import ua.mk.energy.app.ui.screens.MoreScreen
import ua.mk.energy.app.ui.screens.NotificationHistoryScreen
import ua.mk.energy.app.ui.screens.NotificationSettingsScreen
import ua.mk.energy.app.ui.screens.ProfilesScreen
import ua.mk.energy.app.ui.screens.ScheduleScreen
import ua.mk.energy.app.ui.util.KyivTime
import ua.mk.energy.app.ui.util.rememberKyivNow

private data class TabSpec(
    val tab: AppTab,
    val label: String,
    val icon: Int,
    val iconSelected: Int,
    val title: String,
)

private fun tabSpecs(s: AppStrings): List<TabSpec> = listOf(
    TabSpec(AppTab.SCHEDULE, s.tabSchedule, R.drawable.ic_ms_bolt, R.drawable.ic_ms_bolt_fill, s.tabSchedule),
    TabSpec(AppTab.COMPARE, s.tabCompare, R.drawable.ic_ms_compare_arrows, R.drawable.ic_ms_compare_arrows_fill, s.tabCompare),
    TabSpec(
        AppTab.ANALYTICS,
        s.raw(R.string.tab_analytics),
        R.drawable.ic_ms_analytics,
        R.drawable.ic_ms_analytics_fill,
        s.raw(R.string.tab_analytics),
    ),
    TabSpec(
        AppTab.HISTORY,
        s.raw(R.string.tab_history),
        R.drawable.ic_ms_history,
        R.drawable.ic_ms_history,
        s.raw(R.string.tab_history),
    ),
    TabSpec(AppTab.MORE, s.tabMore, R.drawable.ic_ms_more_horiz, R.drawable.ic_ms_more_horiz_fill, s.tabMore),
)

private fun subScreenTitle(screen: AppSubScreen, s: AppStrings): String = when (screen) {
    AppSubScreen.PROFILES -> s.raw(R.string.sub_profiles)
    AppSubScreen.ADDRESS_SEARCH -> s.raw(R.string.sub_address_search)
    AppSubScreen.NOTIFICATION_SETTINGS -> s.raw(R.string.sub_notification_settings)
    AppSubScreen.NOTIFICATION_HISTORY -> s.raw(R.string.sub_notification_history)
    AppSubScreen.EXPORT_BACKUP -> s.raw(R.string.sub_export_backup)
    AppSubScreen.DIAGNOSTICS -> s.raw(R.string.sub_diagnostics)
    AppSubScreen.BACKGROUND_MODE -> s.raw(R.string.sub_background_mode)
}

@Composable
fun EnergyApp(viewModel: EnergyViewModel) {
    val s = LocalAppStrings.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val subScreens by viewModel.subScreens.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val prefsLoaded by viewModel.prefsLoaded.collectAsStateWithLifecycle()
    val selectedQueueId by viewModel.selectedQueueId.collectAsStateWithLifecycle()
    val selectedQueueName by viewModel.selectedQueueName.collectAsStateWithLifecycle()
    val coarseNow by rememberKyivNow(30_000L)
    val snackbarHostState = remember { SnackbarHostState() }

    // Ask for the notification permission once, on first launch (Android 13+),
    // so background notifications work out of the box. Denial is handled
    // gracefully: the Notifications card in "More" can request it again.
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Effective state is derived from the system permission in the UI. */ }
    LaunchedEffect(prefsLoaded, prefs.notificationPromptShown, prefs.notificationsEnabled) {
        if (!prefsLoaded || prefs.notificationPromptShown || !prefs.notificationsEnabled) return@LaunchedEffect
        viewModel.markNotificationPromptShown()
        if (Build.VERSION.SDK_INT >= 33) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Restarting the collector on a language switch cancels an in-flight
    // snackbar so it cannot linger in the previous language.
    LaunchedEffect(viewModel, s) {
        viewModel.messages.collect { message ->
            val result = snackbarHostState.showSnackbar(
                message = message.text,
                actionLabel = message.actionLabel,
                withDismissAction = message.actionLabel != null,
                duration = if (message.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                message.action?.invoke()
            }
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        // Clock and periodic refresh only run while the UI is actually resumed;
        // no foreground polling when the app is in the background (the
        // WorkManager worker handles background refreshes).
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(60_000L)
                viewModel.onClockTick()
                viewModel.autoRefreshTick()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onAppResumed()
    }
    BackHandler(enabled = selectedTab != AppTab.SCHEDULE || subScreens.isNotEmpty()) {
        viewModel.handleBack()
    }

    val data = dataState.data
    if (data == null || data.queues.isEmpty()) {
        if (data == null && (dataState.initialLoading || (dataState.error == null && dataState.refreshing))) {
            InitialLoadingScreen()
        } else {
            InitialErrorScreen(
                message = dataState.error
                    ?: if (data != null) s.initialErrorEmptyQueues else s.initialErrorGeneric,
                isRetrying = dataState.refreshing,
                onRetry = { viewModel.refresh(true) },
            )
        }
        return
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        if (useRail) {
            val railTabs = remember(s) { tabSpecs(s) }
            val startInsets = WindowInsets.systemBars
                .union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Start)
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    windowInsets = NavigationRailDefaults.windowInsets.union(
                        WindowInsets.displayCutout.only(WindowInsetsSides.Start),
                    ),
                    header = {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.padding(vertical = 8.dp).size(48.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                MsIcon(
                                    R.drawable.ic_ms_bolt_fill,
                                    contentDescription = "Energy MK",
                                    modifier = Modifier.size(26.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                    },
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        railTabs.forEach { spec ->
                            val selected = spec.tab == selectedTab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(spec.tab) },
                                icon = {
                                    MsIcon(
                                        if (selected) spec.iconSelected else spec.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        spec.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                alwaysShowLabel = true,
                            )
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .consumeWindowInsets(startInsets),
                ) {
                    AppScaffold(
                        viewModel = viewModel,
                        selectedTab = selectedTab,
                        subScreens = subScreens,
                        dataState = dataState,
                        selectedQueueId = selectedQueueId,
                        selectedQueueName = selectedQueueName,
                        nowMs = coarseNow.epochMs,
                        snackbarHostState = snackbarHostState,
                        showBottomBar = false,
                    )
                }
            }
        } else {
            AppScaffold(
                viewModel = viewModel,
                selectedTab = selectedTab,
                subScreens = subScreens,
                dataState = dataState,
                selectedQueueId = selectedQueueId,
                selectedQueueName = selectedQueueName,
                nowMs = coarseNow.epochMs,
                snackbarHostState = snackbarHostState,
                showBottomBar = true,
            )
        }
    }
}

@Composable
private fun AppScaffold(
    viewModel: EnergyViewModel,
    selectedTab: AppTab,
    subScreens: List<AppSubScreen>,
    dataState: DataState,
    selectedQueueId: Long,
    selectedQueueName: String,
    nowMs: Long,
    snackbarHostState: SnackbarHostState,
    showBottomBar: Boolean,
) {
    val s = LocalAppStrings.current
    val tabs = remember(s) { tabSpecs(s) }
    val currentSub = subScreens.lastOrNull()
    val title = if (currentSub != null) {
        subScreenTitle(currentSub, s)
    } else {
        tabs.firstOrNull { it.tab == selectedTab }?.title ?: "Energy MK"
    }
    val showRefresh = currentSub == null &&
        (selectedTab == AppTab.SCHEDULE || selectedTab == AppTab.COMPARE || selectedTab == AppTab.HISTORY)
    // Preserves scroll position and rememberSaveable state of each tab when
    // Crossfade removes it from composition.
    val tabStateHolder = rememberSaveableStateHolder()
    var previousSubScreens by remember { mutableStateOf(subScreens) }
    LaunchedEffect(subScreens) {
        val currentSet = subScreens.toSet()
        previousSubScreens.forEach { removed ->
            if (removed !in currentSet) {
                tabStateHolder.removeState("sub-${removed.name}")
            }
        }
        previousSubScreens = subScreens
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .then(
                        if (showBottomBar) {
                            Modifier
                        } else {
                            Modifier.windowInsetsPadding(
                                WindowInsets.navigationBars.union(
                                    WindowInsets.displayCutout.only(WindowInsetsSides.End),
                                ),
                            )
                        },
                    )
                    .imePadding(),
            )
        },
        topBar = {
            TopAppBar(
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    if (currentSub != null) {
                        IconButton(onClick = { viewModel.closeSubScreen() }) {
                            MsIcon(
                                R.drawable.ic_ms_arrow_back,
                                contentDescription = s.raw(R.string.action_back),
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                },
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (currentSub == null) {
                            MsIcon(
                                R.drawable.ic_ms_bolt_fill,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (showRefresh) {
                        IconButton(
                            onClick = { viewModel.refresh(true) },
                            enabled = !dataState.refreshing,
                            modifier = if (dataState.refreshing) {
                                Modifier.semantics { contentDescription = s.actionLoading }
                            } else {
                                Modifier
                            },
                        ) {
                            if (dataState.refreshing) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                MsIcon(
                                    R.drawable.ic_ms_refresh,
                                    contentDescription = s.actionRefreshData,
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    tabs.forEach { spec ->
                        val selected = spec.tab == selectedTab
                        NavigationBarItem(
                            selected = selected,
                            onClick = { viewModel.selectTab(spec.tab) },
                            icon = {
                                MsIcon(
                                    if (selected) spec.iconSelected else spec.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(24.dp),
                                )
                            },
                            label = {
                                Text(
                                    spec.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            alwaysShowLabel = true,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
            .consumeWindowInsets(innerPadding)
            .then(
                if (showBottomBar) {
                    Modifier
                } else {
                    Modifier.windowInsetsPadding(
                        WindowInsets.navigationBars.union(
                            WindowInsets.displayCutout.only(WindowInsetsSides.End),
                        ),
                    )
                },
            )
        val horizontalPad = if (showBottomBar) 16.dp else 24.dp
        Column(
            modifier = contentModifier,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .widthIn(max = 840.dp)
                    .fillMaxWidth(),
            ) {
                val data = dataState.data
                if (currentSub == null && data != null) {
                    FreshnessStrip(
                        data = data,
                        dataState = dataState,
                        selectedQueueId = selectedQueueId,
                        selectedQueueName = selectedQueueName,
                        nowMs = nowMs,
                        onClick = { viewModel.openSubScreen(AppSubScreen.DIAGNOSTICS) },
                        modifier = Modifier.padding(horizontal = horizontalPad, vertical = 4.dp),
                    )
                }
                val error = dataState.error
                if (error != null && currentSub != AppSubScreen.DIAGNOSTICS) {
                    ErrorBanner(
                        title = s.errorRefreshTitle,
                        message = if (dataState.data != null) s.errorShowingSaved(error) else error,
                        isRetrying = dataState.refreshing,
                        onRetry = { viewModel.refresh(true) },
                        modifier = Modifier.padding(start = horizontalPad, end = horizontalPad, top = 8.dp, bottom = 4.dp),
                    )
                }
                Box(modifier = Modifier.weight(1f)) {
                    if (currentSub != null) {
                        tabStateHolder.SaveableStateProvider("sub-${currentSub.name}") {
                            Box(modifier = Modifier.fillMaxSize()) {
                                when (currentSub) {
                                    AppSubScreen.PROFILES -> ProfilesScreen(viewModel)
                                    AppSubScreen.ADDRESS_SEARCH -> AddressScreen(viewModel)
                                    AppSubScreen.NOTIFICATION_SETTINGS -> NotificationSettingsScreen(viewModel)
                                    AppSubScreen.NOTIFICATION_HISTORY -> NotificationHistoryScreen(viewModel)
                                    AppSubScreen.EXPORT_BACKUP -> ExportScreen(viewModel)
                                    AppSubScreen.DIAGNOSTICS -> DiagnosticsScreen(viewModel)
                                    AppSubScreen.BACKGROUND_MODE -> BackgroundSettingsScreen(viewModel)
                                }
                            }
                        }
                    } else {
                        Crossfade(
                            targetState = selectedTab,
                            animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
                            label = "tab-content",
                            modifier = Modifier.fillMaxSize(),
                        ) { tab ->
                            tabStateHolder.SaveableStateProvider(tab.name) {
                                Box(modifier = Modifier.fillMaxSize()) {
                                    when (tab) {
                                        AppTab.SCHEDULE -> ScheduleScreen(viewModel)
                                        AppTab.COMPARE -> CompareScreen(viewModel)
                                        AppTab.ANALYTICS -> AnalyticsScreen(viewModel)
                                        AppTab.HISTORY -> HistoryScreen(viewModel)
                                        AppTab.MORE -> MoreScreen(viewModel)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FreshnessStrip(
    data: AppData,
    dataState: DataState,
    selectedQueueId: Long,
    selectedQueueName: String,
    nowMs: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val fetchedMs = KyivTime.parseIsoMillis(data.fetchedAt)
    val ageMs = if (fetchedMs != null) (nowMs - fetchedMs).coerceAtLeast(0L) else Long.MAX_VALUE
    val relative = when {
        fetchedMs == null -> s.noDataDash
        ageMs < 60_000L -> s.raw(R.string.fresh_relative_now)
        ageMs < 3_600_000L -> s.raw(R.string.fresh_relative_minutes, (ageMs / 60_000L).toInt().coerceAtLeast(1))
        ageMs < 86_400_000L -> s.raw(R.string.fresh_relative_hours, (ageMs / 3_600_000L).toInt().coerceAtLeast(1))
        else -> s.raw(R.string.fresh_relative_days, (ageMs / 86_400_000L).toInt().coerceAtLeast(1))
    }
    val updated = s.raw(R.string.fresh_updated_relative, relative)
    val channelKey = if (dataState.fromCache || dataState.transport == "cache") {
        "cache"
    } else {
        dataState.transport.ifBlank { data.transport }
    }
    val channel = when (channelKey) {
        "direct" -> s.raw(R.string.fresh_channel_direct)
        "relay" -> s.raw(R.string.fresh_channel_relay)
        "cache" -> s.raw(R.string.fresh_channel_cache)
        else -> s.raw(R.string.fresh_channel_none)
    }
    val queue = (if (selectedQueueId > 0L) data.queueById(selectedQueueId) else null)
        ?: data.subQueues().firstOrNull { it.name == selectedQueueName }
        ?: data.subQueues().firstOrNull { it.name == "6.2" }
        ?: data.subQueues().firstOrNull()
    val today = KyivTime.today(nowMs).toString()
    val published = queue != null && data.days.any { it.date == today && it.hasSchedule }
    val publication = s.raw(if (published) R.string.fresh_published else R.string.fresh_not_published)
    val offline = dataState.error != null
    val stale = !offline && ageMs > 30 * 60 * 1000L
    val line = buildString {
        append(updated)
        append(" · ")
        append(channel)
        append(" · ")
        append(publication)
        if (offline) {
            append(" · ")
            append(s.raw(R.string.fresh_offline))
        } else if (stale) {
            append(" · ")
            append(s.raw(R.string.fresh_stale))
        }
    }
    val active = offline || stale
    val container = if (offline) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (offline) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
        modifier = modifier
            .fillMaxWidth()
            .semantics { role = Role.Button },
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MsIcon(
                if (offline) R.drawable.ic_ms_cloud_off else R.drawable.ic_ms_cloud_done,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = when {
                    offline -> MaterialTheme.colorScheme.onErrorContainer
                    active -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                },
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            MsIcon(
                R.drawable.ic_ms_chevron_right,
                contentDescription = s.raw(R.string.fresh_a11y_open_diagnostics),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun InitialLoadingScreen() {
    val s = LocalAppStrings.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_bolt_fill,
                    contentDescription = null,
                    modifier = Modifier.size(52.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "Energy MK",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                s.loadingSubtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            CircularProgressIndicator(modifier = Modifier.size(36.dp), strokeWidth = 3.dp)
            Spacer(Modifier.height(14.dp))
            Text(
                s.loadingTitle,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                s.loadingHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun InitialErrorScreen(message: String, isRetrying: Boolean, onRetry: () -> Unit) {
    val s = LocalAppStrings.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.errorContainer),
                contentAlignment = Alignment.Center,
            ) {
                MsIcon(
                    R.drawable.ic_ms_cloud_off,
                    contentDescription = null,
                    modifier = Modifier.size(42.dp),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                s.initialErrorTitle,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 420.dp),
            )
            Spacer(Modifier.height(18.dp))
            Button(onClick = onRetry, enabled = !isRetrying) {
                if (isRetrying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                } else {
                    MsIcon(R.drawable.ic_ms_refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(if (isRetrying) s.actionLoading else s.actionRetry, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                s.initialErrorHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 420.dp),
            )
        }
    }
}
