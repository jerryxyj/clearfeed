package io.github.clearfeed.model

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.Locale

enum class SocialPlatform(val displayName: String, val shortLabel: String) {
    X("X (Twitter)", "X"),
    XIAOHONGSHU("小红书", "小红书"),
    REDDIT("Reddit", "Reddit"),
    THREADS("Threads", "Threads"),
    BLUESKY("Bluesky", "Bluesky"),
    ZHIHU("知乎", "知乎"),
    SIMULATOR("模拟测试场", "测试");

    fun localizedName(isZh: Boolean): String = when (this) {
        X -> "X (Twitter)"
        XIAOHONGSHU -> if (isZh) "小红书" else "RedNote"
        REDDIT -> "Reddit"
        THREADS -> "Threads"
        BLUESKY -> "Bluesky"
        ZHIHU -> if (isZh) "知乎" else "Zhihu"
        SIMULATOR -> if (isZh) "模拟测试场" else "Simulator"
    }

    fun localizedShortLabel(isZh: Boolean): String = when (this) {
        X -> "X"
        XIAOHONGSHU -> if (isZh) "小红书" else "RedNote"
        REDDIT -> "Reddit"
        THREADS -> "Threads"
        BLUESKY -> "Bluesky"
        ZHIHU -> if (isZh) "知乎" else "Zhihu"
        SIMULATOR -> if (isZh) "测试" else "Sim"
    }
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
    val isImageHeavyShortText: Boolean = false,
    val imageUrl: String? = null,
    val rawBounds: NodeBounds = bounds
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

    fun localizedLabel(isZh: Boolean): String = if (isZh) displayLabel else when (this) {
        NORMAL -> "Normal"
        HARD_AD -> "Sponsored Ad"
        SOFT_AD -> "Soft Ad"
        AFFILIATE_BAIT -> "Affiliate / Bait"
        SUSPECTED_MISINFO -> "Suspected Misinfo"
    }

    fun localizedShortLabel(isZh: Boolean): String = if (isZh) shortLabel else when (this) {
        NORMAL -> "OK"
        HARD_AD -> "Ad"
        SOFT_AD -> "Soft Ad"
        AFFILIATE_BAIT -> "Bait"
        SUSPECTED_MISINFO -> "Misinfo"
    }
}

@Serializable
enum class VerdictSource(val displayLabel: String) {
    L1_LOCAL_RULE("L1 本地规则"),
    L2_LLM("L2 AI 初筛"),
    L2_MULTIMODAL("L2 多模态看图"),
    CACHE("缓存秒杀"),
    USER_WHITELIST("用户白名单"),
    AUTHOR_BLOCKLIST("营销号黑名单");

    fun localizedLabel(isZh: Boolean): String = if (isZh) displayLabel else when (this) {
        L1_LOCAL_RULE -> "L1 Local Rule"
        L2_LLM -> "L2 AI Screen"
        L2_MULTIMODAL -> "L2 Vision"
        CACHE -> "Cache Hit"
        USER_WHITELIST -> "Whitelist"
        AUTHOR_BLOCKLIST -> "Author Blocklist"
    }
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
    UNVERIFIABLE("暂无法证实", "❓", 0xFF90A4AEL);

    fun localizedLabel(isZh: Boolean): String = if (isZh) displayLabel else when (this) {
        VERIFIED_TRUE -> "Likely True"
        MISLEADING -> "Misleading"
        FALSE_RUMOR -> "False / Rumor"
        UNVERIFIABLE -> "Unverifiable"
    }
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

data class BlockedAuthor(
    val authorKey: String,
    val platform: SocialPlatform,
    val author: String,
    val adHits: Int,
    val isBlocked: Boolean,
    val updatedAtMs: Long
)

data class TokenUsage(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val thoughtTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0
) {
    val totalTokens: Long get() = inputTokens + outputTokens + thoughtTokens
}

data class UsageStats(
    val totalRequests: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val totalThoughtTokens: Long = 0L,
    val estimatedCostUsd: Double = 0.0
) {
    val totalTokens: Long get() = totalInputTokens + totalOutputTokens + totalThoughtTokens
}

object TokenCostEstimator {
    fun estimateUsd(
        model: String,
        inputTokens: Long,
        outputTokens: Long,
        thoughtTokens: Long = 0L
    ): Double {
        val lower = model.lowercase(Locale.ROOT)
        val (inPerMillion, outPerMillion) = when {
            lower.contains("flash-lite") -> 0.30 to 2.50
            lower.contains("helium") || lower.contains("hydrogen") || lower.contains("3.6-flash") -> 1.50 to 7.50
            lower.contains("neon") || lower.contains("carbon") -> 3.00 to 15.00
            lower.contains("deepseek") -> 0.27 to 1.10
            else -> 0.15 to 0.60
        }
        val billableOut = outputTokens + thoughtTokens
        return (inputTokens * inPerMillion + billableOut * outPerMillion) / 1_000_000.0
    }
}

object AuthorNormalization {
    private val GENERIC_AUTHORS = setOf(
        "未知用户",
        "小红书用户",
        "小红书博主",
        "x 用户",
        "x用户",
        "测试博主",
        "unknown",
        "x user",
        "rednote user",
        "reddit user",
        "threads user",
        "bluesky user",
        "知乎用户",
        "匿名用户",
        "zhihu user",
        "@test",
        "@user"
    )

    fun normalizeKey(platform: SocialPlatform, author: String): String? {
        val trimmed = author.trim().replace(Regex("\\s+"), " ")
        if (trimmed.length < 2) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in GENERIC_AUTHORS) return null
        return "${platform.name}|$lower"
    }
}

fun computePostHash(
    platform: SocialPlatform,
    author: String,
    content: String
): String {
    val normalizedAuthor = author.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    val normalizedContent = content.trim().replace(Regex("\\s+"), " ").take(160)
    val payload = "${platform.name}|$normalizedAuthor|$normalizedContent"
    val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
    return digest.take(8).joinToString("") { "%02x".format(it) }
}
