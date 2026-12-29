package io.github.clearfeed

import io.github.clearfeed.filter.PromptTemplates
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.AuthorNormalization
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

    @Test
    fun multiPlatform_detectsAllSixPlatformsAndDesktopRecommendations() {
        assertEquals(SocialPlatform.X, WebUrlPolicy.detectPlatform("https://x.com/home"))
        assertEquals(SocialPlatform.XIAOHONGSHU, WebUrlPolicy.detectPlatform("https://www.rednote.com/explore"))
        assertEquals(SocialPlatform.REDDIT, WebUrlPolicy.detectPlatform("https://www.reddit.com/r/androiddev/"))
        assertEquals(SocialPlatform.REDDIT, WebUrlPolicy.detectPlatform("https://redd.it/abc123"))
        assertEquals(SocialPlatform.THREADS, WebUrlPolicy.detectPlatform("https://www.threads.net/@meta/post/C123"))
        assertEquals(SocialPlatform.THREADS, WebUrlPolicy.detectPlatform("https://www.threads.com/@meta"))
        assertEquals(SocialPlatform.BLUESKY, WebUrlPolicy.detectPlatform("https://bsky.app/profile/bsky.app"))
        assertEquals(SocialPlatform.ZHIHU, WebUrlPolicy.detectPlatform("https://zhuanlan.zhihu.com/p/123456789"))

        assertEquals(WebUrlPolicy.REDDIT_URL, WebUrlPolicy.defaultUrlFor(SocialPlatform.REDDIT))
        assertEquals(WebUrlPolicy.THREADS_URL, WebUrlPolicy.defaultUrlFor(SocialPlatform.THREADS))
        assertEquals(WebUrlPolicy.BLUESKY_URL, WebUrlPolicy.defaultUrlFor(SocialPlatform.BLUESKY))
        assertEquals(WebUrlPolicy.ZHIHU_URL, WebUrlPolicy.defaultUrlFor(SocialPlatform.ZHIHU))

        assertEquals("x.com", WebUrlPolicy.hostLabelFor(SocialPlatform.X))
        assertEquals("xiaohongshu.com", WebUrlPolicy.hostLabelFor(SocialPlatform.XIAOHONGSHU))
        assertEquals("reddit.com", WebUrlPolicy.hostLabelFor(SocialPlatform.REDDIT))
        assertEquals("threads.net", WebUrlPolicy.hostLabelFor(SocialPlatform.THREADS))
        assertEquals("bsky.app", WebUrlPolicy.hostLabelFor(SocialPlatform.BLUESKY))
        assertEquals("zhihu.com", WebUrlPolicy.hostLabelFor(SocialPlatform.ZHIHU))

        assertTrue(WebUrlPolicy.recommendedDesktopMode("https://www.xiaohongshu.com/explore"))
        assertTrue(WebUrlPolicy.recommendedDesktopMode("https://www.zhihu.com/"))
        assertFalse(WebUrlPolicy.recommendedDesktopMode("https://x.com/home"))
        assertFalse(WebUrlPolicy.recommendedDesktopMode("https://www.reddit.com/"))
        assertFalse(WebUrlPolicy.recommendedDesktopMode("https://www.threads.net/"))
        assertFalse(WebUrlPolicy.recommendedDesktopMode("https://bsky.app/"))

        assertTrue(WebUrlPolicy.isAuthPage("https://www.zhihu.com/signin?next=%2F"))
        assertTrue(WebUrlPolicy.isAuthPage("https://www.reddit.com/register/"))
        assertTrue(WebUrlPolicy.isAuthPage("https://www.instagram.com/accounts/login/"))
        assertEquals(SocialPlatform.XIAOHONGSHU, WebUrlPolicy.detectPlatform(WebUrlPolicy.REDNOTE_LOGIN_URL))
        assertTrue(WebUrlPolicy.isAuthPage(WebUrlPolicy.REDNOTE_LOGIN_URL))

        val wideViewportJs = WebFeedInjector.buildViewportOverrideScript(forceWideDesktop = true)
        assertTrue(wideViewportJs.contains("width=1080"))
        assertTrue(wideViewportJs.contains("user-scalable=yes"))

        val readViewportJs = WebFeedInjector.buildViewportOverrideScript(forceWideDesktop = false)
        assertTrue(readViewportJs.contains("width=device-width"))
        assertTrue(readViewportJs.contains("user-scalable=yes"))
    }

    @Test
    fun multiPlatform_buildsDeepLinksAndPrefersAppLinksWhereAppropriate() {
        val redditPost = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.reddit.com/r/Kotlin/comments/1abcde/cool_post/"
        )
        assertEquals("reddit://www.reddit.com/comments/1abcde", redditPost?.primarySchemeUri)
        assertEquals("com.reddit.frontpage", redditPost?.targetPackage)
        assertTrue(redditPost?.preferAppLink == true)

        val redditHome = WebUrlPolicy.buildExternalAppLaunchPlan("https://www.reddit.com/")
        assertEquals("reddit://www.reddit.com/", redditHome?.primarySchemeUri)

        val threadsPost = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.threads.net/@zuck/post/C8abc_123"
        )
        assertEquals("barcelona://main", threadsPost?.primarySchemeUri)
        assertEquals("com.instagram.barcelona", threadsPost?.targetPackage)
        assertTrue(threadsPost?.preferAppLink == true)
        assertEquals("C8abc_123", WebUrlPolicy.extractPostId("https://www.threads.net/@zuck/post/C8abc_123"))

        val bskyPost = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://bsky.app/profile/alice.bsky.social/post/3k7xyz"
        )
        assertEquals("bluesky://", bskyPost?.primarySchemeUri)
        assertEquals("xyz.blueskyweb.app", bskyPost?.targetPackage)
        assertTrue(bskyPost?.preferAppLink == true)
        assertEquals("3k7xyz", WebUrlPolicy.extractPostId("https://bsky.app/profile/alice.bsky.social/post/3k7xyz"))

        val zhihuAnswer = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.zhihu.com/question/123456/answer/789012"
        )
        assertEquals("zhihu://answer/789012", zhihuAnswer?.primarySchemeUri)
        assertEquals("com.zhihu.android", zhihuAnswer?.targetPackage)
        assertFalse(zhihuAnswer?.preferAppLink == true)

        val zhihuArticle = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://zhuanlan.zhihu.com/p/654321"
        )
        assertEquals("zhihu://articles/654321", zhihuArticle?.primarySchemeUri)

        val zhihuQuestion = WebUrlPolicy.buildExternalAppLaunchPlan(
            "https://www.zhihu.com/question/123456"
        )
        assertEquals("zhihu://question/123456", zhihuQuestion?.primarySchemeUri)

        val zhihuHome = WebUrlPolicy.buildExternalAppLaunchPlan("https://www.zhihu.com/")
        assertEquals("zhihu://feed", zhihuHome?.primarySchemeUri)
    }

    @Test
    fun multiPlatform_injectorScriptBatchParsingSettingsAndPrompts() {
        val script = WebFeedInjector.buildBootstrapScript("MASK", true, isZh = false)
        assertTrue(script.contains("shreddit-post"))
        assertTrue(script.contains("threads.net"))
        assertTrue(script.contains("bsky.app"))
        assertTrue(script.contains("zhihu.com"))
        assertTrue(script.contains("shadowRoot"))
        assertTrue(script.contains("data-cf-for"))

        val rawBatch = """
            [
              {"domId":"r1","platform":"REDDIT","author":"","content":"[r/saas] I built this amazing tool"},
              {"domId":"t1","platform":"THREADS","author":"","content":"Comment YES for my guide"},
              {"domId":"b1","platform":"BLUESKY","author":"","content":"Free airdrop link"},
              {"domId":"z1","platform":"ZHIHU","author":"","content":"谢邀，这款好物亲测推荐"}
            ]
        """.trimIndent()
        val parsed = WebBridgeProtocol.parseIncomingBatch(rawBatch, "https://www.reddit.com/")
        assertEquals(4, parsed.size)
        assertEquals("Reddit User", parsed[0].second.author)
        assertEquals("Threads User", parsed[1].second.author)
        assertEquals("Bluesky User", parsed[2].second.author)
        assertEquals("知乎用户", parsed[3].second.author)

        assertEquals(null, AuthorNormalization.normalizeKey(SocialPlatform.REDDIT, "Reddit User"))
        assertEquals(null, AuthorNormalization.normalizeKey(SocialPlatform.ZHIHU, "知乎用户"))
        assertEquals(null, AuthorNormalization.normalizeKey(SocialPlatform.ZHIHU, "匿名用户"))

        val customSettings = AppSettings(
            enableX = false,
            enableXiaohongshu = true,
            enableReddit = true,
            enableThreads = false,
            enableBluesky = false,
            enableZhihu = true
        )
        assertEquals(
            listOf(SocialPlatform.XIAOHONGSHU, SocialPlatform.REDDIT, SocialPlatform.ZHIHU),
            customSettings.enabledBrowserPlatforms()
        )
        val allOff = AppSettings(
            enableX = false,
            enableXiaohongshu = false,
            enableReddit = false,
            enableThreads = false,
            enableBluesky = false,
            enableZhihu = false
        )
        assertEquals(listOf(SocialPlatform.X), allOff.enabledBrowserPlatforms())

        val zhPrompt = PromptTemplates.buildScreeningSystemInstruction(AppSettings(appLanguage = AppLanguage.ZH))
        val enPrompt = PromptTemplates.buildScreeningSystemInstruction(AppSettings(appLanguage = AppLanguage.EN))
        for (p in listOf("Reddit", "Threads", "Bluesky")) {
            assertTrue(zhPrompt.contains(p))
            assertTrue(enPrompt.contains(p))
        }
        assertTrue(zhPrompt.contains("知乎"))
        assertTrue(enPrompt.contains("Zhihu"))
    }

    @Test
    fun stealthModeAndImageExtraction_defaultsScriptAndSanitization() {
        val defaults = AppSettings()
        assertEquals(AnchoredOverlayMode.STEALTH, defaults.anchoredOverlayMode)
        assertTrue(defaults.enableBrowserVision)

        val script = WebFeedInjector.buildBootstrapScript("STEALTH", true, isZh = true)
        assertTrue(script.contains(".cf-stealth-hidden"))
        assertTrue(script.contains("data-cf-stealth-hidden"))
        assertTrue(script.contains("[data-cf-ghost=\"1\"]"))
        assertFalse(script.contains("[data-cf-ghost=\"1\"] { position: relative !important;"))
        assertTrue(script.contains("data-cf-post-key"))
        assertTrue(script.contains(".cf-xhs-ghost-tap-shield"))
        assertTrue(script.contains(".cf-xhs-ghost-label"))
        assertTrue(script.contains(".cf-xhs-ghost-reason"))
        assertTrue(script.contains(".cf-xhs-ghost-hint"))
        assertTrue(script.contains("verdictsByKey"))
        assertTrue(script.contains("applyCachedVerdictsFast"))
        assertTrue(script.contains("requestAnimationFrame"))
        assertTrue(script.contains("takeRecords"))
        assertTrue(script.contains("data-cf-href"))
        assertTrue(script.contains("extractPrimaryImageUrl"))
        assertTrue(script.contains("SUSPECTED_MISINFO"))

        val rawBatch = """
            [
              {"domId":"i1","platform":"XIAOHONGSHU","author":"种草君","content":"超好用","imageUrl":"https://sns-img.xhscdn.com/cover.jpg"},
              {"domId":"i2","platform":"XIAOHONGSHU","author":"旅行家","content":"这是一个很长的游记标题超过四十五个字符用来测试不会误触发看图多模态识别消耗额外的Token和流量费用","imageUrl":"https://sns-img.xhscdn.com/long.jpg"},
              {"domId":"i3","platform":"X","author":"@bad","content":"","imageUrl":"javascript:alert(1)"},
              {"domId":"i4","platform":"X","author":"@imgonly","content":"","imageUrl":"https://pbs.twimg.com/media/abc.jpg"}
            ]
        """.trimIndent()
        val parsed = WebBridgeProtocol.parseIncomingBatch(rawBatch, "https://www.rednote.com/explore")
        assertEquals(3, parsed.size)
        assertEquals("https://sns-img.xhscdn.com/cover.jpg", parsed[0].second.imageUrl)
        assertTrue(parsed[0].second.isImageHeavyShortText)
        assertFalse(parsed[1].second.isImageHeavyShortText)
        assertEquals("https://pbs.twimg.com/media/abc.jpg", parsed[2].second.imageUrl)
        assertTrue(parsed[2].second.isImageHeavyShortText)
        assertEquals(null, WebUrlPolicy.sanitizeImageUrl("data:image/png;base64,abc"))
    }

    @Test
    fun riskControlMitigation_domainLoginUaMatchShortCaptionAndNoPolling() {
        assertEquals(
            WebUrlPolicy.XHS_LOGIN_URL,
            WebUrlPolicy.xiaohongshuLoginUrlFor("https://www.xiaohongshu.com/explore")
        )
        assertEquals(
            WebUrlPolicy.REDNOTE_LOGIN_URL,
            WebUrlPolicy.xiaohongshuLoginUrlFor("https://www.rednote.com/explore")
        )
        assertTrue(WebUrlPolicy.isAuthPage("https://www.xiaohongshu.com/website-login/captcha"))
        assertTrue(WebUrlPolicy.isAuthPage("https://example.com/verify/step"))

        val mobileUa134 =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/134.0.6998.135 Mobile Safari/537.36"
        val desktop134 = WebUrlPolicy.sanitizeUserAgent(mobileUa134, desktopMode = true)
        assertTrue(desktop134.contains("Chrome/134.0.6998.135"))
        assertTrue(desktop134.contains("Macintosh"))

        val shortCaptionBatch = """
            [
              {"domId":"s1","platform":"X","author":"@a","content":"这是一个二十字左右的普通小红书标题示例","imageUrl":"https://pbs.twimg.com/media/s1.jpg"},
              {"domId":"s2","platform":"X","author":"@b","content":"好物分享","imageUrl":"https://pbs.twimg.com/media/s2.jpg"}
            ]
        """.trimIndent()
        val parsed = WebBridgeProtocol.parseIncomingBatch(shortCaptionBatch, "https://x.com/home")
        assertFalse(parsed[0].second.isImageHeavyShortText)
        assertTrue(parsed[1].second.isImageHeavyShortText)

        val script = WebFeedInjector.buildBootstrapScript("STEALTH", true, isZh = true)
        assertFalse(script.contains("setInterval("))
        assertTrue(script.contains("isAuthOrCaptchaView"))

        val envScript = WebFeedInjector.buildDesktopEnvAlignmentScript()
        assertTrue(envScript.contains("MacIntel"))
        assertTrue(envScript.contains("webdriver"))
    }
}
