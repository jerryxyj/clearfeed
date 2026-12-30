package io.github.clearfeed.service

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.SocialPlatform
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class PackageEventDecision {
    PROCESS_TARGET,
    IGNORE_NOISE,
    CLEAR_ON_APP_EXIT
}

object AccessibilityPackagePolicy {
    private val SYSTEM_NOISE_PACKAGES = setOf(
        "android",
        "com.android.systemui"
    )

    fun isSystemNoisePackage(pkg: String): Boolean {
        val lower = pkg.trim().lowercase()
        if (lower.isEmpty()) return true
        if (lower in SYSTEM_NOISE_PACKAGES) return true
        if (lower.startsWith("com.android.systemui.")) return true
        return lower.contains("inputmethod") ||
            lower.contains("keyboard") ||
            lower.contains("permissioncontroller")
    }

    fun decidePackageAction(
        eventPkg: String,
        selfPkg: String,
        activeMonitoredPkg: String,
        foregroundAppPkg: String?,
        isEventPkgMonitored: Boolean,
        isWindowStateChanged: Boolean
    ): PackageEventDecision {
        if (isSystemNoisePackage(eventPkg)) {
            return PackageEventDecision.IGNORE_NOISE
        }

        if (eventPkg == selfPkg) {
            return if (isEventPkgMonitored && foregroundAppPkg == selfPkg) {
                PackageEventDecision.PROCESS_TARGET
            } else {
                PackageEventDecision.IGNORE_NOISE
            }
        }

        if (isEventPkgMonitored) {
            if (foregroundAppPkg != null &&
                foregroundAppPkg != eventPkg &&
                activeMonitoredPkg == foregroundAppPkg
            ) {
                return PackageEventDecision.IGNORE_NOISE
            }
            return PackageEventDecision.PROCESS_TARGET
        }

        if (activeMonitoredPkg.isEmpty()) {
            return PackageEventDecision.IGNORE_NOISE
        }
        if (foregroundAppPkg != null && foregroundAppPkg == activeMonitoredPkg) {
            return PackageEventDecision.IGNORE_NOISE
        }
        if (foregroundAppPkg != null && foregroundAppPkg != activeMonitoredPkg) {
            return PackageEventDecision.CLEAR_ON_APP_EXIT
        }
        return if (isWindowStateChanged) {
            PackageEventDecision.CLEAR_ON_APP_EXIT
        } else {
            PackageEventDecision.IGNORE_NOISE
        }
    }
}

class VerdictMemoryCache(private val maxEntries: Int = 600) {
    private val lock = Any()
    private val byHash = object : LinkedHashMap<String, FilterVerdict>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FilterVerdict>?): Boolean {
            return size > maxEntries
        }
    }
    private val byContent = object : LinkedHashMap<String, FilterVerdict>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FilterVerdict>?): Boolean {
            return size > maxEntries
        }
    }
    private val byPrefix = object : LinkedHashMap<String, FilterVerdict>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FilterVerdict>?): Boolean {
            return size > maxEntries
        }
    }

    fun putAll(posts: List<ExtractedPost>, verdicts: Map<String, FilterVerdict>) {
        if (verdicts.isEmpty()) return
        val postsByHash = posts.associateBy { it.postIdHash }
        synchronized(lock) {
            for ((hash, verdict) in verdicts) {
                byHash[hash] = verdict
                val post = postsByHash[hash] ?: continue
                contentKey(post)?.let { ck -> byContent[ck] = verdict }
                prefixKey(post)?.let { pk -> byPrefix[pk] = verdict }
            }
        }
    }

    fun putVerdict(post: ExtractedPost, verdict: FilterVerdict) {
        synchronized(lock) {
            byHash[post.postIdHash] = verdict
            byHash[verdict.postIdHash] = verdict
            contentKey(post)?.let { ck -> byContent[ck] = verdict }
            prefixKey(post)?.let { pk -> byPrefix[pk] = verdict }
        }
    }

    fun getForPost(post: ExtractedPost): FilterVerdict? {
        synchronized(lock) {
            val exact = byHash[post.postIdHash]
            if (exact != null) return exact
            val ck = contentKey(post)
            val byText = ck?.let { byContent[it] } ?: prefixKey(post)?.let { byPrefix[it] } ?: return null
            return if (byText.postIdHash == post.postIdHash) {
                byText
            } else {
                byText.copy(postIdHash = post.postIdHash)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            byHash.clear()
            byContent.clear()
            byPrefix.clear()
        }
    }

    companion object {
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun normalizedContent(content: String): String {
            return content.trim().replace(WHITESPACE_REGEX, " ").take(80)
        }

        fun contentKey(post: ExtractedPost): String? {
            val norm = normalizedContent(post.content)
            if (norm.length < 6) return null
            return "${post.platform.name}|$norm"
        }

        fun prefixKey(post: ExtractedPost): String? {
            val norm = normalizedContent(post.content)
            if (norm.length < 12) return null
            return "${post.platform.name}|${norm.take(28).trim()}"
        }

        fun stableOverlayKey(post: ExtractedPost): String {
            return contentKey(post) ?: "${post.platform.name}|${post.postIdHash}"
        }
    }
}

class SpatialOverlayTracker(private val maxAgeMs: Long = 1400L) {
    private class ActiveTrack(
        val key: String,
        val platform: SocialPlatform,
        val post: ExtractedPost,
        val verdict: FilterVerdict,
        var bounds: NodeBounds,
        var updatedAtMs: Long
    )

    private val lock = Any()
    private val tracksByKey = LinkedHashMap<String, ActiveTrack>()

    fun reconcile(
        platform: SocialPlatform,
        allExtractedPosts: List<ExtractedPost>,
        matchedPairs: List<Pair<ExtractedPost, FilterVerdict>>,
        rawCardBounds: List<NodeBounds>,
        screenHeight: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<Pair<ExtractedPost, FilterVerdict>> {
        synchronized(lock) {
            val activeIterator = tracksByKey.entries.iterator()
            while (activeIterator.hasNext()) {
                val track = activeIterator.next().value
                if (track.platform != platform || nowMs - track.updatedAtMs > maxAgeMs) {
                    activeIterator.remove()
                }
            }

            val activeMatchedKeys = HashSet<String>(matchedPairs.size)
            for ((post, _) in matchedPairs) {
                activeMatchedKeys.add(VerdictMemoryCache.stableOverlayKey(post))
            }

            val occupied = BooleanArray(rawCardBounds.size)
            for (post in allExtractedPosts) {
                for (i in rawCardBounds.indices) {
                    if (!occupied[i] && isSameCardBounds(post.bounds, rawCardBounds[i])) {
                        occupied[i] = true
                    }
                }
            }

            val result = ArrayList<Pair<ExtractedPost, FilterVerdict>>(matchedPairs.size + tracksByKey.size)
            result.addAll(matchedPairs)

            val maxVerticalShift = (screenHeight * 0.30f).toInt().coerceAtLeast(160)
            val staleIterator = tracksByKey.entries.iterator()
            while (staleIterator.hasNext()) {
                val entry = staleIterator.next()
                val track = entry.value
                if (track.key in activeMatchedKeys || !track.verdict.category.isFlagged) continue

                var bestIndex = -1
                var bestShift = Int.MAX_VALUE
                for (i in rawCardBounds.indices) {
                    if (occupied[i]) continue
                    val candidate = rawCardBounds[i]
                    if (abs(candidate.left - track.bounds.left) > 36 ||
                        abs(candidate.right - track.bounds.right) > 36
                    ) {
                        continue
                    }
                    val dyTop = abs(candidate.top - track.bounds.top)
                    val dyBottom = abs(candidate.bottom - track.bounds.bottom)
                    val shift = min(dyTop, dyBottom)
                    if (shift <= maxVerticalShift && shift < bestShift) {
                        bestShift = shift
                        bestIndex = i
                    }
                }

                if (bestIndex >= 0) {
                    val matchedBounds = rawCardBounds[bestIndex]
                    occupied[bestIndex] = true
                    track.bounds = matchedBounds
                    track.updatedAtMs = nowMs
                    result.add(track.post.copy(bounds = matchedBounds) to track.verdict)
                } else {
                    staleIterator.remove()
                }
            }

            for ((post, verdict) in matchedPairs) {
                if (!verdict.category.isFlagged) continue
                val key = VerdictMemoryCache.stableOverlayKey(post)
                tracksByKey[key] = ActiveTrack(
                    key = key,
                    platform = platform,
                    post = post,
                    verdict = verdict,
                    bounds = post.bounds,
                    updatedAtMs = nowMs
                )
            }

            return result
        }
    }

    fun clear() {
        synchronized(lock) {
            tracksByKey.clear()
        }
    }

    fun shiftActiveTracks(dyPx: Int) {
        if (dyPx == 0) return
        synchronized(lock) {
            for (track in tracksByKey.values) {
                track.bounds = track.bounds.copy(
                    top = track.bounds.top + dyPx,
                    bottom = track.bounds.bottom + dyPx
                )
            }
        }
    }

    private fun isSameCardBounds(a: NodeBounds, b: NodeBounds): Boolean {
        val xOverlap = min(a.right, b.right) - max(a.left, b.left)
        val yOverlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (xOverlap <= 0 || yOverlap <= 0) return false
        val minW = min(a.width, b.width).coerceAtLeast(1)
        val minH = min(a.height, b.height).coerceAtLeast(1)
        return xOverlap >= minW * 0.60 && yOverlap >= minH * 0.55
    }
}

class ScrollDeltaTracker {
    private val lock = Any()

    @Volatile
    var cumulativeShiftY: Long = 0L
        private set

    private var lastScrollY: Int = -1
    private var lastSourceTag: String = ""
    private var lastEventAtMs: Long = 0L

    fun onScrollEvent(
        scrollDeltaX: Int,
        scrollDeltaY: Int,
        scrollY: Int,
        maxScrollY: Int,
        className: String,
        screenHeight: Int,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (className.contains("viewpager", ignoreCase = true)) {
            return 0
        }
        val maxJump = (screenHeight * 0.65f).toInt().coerceAtLeast(300)

        synchronized(lock) {
            // API 28+ scrollDeltaX/Y are both -1 when unset
            if (!(scrollDeltaX == -1 && scrollDeltaY == -1)) {
                if (abs(scrollDeltaX) > abs(scrollDeltaY) && abs(scrollDeltaX) > 8) {
                    return 0
                }
                if (scrollDeltaY != 0 && abs(scrollDeltaY) <= maxJump) {
                    val screenShift = -scrollDeltaY
                    cumulativeShiftY += screenShift
                    lastScrollY = scrollY
                    lastSourceTag = className
                    lastEventAtMs = nowMs
                    return screenShift
                }
                return 0
            }

            if (scrollY >= 0 && maxScrollY > 0) {
                val dy = if (className == lastSourceTag &&
                    lastScrollY >= 0 &&
                    nowMs - lastEventAtMs <= 280L
                ) {
                    scrollY - lastScrollY
                } else {
                    0
                }
                lastScrollY = scrollY
                lastSourceTag = className
                lastEventAtMs = nowMs
                if (dy != 0 && abs(dy) <= maxJump) {
                    val screenShift = -dy
                    cumulativeShiftY += screenShift
                    return screenShift
                }
            }
            return 0
        }
    }

    fun reset() {
        synchronized(lock) {
            lastScrollY = -1
            lastSourceTag = ""
            lastEventAtMs = 0L
        }
    }
}
