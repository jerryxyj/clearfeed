package io.github.clearfeed.parser

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode
import io.github.clearfeed.model.computePostHash

class XPlatformAdapter : PlatformAdapter {
    override val platform: SocialPlatform = SocialPlatform.X
    override val packageNames: Set<String> = setOf(
        "com.twitter.android",
        "com.twitter.android.lite"
    )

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
            val rawSegments = NodeTextUtils.collectVisibleTexts(row, includeContentDesc = true)
            val deduped = NodeTextUtils.deduplicatePreserveOrder(rawSegments)

            val adHint = detectNativeAdMarker(deduped, viewIds)
            val hasNativeAdMarker = adHint != null

            val filtered = deduped.filter { seg ->
                !isNoiseToken(seg) && !isStandaloneAdToken(seg)
            }
            if (filtered.isEmpty() && !hasNativeAdMarker) continue

            val author: String
            val bodyParts: List<String>
            if (filtered.size == 1) {
                author = INLINE_HANDLE_REGEX.find(filtered[0])?.value ?: "X 用户"
                bodyParts = filtered
            } else {
                author = extractAuthor(filtered)
                bodyParts = filtered.filter { seg ->
                    seg != author &&
                        !HANDLE_ONLY_REGEX.matches(seg) &&
                        !RELATIVE_TIME_REGEX.matches(seg)
                }
            }

            // Avoid duplicating a composite contentDesc line that already contains individual child texts.
            val cleanBody = buildCleanBody(bodyParts)
            if (cleanBody.length < 8 && !hasNativeAdMarker) continue

            val clampedBounds = row.bounds.clampVertical(clampTop, clampBottom)
            if (clampedBounds.height < 48) continue

            val hash = computePostHash(platform, author, cleanBody.ifBlank { adHint ?: "ad" })
            if (!seenHashes.add(hash)) continue

            posts.add(
                ExtractedPost(
                    postIdHash = hash,
                    platform = platform,
                    screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                    author = author,
                    content = cleanBody.ifBlank { "(官方推广内容)" },
                    bounds = clampedBounds,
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
        val container = findMainFeedContainer(root, screenHeight) ?: root
        val minRowWidth = (screenWidth * 0.75f).toInt()
        val maxFallbackRowHeight = (screenHeight * 0.82f).toInt()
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
            isListLike && node.bounds.height >= (screenHeight * 0.50f).toInt() && node.children.size >= 1
        }
        return candidates.maxByOrNull { it.children.size * 1000 + it.bounds.height }
    }

    private fun detectNativeAdMarker(segments: List<String>, viewIds: List<String>): String? {
        if (viewIds.any { it.contains("promoted") || it.contains("ad_badge") }) {
            return "Promoted"
        }
        for (seg in segments) {
            if (isStandaloneAdToken(seg)) return seg
            if (seg.contains("Promoted by", ignoreCase = true)) return "Promoted"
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
        if (normalized in ACTION_NOISE_TOKENS) return true
        if (normalized == "live" || normalized == "直播") return true
        if (NodeTextUtils.isMediaTimerToken(normalized)) return true
        if (METRIC_ONLY_REGEX.matches(normalized)) return true
        if (ACTION_WITH_COUNT_REGEX.matches(normalized)) return true
        return false
    }

    private fun extractAuthor(segments: List<String>): String {
        val handle = segments.firstOrNull { seg ->
            seg.startsWith("@") && seg.length in 2..32 && !seg.contains(" ")
        }
        if (handle != null) return handle

        val firstShort = segments.firstOrNull { it.length in 2..40 && !RELATIVE_TIME_REGEX.matches(it) }
        return firstShort ?: "未知用户"
    }

    private fun buildCleanBody(parts: List<String>): String {
        if (parts.isEmpty()) return ""
        val meaningful = parts.filter { it.length >= 2 }.distinct()
        // If there's a composite contentDescription that embeds multiple shorter lines, keep the longest distinct segments.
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
        private val AD_TOKENS = setOf("promoted", "推广", "ad", "sponsored", "广告", "赞助")
        private val ACTION_NOISE_TOKENS = setOf(
            "reply", "repost", "retweet", "like", "bookmark", "share", "views", "view",
            "more", "follow", "following", "grok", "show more", "translate post",
            "回复", "转帖", "转发", "喜欢", "点赞", "书签", "收藏", "分享", "关注", "正在关注", "更多", "查看"
        )
        private val METRIC_ONLY_REGEX = Regex("^[\\d.,]+\\s*[kmbw万亿]?$")
        private val ACTION_WITH_COUNT_REGEX = Regex("^(reply|repost|like|bookmark|views?|回复|转帖|喜欢|收藏)\\s*\\d.*$")
        private val HANDLE_ONLY_REGEX = Regex("^@[a-zA-Z0-9_]{1,30}$")
        private val INLINE_HANDLE_REGEX = Regex("@[a-zA-Z0-9_]{1,30}")
        private val RELATIVE_TIME_REGEX = Regex("^(·\\s*)?\\d+\\s*(s|m|h|d|w|秒|分钟|小时|天|周)(前)?$", RegexOption.IGNORE_CASE)
    }
}
