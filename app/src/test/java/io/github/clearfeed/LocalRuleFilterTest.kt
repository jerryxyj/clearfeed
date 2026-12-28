package io.github.clearfeed

import io.github.clearfeed.filter.LocalRuleFilter
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalRuleFilterTest {
    private val filter = LocalRuleFilter()
    private val settings = AppSettings()

    private fun post(content: String, hasNativeAd: Boolean = false) = ExtractedPost(
        postIdHash = "hash_${content.hashCode()}",
        platform = SocialPlatform.X,
        screenContext = ScreenContext.SINGLE_COLUMN_FEED,
        author = "@user",
        content = content,
        bounds = NodeBounds(0, 0, 1080, 400),
        hasNativeAdMarker = hasNativeAd
    )

    @Test
    fun nativeAdMarker_returnsHardAd() {
        val verdict = filter.evaluate(post("Anything here", hasNativeAd = true), settings)
        assertNotNull(verdict)
        assertEquals(FilterCategory.HARD_AD, verdict?.category)
        assertEquals(VerdictSource.L1_LOCAL_RULE, verdict?.source)
        assertEquals(0.99f, verdict?.confidence)
    }

    @Test
    fun cryptoRebate_returnsAffiliateBait() {
        val verdict = filter.evaluate(post("用我的邀请码注册币安永久返佣45%"), settings)
        assertNotNull(verdict)
        assertEquals(FilterCategory.AFFILIATE_BAIT, verdict?.category)
    }

    @Test
    fun customKeyword_matchesUserRule() {
        val customSettings = settings.copy(customBlockedKeywords = "卖课大师,割韭菜")
        val verdict = filter.evaluate(post("这个AI卖课大师又在发焦虑帖了"), customSettings)
        assertNotNull(verdict)
        assertEquals(FilterCategory.AFFILIATE_BAIT, verdict?.category)
    }

    @Test
    fun normalPost_returnsNullSoItGoesToLlm() {
        val verdict = filter.evaluate(post("今天在公园跑步五公里，秋风很舒服。"), settings)
        assertNull(verdict)
    }
}
