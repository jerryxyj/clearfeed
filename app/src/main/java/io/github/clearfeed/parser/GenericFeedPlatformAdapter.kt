package io.github.clearfeed.parser

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode
import io.github.clearfeed.model.computePostHash

class GenericFeedPlatformAdapter(
    override val platform: SocialPlatform,
    override val packageNames: Set<String>,
    private val defaultAuthor: String
) : PlatformAdapter {

    override fun extractVisibleCardBounds(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<NodeBounds> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()
        val clampTop = (screenHeight * 0.06f).toInt()
        val clampBottom = (screenHeight * 0.94f).toInt()
        return findCandidateRows(root, screenWidth, screenHeight)
            .filter { it.bounds.clampVertical(clampTop, clampBottom).height >= 48 }
            .map { it.bounds }
    }

    override fun extractVisiblePosts(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()

        val clampTop = (screenHeight * 0.06f).toInt()
        val clampBottom = (screenHeight * 0.94f).toInt()
        val candidateRows = findCandidateRows(root, screenWidth, screenHeight)

        val posts = ArrayList<ExtractedPost>()
        val seenHashes = HashSet<String>()

        for (row in candidateRows) {
            val viewIds = NodeTextUtils.collectViewIds(row)
            val deduped = NodeTextUtils.deduplicatePreserveOrder(
                NodeTextUtils.collectVisibleTexts(row, includeContentDesc = true)
            )
            val adHint = detectNativeAdMarker(deduped, viewIds)
            val hasNativeAdMarker = adHint != null

            val filtered = deduped.filter { seg ->
                !isNoiseToken(seg) && !isStandaloneAdToken(seg)
            }
            if (filtered.isEmpty() && !hasNativeAdMarker) continue

            val author: String
            val bodyParts: List<String>
            if (filtered.size == 1) {
                author = REDDIT_USER_REGEX.find(filtered[0])?.value
                    ?: INLINE_HANDLE_REGEX.find(filtered[0])?.value
                    ?: defaultAuthor
                bodyParts = filtered
            } else {
                author = extractAuthor(filtered)
                bodyParts = filtered.filter { it != author && !RELATIVE_TIME_REGEX.matches(it) }
            }

            val cleanBody = buildCleanBody(bodyParts)
            if (cleanBody.length < 8 && !hasNativeAdMarker) continue

            val clamped = row.bounds.clampVertical(clampTop, clampBottom)
            if (clamped.height < 48) continue

            val hash = computePostHash(platform, author, cleanBody.ifBlank { adHint ?: "ad" })
            if (!seenHashes.add(hash)) continue

            posts.add(
                ExtractedPost(
                    postIdHash = hash,
                    platform = platform,
                    screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                    author = author,
                    content = cleanBody.ifBlank { "(Promoted / 推广)" },
                    bounds = clamped,
                    hasNativeAdMarker = hasNativeAdMarker,
                    nativeAdHint = adHint,
                    rawBounds = row.bounds
                )
            )
        }
        return posts
    }

    private fun findCandidateRows(root: UiNode, screenWidth: Int, screenHeight: Int): List<UiNode> {
        val feedTop = (screenHeight * 0.06f).toInt()
        val feedBottom = (screenHeight * 0.94f).toInt()
        val minRowWidth = (screenWidth * 0.75f).toInt()
        val maxFallbackRowHeight = (screenHeight * 0.82f).toInt()
        val container = findMainFeedContainer(root, screenHeight) ?: root
        val directRows = container.children.filter { child ->
            child.bounds.width >= minRowWidth &&
                child.bounds.height >= 72 &&
                child.bounds.bottom > feedTop &&
                child.bounds.top < feedBottom
        }
        if (directRows.isNotEmpty()) return directRows
        val wideNodes = NodeTextUtils.findNodes(container) { node ->
            node !== container &&
                node.bounds.width >= minRowWidth &&
                node.bounds.height in 72..maxFallbackRowHeight &&
                node.bounds.bottom > feedTop &&
                node.bounds.top < feedBottom &&
                (node.text.isNotBlank() || node.contentDesc.isNotBlank() || node.children.isNotEmpty())
        }
        return wideNodes.filter { candidate ->
            wideNodes.none { other ->
                other !== candidate &&
                    other.bounds.left <= candidate.bounds.left &&
                    other.bounds.top <= candidate.bounds.top &&
                    other.bounds.right >= candidate.bounds.right &&
                    other.bounds.bottom >= candidate.bounds.bottom &&
                    (other.bounds.width.toLong() * other.bounds.height) > (candidate.bounds.width.toLong() * candidate.bounds.height)
            }
        }
    }

    private fun findMainFeedContainer(root: UiNode, screenHeight: Int): UiNode? {
        val candidates = NodeTextUtils.findNodes(root) { node ->
            val cls = node.className.lowercase()
            val isListLike = node.isScrollable || cls.contains("recyclerview") || cls.contains("listview")
            isListLike && node.bounds.height >= (screenHeight * 0.50f).toInt() && node.children.isNotEmpty()
        }
        return candidates.maxByOrNull { it.children.size * 1000 + it.bounds.height }
    }

    private fun detectNativeAdMarker(segments: List<String>, viewIds: List<String>): String? {
        if (viewIds.any {
                it.contains("promoted") ||
                    it.contains("ad_badge") ||
                    it.contains("ad_tag") ||
                    it.contains("sponsor")
            }
        ) {
            return "Promoted"
        }
        for (seg in segments) {
            if (isStandaloneAdToken(seg)) return seg
        }
        return null
    }

    private fun isStandaloneAdToken(text: String): Boolean {
        val normalized = text.trim().lowercase()
        return normalized in AD_TOKENS
    }

    private fun isNoiseToken(text: String): Boolean {
        val normalized = text.trim().lowercase()
        if (normalized.isEmpty()) return true
        if (normalized in NOISE_TOKENS) return true
        if (normalized == "live" || normalized == "直播中") return true
        if (NodeTextUtils.isMediaTimerToken(normalized)) return true
        if (METRIC_ONLY_REGEX.matches(normalized)) return true
        return false
    }

    private fun extractAuthor(segments: List<String>): String {
        val redditUser = segments.firstOrNull { seg -> REDDIT_USER_REGEX.matches(seg.trim()) }
        if (redditUser != null) return redditUser.trim()

        val handle = segments.firstOrNull { seg ->
            seg.startsWith("@") && seg.length in 2..36 && !seg.contains(" ")
        }
        if (handle != null) return handle

        return segments.firstOrNull { it.length in 2..36 && !RELATIVE_TIME_REGEX.matches(it) }
            ?: defaultAuthor
    }

    private fun buildCleanBody(parts: List<String>): String {
        if (parts.isEmpty()) return ""
        val meaningful = parts.filter { it.length >= 2 }.distinct()
        val filtered = meaningful.filterIndexed { idx, item ->
            meaningful.noneIndexed { otherIdx, other ->
                otherIdx != idx && other.length > item.length + 12 && other.contains(item)
            }
        }
        return filtered.joinToString("\n").take(600)
    }

    private inline fun <T> List<T>.noneIndexed(predicate: (Int, T) -> Boolean): Boolean {
        for (i in indices) {
            if (predicate(i, this[i])) return false
        }
        return true
    }

    companion object {
        private val AD_TOKENS = setOf(
            "promoted", "sponsored", "paid partnership", "ad",
            "广告", "品牌合作", "商业推广", "盐选推荐", "推广", "赞助"
        )
        private val NOISE_TOKENS = setOf(
            "share", "comment", "comments", "reply", "repost", "like", "save", "vote", "join",
            "follow", "following", "more", "award",
            "赞同", "反对", "评论", "分享", "收藏", "关注", "已关注", "更多", "点赞", "转发", "喜欢"
        )
        private val METRIC_ONLY_REGEX = Regex("^[\\d.,]+\\s*[kmbw万亿+]?$")
        private val REDDIT_USER_REGEX = Regex("^u/[a-zA-Z0-9_-]{2,30}$", RegexOption.IGNORE_CASE)
        private val INLINE_HANDLE_REGEX = Regex("@[a-zA-Z0-9_.-]{1,36}")
        private val RELATIVE_TIME_REGEX = Regex("^(·\\s*)?\\d+\\s*(s|m|h|d|w|mo|y|秒|分钟|小时|天|周|个月|年)(前)?$", RegexOption.IGNORE_CASE)

        fun defaultAdapters(): List<GenericFeedPlatformAdapter> = listOf(
            GenericFeedPlatformAdapter(
                platform = SocialPlatform.REDDIT,
                packageNames = setOf("com.reddit.frontpage"),
                defaultAuthor = "Reddit User"
            ),
            GenericFeedPlatformAdapter(
                platform = SocialPlatform.THREADS,
                packageNames = setOf("com.instagram.barcelona"),
                defaultAuthor = "Threads User"
            ),
            GenericFeedPlatformAdapter(
                platform = SocialPlatform.BLUESKY,
                packageNames = setOf("xyz.blueskyweb.app"),
                defaultAuthor = "Bluesky User"
            ),
            GenericFeedPlatformAdapter(
                platform = SocialPlatform.ZHIHU,
                packageNames = setOf("com.zhihu.android"),
                defaultAuthor = "知乎用户"
            )
        )
    }
}
