@file:OptIn(ExperimentalMaterial3Api::class)

package ua.mk.energy.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import ua.mk.energy.app.R
import ua.mk.energy.app.i18n.AppStrings
import ua.mk.energy.app.ui.components.ErrorBanner
import ua.mk.energy.app.ui.components.MsIcon
import ua.mk.energy.app.ui.i18n.LocalAppStrings
import ua.mk.energy.app.ui.screens.AddressScreen
import ua.mk.energy.app.ui.screens.CompareScreen
import ua.mk.energy.app.ui.screens.MoreScreen
import ua.mk.energy.app.ui.screens.ScheduleScreen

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
    TabSpec(AppTab.ADDRESS, s.tabAddress, R.drawable.ic_ms_location_on, R.drawable.ic_ms_location_on_fill, s.tabAddress),
    TabSpec(AppTab.MORE, s.tabMore, R.drawable.ic_ms_more_horiz, R.drawable.ic_ms_more_horiz_fill, s.tabMore),
)

@Composable
fun EnergyApp(viewModel: EnergyViewModel) {
    val s = LocalAppStrings.current
    val dataState by viewModel.dataState.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val prefs by viewModel.prefs.collectAsStateWithLifecycle()
    val prefsLoaded by viewModel.prefsLoaded.collectAsStateWithLifecycle()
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
    BackHandler(enabled = selectedTab != AppTab.SCHEDULE) {
        viewModel.selectTab(AppTab.SCHEDULE)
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
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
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
                    tabSpecs(s).forEach { spec ->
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
                            label = { Text(spec.label, maxLines = 1) },
                            alwaysShowLabel = true,
                        )
                    }
                }
                Box(modifier = Modifier.weight(1f)) {
                    AppScaffold(
                        viewModel = viewModel,
                        selectedTab = selectedTab,
                        dataState = dataState,
                        snackbarHostState = snackbarHostState,
                        showBottomBar = false,
                    )
                }
            }
        } else {
            AppScaffold(
                viewModel = viewModel,
                selectedTab = selectedTab,
                dataState = dataState,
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
    dataState: DataState,
    snackbarHostState: SnackbarHostState,
    showBottomBar: Boolean,
) {
    val s = LocalAppStrings.current
    val tabs = remember(s) { tabSpecs(s) }
    val title = tabs.firstOrNull { it.tab == selectedTab }?.title ?: "Energy MK"
    val showRefresh = selectedTab == AppTab.SCHEDULE || selectedTab == AppTab.COMPARE
    // Preserves scroll position and rememberSaveable state of each tab when
    // Crossfade removes it from composition.
    val tabStateHolder = rememberSaveableStateHolder()

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MsIcon(
                            R.drawable.ic_ms_bolt_fill,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                },
                actions = {
                    if (showRefresh) {
                        IconButton(
                            onClick = { viewModel.refresh(true) },
                            enabled = !dataState.refreshing,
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
                            label = { Text(spec.label, maxLines = 1) },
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
            .then(if (showBottomBar) Modifier else Modifier.navigationBarsPadding())
        Column(modifier = contentModifier) {
            val error = dataState.error
            if (error != null) {
                ErrorBanner(
                    title = s.errorRefreshTitle,
                    message = if (dataState.data != null) s.errorShowingSaved(error) else error,
                    isRetrying = dataState.refreshing,
                    onRetry = { viewModel.refresh(true) },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                )
            }
            Crossfade(
                targetState = selectedTab,
                animationSpec = tween(durationMillis = 220),
                label = "tab-content",
                modifier = Modifier.weight(1f),
            ) { tab ->
                tabStateHolder.SaveableStateProvider(tab.name) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        when (tab) {
                            AppTab.SCHEDULE -> ScheduleScreen(viewModel)
                            AppTab.COMPARE -> CompareScreen(viewModel)
                            AppTab.ADDRESS -> AddressScreen(viewModel)
                            AppTab.MORE -> MoreScreen(viewModel)
                        }
                    }
                }
            }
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
                .systemBarsPadding()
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
            Text("Energy MK", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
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
                .systemBarsPadding()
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
            FilledTonalButton(onClick = onRetry, enabled = !isRetrying) {
                if (isRetrying) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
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
