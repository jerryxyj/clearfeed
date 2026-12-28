package io.github.clearfeed.parser

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode

interface PlatformAdapter {
    val platform: SocialPlatform
    val packageNames: Set<String>
    fun extractVisiblePosts(
        root: UiNode,
        screenWidth: Int,
        screenHeight: Int
    ): List<ExtractedPost>
}

internal object NodeTextUtils {
    fun collectVisibleTexts(node: UiNode, includeContentDesc: Boolean = true): List<String> {
        val out = ArrayList<String>()
        fun walk(current: UiNode) {
            val t = current.text.trim()
            if (t.isNotEmpty()) out.add(t)
            if (includeContentDesc) {
                val d = current.contentDesc.trim()
                if (d.isNotEmpty() && d != t) out.add(d)
            }
            current.children.forEach(::walk)
        }
        walk(node)
        return out
    }

    fun collectViewIds(node: UiNode): List<String> {
        val out = ArrayList<String>()
        fun walk(current: UiNode) {
            if (current.viewId.isNotEmpty()) out.add(current.viewId.lowercase())
            current.children.forEach(::walk)
        }
        walk(node)
        return out
    }

    fun findNodes(node: UiNode, predicate: (UiNode) -> Boolean): List<UiNode> {
        val out = ArrayList<UiNode>()
        fun walk(current: UiNode) {
            if (predicate(current)) out.add(current)
            current.children.forEach(::walk)
        }
        walk(node)
        return out
    }

    fun deduplicatePreserveOrder(raw: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (item in raw) {
            val normalized = item.trim().replace(Regex("\\s+"), " ")
            if (normalized.isEmpty()) continue
            if (seen.add(normalized)) {
                result.add(normalized)
            }
        }
        return result
    }
}
