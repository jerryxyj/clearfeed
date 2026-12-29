package io.github.clearfeed.web

import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import io.github.clearfeed.data.SettingsRepository
import io.github.clearfeed.data.VerdictCacheDatabase
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.LlmProvider
import io.github.clearfeed.model.SocialPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Collections

class WebFilterBridge(
    private val webViewProvider: () -> WebView?,
    private val urlProvider: () -> String,
    private val filterPipeline: FilterPipeline,
    private val settingsRepository: SettingsRepository,
    private val verdictDb: VerdictCacheDatabase,
    private val scope: CoroutineScope,
    private val onEvaluatingChange: (Boolean) -> Unit,
    private val onFlaggedItem: (FilterVerdict) -> Unit,
    private val onPageScannedDelta: (Int) -> Unit,
    private val onPageFlaggedDelta: (Int) -> Unit,
    private val onError: (String) -> Unit,
    private val imageFetcher: WebImageFetcher = WebImageFetcher(),
    private val userAgentProvider: () -> String? = { null }
) {
    private val inFlightDomIds = Collections.synchronizedSet(HashSet<String>())
    private val countedScannedHashes = Collections.synchronizedSet(HashSet<String>())
    private val countedFlaggedHashes = Collections.synchronizedSet(HashSet<String>())

    @JavascriptInterface
    fun submitBatch(rawJson: String) {
        val settings = settingsRepository.getCurrent()
        if (settings.anchoredOverlayMode == AnchoredOverlayMode.OFF) return

        val pageUrl = urlProvider()
        val pairs = WebBridgeProtocol.parseIncomingBatch(rawJson, pageUrl)
            .filter { (domId, _) -> inFlightDomIds.add(domId) }
        if (pairs.isEmpty()) return

        val host = pageUrl.substringAfter("://", "").substringBefore("/").ifBlank { "unknown" }
        Log.d(TAG, "submitBatch host=$host count=${pairs.size}")

        val domIdsByHash = HashMap<String, MutableList<String>>()
        var newScannedCount = 0
        for ((domId, post) in pairs) {
            domIdsByHash.getOrPut(post.postIdHash) { mutableListOf() }.add(domId)
            if (countedScannedHashes.add(post.postIdHash)) {
                newScannedCount++
            }
        }
        if (newScannedCount > 0) {
            scope.launch(Dispatchers.Main.immediate) { onPageScannedDelta(newScannedCount) }
        }
        val posts = pairs.map { it.second }

        scope.launch(Dispatchers.IO) {
            try {
                // Stage 1: instant cache + L1 local rules
                val (instantMap, pendingForLlm) = filterPipeline.evaluateLocalAndCache(posts, settings)
                Log.d(TAG, "stage1 instant=${instantMap.size} pendingLlm=${pendingForLlm.size}")
                if (instantMap.isNotEmpty()) {
                    pushVerdicts(instantMap, domIdsByHash, settings)
                }

                // Stage 2: optional multimodal vision for image-heavy short posts (Gemini only) + L2 text batch
                if (pendingForLlm.isNotEmpty() && settings.hasActiveApiKey()) {
                    scope.launch(Dispatchers.Main.immediate) { onEvaluatingChange(true) }

                    val canUseVision = settings.enableBrowserVision && settings.llmProvider == LlmProvider.GEMINI
                    val visionCandidates = if (canUseVision) {
                        pendingForLlm.filter {
                            it.platform != SocialPlatform.XIAOHONGSHU &&
                                it.isImageHeavyShortText &&
                                !it.imageUrl.isNullOrBlank()
                        }.take(MAX_VISION_PER_BATCH)
                    } else {
                        emptyList()
                    }
                    val visionIds = visionCandidates.map { it.postIdHash }.toSet()
                    val textPending = pendingForLlm.filter { it.postIdHash !in visionIds }.toMutableList()

                    if (visionCandidates.isNotEmpty()) {
                        val ua = userAgentProvider()
                        val visionResults = coroutineScope {
                            visionCandidates.map { post ->
                                async {
                                    val jpeg = post.imageUrl?.let { imgUrl ->
                                        val cookie = runCatching {
                                            CookieManager.getInstance()?.getCookie(imgUrl)
                                        }.getOrNull()
                                        imageFetcher.fetchThumbnailJpeg(imgUrl, pageUrl, ua, cookie)
                                    }
                                    if (jpeg == null) {
                                        post to null
                                    } else {
                                        val res = filterPipeline.evaluateWithScreenshot(post, jpeg, settings)
                                        post to res
                                    }
                                }
                            }.awaitAll()
                        }

                        val visionVerdicts = LinkedHashMap<String, FilterVerdict>()
                        for ((post, outcome) in visionResults) {
                            val verdict = outcome?.getOrNull()
                            if (verdict != null) {
                                visionVerdicts[post.postIdHash] = verdict
                            } else {
                                textPending.add(post)
                            }
                        }
                        if (visionVerdicts.isNotEmpty()) {
                            Log.d(TAG, "stage2 vision=${visionVerdicts.size} fallbackText=${textPending.size}")
                            pushVerdicts(visionVerdicts, domIdsByHash, settings)
                        }
                    }

                    if (textPending.isNotEmpty()) {
                        val result = filterPipeline.evaluatePosts(textPending, settings)
                        val flaggedCount = result.verdicts.values.count { it.category.isFlagged }
                        Log.d(TAG, "stage2 verdicts=${result.verdicts.size} flagged=$flaggedCount err=${result.lastError}")
                        if (result.verdicts.isNotEmpty()) {
                            pushVerdicts(result.verdicts, domIdsByHash, settings)
                        }
                        result.lastError?.let { msg ->
                            scope.launch(Dispatchers.Main.immediate) { onError(msg) }
                        }
                    }
                }
            } finally {
                pairs.forEach { (domId, _) -> inFlightDomIds.remove(domId) }
                scope.launch(Dispatchers.Main.immediate) { onEvaluatingChange(false) }
            }
        }
    }

    @JavascriptInterface
    fun requestFactCheck(domId: String, rawPostJson: String) {
        val pageUrl = urlProvider()
        val parsed = WebBridgeProtocol.parseSinglePost(rawPostJson, pageUrl) ?: return
        val settings = settingsRepository.getCurrent()
        val isZh = settings.appLanguage.isChinese()

        val loadingJson = WebBridgeProtocol.formatFactCheckLoadingJson(domId, isZh)
        evaluateJs("window.__clearFeedApplyFactCheck && window.__clearFeedApplyFactCheck($loadingJson);")

        scope.launch(Dispatchers.IO) {
            val result = filterPipeline.factCheck(parsed.second, settings)
            val payloadJson = WebBridgeProtocol.formatFactCheckJson(domId, result, isZh)
            evaluateJs("window.__clearFeedApplyFactCheck && window.__clearFeedApplyFactCheck($payloadJson);")
        }
    }

    @JavascriptInterface
    fun whitelistPost(postIdHash: String) {
        if (postIdHash.isBlank()) return
        scope.launch(Dispatchers.IO) {
            verdictDb.markWhitelisted(postIdHash)
        }
    }

    fun resetPageCounters() {
        countedScannedHashes.clear()
        countedFlaggedHashes.clear()
        inFlightDomIds.clear()
    }

    private fun pushVerdicts(
        verdictsByHash: Map<String, FilterVerdict>,
        domIdsByHash: Map<String, List<String>>,
        settings: io.github.clearfeed.model.AppSettings
    ) {
        val resolvedPairs = ArrayList<Pair<String, FilterVerdict>>()
        var newFlaggedCount = 0
        var latestFlagged: FilterVerdict? = null

        for ((hash, verdict) in verdictsByHash) {
            val domIds = domIdsByHash[hash] ?: continue
            for (domId in domIds) {
                resolvedPairs.add(domId to verdict)
            }
            if (verdict.category.isFlagged &&
                verdict.confidence >= settings.confidenceThreshold &&
                countedFlaggedHashes.add(hash)
            ) {
                newFlaggedCount++
                latestFlagged = verdict
            }
        }

        if (resolvedPairs.isEmpty()) return
        val jsonArray = WebBridgeProtocol.formatVerdictsJson(resolvedPairs, settings)
        evaluateJs("window.__clearFeedApplyVerdicts && window.__clearFeedApplyVerdicts($jsonArray);")

        if (newFlaggedCount > 0) {
            scope.launch(Dispatchers.Main.immediate) {
                onPageFlaggedDelta(newFlaggedCount)
                latestFlagged?.let(onFlaggedItem)
            }
        }
    }

    private fun evaluateJs(script: String) {
        scope.launch(Dispatchers.Main.immediate) {
            webViewProvider()?.evaluateJavascript(script, null)
        }
    }

    companion object {
        private const val TAG = "ClearFeedWeb"
        private const val MAX_VISION_PER_BATCH = 2
    }
}
