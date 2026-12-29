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
    val nativeAdHint: String? = null,
    val imageUrl: String = ""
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
    val targetPackage: String,
    val preferAppLink: Boolean = false
)

object WebUrlPolicy {
    const val X_URL = "https://x.com/home"
    const val XHS_URL = "https://www.xiaohongshu.com/explore"
    const val XHS_LOGIN_URL = "https://www.xiaohongshu.com/login?redirectPath=https%3A%2F%2Fwww.xiaohongshu.com%2Fexplore"
    const val REDNOTE_LOGIN_URL = "https://www.rednote.com/login?redirectPath=https%3A%2F%2Fwww.rednote.com%2Fexplore"

    fun xiaohongshuLoginUrlFor(currentUrl: String?): String {
        return if (currentUrl.orEmpty().lowercase().contains("rednote.com")) {
            REDNOTE_LOGIN_URL
        } else {
            XHS_LOGIN_URL
        }
    }
    const val REDDIT_URL = "https://www.reddit.com/"
    const val THREADS_URL = "https://www.threads.net/"
    const val BLUESKY_URL = "https://bsky.app/"
    const val ZHIHU_URL = "https://www.zhihu.com/"

    fun defaultUrlFor(platform: SocialPlatform): String = when (platform) {
        SocialPlatform.X -> X_URL
        SocialPlatform.XIAOHONGSHU -> XHS_URL
        SocialPlatform.REDDIT -> REDDIT_URL
        SocialPlatform.THREADS -> THREADS_URL
        SocialPlatform.BLUESKY -> BLUESKY_URL
        SocialPlatform.ZHIHU -> ZHIHU_URL
        SocialPlatform.SIMULATOR -> X_URL
    }

    fun hostLabelFor(platform: SocialPlatform): String = when (platform) {
        SocialPlatform.X -> "x.com"
        SocialPlatform.XIAOHONGSHU -> "xiaohongshu.com"
        SocialPlatform.REDDIT -> "reddit.com"
        SocialPlatform.THREADS -> "threads.net"
        SocialPlatform.BLUESKY -> "bsky.app"
        SocialPlatform.ZHIHU -> "zhihu.com"
        SocialPlatform.SIMULATOR -> "clearfeed.local"
    }

    private val CHROME_VERSION_REGEX = Regex("Chrome/([0-9.]+)")

    private val ALLOWED_SCHEMES = setOf("http", "https", "about", "blob", "data", "javascript")
    private val AUTH_PATH_KEYWORDS = listOf(
        "/i/flow/",
        "/login",
        "/signin",
        "/signup",
        "/register",
        "/accounts/login",
        "instagram.com/accounts",
        "/oauth",
        "/account/access",
        "accounts.google.com",
        "appleid.apple.com",
        "passport.",
        "captcha",
        "/verify",
        "website-login",
        "sec-verify",
        "security"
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
        val platform = detectPlatform(url)
        return platform == SocialPlatform.XIAOHONGSHU || platform == SocialPlatform.ZHIHU
    }

    private val XHS_NOTE_ID_REGEX = Regex("/(?:explore|discovery/item)/([a-zA-Z0-9]{16,32})")
    private val X_STATUS_ID_REGEX = Regex("/status/(\\d+)")
    private val REDDIT_POST_ID_REGEX = Regex("/comments/([a-zA-Z0-9]+)")
    private val THREADS_POST_ID_REGEX = Regex("/@[^/]+/post/([a-zA-Z0-9_-]+)")
    private val BLUESKY_POST_ID_REGEX = Regex("/profile/[^/]+/post/([a-zA-Z0-9]+)")
    private val ZHIHU_ANSWER_ID_REGEX = Regex("/answer/(\\d+)")
    private val ZHIHU_ARTICLE_ID_REGEX = Regex("/p/(\\d+)")
    private val ZHIHU_QUESTION_ID_REGEX = Regex("/question/(\\d+)")

    fun extractPostId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return when (detectPlatform(url)) {
            SocialPlatform.XIAOHONGSHU -> XHS_NOTE_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.X -> X_STATUS_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.REDDIT -> REDDIT_POST_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.THREADS -> THREADS_POST_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.BLUESKY -> BLUESKY_POST_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.ZHIHU -> ZHIHU_ANSWER_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
                ?: ZHIHU_ARTICLE_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
                ?: ZHIHU_QUESTION_ID_REGEX.find(url)?.groupValues?.getOrNull(1)
            SocialPlatform.SIMULATOR -> null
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
            SocialPlatform.REDDIT -> {
                val postId = extractPostId(trimmed)
                val schemeUri = if (postId != null) {
                    "reddit://www.reddit.com/comments/$postId"
                } else {
                    "reddit://www.reddit.com/"
                }
                ExternalAppLaunchPlan(
                    primarySchemeUri = schemeUri,
                    fallbackWebUrl = trimmed,
                    targetPackage = "com.reddit.frontpage",
                    preferAppLink = true
                )
            }
            SocialPlatform.THREADS -> ExternalAppLaunchPlan(
                primarySchemeUri = "barcelona://main",
                fallbackWebUrl = trimmed,
                targetPackage = "com.instagram.barcelona",
                preferAppLink = true
            )
            SocialPlatform.BLUESKY -> ExternalAppLaunchPlan(
                primarySchemeUri = "bluesky://",
                fallbackWebUrl = trimmed,
                targetPackage = "xyz.blueskyweb.app",
                preferAppLink = true
            )
            SocialPlatform.ZHIHU -> {
                val answerId = ZHIHU_ANSWER_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
                val articleId = ZHIHU_ARTICLE_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
                val questionId = ZHIHU_QUESTION_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
                val schemeUri = when {
                    answerId != null -> "zhihu://answer/$answerId"
                    articleId != null -> "zhihu://articles/$articleId"
                    questionId != null -> "zhihu://question/$questionId"
                    else -> "zhihu://feed"
                }
                ExternalAppLaunchPlan(
                    primarySchemeUri = schemeUri,
                    fallbackWebUrl = trimmed,
                    targetPackage = "com.zhihu.android",
                    preferAppLink = false
                )
            }
            SocialPlatform.SIMULATOR -> null
        }
    }

    fun detectPlatform(url: String?): SocialPlatform {
        val lower = url.orEmpty().lowercase()
        return when {
            lower.contains("xiaohongshu.com") ||
                lower.contains("rednote.com") ||
                lower.contains("xhslink.com") -> SocialPlatform.XIAOHONGSHU
            lower.contains("reddit.com") || lower.contains("redd.it") -> SocialPlatform.REDDIT
            lower.contains("threads.net") || lower.contains("threads.com") -> SocialPlatform.THREADS
            lower.contains("bsky.app") -> SocialPlatform.BLUESKY
            lower.contains("zhihu.com") -> SocialPlatform.ZHIHU
            lower.contains("x.com") || lower.contains("twitter.com") -> SocialPlatform.X
            else -> SocialPlatform.X
        }
    }

    fun sanitizeUserAgent(defaultUa: String, desktopMode: Boolean): String {
        if (desktopMode) {
            val chromeVer = CHROME_VERSION_REGEX.find(defaultUa)?.groupValues?.getOrNull(1) ?: "131.0.0.0"
            return "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromeVer Safari/537.36"
        }
        return defaultUa
            .replace("; wv", "")
            .replace("Version/4.0 ", "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    fun sanitizeImageUrl(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val trimmed = url.trim()
        if (trimmed.length > 1024) return null
        val lower = trimmed.lowercase()
        return if (lower.startsWith("https://") || lower.startsWith("http://")) {
            trimmed
        } else {
            null
        }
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
            val cleanImageUrl = WebUrlPolicy.sanitizeImageUrl(item.imageUrl)
            if (content.isEmpty() && !item.hasNativeAdMarker && cleanImageUrl == null) return@mapNotNull null

            val platform = runCatching { SocialPlatform.valueOf(item.platform.uppercase()) }
                .getOrDefault(fallbackPlatform)
            val screenContext = runCatching { ScreenContext.valueOf(item.screenContext.uppercase()) }
                .getOrDefault(ScreenContext.SINGLE_COLUMN_FEED)
            val author = item.author.trim().ifBlank {
                when (platform) {
                    SocialPlatform.XIAOHONGSHU -> "小红书用户"
                    SocialPlatform.REDDIT -> "Reddit User"
                    SocialPlatform.THREADS -> "Threads User"
                    SocialPlatform.BLUESKY -> "Bluesky User"
                    SocialPlatform.ZHIHU -> "知乎用户"
                    else -> "X 用户"
                }
            }
            val effectiveContent = content.ifBlank {
                if (item.hasNativeAdMarker) "(官方推广内容)" else "(图片内容)"
            }
            val hashBasis = item.postKey.trim().ifBlank { cleanImageUrl ?: effectiveContent }
            val hash = computePostHash(platform, author, hashBasis)

            item.domId to ExtractedPost(
                postIdHash = hash,
                platform = platform,
                screenContext = screenContext,
                author = author,
                content = effectiveContent,
                bounds = NodeBounds(0, 0, 0, 0),
                hasNativeAdMarker = item.hasNativeAdMarker,
                nativeAdHint = item.nativeAdHint,
                isImageHeavyShortText = cleanImageUrl != null && content.length <= 12,
                imageUrl = cleanImageUrl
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
