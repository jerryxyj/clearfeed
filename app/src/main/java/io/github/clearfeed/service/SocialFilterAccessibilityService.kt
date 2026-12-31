package io.github.clearfeed.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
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
import kotlin.math.abs

class SocialFilterAccessibilityService : AccessibilityService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val screenshotExecutor = Executors.newSingleThreadExecutor()
    private val treeReadExecutor = Executors.newSingleThreadExecutor()
    private val treeReadDispatcher = treeReadExecutor.asCoroutineDispatcher()

    private lateinit var settingsRepo: SettingsRepository
    private lateinit var verdictDb: VerdictCacheDatabase
    private lateinit var filterPipeline: FilterPipeline
    private lateinit var overlayController: OverlayController
    private lateinit var keyguardManager: KeyguardManager
    private lateinit var powerManager: PowerManager
    private var receiverRegistered: Boolean = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> clearOverlaysForLockOrExit()
                Intent.ACTION_SCREEN_ON -> if (isScreenLockedOrOff()) clearOverlaysForLockOrExit()
                Intent.ACTION_USER_PRESENT -> resumeScanAfterUnlock()
            }
        }
    }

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
    private var lastScanDispatchedAtMs: Long = 0L
    private var lastScrollTrackAtMs: Long = 0L
    @Volatile
    private var pendingScrollTrack: Boolean = false
    @Volatile
    private var activeScrollTrackIntervalMs: Long = FALLBACK_SCROLL_TRACK_INTERVAL_MS
    @Volatile
    private var lastDirectDeltaScrollAtMs: Long = 0L
    @Volatile
    private var lastValidExtraction: ExtractionResult? = null
    private val scrollSourceLock = Any()
    private var latestScrollSource: AccessibilityNodeInfo? = null
    private var consecutiveEmptyExtractions: Int = 0
    private val memoryCache = VerdictMemoryCache()
    private val spatialTracker = SpatialOverlayTracker()
    private val scrollDeltaTracker = ScrollDeltaTracker()
    private val localRuleFilter = LocalRuleFilter()
    private val inFlightHashes = Collections.synchronizedSet(HashSet<String>())
    private val inFlightOverlayKeys = Collections.synchronizedSet(HashSet<String>())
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
        keyguardManager = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        powerManager = getSystemService(POWER_SERVICE) as PowerManager
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(this, screenStateReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        _isServiceRunning.value = true
    }

    private fun isScreenLockedOrOff(): Boolean {
        val interactive = if (::powerManager.isInitialized) powerManager.isInteractive else true
        val locked = if (::keyguardManager.isInitialized) {
            keyguardManager.isKeyguardLocked || keyguardManager.isDeviceLocked
        } else {
            false
        }
        return !interactive || locked
    }

    private fun isSystemShadeCoveringScreen(): Boolean {
        val windowList = runCatching { windows }.getOrNull() ?: return false
        val dm = resources.displayMetrics
        val minCoverH = (dm.heightPixels * 0.55f).toInt()
        val minCoverW = (dm.widthPixels * 0.70f).toInt()
        val rect = Rect()
        var hasActiveAppWindow = false
        var hasCoveringSystemWindow = false
        for (window in windowList) {
            when (window.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> {
                    if (window.isActive) hasActiveAppWindow = true
                }
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    if (window.isActive || window.isFocused) {
                        window.getBoundsInScreen(rect)
                        if (rect.height() >= minCoverH && rect.width() >= minCoverW) {
                            hasCoveringSystemWindow = true
                        }
                    }
                }
            }
        }
        return !hasActiveAppWindow && hasCoveringSystemWindow
    }

    private fun clearOverlaysForLockOrExit() {
        activePackage = ""
        pendingScrollTrack = false
        lastValidExtraction = null
        replaceLatestScrollSource(null)
        scanJob?.cancel()
        scrollTrackJob?.cancel()
        postScrollSnapJob?.cancel()
        refreshWatchdogJob?.cancel()
        spatialTracker.clear()
        scrollDeltaTracker.reset()
        consecutiveEmptyExtractions = 0
        if (::overlayController.isInitialized) {
            overlayController.clearAll()
        }
    }

    private fun resumeScanAfterUnlock() {
        if (isScreenLockedOrOff() || !::settingsRepo.isInitialized) return
        val fgPkg = detectForegroundAppPackage() ?: return
        val settings = settingsRepo.getCurrent()
        val adapter = findEnabledAdapter(fgPkg, settings) ?: return
        activePackage = fgPkg
        consecutiveEmptyExtractions = 0
        scheduleScan(adapter, fgPkg, settings, forceReset = true)
        scheduleRefreshWatchdog(adapter, fgPkg)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pkg = event.packageName?.toString() ?: return
        val settings = settingsRepo.getCurrent()
        val adapter = findEnabledAdapter(pkg, settings)
        val isEventPkgMonitored = adapter != null
        val isWindowStateChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        val lockedOrOff = isScreenLockedOrOff()
        val shadeCovering = !lockedOrOff &&
            activePackage.isNotEmpty() &&
            (!isEventPkgMonitored || pkg != activePackage) &&
            isSystemShadeCoveringScreen()

        val foregroundAppPkg = if (lockedOrOff || shadeCovering) {
            null
        } else if (pkg == packageName || !isEventPkgMonitored || pkg != activePackage) {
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
            isWindowStateChanged = isWindowStateChanged,
            isScreenLockedOrCovered = lockedOrOff || shadeCovering
        )

        when (decision) {
            PackageEventDecision.IGNORE_NOISE -> return

            PackageEventDecision.CLEAR_ON_APP_EXIT -> {
                clearOverlaysForLockOrExit()
                return
            }

            PackageEventDecision.PROCESS_TARGET -> {
                val targetAdapter = adapter ?: return
                if (activePackage != pkg) {
                    activePackage = pkg
                    pendingScrollTrack = false
                    lastValidExtraction = null
                    replaceLatestScrollSource(null)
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
                        val uptimeNow = SystemClock.uptimeMillis()
                        val evTime = event.eventTime.takeIf { it in 1L..uptimeNow } ?: uptimeNow
                        val dy = scrollDeltaTracker.onScrollEvent(
                            scrollDeltaX = event.scrollDeltaX,
                            scrollDeltaY = event.scrollDeltaY,
                            scrollY = event.scrollY,
                            maxScrollY = event.maxScrollY,
                            className = event.className?.toString().orEmpty(),
                            screenHeight = screenH,
                            nowMs = uptimeNow,
                            eventTimeMs = evTime
                        )
                        val vel = scrollDeltaTracker.currentVelocityPxPerMs(nowMs = uptimeNow)
                        val leadMs = scrollDeltaTracker.recommendedLeadMs()
                        if (dy != 0) {
                            lastDirectDeltaScrollAtMs = System.currentTimeMillis()
                            spatialTracker.shiftActiveTracks(dy)
                            overlayController.applyVerticalScrollDelta(dy, vel, leadMs, screenH)
                            scheduleLiveScrollTrack(targetAdapter, pkg, intervalMs = DIRECT_DELTA_DISCOVERY_INTERVAL_MS)
                        } else {
                            runCatching { event.source }.getOrNull()?.let { replaceLatestScrollSource(it) }
                            if (vel != 0f) {
                                overlayController.onMeasuredScrollVelocity(vel, screenH)
                            }
                            scheduleLiveScrollTrack(targetAdapter, pkg, intervalMs = FALLBACK_SCROLL_TRACK_INTERVAL_MS)
                        }
                        postScrollSnapJob?.cancel()
                        postScrollSnapJob = serviceScope.launch {
                            delay(POST_SCROLL_SNAP_MS)
                            if (activePackage == pkg) {
                                scrollDeltaTracker.stopVelocity()
                                overlayController.resetScrollPrediction(resources.displayMetrics.heightPixels)
                                performLiveScrollTrack(
                                    targetAdapter,
                                    pkg,
                                    settingsRepo.getCurrent(),
                                    fastScroll = false,
                                    snapToExact = true
                                )
                            }
                        }
                        scheduleScrollScan(targetAdapter, pkg, settings, vel)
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

    private fun replaceLatestScrollSource(newNode: AccessibilityNodeInfo?) {
        val previous: AccessibilityNodeInfo?
        synchronized(scrollSourceLock) {
            previous = latestScrollSource
            latestScrollSource = newNode
        }
        if (previous != null && previous !== newNode) {
            @Suppress("DEPRECATION")
            runCatching { previous.recycle() }
        }
    }

    private fun takeLatestScrollSource(): AccessibilityNodeInfo? {
        synchronized(scrollSourceLock) {
            val node = latestScrollSource
            latestScrollSource = null
            return node
        }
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

        if (fastScroll) {
            val scrollSrc = takeLatestScrollSource()
            if (scrollSrc != null) {
                val srcRoot = try {
                    AccessibilityNodeMapper.mapTree(
                        scrollSrc,
                        maxNodes = AccessibilityNodeMapper.SCROLL_SOURCE_MAX_NODES,
                        maxDepth = AccessibilityNodeMapper.SCROLL_SOURCE_MAX_DEPTH
                    )
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { scrollSrc.recycle() }
                }
                if (srcRoot != null) {
                    val srcPosts = adapter.extractVisiblePosts(srcRoot, metrics.widthPixels, metrics.heightPixels)
                    val srcCardBounds = adapter.extractVisibleCardBounds(srcRoot, metrics.widthPixels, metrics.heightPixels)
                    if (srcPosts.isNotEmpty() || srcCardBounds.isNotEmpty()) {
                        val srcRes = ExtractionResult(
                            posts = srcPosts,
                            cardBounds = srcCardBounds,
                            screenHeight = metrics.heightPixels,
                            windowAvailable = true,
                            snapshotShiftY = shiftBefore,
                            snapshotAtMs = snapshotAtMs
                        )
                        if (srcPosts.isNotEmpty()) {
                            lastValidExtraction = srcRes
                        }
                        return srcRes
                    }
                }
            }
        }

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
        val result = ExtractionResult(
            posts = posts,
            cardBounds = cardBounds,
            screenHeight = metrics.heightPixels,
            windowAvailable = true,
            snapshotShiftY = shiftBefore,
            snapshotAtMs = snapshotAtMs
        )
        if (posts.isNotEmpty()) {
            lastValidExtraction = result
        }
        return result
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
        pkg: String,
        intervalMs: Long
    ) {
        activeScrollTrackIntervalMs = if (pendingScrollTrack) {
            minOf(activeScrollTrackIntervalMs, intervalMs)
        } else {
            intervalMs
        }
        pendingScrollTrack = true
        if (scrollTrackJob?.isActive == true) return
        scrollTrackJob = serviceScope.launch {
            while (pendingScrollTrack && activePackage == pkg) {
                val interval = activeScrollTrackIntervalMs
                val elapsed = System.currentTimeMillis() - lastScrollTrackAtMs
                val waitMs = if (elapsed >= interval) 0L else (interval - elapsed).coerceAtLeast(1L)
                if (waitMs > 0L) delay(waitMs)
                if (activePackage != pkg) break
                pendingScrollTrack = false
                activeScrollTrackIntervalMs = DIRECT_DELTA_DISCOVERY_INTERVAL_MS
                lastScrollTrackAtMs = System.currentTimeMillis()
                performLiveScrollTrack(
                    adapter,
                    pkg,
                    settingsRepo.getCurrent(),
                    fastScroll = true,
                    snapToExact = false
                )
            }
        }
    }

    private suspend fun performLiveScrollTrack(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings,
        fastScroll: Boolean,
        snapToExact: Boolean
    ) {
        val loaded = withContext(treeReadDispatcher) {
            val raw = extractPostsForPackage(adapter, pkg, refreshRoot = false, fastScroll = fastScroll)
            if (!raw.windowAvailable) return@withContext null
            val comp = raw.compensatedToCurrentScroll()
            if (comp.posts.isEmpty()) return@withContext null
            val (instant, _) = resolveInstantWithMemory(comp.posts, settings)
            comp to instant
        } ?: return
        if (activePackage != pkg) return
        val (extraction, fastVerdicts) = loaded
        consecutiveEmptyExtractions = 0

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
            animateNew = false,
            snapToExact = snapToExact
        )
    }

    private fun scheduleScrollScan(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings,
        velocityPxPerMs: Float
    ) {
        val now = System.currentTimeMillis()
        if (scanJob?.isActive == true &&
            (now - lastScanDispatchedAtMs) >= MAX_SCROLL_SCAN_STARVATION_MS &&
            abs(velocityPxPerMs) <= 2.4f
        ) {
            // Allow mid-scroll LLM batch to dispatch instead of starving indefinitely on long flings
            return
        }
        scheduleScan(adapter, pkg, settings, forceReset = true)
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
        lastScanDispatchedAtMs = System.currentTimeMillis()
        val stage1 = withContext(treeReadDispatcher) {
            val rawExtraction = extractPostsForPackage(adapter, pkg, refreshRoot = refreshRoot)
            if (!rawExtraction.windowAvailable) return@withContext null
            val extraction = rawExtraction.compensatedToCurrentScroll()
            if (extraction.posts.isEmpty()) {
                return@withContext Triple(extraction, emptyMap<String, FilterVerdict>(), emptyList<ExtractedPost>())
            }
            val (instant, pending) = resolveInstantWithMemory(extraction.posts, settings)
            Triple(extraction, instant, pending)
        }
        lastScanFinishedAtMs = System.currentTimeMillis()
        if (activePackage != pkg || stage1 == null) return

        val (extraction, instantVerdicts, pendingForLlm) = stage1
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
        // Deduplicate by both postIdHash and stableOverlayKey so scrolling cards don't double-bill!
        val addedHashes = ArrayList<String>()
        val addedKeys = ArrayList<String>()
        val toQuery = pendingForLlm.filter { post ->
            if (memoryCache.getForPost(post) != null) return@filter false
            if (!inFlightHashes.add(post.postIdHash)) return@filter false
            val overlayKey = VerdictMemoryCache.stableOverlayKey(post)
            if (!inFlightOverlayKeys.add(overlayKey)) {
                inFlightHashes.remove(post.postIdHash)
                return@filter false
            }
            addedHashes.add(post.postIdHash)
            addedKeys.add(overlayKey)
            true
        }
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

                        // 0ms immediate paint from latest cached extraction + RAM memoryCache
                        val quickComp = lastValidExtraction?.compensatedToCurrentScroll()
                        if (quickComp != null && quickComp.posts.isNotEmpty()) {
                            val quickVerdicts = LinkedHashMap<String, FilterVerdict>()
                            for (p in quickComp.posts) {
                                memoryCache.getForPost(p)?.let { quickVerdicts[p.postIdHash] = it }
                                    ?: merged[p.postIdHash]?.let { quickVerdicts[p.postIdHash] = it }
                            }
                            renderOverlays(
                                platform = adapter.platform,
                                posts = quickComp.posts,
                                verdicts = quickVerdicts,
                                settings = latestSettings,
                                screenHeight = quickComp.screenHeight,
                                cardBounds = quickComp.cardBounds,
                                animateNew = true,
                                appliedDriftPx = quickComp.appliedDriftPx,
                                snapshotAtMs = quickComp.snapshotAtMs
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

                        // Follow-up full sync only when not actively mid-scroll
                        if (System.currentTimeMillis() - lastDirectDeltaScrollAtMs > 140L) {
                            val refreshed = withContext(treeReadDispatcher) {
                                val latestRaw = extractPostsForPackage(adapter, pkg, refreshRoot = true)
                                if (!latestRaw.windowAvailable) return@withContext null
                                val comp = latestRaw.compensatedToCurrentScroll()
                                if (comp.posts.isEmpty()) return@withContext null
                                val (latestInstant, _) = resolveInstantWithMemory(comp.posts, latestSettings)
                                comp to latestInstant
                            }
                            if (activePackage == pkg && refreshed != null) {
                                val (latestExtraction, latestInstant) = refreshed
                                consecutiveEmptyExtractions = 0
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
                            }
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
                    addedHashes.forEach { inFlightHashes.remove(it) }
                    addedKeys.forEach { inFlightOverlayKeys.remove(it) }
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
                                        val latestComp = lastValidExtraction?.compensatedToCurrentScroll()
                                        if (latestComp != null && latestComp.posts.isNotEmpty()) {
                                            val quickVerdicts = LinkedHashMap<String, FilterVerdict>()
                                            for (p in latestComp.posts) {
                                                memoryCache.getForPost(p)?.let { quickVerdicts[p.postIdHash] = it }
                                                    ?: merged[p.postIdHash]?.let { quickVerdicts[p.postIdHash] = it }
                                            }
                                            renderOverlays(
                                                platform = post.platform,
                                                posts = latestComp.posts,
                                                verdicts = quickVerdicts,
                                                settings = settings,
                                                screenHeight = latestComp.screenHeight,
                                                cardBounds = latestComp.cardBounds,
                                                appliedDriftPx = latestComp.appliedDriftPx,
                                                snapshotAtMs = latestComp.snapshotAtMs
                                            )
                                        } else {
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
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenStateReceiver) }
            receiverRegistered = false
        }
        pendingScrollTrack = false
        lastValidExtraction = null
        replaceLatestScrollSource(null)
        scanJob?.cancel()
        scrollTrackJob?.cancel()
        postScrollSnapJob?.cancel()
        refreshWatchdogJob?.cancel()
        spatialTracker.clear()
        scrollDeltaTracker.reset()
        memoryCache.clear()
        inFlightOverlayKeys.clear()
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
        private const val SCAN_DEBOUNCE_MS = 95L
        private const val MIN_CONTENT_SCAN_INTERVAL_MS = 360L
        private const val MAX_SCROLL_SCAN_STARVATION_MS = 480L
        private const val FALLBACK_SCROLL_TRACK_INTERVAL_MS = 12L
        private const val DIRECT_DELTA_DISCOVERY_INTERVAL_MS = 110L
        private const val POST_SCROLL_SNAP_MS = 48L
        private const val REFRESH_WATCHDOG_FIRST_MS = 850L
        private const val REFRESH_WATCHDOG_SECOND_DELTA_MS = 1100L
        private const val LLM_RETRY_DELAY_MS = 1200L

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()
    }
}
