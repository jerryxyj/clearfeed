package io.github.clearfeed.parser

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode
import io.github.clearfeed.model.computePostHash

class SimulatorPlatformAdapter : PlatformAdapter {
    override val platform: SocialPlatform = SocialPlatform.SIMULATOR
    override val packageNames: Set<String> = setOf("io.github.clearfeed")

    override fun extractVisiblePosts(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost> {
        if (screenWidth <= 0 || screenHeight <= 0) return emptyList()

        val clampTop = (screenHeight * 0.08f).toInt()
        val clampBottom = (screenHeight * 0.90f).toInt()

        val taggedNodes = NodeTextUtils.findNodes(root) { node ->
            node.contentDesc.startsWith(SEMANTICS_PREFIX)
        }

        val posts = ArrayList<ExtractedPost>()
        val seenHashes = HashSet<String>()

        for (node in taggedNodes) {
            val payload = node.contentDesc.removePrefix(SEMANTICS_PREFIX)
            val parts = payload.split("|")
            val sourcePlatform = parts.getOrNull(0)?.let {
                runCatching { SocialPlatform.valueOf(it) }.getOrNull()
            } ?: SocialPlatform.SIMULATOR
            val author = parts.getOrNull(1)?.ifBlank { "测试博主" } ?: "测试博主"
            val isPromoted = parts.getOrNull(2)?.equals("true", ignoreCase = true) == true
            val contentFromTag = parts.getOrNull(3)

            val content = contentFromTag?.takeIf { it.isNotBlank() }
                ?: NodeTextUtils.deduplicatePreserveOrder(
                    NodeTextUtils.collectVisibleTexts(node, includeContentDesc = false)
                ).joinToString("\n").take(600)

            if (content.isBlank() && !isPromoted) continue
            val clamped = node.bounds.clampVertical(clampTop, clampBottom)
            if (clamped.height < 48) continue

            val hash = computePostHash(sourcePlatform, author, content)
            if (!seenHashes.add(hash)) continue

            posts.add(
                ExtractedPost(
                    postIdHash = hash,
                    platform = sourcePlatform,
                    screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                    author = author,
                    content = content,
                    bounds = clamped,
                    hasNativeAdMarker = isPromoted,
                    nativeAdHint = if (isPromoted) "Promoted / 推广" else null
                )
            )
        }

        return posts
    }

    companion object {
        const val SEMANTICS_PREFIX = "clearfeed_sim_post:"

        fun buildTag(
            platform: SocialPlatform,
            author: String,
            isPromoted: Boolean,
            content: String
        ): String {
            val safeAuthor = author.replace("|", " ")
            val safeContent = content.replace("|", " ").replace("\n", " ").take(240)
            return "$SEMANTICS_PREFIX${platform.name}|$safeAuthor|$isPromoted|$safeContent"
        }
    }
}
