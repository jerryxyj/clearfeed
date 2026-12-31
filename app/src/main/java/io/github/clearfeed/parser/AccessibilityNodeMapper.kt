package io.github.clearfeed.parser

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.UiNode

object AccessibilityNodeMapper {
    const val DEFAULT_MAX_DEPTH = 28
    const val DEFAULT_MAX_NODES = 1400
    const val FAST_SCROLL_MAX_DEPTH = 16
    const val FAST_SCROLL_MAX_NODES = 560
    const val SCROLL_SOURCE_MAX_DEPTH = 10
    const val SCROLL_SOURCE_MAX_NODES = 220
    private const val MAX_CHILDREN_PER_NODE = 64

    fun mapTree(
        root: AccessibilityNodeInfo?,
        maxNodes: Int = DEFAULT_MAX_NODES,
        maxDepth: Int = DEFAULT_MAX_DEPTH
    ): UiNode? {
        root ?: return null
        val counter = NodeCounter(maxNodes)
        return mapNode(root, depth = 0, maxDepth = maxDepth, counter = counter)
    }

    private fun mapNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        maxDepth: Int,
        counter: NodeCounter
    ): UiNode? {
        if (depth > maxDepth) return null

        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (depth > 0 && (rect.right <= rect.left || rect.bottom <= rect.top)) {
            return null
        }
        if (!counter.tryConsume()) return null
        val bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom)

        val children = if (depth < maxDepth && node.childCount > 0) {
            val list = ArrayList<UiNode>(node.childCount.coerceAtMost(MAX_CHILDREN_PER_NODE))
            val childLimit = node.childCount.coerceAtMost(MAX_CHILDREN_PER_NODE)
            for (i in 0 until childLimit) {
                val childInfo = node.getChild(i) ?: continue
                try {
                    mapNode(childInfo, depth + 1, maxDepth = maxDepth, counter = counter)?.let(list::add)
                } finally {
                    @Suppress("DEPRECATION")
                    runCatching { childInfo.recycle() }
                }
                if (counter.exhausted()) break
            }
            list
        } else {
            emptyList()
        }

        return UiNode(
            className = node.className?.toString() ?: "",
            viewId = node.viewIdResourceName ?: "",
            text = node.text?.toString() ?: "",
            contentDesc = node.contentDescription?.toString() ?: "",
            bounds = bounds,
            isScrollable = node.isScrollable,
            isClickable = node.isClickable,
            children = children
        )
    }

    private class NodeCounter(private val limit: Int) {
        private var count = 0
        fun tryConsume(): Boolean {
            if (count >= limit) return false
            count++
            return true
        }
        fun exhausted(): Boolean = count >= limit
    }
}
