package io.github.clearfeed.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import io.github.clearfeed.data.SettingsRepository
import io.github.clearfeed.data.VerdictCacheDatabase
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.overlay.OverlayController
import io.github.clearfeed.parser.AccessibilityNodeMapper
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
    )

    private var activePackage: String = ""
    private var scanJob: Job? = null
    private val inFlightHashes = Collections.synchronizedSet(HashSet<String>())
    private var lastAutoSwipeTimeMs: Long = 0L
    private var lastTopCapsulePostHash: String = ""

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
        if (adapter == null) {
            if (activePackage != pkg) {
                activePackage = pkg
                scanJob?.cancel()
                overlayController.clearAll()
            }
            return
        }

        activePackage = pkg

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // Immediately hide anchored overlays while scrolling to eliminate ghosting/lag
                overlayController.clearAnchoredOverlays()
                scheduleDebouncedScan(adapter, pkg, settings)
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                scheduleDebouncedScan(adapter, pkg, settings)
            }
        }
    }

    private fun scheduleDebouncedScan(
        adapter: PlatformAdapter,
        pkg: String,
        settings: AppSettings
    ) {
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            delay(SCAN_DEBOUNCE_MS)
            val rootInfo = rootInActiveWindow ?: return@launch
            val uiRoot = try {
                AccessibilityNodeMapper.mapTree(rootInfo)
            } finally {
                @Suppress("DEPRECATION")
                runCatching { rootInfo.recycle() }
            } ?: return@launch

            val metrics = resources.displayMetrics
            val posts = adapter.extractVisiblePosts(uiRoot, metrics.widthPixels, metrics.heightPixels)
            if (posts.isEmpty()) {
                overlayController.clearAnchoredOverlays()
                return@launch
            }

            // Stage 1: instant cache + L1 rule evaluation
            val (instantVerdicts, pendingForLlm) = filterPipeline.evaluateLocalAndCache(posts, settings)
            if (activePackage != pkg) return@launch

            if (instantVerdicts.isNotEmpty()) {
                renderOverlays(posts, instantVerdicts, settings, metrics.heightPixels)
            }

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
                    captureAndClassifyImage(shortImagePost, pkg, settings, posts, instantVerdicts, metrics.heightPixels)
                }
            }

            // Stage 3: batched L2 LLM evaluation on uncached posts
            val toQuery = pendingForLlm.filter { inFlightHashes.add(it.postIdHash) }
            if (toQuery.isNotEmpty() && settings.hasActiveApiKey()) {
                launch(Dispatchers.IO) {
                    try {
                        val result = filterPipeline.evaluatePosts(toQuery, settings)
                        val merged = LinkedHashMap<String, FilterVerdict>(instantVerdicts)
                        merged.putAll(result.verdicts)
                        launch(Dispatchers.Main.immediate) {
                            if (activePackage == pkg) {
                                renderOverlays(posts, merged, settings, metrics.heightPixels)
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
        posts: List<ExtractedPost>,
        verdicts: Map<String, FilterVerdict>,
        settings: AppSettings,
        screenHeight: Int
    ) {
        val paired = posts.mapNotNull { post ->
            val v = verdicts[post.postIdHash] ?: return@mapNotNull null
            post to v
        }

        overlayController.showAnchoredOverlays(paired, settings, screenHeight)

        // Pick highest-priority flagged item for the Top Dynamic-Island Capsule
        val topCandidate = paired
            .filter { (_, v) -> v.category.isFlagged && v.confidence >= settings.confidenceThreshold }
            .maxByOrNull { (_, v) ->
                val severity = if (v.category == FilterCategory.SUSPECTED_MISINFO) 2f else 1f
                severity + v.confidence
            }

        if (topCandidate != null) {
            val (post, verdict) = topCandidate
            if (post.postIdHash != lastTopCapsulePostHash ||
                post.screenContext == ScreenContext.POST_DETAIL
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
                                val merged = LinkedHashMap<String, FilterVerdict>(existingVerdicts)
                                merged[verdict.postIdHash] = verdict
                                launch(Dispatchers.Main.immediate) {
                                    if (activePackage == pkg) {
                                        renderOverlays(allPosts, merged, settings, screenHeight)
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
            if (pkg !in adapter.packageNames) return@firstOrNull false
            when (adapter.platform) {
                SocialPlatform.X -> settings.enableX
                SocialPlatform.XIAOHONGSHU -> settings.enableXiaohongshu
                SocialPlatform.SIMULATOR -> settings.enableSimulatorOverlay
            }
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
        if (::overlayController.isInitialized) {
            overlayController.clearAll()
        }
        serviceScope.cancel()
        screenshotExecutor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val SCAN_DEBOUNCE_MS = 220L

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()
    }
}
