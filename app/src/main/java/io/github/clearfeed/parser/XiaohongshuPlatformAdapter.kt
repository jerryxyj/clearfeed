package io.github.clearfeed.parser

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode
import io.github.clearfeed.model.computePostHash

class XiaohongshuPlatformAdapter : PlatformAdapter {
    override val platform: SocialPlatform = SocialPlatform.XIAOHONGSHU
    override val packageNames: Set<String> = setOf(
        "com.xingin.xhs",
        "com.xingin.xhs.hos",
        "com.xingin.xhs_hos",
        "com.xingin.xhs.international"
    )

    override fun extractVisibleCardBounds(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<NodeBounds> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()
        val clampTop = (screenHeight * 0.06f).toInt()
        val clampBottom = (screenHeight * 0.94f).toInt()
        return findOuterWaterfallCards(root, screenWidth, screenHeight)
            .filter { it.bounds.clampVertical(clampTop, clampBottom).height >= 48 }
            .map { it.bounds }
    }

    override fun extractVisiblePosts(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()

        val waterfallPosts = extractWaterfallCards(root, screenWidth, screenHeight)
        if (waterfallPosts.isNotEmpty()) {
            return waterfallPosts
        }
        return extractPostDetail(root, screenWidth, screenHeight)
    }

    private fun findOuterWaterfallCards(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<UiNode> {
        val minCardWidth = (screenWidth * 0.36f).toInt()
        val maxCardWidth = (screenWidth * 0.56f).toInt()
        val minCardHeight = (screenHeight * 0.06f).toInt().coerceAtLeast(88)
        val clampTop = (screenHeight * 0.06f).toInt()
        val clampBottom = (screenHeight * 0.94f).toInt()

        val cardCandidates = ArrayList<UiNode>()
        fun collectCandidates(node: UiNode, parentIsList: Boolean) {
            val isHalfWidthCard = node.bounds.width in minCardWidth..maxCardWidth &&
                node.bounds.height >= minCardHeight &&
                node.bounds.bottom > clampTop &&
                node.bounds.top < clampBottom
            if (isHalfWidthCard && (node.isClickable || parentIsList)) {
                cardCandidates.add(node)
            }
            val cls = node.className.lowercase()
            val thisIsList = node.isScrollable || cls.contains("recyclerview") || cls.contains("listview")
            for (child in node.children) {
                collectCandidates(child, thisIsList)
            }
        }
        collectCandidates(root, parentIsList = false)

        // Keep outer-most cards to avoid matching nested clickable subviews inside the same card.
        return cardCandidates.filter { candidate ->
            cardCandidates.none { other ->
                other !== candidate &&
                    other.bounds.left <= candidate.bounds.left &&
                    other.bounds.top <= candidate.bounds.top &&
                    other.bounds.right >= candidate.bounds.right &&
                    other.bounds.bottom >= candidate.bounds.bottom &&
                    (other.bounds.width * other.bounds.height) > (candidate.bounds.width * candidate.bounds.height)
            }
        }
    }

    private fun extractWaterfallCards(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost> {
        val clampTop = (screenHeight * 0.06f).toInt()
        val clampBottom = (screenHeight * 0.94f).toInt()
        val outerCards = findOuterWaterfallCards(root, screenWidth, screenHeight)

        val posts = ArrayList<ExtractedPost>()
        val seenHashes = HashSet<String>()

        for (card in outerCards) {
            val viewIds = NodeTextUtils.collectViewIds(card)
            val segments = NodeTextUtils.deduplicatePreserveOrder(
                NodeTextUtils.collectVisibleTexts(card, includeContentDesc = true)
            )
            if (segments.isEmpty()) continue

            val adHint = detectNativeAdMarker(segments, viewIds)
            val cleanSegments = segments.filter { seg ->
                !isDetailNoise(seg) && !isStandaloneAdTag(seg)
            }
            if (cleanSegments.isEmpty() && adHint == null) continue

            val title = cleanSegments.maxByOrNull { it.length } ?: ""
            if (title.length < 4 && adHint == null) continue
            // Skip half-bound cards (e.g., author-only while pull-to-refresh is still binding title)
            if (cleanSegments.size == 1 && title.length < 10 && adHint == null) continue

            val author = cleanSegments
                .filter { it != title && it.length in 2..20 && !METRIC_REGEX.matches(it) }
                .lastOrNull() ?: "小红书博主"

            val clamped = card.bounds.clampVertical(clampTop, clampBottom)
            if (clamped.height < 48) continue

            val hash = computePostHash(platform, author, title.ifBlank { adHint ?: "ad" })
            if (!seenHashes.add(hash)) continue

            posts.add(
                ExtractedPost(
                    postIdHash = hash,
                    platform = platform,
                    screenContext = ScreenContext.WATERFALL_GRID,
                    author = author,
                    content = title.ifBlank { "(小红书广告卡片)" },
                    bounds = clamped,
                    hasNativeAdMarker = adHint != null,
                    nativeAdHint = adHint,
                    rawBounds = card.bounds
                )
            )
        }
        return posts
    }

    private fun extractPostDetail(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost> {
        val wideMinWidth = (screenWidth * 0.72f).toInt()
        val topLimit = (screenHeight * 0.08f).toInt()
        val bottomLimit = (screenHeight * 0.88f).toInt()

        val wideNodes = NodeTextUtils.findNodes(root) { node ->
            node.bounds.width >= wideMinWidth &&
                node.bounds.top >= topLimit &&
                node.bounds.bottom <= bottomLimit &&
                (node.text.isNotBlank() || node.contentDesc.isNotBlank())
        }

        val allSegments = NodeTextUtils.deduplicatePreserveOrder(
            wideNodes.map { it.text.trim().ifBlank { it.contentDesc.trim() } }
        ).filter { !isDetailNoise(it) }

        val viewIds = NodeTextUtils.collectViewIds(root)
        val adHint = detectNativeAdMarker(allSegments, viewIds)
        val bodySegments = allSegments.filter { !isStandaloneAdTag(it) }

        val content = bodySegments.joinToString("\n").take(900)
        if (content.isBlank() && adHint == null) return emptyList()

        // Find author heuristically near the top bar region.
        val authorCandidate = NodeTextUtils.findNodes(root) { node ->
            node.bounds.top in (screenHeight * 0.03f).toInt()..(screenHeight * 0.16f).toInt() &&
                node.text.trim().length in 2..20 &&
                !isDetailNoise(node.text)
        }.firstOrNull()?.text?.trim() ?: "小红书博主"

        val bounds = NodeBounds(
            left = 0,
            top = (screenHeight * 0.10f).toInt(),
            right = screenWidth,
            bottom = (screenHeight * 0.86f).toInt()
        )
        val isImageHeavy = content.length in 1..28

        return listOf(
            ExtractedPost(
                postIdHash = computePostHash(platform, authorCandidate, content.ifBlank { adHint ?: "ad" }),
                platform = platform,
                screenContext = ScreenContext.POST_DETAIL,
                author = authorCandidate,
                content = content.ifBlank { "(小红书推广笔记)" },
                bounds = bounds,
                hasNativeAdMarker = adHint != null,
                nativeAdHint = adHint,
                isImageHeavyShortText = isImageHeavy
            )
        )
    }

    private fun detectNativeAdMarker(segments: List<String>, viewIds: List<String>): String? {
        if (viewIds.any { it.contains("ad_tag") || it.contains("sponsor") || it.contains("goods_card") }) {
            return "商品/广告标识"
        }
        return segments.firstOrNull { isStandaloneAdTag(it) }
    }

    private fun isStandaloneAdTag(text: String): Boolean {
        val t = text.trim()
        return t in AD_TAGS || t.contains("品牌合作") || t.contains("报备笔记")
    }

    private fun isDetailNoise(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return true
        if (t in NOISE_TOKENS) return true
        if (t == "直播中" || t.equals("LIVE", ignoreCase = true)) return true
        if (NodeTextUtils.isMediaTimerToken(t)) return true
        if (METRIC_REGEX.matches(t)) return true
        return false
    }

    companion object {
        private val AD_TAGS = setOf("广告", "赞助", "商品", "品牌合作", "推广", "Sponsored", "Ad")
        private val NOISE_TOKENS = setOf(
            "说点什么...", "说点什么", "赞", "点赞", "收藏", "评论", "关注", "已关注",
            "分享", "返回", "搜索", "首页", "市集", "消息", "我", "发现", "视频", "购物"
        )
        private val METRIC_REGEX = Regex("^[\\d.,]+\\s*[kKwW万亿+]?$")
    }
}
