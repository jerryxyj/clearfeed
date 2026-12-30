package io.github.clearfeed.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.clearfeed.data.SettingsRepository
import io.github.clearfeed.data.VerdictCacheDatabase
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.filter.LocalRuleFilter
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.overlay.OverlayController
import io.github.clearfeed.parser.AccessibilityNodeMapper
import io.github.clearfeed.parser.GenericFeedPlatformAdapter
import io.github.clearfeed.parser.PlatformAdapter
import io.github.clearfeed.parser.SimulatorPlatformAdapter
import io.github.clearfeed.parser.XPlatformAdapter
import io.github.clearfeed.parser.XiaohongshuPlatformAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.Executors

class SocialFilterAccessibilityService : AccessibilityService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    private lateinit var settingsRepo: SettingsRepository
    private lateinit var verdictDb: VerdictCacheDatabase
    private lateinit var filterPipeline: FilterPipeline
    private lateinit var overlayController: OverlayController

    private val adapters: List<PlatformAdapter> = listOf(
        XPlatformAdapter(),
        XiaohongshuPlatformAdapter(),
        SimulatorPlatformAdapter()
    ) + GenericFeedPlatformAdapter.defaultAdapters()

    private var activePackage: String = ""
    private var scanJob: Job? = null
    private var scrollTrackJob: Job? = null
    private var postScrollSnapJob: Job? = null
    private var lastScanFinishedAtMs: Long = 0L
    private var lastScrollTrackAtMs: Long = 0L
    private var consecutiveEmptyExtractions: Int = 0
    private val memoryCache = VerdictMemoryCache()
    private val spatialTracker = SpatialOverlayTracker()
    private val localRuleFilter = LocalRuleFilter()
    private val inFlightHashes = Collections.synchronizedSet(HashSet<String>())
    private var lastAutoSwipeTimeMs: Long = 0L
    private var lastTopCapsulePostHash: String = ""

    private data class ExtractionResult(
        val posts: List<ExtractedPost>,
        val cardBounds: List<NodeBounds>,
        val screenHeight: Int,
        val windowAvailable: Boolean
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        settingsRepo = SettingsRepository.getInstance(this)
        verdictDb = VerdictCacheDatabase.getInstance(this)
        filterPipeline = FilterPipeline(verdictDb)
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        overlayController = OverlayController(this, wm)
        _isServiceRunning.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        val settings = settingsRepo.getCurrent()
        val adapter = findEnabledAdapter(pkg, settings)
        val isEventPkgMonitored = adapter != null
        val isWindowStateChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED

        val foregroundAppPkg = if (pkg == packageName || !isEventPkgMonitored || pkg != activePackage) {
            detectForegroundAppPackage()
        } else {
            activePackage
        }

        val decision = AccessibilityPackagePolicy.decidePackageAction(
            eventPkg = pkg,
            selfPkg = packageName,
            activeMonitoredPkg = activePackage,
            foregroundAppPkg = foregroundAppPkg,
            isEventPkgMonitored = isEventPkgMonitored,
            isWindowStateChanged = isWindowStateChanged
        )

        when (decision) {
            PackageEventDecision.IGNORE_NOISE -> return

            PackageEventDecision.CLEAR_ON_APP_EXIT -> {
                activePackage = ""
                scanJob?.cancel()
                scrollTrackJob?.cancel()
                postScrollSnapJob?.cancel()
                spatialTracker.clear()
                consecutiveEmptyExtractions = 0
                overlayController.clearAll()
                return
            }

            PackageEventDecision.PROCESS_TARGET -> {
                val targetAdapter = adapter ?: return
                if (activePackage != pkg) {
                    activePackage = pkg
                    postScrollSnapJob?.cancel()
                    spatialTracker.clear()
                    consecutiveEmptyExtractions = 0
                    overlayController.clearAnchoredOverlays()
                }

                when (event.eventType) {
                    AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                        // Keep overlays attached and glide them smoothly on GPU RenderNode while scrolling
                        scheduleLiveScrollTrack(targetAdapter, pkg, settings)
                        postScrollSnapJob?.cancel()
                        postScrollSnapJob = serviceScope.launch {
                            delay(POST_SCROLL_SNAP_MS)
                            if (activePackage == pkg) {
                                performLiveScrollTrack(targetAdapter, pkg, settingsRepo.getCurrent())
                            }
                        }
                        scheduleScan(targetAdapter, pkg, settings, forceReset = true)
                    }

                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                        scheduleScan(targetAdapter, pkg, settings, forceReset = true)
                    }

                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                        // Throttle instead of continuously canceling, so active feeds aren't starved
                        scheduleScan(targetAdapter, pkg, settings, forceReset = false)
                    }
                }
            }
        }
    }

    private fun detectForegroundAppPackage(): String? {
        val windowList = runCatching { windows }.getOrNull() ?: return null
        var fallbackPkg: String? = null
        for (window in windowList) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { window.root }.getOrNull() ?: continue
            val pkg = try {
                root.packageName?.toString()
            } finally {
                @Suppress("DEPRECATION")
                runCatching { root.recycle() }
            }
            if (pkg.isNullOrBlank() || AccessibilityPackagePolicy.isSystemNoisePackage(pkg)) continue
            if (window.isActive || window.isFocused) {
                return pkg
            }
            if (fallbackPkg == null) {
                fallbackPkg = pkg
            }
        }
        return fallbackPkg
    }

    private fun resolveTargetWindowRoot(pkg: String): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val activePkg = activeRoot.packageName?.toString()
            if (activePkg == null || activePkg == pkg) {
                return activeRoot
            }
            @Suppress("DEPRECATION")
            runCatching { activeRoot.recycle() }
        }
        val windowList = runCatching { windows }.getOrNull() ?: return null
        for (window in windowList) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = runCatching { window.root }.getOrNull() ?: continue
            if (root.packageName?.toString() == pkg) {
                return root
            }
            @Suppress("DEPRECATION")
            runCatching { root.recycle() }
        }
        return null
    }

    private fun extractPostsForPackage(adapter: PlatformAdapter, pkg: String): ExtractionResult {
        val metrics = resources.displayMetrics
        val rootInfo = resolveTargetWindowRoot(pkg)
            ?: return ExtractionResult(emptyList(), emptyList(), metrics.heightPixels, windowAvailable = false)
        val uiRoot = try {
            AccessibilityNodeMapper.mapTree(rootInfo)
        } finally {
            @Suppress("DEPRECATION")
            runCatching { rootInfo.recycle() }
        } ?: return ExtractionResult(emptyList(), emptyList(), metrics.heightPixels, windowAvailable = false)
        val posts = adapter.extractVisiblePosts(uiRoot, metrics.widthPixels, metrics.heightPixels)
        val cardBounds = adapter.extractVisibleCardBounds(uiRoot, metrics.widthPixels, metrics.heightPixels)
        return ExtractionResult(posts, cardBounds, metrics.heightPixels, windowAvailable = true)
    }

    private fun scheduleLiveScrollTrack(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings
    ) {
        val now = System.currentTimeMillis()
        val elapsed = now - lastScrollTrackAtMs
        if (elapsed >= SCROLL_TRACK_INTERVAL_MS) {
            lastScrollTrackAtMs = now
            performLiveScrollTrack(adapter, pkg, settings)
        } else if (scrollTrackJob?.isActive != true) {
            scrollTrackJob = serviceScope.launch {
                delay((SCROLL_TRACK_INTERVAL_MS - elapsed).coerceAtLeast(16L))
                lastScrollTrackAtMs = System.currentTimeMillis()
                if (activePackage == pkg) {
                    performLiveScrollTrack(adapter, pkg, settingsRepo.getCurrent())
                }
            }
        }
    }

    private fun performLiveScrollTrack(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings
    ) {
        val extraction = extractPostsForPackage(adapter, pkg)
        if (!extraction.windowAvailable) return
        if (extraction.posts.isEmpty()) {
            return
        }
        consecutiveEmptyExtractions = 0

        val fastVerdicts = LinkedHashMap<String, FilterVerdict>()
        for (post in extraction.posts) {
            val cached = memoryCache.getForPost(post)
            if (cached != null) {
                fastVerdicts[post.postIdHash] = cached
                continue
            }
            val local = localRuleFilter.evaluate(post, settings)
            if (local != null) {
                memoryCache.putVerdict(post, local)
                fastVerdicts[post.postIdHash] = local
            }
        }

        val paired = extraction.posts.mapNotNull { post ->
            val v = fastVerdicts[post.postIdHash] ?: return@mapNotNull null
            post to v
        }
        val reconciled = spatialTracker.reconcile(
            platform = adapter.platform,
            allExtractedPosts = extraction.posts,
            matchedPairs = paired,
            rawCardBounds = extraction.cardBounds,
            screenHeight = extraction.screenHeight
        )
        overlayController.showAnchoredOverlays(
            items = reconciled,
            settings = settings,
            screenHeight = extraction.screenHeight,
            animateNew = false
        )
    }

    private fun resolveInstantWithMemory(
        posts: List<ExtractedPost>,
        settings: AppSettings
    ): Pair<Map<String, FilterVerdict>, List<ExtractedPost>> {
        val (dbInstant, pending) = filterPipeline.evaluateLocalAndCache(posts, settings)
        memoryCache.putAll(posts, dbInstant)

        val merged = LinkedHashMap<String, FilterVerdict>(dbInstant)
        val trulyPending = ArrayList<ExtractedPost>(pending.size)
        for (post in pending) {
            val memHit = memoryCache.getForPost(post)
            if (memHit != null) {
                merged[post.postIdHash] = memHit
            } else {
                trulyPending.add(post)
            }
        }
        return merged to trulyPending
    }

    private fun scheduleScan(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings,
        forceReset: Boolean
    ) {
        if (!forceReset && scanJob?.isActive == true) {
            return
        }
        if (forceReset) {
            scanJob?.cancel()
        }
        val waitMs = if (forceReset) {
            SCAN_DEBOUNCE_MS
        } else {
            val elapsed = System.currentTimeMillis() - lastScanFinishedAtMs
            (MIN_CONTENT_SCAN_INTERVAL_MS - elapsed).coerceAtLeast(SCAN_DEBOUNCE_MS)
        }
        scanJob = serviceScope.launch {
            delay(waitMs)
            val extraction = extractPostsForPackage(adapter, pkg)
            lastScanFinishedAtMs = System.currentTimeMillis()
            if (!extraction.windowAvailable) return@launch

            val posts = extraction.posts
            val screenHeight = extraction.screenHeight
            if (posts.isEmpty()) {
                consecutiveEmptyExtractions++
                if (consecutiveEmptyExtractions >= 2) {
                    overlayController.clearAnchoredOverlays()
                }
                return@launch
            }
            consecutiveEmptyExtractions = 0

            // Stage 1: instant memory + SQLite cache + L1 rule evaluation
            val (instantVerdicts, pendingForLlm) = resolveInstantWithMemory(posts, settings)
            if (activePackage != pkg) return@launch

            renderOverlays(
                platform = adapter.platform,
                posts = posts,
                verdicts = instantVerdicts,
                settings = settings,
                screenHeight = screenHeight,
                cardBounds = extraction.cardBounds,
                animateNew = true
            )

            // Stage 2: optional multimodal screenshot check for short-text Xiaohongshu notes
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                settings.enableMultimodalScreenshot &&
                settings.hasActiveApiKey() &&
                adapter.platform == SocialPlatform.XIAOHONGSHU
            ) {
                val shortImagePost = posts.firstOrNull {
                    it.screenContext == ScreenContext.POST_DETAIL &&
                        it.isImageHeavyShortText &&
                        !instantVerdicts.containsKey(it.postIdHash) &&
                        inFlightHashes.add("mm:${it.postIdHash}")
                }
                if (shortImagePost != null) {
                    captureAndClassifyImage(shortImagePost, pkg, settings, posts, instantVerdicts, screenHeight)
                }
            }

            // Stage 3: batched L2 LLM evaluation on uncached posts.
            // IMPORTANT: Launch on serviceScope (NOT child of scanJob) so UI refreshes never cancel in-flight LLM calls!
            val toQuery = pendingForLlm.filter { inFlightHashes.add(it.postIdHash) }
            if (toQuery.isNotEmpty() && settings.hasActiveApiKey()) {
                serviceScope.launch(Dispatchers.IO) {
                    try {
                        val result = filterPipeline.evaluatePosts(toQuery, settings)
                        memoryCache.putAll(toQuery, result.verdicts)
                        val merged = LinkedHashMap<String, FilterVerdict>(instantVerdicts)
                        merged.putAll(result.verdicts)
                        launch(Dispatchers.Main.immediate) {
                            if (activePackage != pkg) return@launch
                            val latestSettings = settingsRepo.getCurrent()
                            val latestExtraction = extractPostsForPackage(adapter, pkg)
                            if (latestExtraction.windowAvailable && latestExtraction.posts.isNotEmpty()) {
                                consecutiveEmptyExtractions = 0
                                val (latestInstant, _) = resolveInstantWithMemory(latestExtraction.posts, latestSettings)
                                renderOverlays(
                                    platform = adapter.platform,
                                    posts = latestExtraction.posts,
                                    verdicts = latestInstant,
                                    settings = latestSettings,
                                    screenHeight = latestExtraction.screenHeight,
                                    cardBounds = latestExtraction.cardBounds,
                                    animateNew = true
                                )
                            } else if (!latestExtraction.windowAvailable) {
                                renderOverlays(
                                    platform = adapter.platform,
                                    posts = posts,
                                    verdicts = merged,
                                    settings = latestSettings,
                                    screenHeight = screenHeight,
                                    cardBounds = extraction.cardBounds,
                                    animateNew = true
                                )
                            }
                        }
                    } finally {
                        toQuery.forEach { inFlightHashes.remove(it.postIdHash) }
                    }
                }
            }
        }
    }

    private fun renderOverlays(
        platform: SocialPlatform,
        posts: List<ExtractedPost>,
        verdicts: Map<String, FilterVerdict>,
        settings: AppSettings,
        screenHeight: Int,
        cardBounds: List<NodeBounds> = emptyList(),
        animateNew: Boolean = true
    ) {
        val paired = posts.mapNotNull { post ->
            val v = verdicts[post.postIdHash] ?: return@mapNotNull null
            post to v
        }
        val reconciled = spatialTracker.reconcile(
            platform = platform,
            allExtractedPosts = posts,
            matchedPairs = paired,
            rawCardBounds = cardBounds,
            screenHeight = screenHeight
        )

        overlayController.showAnchoredOverlays(reconciled, settings, screenHeight, animateNew = animateNew)

        // Pick highest-priority flagged item for the Top Dynamic-Island Capsule
        val topCandidate = paired
            .filter { (_, v) -> v.category.isFlagged && v.confidence >= settings.confidenceThreshold }
            .maxByOrNull { (_, v) ->
                val severity = if (v.category == FilterCategory.SUSPECTED_MISINFO) 2f else 1f
                severity + v.confidence
            }

        if (topCandidate != null) {
            val (post, verdict) = topCandidate
            val allowCapsule = settings.anchoredOverlayMode != AnchoredOverlayMode.STEALTH ||
                verdict.category == FilterCategory.SUSPECTED_MISINFO
            if (allowCapsule && (
                    post.postIdHash != lastTopCapsulePostHash ||
                        post.screenContext == ScreenContext.POST_DETAIL
                    )
            ) {
                lastTopCapsulePostHash = post.postIdHash
                overlayController.showTopCapsule(
                    verdict = verdict,
                    post = post,
                    settings = settings,
                    onFactCheckClick = { targetPost -> triggerFactCheck(targetPost) }
                )
            }

            // Optional experimental auto-swipe for high-confidence ads in detail view
            if (settings.enableAutoSwipeAds &&
                post.screenContext == ScreenContext.POST_DETAIL &&
                verdict.category.isAdOrBait &&
                verdict.confidence >= 0.90f
            ) {
                performAutoSwipeUp()
            }
        }
    }

    private fun triggerFactCheck(post: ExtractedPost) {
        val settings = settingsRepo.getCurrent()
        overlayController.showFactCheckLoading()
        serviceScope.launch(Dispatchers.IO) {
            val result = filterPipeline.factCheck(post, settings)
            launch(Dispatchers.Main.immediate) {
                result.onSuccess { overlayController.showFactCheckResult(it) }
                    .onFailure { overlayController.showFactCheckError(it.message ?: "未知错误") }
            }
        }
    }

    private fun captureAndClassifyImage(
        post: ExtractedPost,
        pkg: String,
        settings: AppSettings,
        allPosts: List<ExtractedPost>,
        existingVerdicts: Map<String, FilterVerdict>,
        screenHeight: Int
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            screenshotExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    serviceScope.launch(Dispatchers.IO) {
                        try {
                            val buffer = screenshot.hardwareBuffer
                            val bitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            buffer.close()
                            if (bitmap == null) return@launch
                            val software = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                            bitmap.recycle()

                            val targetW = software.width.coerceAtMost(720)
                            val targetH = ((software.height.toFloat() / software.width.toFloat()) * targetW).toInt()
                                .coerceAtLeast(1)
                            val scaled = Bitmap.createScaledBitmap(software, targetW, targetH, true)
                            if (scaled !== software) software.recycle()

                            val out = ByteArrayOutputStream()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                            scaled.recycle()

                            val res = filterPipeline.evaluateWithScreenshot(post, out.toByteArray(), settings)
                            res.onSuccess { verdict ->
                                memoryCache.putVerdict(post, verdict)
                                val merged = LinkedHashMap<String, FilterVerdict>(existingVerdicts)
                                merged[verdict.postIdHash] = verdict
                                launch(Dispatchers.Main.immediate) {
                                    if (activePackage == pkg) {
                                        renderOverlays(
                                            platform = post.platform,
                                            posts = allPosts,
                                            verdicts = merged,
                                            settings = settings,
                                            screenHeight = screenHeight
                                        )
                                    }
                                }
                            }
                        } finally {
                            inFlightHashes.remove("mm:${post.postIdHash}")
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    inFlightHashes.remove("mm:${post.postIdHash}")
                }
            }
        )
    }

    private fun performAutoSwipeUp() {
        val now = System.currentTimeMillis()
        if (now - lastAutoSwipeTimeMs < 2500L) return
        lastAutoSwipeTimeMs = now

        val dm = resources.displayMetrics
        val startX = dm.widthPixels * 0.5f
        val startY = dm.heightPixels * 0.78f
        val endY = dm.heightPixels * 0.22f
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(startX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun findEnabledAdapter(pkg: String, settings: AppSettings): PlatformAdapter? {
        return adapters.firstOrNull { adapter ->
            pkg in adapter.packageNames && settings.isPlatformEnabled(adapter.platform)
        }
    }

    override fun onInterrupt() {
        if (::overlayController.isInitialized) {
            overlayController.clearAll()
        }
    }

    override fun onDestroy() {
        _isServiceRunning.value = false
        scanJob?.cancel()
        scrollTrackJob?.cancel()
        postScrollSnapJob?.cancel()
        spatialTracker.clear()
        memoryCache.clear()
        if (::overlayController.isInitialized) {
            overlayController.clearAll()
        }
        serviceScope.cancel()
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val SCAN_DEBOUNCE_MS = 220L
        private const val MIN_CONTENT_SCAN_INTERVAL_MS = 450L
        private const val SCROLL_TRACK_INTERVAL_MS = 18L
        private const val POST_SCROLL_SNAP_MS = 65L

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()
    }
}
