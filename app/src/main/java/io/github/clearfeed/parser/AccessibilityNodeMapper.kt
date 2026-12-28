package io.github.clearfeed.parser

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.UiNode

object AccessibilityNodeMapper {
    private const val MAX_DEPTH = 18
    private const val MAX_NODES = 450

    fun mapTree(root: AccessibilityNodeInfo?): UiNode? {
        root ?: return null
        val counter = NodeCounter(MAX_NODES)
        return mapNode(root, depth = 0, counter = counter)
    }

    private fun mapNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        counter: NodeCounter
    ): UiNode? {
        if (depth > MAX_DEPTH || !counter.tryConsume()) return null

        val rect = Rect()
        node.getBoundsInScreen(rect)
        val bounds = NodeBounds(rect.left, rect.top, rect.right, rect.bottom)

        val children = if (depth < MAX_DEPTH && node.childCount > 0) {
            val list = ArrayList<UiNode>(node.childCount.coerceAtMost(32))
            for (i in 0 until node.childCount) {
                val childInfo = node.getChild(i) ?: continue
                try {
                    mapNode(childInfo, depth + 1, counter)?.let(list::add)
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
