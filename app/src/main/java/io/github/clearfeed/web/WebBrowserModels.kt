package io.github.clearfeed.web

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.computePostHash
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

@Serializable
data class WebPostItem(
    val domId: String,
    val postKey: String = "",
    val platform: String = "X",
    val screenContext: String = "SINGLE_COLUMN_FEED",
    val author: String = "",
    val content: String = "",
    val hasNativeAdMarker: Boolean = false,
    val nativeAdHint: String? = null
)

@Serializable
data class WebVerdictItem(
    val domId: String,
    val postIdHash: String,
    val category: String,
    val categoryLabel: String,
    val shortLabel: String,
    val badgeEmoji: String,
    val accentColor: String,
    val confidence: Float,
    val reason: String,
    val sourceLabel: String,
    val shouldFlag: Boolean,
    val allowFactCheck: Boolean
)

@Serializable
data class WebFactCheckPayload(
    val domId: String,
    val statusLabel: String,
    val badgeEmoji: String,
    val accentColor: String,
    val summary: String,
    val sources: List<String> = emptyList(),
    val isError: Boolean = false
)

data class ExternalAppLaunchPlan(
    val primarySchemeUri: String,
    val fallbackWebUrl: String,
    val targetPackage: String
)

object WebUrlPolicy {
    const val X_URL = "https://x.com/home"
    const val XHS_URL = "https://www.xiaohongshu.com/explore"

    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val ALLOWED_SCHEMES = setOf("http", "https", "about", "blob", "data", "javascript")
    private val AUTH_PATH_KEYWORDS = listOf(
        "/i/flow/",
        "/login",
        "/oauth",
        "/account/access",
        "accounts.google.com",
        "appleid.apple.com",
        "passport.",
        "captcha"
    )

    fun shouldBlockNavigation(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val trimmed = url.trim()
        val scheme = runCatching { URI(trimmed).scheme?.lowercase() }.getOrNull()
            ?: trimmed.substringBefore(":", missingDelimiterValue = "").lowercase()
        return scheme !in ALLOWED_SCHEMES
    }

    fun isAuthPage(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return AUTH_PATH_KEYWORDS.any { lower.contains(it) }
    }

    fun recommendedDesktopMode(url: String?): Boolean {
        return detectPlatform(url) == SocialPlatform.XIAOHONGSHU
    }

    private val XHS_NOTE_ID_REGEX = Regex("/(?:explore|discovery/item)/([a-zA-Z0-9]{16,32})")
    private val X_STATUS_ID_REGEX = Regex("/status/(\\d+)")

    fun extractPostId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return when (detectPlatform(url)) {
            SocialPlatform.XIAOHONGSHU -> XHS_NOTE_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.X -> X_STATUS_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            else -> null
        }
    }

    fun buildExternalAppLaunchPlan(url: String?): ExternalAppLaunchPlan? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        return when (detectPlatform(trimmed)) {
            SocialPlatform.XIAOHONGSHU -> {
                val noteId = extractPostId(trimmed)
                val schemeUri = if (noteId != null) {
                    "xhsdiscover://item/$noteId"
                } else {
                    "xhsdiscover://home"
                }
                ExternalAppLaunchPlan(
                    primarySchemeUri = schemeUri,
                    fallbackWebUrl = trimmed,
                    targetPackage = "com.xingin.xhs"
                )
            }
            SocialPlatform.X -> {
                val statusId = extractPostId(trimmed)
                val schemeUri = if (statusId != null) {
                    "twitter://status?status_id=$statusId"
                } else {
                    "twitter://timeline"
                }
                ExternalAppLaunchPlan(
                    primarySchemeUri = schemeUri,
                    fallbackWebUrl = trimmed,
                    targetPackage = "com.twitter.android"
                )
            }
            else -> null
        }
    }

    fun detectPlatform(url: String?): SocialPlatform {
        val lower = url.orEmpty().lowercase()
        return when {
            lower.contains("xiaohongshu.com") ||
                lower.contains("rednote.com") ||
                lower.contains("xhslink.com") -> SocialPlatform.XIAOHONGSHU
            lower.contains("x.com") || lower.contains("twitter.com") -> SocialPlatform.X
            else -> SocialPlatform.X
        }
    }

    fun sanitizeUserAgent(defaultUa: String, desktopMode: Boolean): String {
        if (desktopMode) return DESKTOP_CHROME_UA
        return defaultUa
            .replace("; wv", "")
            .replace("Version/4.0 ", "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }
}

object WebBridgeProtocol {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun parseIncomingBatch(rawJson: String, pageUrl: String): List<Pair<String, ExtractedPost>> {
        val items = runCatching {
            json.decodeFromString<List<WebPostItem>>(rawJson)
        }.getOrElse { return emptyList() }

        val fallbackPlatform = WebUrlPolicy.detectPlatform(pageUrl)

        return items.mapNotNull { item ->
            if (item.domId.isBlank()) return@mapNotNull null
            val content = item.content.trim()
            if (content.isEmpty() && !item.hasNativeAdMarker) return@mapNotNull null

            val platform = runCatching { SocialPlatform.valueOf(item.platform.uppercase()) }
                .getOrDefault(fallbackPlatform)
            val screenContext = runCatching { ScreenContext.valueOf(item.screenContext.uppercase()) }
                .getOrDefault(ScreenContext.SINGLE_COLUMN_FEED)
            val author = item.author.trim().ifBlank {
                if (platform == SocialPlatform.XIAOHONGSHU) "小红书用户" else "X 用户"
            }
            val hashBasis = item.postKey.trim().ifBlank { content }
            val hash = computePostHash(platform, author, hashBasis)

            item.domId to ExtractedPost(
                postIdHash = hash,
                platform = platform,
                screenContext = screenContext,
                author = author,
                content = content.ifBlank { "(官方推广内容)" },
                bounds = NodeBounds(0, 0, 0, 0),
                hasNativeAdMarker = item.hasNativeAdMarker,
                nativeAdHint = item.nativeAdHint
            )
        }
    }

    fun parseSinglePost(rawJson: String, pageUrl: String): Pair<String, ExtractedPost>? {
        val item = runCatching {
            json.decodeFromString<WebPostItem>(rawJson)
        }.getOrNull() ?: return null
        return parseIncomingBatch("[${json.encodeToString(item)}]", pageUrl).firstOrNull()
    }

    fun formatVerdictsJson(
        pairs: List<Pair<String, FilterVerdict>>,
        settings: AppSettings
    ): String {
        val isZh = settings.appLanguage.isChinese()
        val items = pairs.map { (domId, verdict) ->
            val shouldFlag = verdict.category.isFlagged && verdict.confidence >= settings.confidenceThreshold
            WebVerdictItem(
                domId = domId,
                postIdHash = verdict.postIdHash,
                category = verdict.category.name,
                categoryLabel = verdict.category.localizedLabel(isZh),
                shortLabel = verdict.category.localizedShortLabel(isZh),
                badgeEmoji = verdict.category.badgeEmoji,
                accentColor = colorLongToHex(verdict.category.accentColorHex),
                confidence = verdict.confidence,
                reason = verdict.reason,
                sourceLabel = verdict.source.localizedLabel(isZh),
                shouldFlag = shouldFlag,
                allowFactCheck = shouldFlag &&
                    verdict.category == FilterCategory.SUSPECTED_MISINFO &&
                    settings.enableFactCheckButton
            )
        }
        return json.encodeToString(items)
    }

    fun formatFactCheckJson(
        domId: String,
        result: Result<FactCheckResult>,
        isZh: Boolean = true
    ): String {
        val payload = result.fold(
            onSuccess = { fc ->
                WebFactCheckPayload(
                    domId = domId,
                    statusLabel = fc.verdict.localizedLabel(isZh),
                    badgeEmoji = fc.verdict.badgeEmoji,
                    accentColor = colorLongToHex(fc.verdict.colorHex),
                    summary = fc.summary,
                    sources = fc.sources.take(4),
                    isError = false
                )
            },
            onFailure = { err ->
                WebFactCheckPayload(
                    domId = domId,
                    statusLabel = if (isZh) "核查失败" else "Verification Failed",
                    badgeEmoji = "⚠️",
                    accentColor = colorLongToHex(FactCheckStatus.UNVERIFIABLE.colorHex),
                    summary = err.message ?: if (isZh) "请检查网络与 API Key" else "Check network and API key",
                    sources = emptyList(),
                    isError = true
                )
            }
        )
        return json.encodeToString(payload)
    }

    fun formatFactCheckLoadingJson(domId: String, isZh: Boolean = true): String {
        val payload = WebFactCheckPayload(
            domId = domId,
            statusLabel = if (isZh) "正在联网核查..." else "Verifying...",
            badgeEmoji = "⏳",
            accentColor = "#60A5FA",
            summary = if (isZh) "正在调用 Google Search 核查权威信源，请稍候..." else "Checking reliable sources via Google Search...",
            sources = emptyList(),
            isError = false
        )
        return json.encodeToString(payload)
    }

    private fun colorLongToHex(argb: Long): String {
        val rgb = argb and 0xFFFFFFL
        return "#%06X".format(rgb)
    }
}
