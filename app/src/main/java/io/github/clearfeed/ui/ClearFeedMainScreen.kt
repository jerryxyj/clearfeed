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
import io.github.clearfeed.model.BlockedAuthor
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.service.SocialFilterAccessibilityService
import io.github.clearfeed.ui.i18n.stringsFor
import io.github.clearfeed.ui.screens.BrowserScreen
import io.github.clearfeed.ui.screens.DashboardScreen
import io.github.clearfeed.ui.screens.HistoryScreen
import io.github.clearfeed.ui.screens.SettingsScreen
import io.github.clearfeed.ui.screens.SimulatorScreen
import io.github.clearfeed.ui.screens.rememberClearFeedBrowserState
import io.github.clearfeed.web.WebUrlPolicy

private enum class ClearFeedTab(val icon: ImageVector) {
    DASHBOARD(Icons.Default.Home),
    BROWSER(Icons.Default.Search),
    SETTINGS(Icons.Default.Settings),
    SIMULATOR(Icons.Default.PlayArrow),
    HISTORY(Icons.AutoMirrored.Filled.List)
}

@Composable
fun ClearFeedMainScreen(
    settingsRepository: SettingsRepository,
    verdictDb: VerdictCacheDatabase
) {
    val context = LocalContext.current
    var selectedTab by rememberSaveable { mutableStateOf(ClearFeedTab.DASHBOARD) }
    val settings by settingsRepository.settings.collectAsState()
    val strings = stringsFor(settings.appLanguage)
    val stats by verdictDb.statsFlow.collectAsState()
    val usageStats by verdictDb.usageStatsFlow.collectAsState()
    val historyVersion by verdictDb.historyVersion.collectAsState()
    val blockedAuthorsVersion by verdictDb.blockedAuthorsVersion.collectAsState()
    val isServiceRunning by SocialFilterAccessibilityService.isServiceRunning.collectAsState()
    val filterPipeline = remember(verdictDb) { FilterPipeline(verdictDb) }
    val browserState = rememberClearFeedBrowserState(
        context = context,
        settingsRepository = settingsRepository,
        verdictDb = verdictDb,
        filterPipeline = filterPipeline,
        initialUrl = null
    )

    var flaggedItems by remember { mutableStateOf<List<FilterVerdict>>(emptyList()) }
    LaunchedEffect(historyVersion) {
        flaggedItems = verdictDb.getRecentFlagged(limit = 100)
    }

    var blockedAuthors by remember { mutableStateOf<List<BlockedAuthor>>(emptyList()) }
    LaunchedEffect(blockedAuthorsVersion) {
        blockedAuthors = verdictDb.getBlockedAuthors(limit = 100)
    }

    fun tabLabel(tab: ClearFeedTab): String = when (tab) {
        ClearFeedTab.DASHBOARD -> strings.tabHome
        ClearFeedTab.BROWSER -> strings.tabBrowser
        ClearFeedTab.SETTINGS -> strings.tabSettings
        ClearFeedTab.SIMULATOR -> strings.tabSimulator
        ClearFeedTab.HISTORY -> strings.tabHistory
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                ClearFeedTab.entries.forEach { tab ->
                    val label = tabLabel(tab)
                    NavigationBarItem(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        icon = { Icon(tab.icon, contentDescription = label) },
                        label = { Text(label) }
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
                    strings = strings,
                    isServiceRunning = isServiceRunning,
                    settings = settings,
                    stats = stats,
                    usageStats = usageStats,
                    blockedAuthorsCount = blockedAuthors.count { it.isBlocked },
                    onUpdateSettings = settingsRepository::update,
                    onResetUsageStats = { verdictDb.resetUsageStats() },
                    onNavigateToSettings = { selectedTab = ClearFeedTab.SETTINGS },
                    onNavigateToSimulator = { selectedTab = ClearFeedTab.SIMULATOR },
                    onOpenBrowser = { url ->
                        val targetPlatform = WebUrlPolicy.detectPlatform(url)
                        val currentPlatform = browserState.currentUrl
                            .takeIf { it.isNotBlank() }
                            ?.let { WebUrlPolicy.detectPlatform(it) }
                        if (currentPlatform != targetPlatform) {
                            browserState.loadSite(url)
                        }
                        selectedTab = ClearFeedTab.BROWSER
                    }
                )

                ClearFeedTab.BROWSER -> BrowserScreen(
                    strings = strings,
                    browserState = browserState,
                    settings = settings,
                    onUpdateSettings = settingsRepository::update
                )

                ClearFeedTab.SETTINGS -> SettingsScreen(
                    strings = strings,
                    settings = settings,
                    blockedAuthors = blockedAuthors,
                    onUpdateSettings = settingsRepository::update,
                    onImportBlockedAuthors = { list -> verdictDb.importBlockedAuthors(list) }
                )

                ClearFeedTab.SIMULATOR -> SimulatorScreen(
                    strings = strings,
                    settings = settings,
                    filterPipeline = filterPipeline,
                    onUpdateSettings = settingsRepository::update
                )

                ClearFeedTab.HISTORY -> HistoryScreen(
                    strings = strings,
                    flaggedItems = flaggedItems,
                    blockedAuthors = blockedAuthors,
                    onWhitelist = { hash -> verdictDb.markWhitelisted(hash) },
                    onUnblockAuthor = { author -> verdictDb.unblockAuthor(author.platform, author.author) },
                    onClearAll = { verdictDb.clearAll() }
                )
            }
        }
    }
}
