package io.github.clearfeed.model

import kotlinx.serialization.Serializable
import java.security.MessageDigest

enum class SocialPlatform(val displayName: String, val shortLabel: String) {
    X("X (Twitter)", "X"),
    XIAOHONGSHU("小红书", "小红书"),
    SIMULATOR("模拟测试场", "测试")
}

enum class ScreenContext {
    SINGLE_COLUMN_FEED,
    WATERFALL_GRID,
    POST_DETAIL
}

data class NodeBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2

    fun intersects(other: NodeBounds): Boolean {
        return left < other.right && right > other.left && top < other.bottom && bottom > other.top
    }

    fun clampVertical(minTop: Int, maxBottom: Int): NodeBounds {
        val clampedTop = top.coerceIn(minTop, maxBottom)
        val clampedBottom = bottom.coerceIn(minTop, maxBottom)
        return copy(top = clampedTop, bottom = clampedBottom.coerceAtLeast(clampedTop))
    }

    fun isValid(): Boolean = width > 0 && height > 0
}

data class UiNode(
    val className: String = "",
    val viewId: String = "",
    val text: String = "",
    val contentDesc: String = "",
    val bounds: NodeBounds,
    val isScrollable: Boolean = false,
    val isClickable: Boolean = false,
    val children: List<UiNode> = emptyList()
)

data class ExtractedPost(
    val postIdHash: String,
    val platform: SocialPlatform,
    val screenContext: ScreenContext,
    val author: String,
    val content: String,
    val bounds: NodeBounds,
    val hasNativeAdMarker: Boolean = false,
    val nativeAdHint: String? = null,
    val isImageHeavyShortText: Boolean = false
)

@Serializable
enum class FilterCategory(
    val displayLabel: String,
    val shortLabel: String,
    val badgeEmoji: String,
    val accentColorHex: Long
) {
    NORMAL("正常内容", "正常", "✅", 0xFF4CAF50L),
    HARD_AD("硬广推广", "硬广", "⚪", 0xFF9E9E9EL),
    SOFT_AD("疑似软广", "软广", "🟠", 0xFFFF9800L),
    AFFILIATE_BAIT("引流/带货", "引流", "🟡", 0xFFFFB300L),
    SUSPECTED_MISINFO("疑似不实信息", "疑似不实", "🔴", 0xFFFF5252L);

    val isFlagged: Boolean get() = this != NORMAL
    val isAdOrBait: Boolean get() = this == HARD_AD || this == SOFT_AD || this == AFFILIATE_BAIT
}

@Serializable
enum class VerdictSource(val displayLabel: String) {
    L1_LOCAL_RULE("L1 本地规则"),
    L2_LLM("L2 AI 初筛"),
    L2_MULTIMODAL("L2 多模态看图"),
    CACHE("缓存秒杀"),
    USER_WHITELIST("用户白名单")
}

data class FilterVerdict(
    val postIdHash: String,
    val category: FilterCategory,
    val confidence: Float,
    val reason: String,
    val source: VerdictSource,
    val platform: SocialPlatform,
    val previewText: String,
    val author: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
enum class FactCheckStatus(val displayLabel: String, val badgeEmoji: String, val colorHex: Long) {
    VERIFIED_TRUE("基本属实", "✅", 0xFF4CAF50L),
    MISLEADING("存在误导", "⚠️", 0xFFFF9800L),
    FALSE_RUMOR("不实谣言", "❌", 0xFFFF5252L),
    UNVERIFIABLE("暂无法证实", "❓", 0xFF90A4AEL)
}

@Serializable
data class FactCheckResult(
    val verdict: FactCheckStatus,
    val summary: String,
    val sources: List<String> = emptyList()
)

data class FilterStats(
    val totalScanned: Int = 0,
    val adsFlagged: Int = 0,
    val misinfoFlagged: Int = 0,
    val cacheHits: Int = 0
)

fun computePostHash(
    platform: SocialPlatform,
    author: String,
    content: String
): String {
    val normalizedAuthor = author.trim().lowercase().replace(Regex("\\s+"), " ")
    val normalizedContent = content.trim().replace(Regex("\\s+"), " ").take(160)
    val payload = "${platform.name}|$normalizedAuthor|$normalizedContent"
    val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it) }
}
