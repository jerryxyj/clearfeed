package io.github.clearfeed.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import io.github.clearfeed.data.SettingsRepository
import io.github.clearfeed.data.VerdictCacheDatabase
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.service.SocialFilterAccessibilityService
import io.github.clearfeed.ui.screens.BrowserScreen
import io.github.clearfeed.ui.screens.DashboardScreen
import io.github.clearfeed.ui.screens.HistoryScreen
import io.github.clearfeed.ui.screens.SettingsScreen
import io.github.clearfeed.ui.screens.SimulatorScreen
import io.github.clearfeed.ui.screens.rememberClearFeedBrowserState
import io.github.clearfeed.web.WebUrlPolicy

private enum class ClearFeedTab(val label: String, val icon: ImageVector) {
    DASHBOARD("首页", Icons.Default.Home),
    BROWSER("浏览", Icons.Default.Search),
    SETTINGS("设置", Icons.Default.Settings),
    SIMULATOR("模拟", Icons.Default.PlayArrow),
    HISTORY("记录", Icons.AutoMirrored.Filled.List)
}

@Composable
fun ClearFeedMainScreen(
    settingsRepository: SettingsRepository,
    verdictDb: VerdictCacheDatabase
) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableStateOf(ClearFeedTab.DASHBOARD) }
    val settings by settingsRepository.settings.collectAsState()
    val stats by verdictDb.statsFlow.collectAsState()
    val historyVersion by verdictDb.historyVersion.collectAsState()
    val isServiceRunning by SocialFilterAccessibilityService.isServiceRunning.collectAsState()
    val filterPipeline = remember(verdictDb) { FilterPipeline(verdictDb) }
    val browserState = rememberClearFeedBrowserState(
        context = context,
        settingsRepository = settingsRepository,
        verdictDb = verdictDb,
        filterPipeline = filterPipeline,
        initialUrl = WebUrlPolicy.X_URL
    )

    var flaggedItems by remember { mutableStateOf<List<FilterVerdict>>(emptyList()) }
    LaunchedEffect(historyVersion) {
        flaggedItems = verdictDb.getRecentFlagged(limit = 100)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                ClearFeedTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            when (selectedTab) {
                ClearFeedTab.DASHBOARD -> DashboardScreen(
                    isServiceRunning = isServiceRunning,
                    settings = settings,
                    stats = stats,
                    onUpdateSettings = settingsRepository::update,
                    onNavigateToSettings = { selectedTab = ClearFeedTab.SETTINGS },
                    onNavigateToSimulator = { selectedTab = ClearFeedTab.SIMULATOR },
                    onOpenBrowser = { url ->
                        if (browserState.currentUrl != url) {
                            browserState.loadSite(url)
                        }
                        selectedTab = ClearFeedTab.BROWSER
                    }
                )

                ClearFeedTab.BROWSER -> BrowserScreen(
                    browserState = browserState,
                    settings = settings,
                    onUpdateSettings = settingsRepository::update
                )

                ClearFeedTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    onUpdateSettings = settingsRepository::update
                )

                ClearFeedTab.SIMULATOR -> SimulatorScreen(
                    settings = settings,
                    filterPipeline = filterPipeline,
                    onUpdateSettings = settingsRepository::update
                )

                ClearFeedTab.HISTORY -> HistoryScreen(
                    flaggedItems = flaggedItems,
                    onWhitelist = { hash -> verdictDb.markWhitelisted(hash) },
                    onClearAll = { verdictDb.clearAll() }
                )
            }
        }
    }
}
