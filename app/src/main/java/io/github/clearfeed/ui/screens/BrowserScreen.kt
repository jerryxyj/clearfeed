package io.github.clearfeed.ui.screens

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.view.Window
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.clearfeed.data.SettingsRepository
import io.github.clearfeed.data.VerdictCacheDatabase
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.ui.i18n.ClearFeedStrings
import io.github.clearfeed.ui.i18n.stringsFor
import io.github.clearfeed.web.WebFeedInjector
import io.github.clearfeed.web.WebFilterBridge
import io.github.clearfeed.web.WebUrlPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Stable
class ClearFeedBrowserState(
    context: Context,
    private val settingsRepository: SettingsRepository,
    private val verdictDb: VerdictCacheDatabase,
    private val filterPipeline: FilterPipeline,
    scope: CoroutineScope,
    initialUrl: String? = null
) {
    var currentUrl by mutableStateOf(initialUrl.orEmpty())
        private set
    var pageProgress by mutableIntStateOf(0)
        private set
    var isLoadingPage by mutableStateOf(false)
        private set
    var isSwitchingSite by mutableStateOf(false)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var desktopMode by mutableStateOf(initialUrl?.let { WebUrlPolicy.recommendedDesktopMode(it) } ?: false)
        private set
    var wideDesktopViewport by mutableStateOf(false)
        private set
    var isEvaluating by mutableStateOf(false)
        private set
    var pageScannedCount by mutableIntStateOf(0)
        private set
    var pageFlaggedCount by mutableIntStateOf(0)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set
    var toastVerdict by mutableStateOf<FilterVerdict?>(null)
    var toastToken by mutableIntStateOf(0)
        private set

    private val defaultUa: String = WebSettings.getDefaultUserAgent(context)
    @Volatile
    private var currentUserAgent: String = WebUrlPolicy.sanitizeUserAgent(defaultUa, desktopMode)
    private var activePopupDialog: Dialog? = null
    private var activePopupWebView: WebView? = null

    init {
        val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
    }

    private val bridge = WebFilterBridge(
        webViewProvider = { webView },
        urlProvider = { currentUrl },
        filterPipeline = filterPipeline,
        settingsRepository = settingsRepository,
        verdictDb = verdictDb,
        scope = scope,
        onEvaluatingChange = { isEvaluating = it },
        onFlaggedItem = { verdict ->
            val currentMode = settingsRepository.getCurrent().anchoredOverlayMode
            if (currentMode != AnchoredOverlayMode.STEALTH || verdict.category == FilterCategory.SUSPECTED_MISINFO) {
                toastVerdict = verdict
                toastToken++
            }
        },
        onPageScannedDelta = { delta ->
            pageScannedCount += delta
        },
        onPageFlaggedDelta = { delta ->
            pageFlaggedCount += delta
        },
        onError = { msg ->
            lastError = msg
        },
        userAgentProvider = { currentUserAgent }
    )

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    val webView: WebView = WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        isFocusable = true
        isFocusableInTouchMode = true

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(this, true)

        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            applyViewportSettings(this, desktopMode)
        }

        addJavascriptInterface(bridge, "ClearFeedBridge")

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                pageProgress = newProgress
                isLoadingPage = newProgress in 1..99
                if (newProgress >= 50) {
                    isSwitchingSite = false
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                dismissPopup()

                val popup = WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    isFocusable = true
                    isFocusableInTouchMode = true
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        javaScriptCanOpenWindowsAutomatically = true
                        userAgentString = this@ClearFeedBrowserState.webView.settings.userAgentString
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        useWideViewPort = true
                        loadWithOverviewMode = desktopMode
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            popupView: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            return WebUrlPolicy.shouldBlockNavigation(request?.url?.toString())
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onCloseWindow(window: WebView?) {
                            dismissPopup()
                        }
                    }
                }

                val dialog = Dialog(context).apply {
                    requestWindowFeature(Window.FEATURE_NO_TITLE)
                    setContentView(popup)
                    setOnDismissListener {
                        if (activePopupWebView === popup) {
                            runCatching { popup.destroy() }
                            activePopupWebView = null
                            activePopupDialog = null
                        }
                    }
                    window?.setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (context.resources.displayMetrics.heightPixels * 0.85f).toInt()
                    )
                }

                activePopupDialog = dialog
                activePopupWebView = popup
                runCatching { dialog.show() }

                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                dismissPopup()
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val target = request?.url?.toString()
                return WebUrlPolicy.shouldBlockNavigation(target)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (!url.isNullOrBlank()) currentUrl = url
                canGoBack = view?.canGoBack() == true
                lastError = null
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                isSwitchingSite = false
                applyDesktopViewportOverride(view, url ?: currentUrl)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isSwitchingSite = false
                if (!url.isNullOrBlank()) currentUrl = url
                canGoBack = view?.canGoBack() == true
                runCatching { CookieManager.getInstance().flush() }
                applyDesktopViewportOverride(view, url ?: currentUrl)
                injectFilterScript(view)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    isSwitchingSite = false
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!url.isNullOrBlank()) currentUrl = url
                canGoBack = view?.canGoBack() == true
                applyDesktopViewportOverride(view, url ?: currentUrl)
                injectFilterScript(view)
            }
        }

        if (!initialUrl.isNullOrBlank()) {
            loadUrl(initialUrl)
        }
    }

    private fun applyViewportSettings(target: WebSettings, isDesktop: Boolean) {
        val ua = WebUrlPolicy.sanitizeUserAgent(defaultUa, isDesktop)
        currentUserAgent = ua
        target.userAgentString = ua
        target.useWideViewPort = true
        if (isDesktop) {
            target.loadWithOverviewMode = true
            target.setSupportZoom(true)
            target.builtInZoomControls = true
            target.displayZoomControls = false
        } else {
            target.loadWithOverviewMode = false
            target.setSupportZoom(false)
            target.builtInZoomControls = false
            target.displayZoomControls = false
        }
    }

    private fun applyViewportMode(isDesktop: Boolean) {
        desktopMode = isDesktop
        applyViewportSettings(webView.settings, isDesktop)
    }

    private fun applyDesktopViewportOverride(view: WebView? = webView, url: String? = currentUrl) {
        if (!desktopMode) return
        val isXhsAuth = WebUrlPolicy.detectPlatform(url) == SocialPlatform.XIAOHONGSHU &&
            WebUrlPolicy.isAuthPage(url)
        val envScript = WebFeedInjector.buildDesktopEnvAlignmentScript()
        view?.evaluateJavascript(envScript, null)
        val script = WebFeedInjector.buildViewportOverrideScript(
            forceWideDesktop = wideDesktopViewport || isXhsAuth
        )
        view?.evaluateJavascript(script, null)
    }

    private fun dismissPopup() {
        val dialog = activePopupDialog
        val popup = activePopupWebView
        activePopupDialog = null
        activePopupWebView = null
        runCatching { dialog?.dismiss() }
        runCatching { popup?.destroy() }
    }

    fun loadSite(url: String) {
        webView.stopLoading()
        pageScannedCount = 0
        pageFlaggedCount = 0
        lastError = null
        wideDesktopViewport = false
        bridge.resetPageCounters()
        isSwitchingSite = true
        isLoadingPage = true
        pageProgress = 10
        applyViewportMode(WebUrlPolicy.recommendedDesktopMode(url))
        currentUrl = url
        webView.loadUrl(url)
    }

    fun openXiaohongshuLogin() {
        webView.stopLoading()
        pageScannedCount = 0
        pageFlaggedCount = 0
        lastError = null
        bridge.resetPageCounters()
        isSwitchingSite = true
        isLoadingPage = true
        pageProgress = 10
        if (!desktopMode) {
            applyViewportMode(true)
        }
        val loginUrl = WebUrlPolicy.xiaohongshuLoginUrlFor(currentUrl)
        currentUrl = loginUrl
        webView.loadUrl(loginUrl)
    }

    fun toggleWideDesktopViewport() {
        if (!desktopMode) {
            applyViewportMode(true)
        }
        wideDesktopViewport = !wideDesktopViewport
        applyDesktopViewportOverride(webView, currentUrl)
    }

    fun reload() {
        pageScannedCount = 0
        pageFlaggedCount = 0
        lastError = null
        bridge.resetPageCounters()
        webView.reload()
    }

    fun goBack() {
        if (webView.canGoBack()) {
            webView.goBack()
        }
    }

    fun toggleDesktopMode() {
        wideDesktopViewport = false
        applyViewportMode(!desktopMode)
        reload()
    }

    fun openInOfficialApp(activityContext: Context): Boolean {
        val liveUrl = webView.url?.takeIf { it.isNotBlank() } ?: currentUrl
        val plan = WebUrlPolicy.buildExternalAppLaunchPlan(liveUrl) ?: return false

        val appLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse(plan.fallbackWebUrl)).setPackage(plan.targetPackage)
        val schemeIntent = Intent(Intent.ACTION_VIEW, Uri.parse(plan.primarySchemeUri))
        val browserFallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(plan.fallbackWebUrl))

        val candidates = if (plan.preferAppLink) {
            listOf(appLinkIntent, schemeIntent, browserFallbackIntent)
        } else {
            listOf(schemeIntent, appLinkIntent, browserFallbackIntent)
        }

        for (intent in candidates) {
            val launched = try {
                activityContext.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
            if (launched) return true
        }

        val toastText = stringsFor(settingsRepository.getCurrent().appLanguage).officialAppNotInstalledToast
        Toast.makeText(activityContext, toastText, Toast.LENGTH_SHORT).show()
        return false
    }

    fun syncOverlayMode(mode: AnchoredOverlayMode, isZh: Boolean) {
        val enabled = mode != AnchoredOverlayMode.OFF
        val script = WebFeedInjector.buildConfigUpdateScript(mode.name, enabled, isZh)
        webView.evaluateJavascript(script, null)
    }

    fun injectFilterScript(view: WebView? = webView) {
        if (WebUrlPolicy.isAuthPage(currentUrl)) return
        val currentSettings = settingsRepository.getCurrent()
        val mode = currentSettings.anchoredOverlayMode
        val enabled = mode != AnchoredOverlayMode.OFF
        val script = WebFeedInjector.buildBootstrapScript(
            displayMode = mode.name,
            enableFiltering = enabled,
            isZh = currentSettings.appLanguage.isChinese()
        )
        view?.evaluateJavascript(script, null)
    }

    fun destroy() {
        dismissPopup()
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("ClearFeedBridge")
            webView.destroy()
        }
    }
}

@Composable
fun rememberClearFeedBrowserState(
    context: Context,
    settingsRepository: SettingsRepository,
    verdictDb: VerdictCacheDatabase,
    filterPipeline: FilterPipeline,
    initialUrl: String? = null
): ClearFeedBrowserState {
    val scope = rememberCoroutineScope()
    val state = remember(context.applicationContext) {
        ClearFeedBrowserState(
            context = context,
            settingsRepository = settingsRepository,
            verdictDb = verdictDb,
            filterPipeline = filterPipeline,
            scope = scope,
            initialUrl = initialUrl
        )
    }
    DisposableEffect(state) {
        onDispose { state.destroy() }
    }
    return state
}

@Composable
fun BrowserScreen(
    strings: ClearFeedStrings,
    browserState: ClearFeedBrowserState,
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    val context = LocalContext.current
    val enabledPlatforms = settings.enabledBrowserPlatforms()
    val activePlatform = if (browserState.currentUrl.isBlank()) {
        enabledPlatforms.first()
    } else {
        WebUrlPolicy.detectPlatform(browserState.currentUrl)
    }
    val isDetailPost = browserState.currentUrl.isNotBlank() &&
        WebUrlPolicy.extractPostId(browserState.currentUrl) != null
    var showToast by remember { mutableStateOf(false) }
    var dismissedHintKey by remember { mutableStateOf<String?>(null) }
    var platformMenuExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (browserState.currentUrl.isBlank()) {
            browserState.loadSite(WebUrlPolicy.defaultUrlFor(enabledPlatforms.first()))
        }
    }

    val loginHintText = when {
        activePlatform == SocialPlatform.X && WebUrlPolicy.isAuthPage(browserState.currentUrl) ->
            strings.loginHintX
        activePlatform == SocialPlatform.XIAOHONGSHU ->
            strings.loginHintXhs
        activePlatform == SocialPlatform.ZHIHU ->
            strings.loginHintZhihu
        else -> null
    }
    val loginHintKey = if (loginHintText != null) "${activePlatform.name}_${loginHintText.hashCode()}" else null

    BackHandler(enabled = browserState.canGoBack) {
        browserState.goBack()
    }

    LaunchedEffect(settings.anchoredOverlayMode, strings.isZh) {
        browserState.syncOverlayMode(settings.anchoredOverlayMode, strings.isZh)
    }

    LaunchedEffect(browserState.toastToken) {
        if (browserState.toastToken > 0 && browserState.toastVerdict != null && settings.enableTopCapsule) {
            showToast = true
            delay(settings.topCapsuleDurationMs.coerceIn(1500L, 4500L))
            showToast = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Compact Top Toolbar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box {
                        Surface(
                            onClick = { platformMenuExpanded = true },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = activePlatform.localizedShortLabel(strings.isZh),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = strings.switchPlatformDesc,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = platformMenuExpanded,
                            onDismissRequest = { platformMenuExpanded = false }
                        ) {
                            enabledPlatforms.forEach { platform ->
                                val isSelected = platform == activePlatform
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = platform.localizedName(strings.isZh),
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                style = MaterialTheme.typography.bodyMedium
                                            )
                                            Text(
                                                text = WebUrlPolicy.hostLabelFor(platform),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        platformMenuExpanded = false
                                        if (!isSelected || browserState.currentUrl.isBlank()) {
                                            browserState.loadSite(WebUrlPolicy.defaultUrlFor(platform))
                                        }
                                    }
                                )
                            }
                            if (activePlatform == SocialPlatform.XIAOHONGSHU) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = strings.xhsLoginMenuTitle,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    onClick = {
                                        platformMenuExpanded = false
                                        browserState.openXiaohongshuLogin()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = strings.wideDesktopMenuTitle,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                    },
                                    trailingIcon = if (browserState.wideDesktopViewport) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        platformMenuExpanded = false
                                        browserState.toggleWideDesktopViewport()
                                    }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    CompactModeChip(
                        label = strings.openInAppChip,
                        selected = isDetailPost,
                        onClick = { browserState.openInOfficialApp(context) }
                    )
                    CompactModeChip(
                        label = if (browserState.desktopMode) strings.pcModeChip else strings.mobileModeChip,
                        selected = browserState.desktopMode,
                        onClick = { browserState.toggleDesktopMode() }
                    )
                    IconButton(
                        onClick = { browserState.goBack() },
                        enabled = browserState.canGoBack,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.backDesc,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = { browserState.reload() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = strings.refreshDesc,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Compact Filter Mode & Status Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val statusText = when {
                        !settings.hasActiveApiKey() -> strings.statusL1Only(browserState.pageScannedCount)
                        browserState.lastError != null -> "⚠ ${browserState.lastError}"
                        browserState.isEvaluating -> strings.statusEvaluating(browserState.pageScannedCount, browserState.pageFlaggedCount)
                        else -> strings.statusIdle(browserState.pageScannedCount, browserState.pageFlaggedCount)
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (browserState.lastError != null) {
                            Color(0xFFEF4444)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    CompactModeChip(
                        label = strings.modeStealth,
                        selected = settings.anchoredOverlayMode == AnchoredOverlayMode.STEALTH,
                        onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = AnchoredOverlayMode.STEALTH) } }
                    )
                    CompactModeChip(
                        label = strings.modeMask,
                        selected = settings.anchoredOverlayMode == AnchoredOverlayMode.MASK,
                        onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = AnchoredOverlayMode.MASK) } }
                    )
                    CompactModeChip(
                        label = strings.modeBadge,
                        selected = settings.anchoredOverlayMode == AnchoredOverlayMode.BADGE,
                        onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = AnchoredOverlayMode.BADGE) } }
                    )
                    CompactModeChip(
                        label = strings.modePause,
                        selected = settings.anchoredOverlayMode == AnchoredOverlayMode.OFF,
                        onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = AnchoredOverlayMode.OFF) } }
                    )
                }
            }
        }

        if (browserState.isLoadingPage) {
            LinearProgressIndicator(
                progress = { browserState.pageProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
            )
        } else {
            HorizontalDivider()
        }

        if (loginHintText != null && loginHintKey != dismissedHintKey) {
            val showXhsQuickActions = activePlatform == SocialPlatform.XIAOHONGSHU &&
                !WebUrlPolicy.isAuthPage(browserState.currentUrl)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = loginHintText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (showXhsQuickActions) {
                    CompactModeChip(
                        label = strings.loginBtnChip,
                        selected = true,
                        onClick = { browserState.openXiaohongshuLogin() }
                    )
                    CompactModeChip(
                        label = strings.widePcChip,
                        selected = browserState.wideDesktopViewport,
                        onClick = { browserState.toggleWideDesktopViewport() }
                    )
                }
                IconButton(
                    onClick = { dismissedHintKey = loginHintKey },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = strings.closeDesc,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        // Main WebView Container + Clean Site-Switch Cover + Floating Capsule Toast
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = {
                    val wv = browserState.webView
                    (wv.parent as? ViewGroup)?.removeView(wv)
                    wv.onResume()
                    wv
                },
                modifier = Modifier.fillMaxSize()
            )

            if (browserState.isSwitchingSite) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp))
                        Text(
                            text = strings.switchingPlatformLabel(activePlatform.localizedName(strings.isZh)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = showToast && browserState.toastVerdict != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp, start = 16.dp, end = 16.dp)
            ) {
                val verdict = browserState.toastVerdict
                if (verdict != null) {
                    val accent = Color(verdict.category.accentColorHex)
                    val pct = (verdict.confidence * 100).roundToInt()
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xEB151820))
                            .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(accent)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${verdict.category.localizedLabel(strings.isZh)} $pct% · ${verdict.reason}",
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        }
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
