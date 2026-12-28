package io.github.clearfeed

import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import io.github.clearfeed.web.WebBridgeProtocol
import io.github.clearfeed.web.WebFeedInjector
import io.github.clearfeed.web.WebUrlPolicy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBridgeProtocolTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun urlPolicy_blocksDeepLinksAndAllowsHttpHttps() {
        assertTrue(WebUrlPolicy.shouldBlockNavigation("xhsdiscover://home"))
        assertTrue(WebUrlPolicy.shouldBlockNavigation("twitter://timeline"))
        assertTrue(WebUrlPolicy.shouldBlockNavigation("intent://scan/#Intent;scheme=zxing;end"))
        assertTrue(WebUrlPolicy.shouldBlockNavigation("market://details?id=com.xingin.xhs"))
        assertTrue(WebUrlPolicy.shouldBlockNavigation(null))
        assertTrue(WebUrlPolicy.shouldBlockNavigation(""))

        assertFalse(WebUrlPolicy.shouldBlockNavigation("https://x.com/home"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("https://x.com/i/flow/login"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("https://www.xiaohongshu.com/explore"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("http://example.com"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("about:blank"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("blob:https://x.com/123"))
        assertFalse(WebUrlPolicy.shouldBlockNavigation("javascript:void(0)"))
    }

    @Test
    fun urlPolicy_detectsAuthPagesAndRecommendedDesktopMode() {
        assertTrue(WebUrlPolicy.isAuthPage("https://x.com/i/flow/login"))
        assertTrue(WebUrlPolicy.isAuthPage("https://accounts.google.com/o/oauth2/v2/auth"))
        assertFalse(WebUrlPolicy.isAuthPage("https://x.com/home"))
        assertFalse(WebUrlPolicy.isAuthPage("https://www.xiaohongshu.com/explore"))

        assertTrue(WebUrlPolicy.recommendedDesktopMode("https://www.xiaohongshu.com/explore"))
        assertTrue(WebUrlPolicy.recommendedDesktopMode("https://www.rednote.com/explore"))
        assertEquals(
            SocialPlatform.XIAOHONGSHU,
            WebUrlPolicy.detectPlatform("https://www.rednote.com/discovery/item/6b30ef0d")
        )
        assertFalse(WebUrlPolicy.recommendedDesktopMode("https://x.com/home"))

        val script = WebFeedInjector.buildBootstrapScript("MASK", true)
        assertTrue(script.contains("rednote.com"))
        assertTrue(script.contains("capture: true"))
    }

    @Test
    fun urlPolicy_buildsExternalAppLaunchPlansForDetailAndFeedUrls() {
        val rednoteDetail = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.rednote.com/discovery/item/6b30ef0d000000001003c4b3?xsec_token=abc"
        )
        assertEquals("xhsdiscover://item/6b30ef0d000000001003c4b3", rednoteDetail?.primarySchemeUri)
        assertEquals("com.xingin.xhs", rednoteDetail?.targetPackage)

        val xhsExploreDetail = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.xiaohongshu.com/explore/6b30ef0d000000001003c4b3"
        )
        assertEquals("xhsdiscover://item/6b30ef0d000000001003c4b3", xhsExploreDetail?.primarySchemeUri)

        val rednoteHome = WebUrlPolicy.buildExternalAppLaunchPlan("https://www.rednote.com/explore")
        assertEquals("xhsdiscover://home", rednoteHome?.primarySchemeUri)
        assertEquals("com.xingin.xhs", rednoteHome?.targetPackage)

        val xTweet = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://x.com/user/status/1876543210987654321"
        )
        assertEquals("twitter://status?status_id=1876543210987654321", xTweet?.primarySchemeUri)
        assertEquals("com.twitter.android", xTweet?.targetPackage)
    }

    @Test
    fun webLocalization_switchesBetweenEnglishAndChineseLabels() {
        val enSettings = AppSettings(appLanguage = AppLanguage.EN, confidenceThreshold = 0.7f)
        val verdict = FilterVerdict(
            postIdHash = "h_en",
            category = FilterCategory.SOFT_AD,
            confidence = 0.90f,
            reason = "Disguised ad",
            source = VerdictSource.AUTHOR_BLOCKLIST,
            platform = SocialPlatform.X,
            previewText = "Buy now",
            author = "@promo"
        )
        val enJson = WebBridgeProtocol.formatVerdictsJson(listOf("cf_1" to verdict), enSettings)
        val enItem = json.parseToJsonElement(enJson).jsonArray[0].jsonObject
        assertEquals("Soft Ad", enItem["categoryLabel"]?.jsonPrimitive?.content)
        assertEquals("Author Blocklist", enItem["sourceLabel"]?.jsonPrimitive?.content)

        val enScript = WebFeedInjector.buildBootstrapScript("MASK", true, isZh = false)
        assertTrue(enScript.contains("isZh: false"))
        assertTrue(enScript.contains("Not an Ad"))
        assertTrue(enScript.contains("Expand"))
        assertTrue(enScript.contains(".cf-xhs-badge-overlay"))
        assertTrue(enScript.contains(".cf-xhs-card-flagged"))
    }

    @Test
    fun urlPolicy_sanitizesMobileUaAndProvidesDesktopUa() {
        val rawMobileUa =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        val sanitized = WebUrlPolicy.sanitizeUserAgent(rawMobileUa, desktopMode = false)
        assertFalse(sanitized.contains("; wv"))
        assertFalse(sanitized.contains("Version/4.0 "))
        assertTrue(sanitized.contains("Chrome/131.0.0.0"))

        val desktop = WebUrlPolicy.sanitizeUserAgent(rawMobileUa, desktopMode = true)
        assertTrue(desktop.contains("Macintosh"))
        assertFalse(desktop.contains("Mobile"))
    }

    @Test
    fun bridgeProtocol_parsesBatchAndFormatsVerdictsWithThreshold() {
        val rawBatch = """
            [
              {
                "domId": "cf_1",
                "postKey": "/user/status/12345",
                "platform": "X",
                "screenContext": "SINGLE_COLUMN_FEED",
                "author": "@rumor_acc",
                "content": "突发震惊：下周起全部账户冻结！",
                "hasNativeAdMarker": false
              },
              {
                "domId": "cf_2",
                "postKey": "/explore/abc",
                "platform": "XIAOHONGSHU",
                "screenContext": "WATERFALL_GRID",
                "author": "种草君",
                "content": "这款面霜真的绝了",
                "hasNativeAdMarker": true,
                "nativeAdHint": "广告"
              }
            ]
        """.trimIndent()

        val parsed = WebBridgeProtocol.parseIncomingBatch(rawBatch, "https://x.com/home")
        assertEquals(2, parsed.size)
        assertEquals("cf_1", parsed[0].first)
        assertEquals(SocialPlatform.X, parsed[0].second.platform)
        assertEquals("cf_2", parsed[1].first)
        assertEquals(SocialPlatform.XIAOHONGSHU, parsed[1].second.platform)
        assertTrue(parsed[1].second.hasNativeAdMarker)

        val settings = AppSettings(confidenceThreshold = 0.75f, enableFactCheckButton = true)
        val misinfoVerdict = FilterVerdict(
            postIdHash = parsed[0].second.postIdHash,
            category = FilterCategory.SUSPECTED_MISINFO,
            confidence = 0.89f,
            reason = "无信源震惊体",
            source = VerdictSource.L2_LLM,
            platform = SocialPlatform.X,
            previewText = parsed[0].second.content,
            author = parsed[0].second.author
        )
        val lowConfAd = FilterVerdict(
            postIdHash = parsed[1].second.postIdHash,
            category = FilterCategory.SOFT_AD,
            confidence = 0.60f,
            reason = "低置信度猜测",
            source = VerdictSource.L2_LLM,
            platform = SocialPlatform.XIAOHONGSHU,
            previewText = parsed[1].second.content,
            author = parsed[1].second.author
        )

        val formatted = WebBridgeProtocol.formatVerdictsJson(
            listOf("cf_1" to misinfoVerdict, "cf_2" to lowConfAd),
            settings
        )
        val arr = json.parseToJsonElement(formatted).jsonArray
        assertEquals(2, arr.size)

        val item1 = arr[0].jsonObject
        assertTrue(item1["shouldFlag"]!!.jsonPrimitive.boolean)
        assertTrue(item1["allowFactCheck"]!!.jsonPrimitive.boolean)
        assertEquals("#FF5252", item1["accentColor"]!!.jsonPrimitive.content)

        val item2 = arr[1].jsonObject
        assertFalse(item2["shouldFlag"]!!.jsonPrimitive.boolean)
        assertFalse(item2["allowFactCheck"]!!.jsonPrimitive.boolean)
    }
}
