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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class SocialFilterAccessibilityService : AccessibilityService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val treeReadExecutor = Executors.newSingleThreadExecutor()
    private val treeReadDispatcher = treeReadExecutor.asCoroutineDispatcher()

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
    private var refreshWatchdogJob: Job? = null
    private var lastScanFinishedAtMs: Long = 0L
    private var lastScrollTrackAtMs: Long = 0L
    @Volatile
    private var pendingScrollTrack: Boolean = false
    private var consecutiveEmptyExtractions: Int = 0
    private val memoryCache = VerdictMemoryCache()
    private val spatialTracker = SpatialOverlayTracker()
    private val scrollDeltaTracker = ScrollDeltaTracker()
    private val localRuleFilter = LocalRuleFilter()
    private val inFlightHashes = Collections.synchronizedSet(HashSet<String>())
    private val llmRetryCounts = ConcurrentHashMap<String, Int>()
    private var lastAutoSwipeTimeMs: Long = 0L
    private var lastTopCapsulePostHash: String = ""

    private data class ExtractionResult(
        val posts: List<ExtractedPost>,
        val cardBounds: List<NodeBounds>,
        val screenHeight: Int,
        val windowAvailable: Boolean,
        val snapshotShiftY: Long = 0L,
        val snapshotAtMs: Long = 0L,
        val appliedDriftPx: Int = 0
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
                pendingScrollTrack = false
                scanJob?.cancel()
                scrollTrackJob?.cancel()
                postScrollSnapJob?.cancel()
                refreshWatchdogJob?.cancel()
                spatialTracker.clear()
                scrollDeltaTracker.reset()
                consecutiveEmptyExtractions = 0
                overlayController.clearAll()
                return
            }

            PackageEventDecision.PROCESS_TARGET -> {
                val targetAdapter = adapter ?: return
                if (activePackage != pkg) {
                    activePackage = pkg
                    pendingScrollTrack = false
                    postScrollSnapJob?.cancel()
                    refreshWatchdogJob?.cancel()
                    spatialTracker.clear()
                    scrollDeltaTracker.reset()
                    consecutiveEmptyExtractions = 0
                    overlayController.clearAnchoredOverlays()
                }

                when (event.eventType) {
                    AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                        // Instant 0.05ms GPU shift directly from scrollDeltaY (zero Binder IPC!)
                        val screenH = resources.displayMetrics.heightPixels
                        val dy = scrollDeltaTracker.onScrollEvent(
                            scrollDeltaX = event.scrollDeltaX,
                            scrollDeltaY = event.scrollDeltaY,
                            scrollY = event.scrollY,
                            maxScrollY = event.maxScrollY,
                            className = event.className?.toString().orEmpty(),
                            screenHeight = screenH
                        )
                        val vel = scrollDeltaTracker.currentVelocityPxPerMs()
                        if (dy != 0) {
                            spatialTracker.shiftActiveTracks(dy)
                            overlayController.applyVerticalScrollDelta(dy, vel, screenH)
                        } else if (vel != 0f) {
                            overlayController.onMeasuredScrollVelocity(vel, screenH)
                        }
                        scheduleLiveScrollTrack(targetAdapter, pkg)
                        postScrollSnapJob?.cancel()
                        postScrollSnapJob = serviceScope.launch {
                            delay(POST_SCROLL_SNAP_MS)
                            if (activePackage == pkg) {
                                scrollDeltaTracker.stopVelocity()
                                overlayController.resetScrollPrediction(resources.displayMetrics.heightPixels)
                                performLiveScrollTrack(targetAdapter, pkg, settingsRepo.getCurrent(), fastScroll = false)
                            }
                        }
                        scheduleScan(targetAdapter, pkg, settings, forceReset = true)
                        scheduleRefreshWatchdog(targetAdapter, pkg)
                    }

                    AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                        scrollDeltaTracker.stopVelocity()
                        overlayController.resetScrollPrediction(resources.displayMetrics.heightPixels)
                        scheduleScan(targetAdapter, pkg, settings, forceReset = false)
                        scheduleRefreshWatchdog(targetAdapter, pkg)
                    }

                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                        scheduleScan(targetAdapter, pkg, settings, forceReset = true)
                        scheduleRefreshWatchdog(targetAdapter, pkg)
                    }

                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                        // Throttle instead of continuously canceling, so active feeds aren't starved
                        scheduleScan(targetAdapter, pkg, settings, forceReset = false)
                        if (refreshWatchdogJob?.isActive != true) {
                            scheduleRefreshWatchdog(targetAdapter, pkg)
                        }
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

    private fun extractPostsForPackage(
        adapter: PlatformAdapter,
        pkg: String,
        refreshRoot: Boolean = false,
        fastScroll: Boolean = false
    ): ExtractionResult {
        val metrics = resources.displayMetrics
        val shiftBefore = scrollDeltaTracker.cumulativeShiftY
        val snapshotAtMs = System.currentTimeMillis()
        val rootInfo = resolveTargetWindowRoot(pkg)
            ?: return ExtractionResult(
                emptyList(),
                emptyList(),
                metrics.heightPixels,
                windowAvailable = false,
                snapshotShiftY = shiftBefore,
                snapshotAtMs = snapshotAtMs
            )
        if (refreshRoot) {
            runCatching { rootInfo.refresh() }
        }
        val maxNodes = if (fastScroll) AccessibilityNodeMapper.FAST_SCROLL_MAX_NODES else AccessibilityNodeMapper.DEFAULT_MAX_NODES
        val maxDepth = if (fastScroll) AccessibilityNodeMapper.FAST_SCROLL_MAX_DEPTH else AccessibilityNodeMapper.DEFAULT_MAX_DEPTH
        val uiRoot = try {
            AccessibilityNodeMapper.mapTree(rootInfo, maxNodes = maxNodes, maxDepth = maxDepth)
        } finally {
            @Suppress("DEPRECATION")
            runCatching { rootInfo.recycle() }
        } ?: return ExtractionResult(
            emptyList(),
            emptyList(),
            metrics.heightPixels,
            windowAvailable = false,
            snapshotShiftY = shiftBefore,
            snapshotAtMs = snapshotAtMs
        )
        val posts = adapter.extractVisiblePosts(uiRoot, metrics.widthPixels, metrics.heightPixels)
        val cardBounds = adapter.extractVisibleCardBounds(uiRoot, metrics.widthPixels, metrics.heightPixels)
        return ExtractionResult(
            posts = posts,
            cardBounds = cardBounds,
            screenHeight = metrics.heightPixels,
            windowAvailable = true,
            snapshotShiftY = shiftBefore,
            snapshotAtMs = snapshotAtMs
        )
    }

    private fun ExtractionResult.compensatedToCurrentScroll(): ExtractionResult {
        val drift = (scrollDeltaTracker.cumulativeShiftY - snapshotShiftY).toInt().coerceIn(-720, 720)
        if (drift == 0) return copy(appliedDriftPx = 0)
        val shiftedPosts = posts.map { post ->
            post.copy(
                bounds = post.bounds.copy(
                    top = post.bounds.top + drift,
                    bottom = post.bounds.bottom + drift
                ),
                rawBounds = post.rawBounds.copy(
                    top = post.rawBounds.top + drift,
                    bottom = post.rawBounds.bottom + drift
                )
            )
        }
        val shiftedCards = cardBounds.map { b ->
            b.copy(top = b.top + drift, bottom = b.bottom + drift)
        }
        return copy(posts = shiftedPosts, cardBounds = shiftedCards, appliedDriftPx = drift)
    }

    private fun scheduleLiveScrollTrack(
        adapter: PlatformAdapter,
        pkg: String
    ) {
        pendingScrollTrack = true
        if (scrollTrackJob?.isActive == true) return
        scrollTrackJob = serviceScope.launch {
            while (pendingScrollTrack && activePackage == pkg) {
                val elapsed = System.currentTimeMillis() - lastScrollTrackAtMs
                val waitMs = if (elapsed >= SCROLL_TRACK_INTERVAL_MS) 0L else (SCROLL_TRACK_INTERVAL_MS - elapsed).coerceAtLeast(1L)
                if (waitMs > 0L) delay(waitMs)
                if (activePackage != pkg) break
                pendingScrollTrack = false
                lastScrollTrackAtMs = System.currentTimeMillis()
                performLiveScrollTrack(adapter, pkg, settingsRepo.getCurrent(), fastScroll = true)
            }
        }
    }

    private suspend fun performLiveScrollTrack(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings,
        fastScroll: Boolean
    ) {
        val rawExtraction = withContext(treeReadDispatcher) {
            extractPostsForPackage(adapter, pkg, refreshRoot = false, fastScroll = fastScroll)
        }
        if (activePackage != pkg || !rawExtraction.windowAvailable) return
        val extraction = rawExtraction.compensatedToCurrentScroll()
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
            screenHeight = extraction.screenHeight,
            appliedDriftPx = extraction.appliedDriftPx,
            snapshotAtMs = extraction.snapshotAtMs
        )
        if (fastScroll && spatialTracker.lastObservedDtMs > 0L) {
            if (scrollDeltaTracker.recordMeasuredCardShift(
                    spatialTracker.lastObservedShiftPx,
                    spatialTracker.lastObservedDtMs
                )
            ) {
                overlayController.onMeasuredScrollVelocity(
                    scrollDeltaTracker.currentVelocityPxPerMs(),
                    extraction.screenHeight
                )
            }
        }
        overlayController.showAnchoredOverlays(
            items = reconciled,
            settings = settings,
            screenHeight = extraction.screenHeight,
            animateNew = false
        )
    }

    private fun scheduleRefreshWatchdog(
        adapter: PlatformAdapter,
        pkg: String
    ) {
        refreshWatchdogJob?.cancel()
        refreshWatchdogJob = serviceScope.launch {
            delay(REFRESH_WATCHDOG_FIRST_MS)
            if (activePackage != pkg) return@launch
            runFullScanPass(adapter, pkg, settingsRepo.getCurrent(), refreshRoot = true)
            delay(REFRESH_WATCHDOG_SECOND_DELTA_MS)
            if (activePackage != pkg) return@launch
            runFullScanPass(adapter, pkg, settingsRepo.getCurrent(), refreshRoot = true)
        }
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
            runFullScanPass(adapter, pkg, settingsRepo.getCurrent(), refreshRoot = true)
        }
    }

    private suspend fun runFullScanPass(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings,
        refreshRoot: Boolean
    ) {
        val rawExtraction = withContext(treeReadDispatcher) {
            extractPostsForPackage(adapter, pkg, refreshRoot = refreshRoot)
        }
        lastScanFinishedAtMs = System.currentTimeMillis()
        if (activePackage != pkg || !rawExtraction.windowAvailable) return

        val extraction = rawExtraction.compensatedToCurrentScroll()
        val posts = extraction.posts
        val screenHeight = extraction.screenHeight
        if (posts.isEmpty()) {
            consecutiveEmptyExtractions++
            if (consecutiveEmptyExtractions >= 2) {
                overlayController.clearAnchoredOverlays()
            }
            return
        }
        consecutiveEmptyExtractions = 0

        // Stage 1: instant memory + SQLite cache + L1 rule evaluation
        val (instantVerdicts, pendingForLlm) = resolveInstantWithMemory(posts, settings)
        if (activePackage != pkg) return

        renderOverlays(
            platform = adapter.platform,
            posts = posts,
            verdicts = instantVerdicts,
            settings = settings,
            screenHeight = screenHeight,
            cardBounds = extraction.cardBounds,
            animateNew = true,
            appliedDriftPx = extraction.appliedDriftPx,
            snapshotAtMs = extraction.snapshotAtMs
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
        // Launch on serviceScope (NOT child of scanJob) so UI refreshes never cancel in-flight LLM calls!
        val toQuery = pendingForLlm.filter { inFlightHashes.add(it.postIdHash) }
        if (toQuery.isNotEmpty() && settings.hasActiveApiKey()) {
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val result = filterPipeline.evaluatePosts(toQuery, settings)
                    memoryCache.putAll(toQuery, result.verdicts)
                    for (hash in result.verdicts.keys) {
                        llmRetryCounts.remove(hash)
                    }
                    val missing = toQuery.filter { !result.verdicts.containsKey(it.postIdHash) }
                    val merged = LinkedHashMap<String, FilterVerdict>(instantVerdicts)
                    merged.putAll(result.verdicts)
                    launch(Dispatchers.Main.immediate) {
                        if (activePackage != pkg) return@launch
                        val latestSettings = settingsRepo.getCurrent()
                        val latestRaw = withContext(treeReadDispatcher) {
                            extractPostsForPackage(adapter, pkg, refreshRoot = true)
                        }
                        if (activePackage != pkg) return@launch
                        val latestExtraction = latestRaw.compensatedToCurrentScroll()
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
                                animateNew = true,
                                appliedDriftPx = latestExtraction.appliedDriftPx,
                                snapshotAtMs = latestExtraction.snapshotAtMs
                            )
                        } else if (consecutiveEmptyExtractions == 0) {
                            renderOverlays(
                                platform = adapter.platform,
                                posts = posts,
                                verdicts = merged,
                                settings = latestSettings,
                                screenHeight = screenHeight,
                                cardBounds = extraction.cardBounds,
                                animateNew = true,
                                appliedDriftPx = extraction.appliedDriftPx,
                                snapshotAtMs = extraction.snapshotAtMs
                            )
                        }
                    }

                    if (missing.isNotEmpty() || result.lastError != null) {
                        var shouldRetry = false
                        if (llmRetryCounts.size > 300) llmRetryCounts.clear()
                        for (post in missing) {
                            val attempts = llmRetryCounts[post.postIdHash] ?: 0
                            if (attempts < 2) {
                                llmRetryCounts[post.postIdHash] = attempts + 1
                                shouldRetry = true
                            }
                        }
                        if (shouldRetry) {
                            launch(Dispatchers.Main.immediate) {
                                delay(LLM_RETRY_DELAY_MS)
                                if (activePackage == pkg) {
                                    scheduleScan(adapter, pkg, settingsRepo.getCurrent(), forceReset = true)
                                }
                            }
                        }
                    }
                } finally {
                    toQuery.forEach { inFlightHashes.remove(it.postIdHash) }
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
        animateNew: Boolean = true,
        appliedDriftPx: Int = 0,
        snapshotAtMs: Long = System.currentTimeMillis()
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
            screenHeight = screenHeight,
            appliedDriftPx = appliedDriftPx,
            snapshotAtMs = snapshotAtMs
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
        pendingScrollTrack = false
        scanJob?.cancel()
        scrollTrackJob?.cancel()
        postScrollSnapJob?.cancel()
        refreshWatchdogJob?.cancel()
        spatialTracker.clear()
        scrollDeltaTracker.reset()
        memoryCache.clear()
        llmRetryCounts.clear()
        if (::overlayController.isInitialized) {
            overlayController.clearAll()
        }
        serviceScope.cancel()
        screenshotExecutor.shutdownNow()
        treeReadExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val SCAN_DEBOUNCE_MS = 220L
        private const val MIN_CONTENT_SCAN_INTERVAL_MS = 450L
        private const val SCROLL_TRACK_INTERVAL_MS = 12L
        private const val POST_SCROLL_SNAP_MS = 48L
        private const val REFRESH_WATCHDOG_FIRST_MS = 850L
        private const val REFRESH_WATCHDOG_SECOND_DELTA_MS = 1100L
        private const val LLM_RETRY_DELAY_MS = 1200L

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()
    }
}
