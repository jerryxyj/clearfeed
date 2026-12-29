package io.github.clearfeed.service

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterVerdict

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

    fun putAll(posts: List<ExtractedPost>, verdicts: Map<String, FilterVerdict>) {
        if (verdicts.isEmpty()) return
        val postsByHash = posts.associateBy { it.postIdHash }
        synchronized(lock) {
            for ((hash, verdict) in verdicts) {
                byHash[hash] = verdict
                val post = postsByHash[hash] ?: continue
                contentKey(post)?.let { ck -> byContent[ck] = verdict }
            }
        }
    }

    fun putVerdict(post: ExtractedPost, verdict: FilterVerdict) {
        synchronized(lock) {
            byHash[post.postIdHash] = verdict
            byHash[verdict.postIdHash] = verdict
            contentKey(post)?.let { ck -> byContent[ck] = verdict }
        }
    }

    fun getForPost(post: ExtractedPost): FilterVerdict? {
        synchronized(lock) {
            val exact = byHash[post.postIdHash]
            if (exact != null) return exact
            val ck = contentKey(post) ?: return null
            val byText = byContent[ck] ?: return null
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

        fun stableOverlayKey(post: ExtractedPost): String {
            return contentKey(post) ?: "${post.platform.name}|${post.postIdHash}"
        }
    }
}
