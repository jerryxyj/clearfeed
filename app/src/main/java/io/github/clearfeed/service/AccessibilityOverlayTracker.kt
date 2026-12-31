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
        isWindowStateChanged: Boolean,
        isScreenLockedOrCovered: Boolean = false
    ): PackageEventDecision {
        if (isScreenLockedOrCovered) {
            return PackageEventDecision.CLEAR_ON_APP_EXIT
        }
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
        var updatedAtMs: Long,
        var lastMeasuredTop: Int,
        var lastMeasuredAtMs: Long
    )

    private val lock = Any()
    private val tracksByKey = LinkedHashMap<String, ActiveTrack>()

    @Volatile
    var lastObservedShiftPx: Int = 0
        private set

    @Volatile
    var lastObservedDtMs: Long = 0L
        private set

    fun reconcile(
        platform: SocialPlatform,
        allExtractedPosts: List<ExtractedPost>,
        matchedPairs: List<Pair<ExtractedPost, FilterVerdict>>,
        rawCardBounds: List<NodeBounds>,
        screenHeight: Int,
        nowMs: Long = System.currentTimeMillis(),
        appliedDriftPx: Int = 0,
        snapshotAtMs: Long = nowMs
    ): List<Pair<ExtractedPost, FilterVerdict>> {
        synchronized(lock) {
            var observedShift = 0
            var observedDt = 0L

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
                    if (!occupied[i] && isSameCardBounds(post.rawBounds, rawCardBounds[i])) {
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
                    val maxHeightDiff = max(160, (track.bounds.height * 0.42f).toInt())
                    if (abs(candidate.height - track.bounds.height) > maxHeightDiff) {
                        continue
                    }
                    // Prevent jumping across card boundaries onto the next/previous card in the same column
                    if (candidate.top >= track.bounds.bottom - 24 || candidate.bottom <= track.bounds.top + 24) {
                        if (min(abs(candidate.top - track.bounds.top), abs(candidate.bottom - track.bounds.bottom)) > 140) {
                            continue
                        }
                    }
                    val dyTop = abs(candidate.top - track.bounds.top)
                    val dyBottom = abs(candidate.bottom - track.bounds.bottom)
                    val shift = max(dyTop, dyBottom)
                    if (shift <= maxVerticalShift && shift < bestShift) {
                        bestShift = shift
                        bestIndex = i
                    }
                }

                if (bestIndex >= 0) {
                    val matchedBounds = rawCardBounds[bestIndex]
                    occupied[bestIndex] = true
                    val uncompensatedNewTop = matchedBounds.top - appliedDriftPx
                    if (observedDt == 0L && snapshotAtMs > track.lastMeasuredAtMs) {
                        val dt = snapshotAtMs - track.lastMeasuredAtMs
                        if (dt in 4L..180L) {
                            observedShift = uncompensatedNewTop - track.lastMeasuredTop
                            observedDt = dt
                        }
                    }
                    track.bounds = matchedBounds
                    track.updatedAtMs = nowMs
                    track.lastMeasuredTop = uncompensatedNewTop
                    track.lastMeasuredAtMs = snapshotAtMs
                    result.add(track.post.copy(bounds = matchedBounds, rawBounds = matchedBounds) to track.verdict)
                } else {
                    staleIterator.remove()
                }
            }

            for ((post, verdict) in matchedPairs) {
                if (!verdict.category.isFlagged) continue
                val key = VerdictMemoryCache.stableOverlayKey(post)
                val newRawBounds = post.rawBounds
                val uncompensatedNewTop = newRawBounds.top - appliedDriftPx
                val prevTrack = tracksByKey[key]
                if (observedDt == 0L && prevTrack != null && snapshotAtMs > prevTrack.lastMeasuredAtMs) {
                    val dt = snapshotAtMs - prevTrack.lastMeasuredAtMs
                    if (dt in 4L..180L) {
                        observedShift = uncompensatedNewTop - prevTrack.lastMeasuredTop
                        observedDt = dt
                    }
                }
                tracksByKey[key] = ActiveTrack(
                    key = key,
                    platform = platform,
                    post = post,
                    verdict = verdict,
                    bounds = newRawBounds,
                    updatedAtMs = nowMs,
                    lastMeasuredTop = uncompensatedNewTop,
                    lastMeasuredAtMs = snapshotAtMs
                )
            }

            lastObservedShiftPx = observedShift
            lastObservedDtMs = observedDt
            return result
        }
    }

    fun clear() {
        synchronized(lock) {
            tracksByKey.clear()
            lastObservedShiftPx = 0
            lastObservedDtMs = 0L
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

    @Volatile
    var velocityPxPerMs: Float = 0f
        private set

    @Volatile
    var lastMotionAtMs: Long = 0L
        private set

    @Volatile
    var lastDeliveryLagMs: Long = 0L
        private set

    private var lastScrollY: Int = -1
    private var lastSourceTag: String = ""
    private var lastEventAtMs: Long = 0L
    private var lastDeltaEventAtMs: Long = 0L
    private var lastSampleEventTimeMs: Long = 0L

    fun onScrollEvent(
        scrollDeltaX: Int,
        scrollDeltaY: Int,
        scrollY: Int,
        maxScrollY: Int,
        className: String,
        screenHeight: Int,
        nowMs: Long = System.currentTimeMillis(),
        eventTimeMs: Long = nowMs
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
                    updateVelocityLocked(
                        screenShift = screenShift,
                        prevSampleTimeMs = lastSampleEventTimeMs,
                        sampleTimeMs = eventTimeMs,
                        nowMs = nowMs
                    )
                    cumulativeShiftY += screenShift
                    lastScrollY = scrollY
                    lastSourceTag = className
                    lastEventAtMs = nowMs
                    lastDeltaEventAtMs = nowMs
                    lastMotionAtMs = nowMs
                    return screenShift
                }
                return 0
            }

            if (scrollY >= 0) {
                val prevSampleTimeMs = if (lastSampleEventTimeMs > 0L) lastSampleEventTimeMs else lastEventAtMs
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
                    updateVelocityLocked(
                        screenShift = screenShift,
                        prevSampleTimeMs = prevSampleTimeMs,
                        sampleTimeMs = eventTimeMs,
                        nowMs = nowMs
                    )
                    cumulativeShiftY += screenShift
                    lastDeltaEventAtMs = nowMs
                    lastMotionAtMs = nowMs
                    return screenShift
                }
            }
            return 0
        }
    }

    private fun updateVelocityLocked(
        screenShift: Int,
        prevSampleTimeMs: Long,
        sampleTimeMs: Long,
        nowMs: Long
    ) {
        val gap = sampleTimeMs - prevSampleTimeMs
        val dt = if (prevSampleTimeMs > 0L && gap in 1L..120L) gap.coerceAtLeast(4L) else 10L
        val inst = (screenShift.toFloat() / dt.toFloat()).coerceIn(-MAX_VELOCITY_PX_PER_MS, MAX_VELOCITY_PX_PER_MS)
        velocityPxPerMs = if (lastMotionAtMs == 0L || nowMs - lastMotionAtMs > 80L || velocityPxPerMs * inst < 0f) {
            inst * 0.90f
        } else {
            velocityPxPerMs * 0.35f + inst * 0.65f
        }
        lastDeliveryLagMs = (nowMs - sampleTimeMs).coerceIn(0L, 24L)
        lastSampleEventTimeMs = sampleTimeMs
    }

    fun recommendedLeadMs(): Float {
        return (11f + lastDeliveryLagMs.toFloat()).coerceIn(12f, 26f)
    }

    fun recordMeasuredCardShift(
        dyPx: Int,
        dtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (dtMs !in 4L..180L) return false
        synchronized(lock) {
            if (abs(dyPx) <= 1 && dtMs >= 12L) {
                if (lastDeltaEventAtMs == 0L || nowMs - lastDeltaEventAtMs >= 12L) {
                    velocityPxPerMs = 0f
                    lastMotionAtMs = 0L
                    return true
                }
                return false
            }
            if (lastDeltaEventAtMs > 0L && nowMs - lastDeltaEventAtMs <= DIRECT_DELTA_FRESH_MS) {
                return false
            }
            val inst = (dyPx.toFloat() / dtMs.coerceAtLeast(4L).toFloat())
                .coerceIn(-MAX_VELOCITY_PX_PER_MS, MAX_VELOCITY_PX_PER_MS)
            if (abs(inst) > MAX_VELOCITY_PX_PER_MS * 0.95f && abs(dyPx) > 900) {
                return false
            }
            velocityPxPerMs = if (lastMotionAtMs == 0L || nowMs - lastMotionAtMs > 80L || velocityPxPerMs * inst < 0f) {
                inst * 0.75f
            } else {
                velocityPxPerMs * 0.42f + inst * 0.58f
            }
            lastMotionAtMs = nowMs
            return true
        }
    }

    fun currentVelocityPxPerMs(nowMs: Long = System.currentTimeMillis()): Float {
        return if (lastMotionAtMs > 0L && nowMs - lastMotionAtMs <= ACTIVE_VELOCITY_WINDOW_MS) {
            velocityPxPerMs
        } else {
            0f
        }
    }

    fun computeLeadOffsetPx(
        nowMs: Long = System.currentTimeMillis(),
        leadMs: Float = 14f,
        maxLeadPx: Int = 36
    ): Int {
        val v = currentVelocityPxPerMs(nowMs)
        return (v * leadMs).toInt().coerceIn(-maxLeadPx, maxLeadPx)
    }

    fun stopVelocity() {
        synchronized(lock) {
            velocityPxPerMs = 0f
            lastMotionAtMs = 0L
        }
    }

    fun reset() {
        synchronized(lock) {
            lastScrollY = -1
            lastSourceTag = ""
            lastEventAtMs = 0L
            lastDeltaEventAtMs = 0L
            lastSampleEventTimeMs = 0L
            lastDeliveryLagMs = 0L
            velocityPxPerMs = 0f
            lastMotionAtMs = 0L
        }
    }

    companion object {
        const val MAX_VELOCITY_PX_PER_MS = 4.5f
        const val ACTIVE_VELOCITY_WINDOW_MS = 48L
        const val DIRECT_DELTA_FRESH_MS = 34L
    }
}
