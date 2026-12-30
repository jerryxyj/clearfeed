package io.github.clearfeed

import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UiNode
import io.github.clearfeed.parser.GenericFeedPlatformAdapter
import io.github.clearfeed.parser.XPlatformAdapter
import io.github.clearfeed.parser.XiaohongshuPlatformAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAdaptersTest {

    @Test
    fun xAdapter_extractsTweetAndDetectsPromotedAndFiltersNoise() {
        val promotedRow = UiNode(
            className = "android.view.ViewGroup",
            bounds = NodeBounds(0, 300, 1080, 760),
            children = listOf(
                UiNode(text = "BrandOfficial", bounds = NodeBounds(140, 320, 420, 360)),
                UiNode(text = "@brand_ads", bounds = NodeBounds(430, 320, 620, 360)),
                UiNode(
                    viewId = "com.twitter.android:id/promoted_indicator",
                    text = "Promoted",
                    bounds = NodeBounds(140, 365, 300, 395)
                ),
                UiNode(
                    text = "Try our cloud hosting today with 50% off for new startups.",
                    bounds = NodeBounds(140, 410, 1020, 560)
                ),
                UiNode(text = "Reply", bounds = NodeBounds(140, 680, 220, 720)),
                UiNode(text = "1.2K", bounds = NodeBounds(240, 680, 320, 720)),
                UiNode(text = "Like", bounds = NodeBounds(500, 680, 580, 720))
            )
        )

        val organicRow = UiNode(
            className = "android.view.ViewGroup",
            bounds = NodeBounds(0, 800, 1080, 1280),
            children = listOf(
                UiNode(text = "@kotlin_dev", bounds = NodeBounds(140, 820, 420, 860)),
                UiNode(text = "2h", bounds = NodeBounds(440, 820, 500, 860)),
                UiNode(
                    text = "Coroutines structured concurrency keeps AccessibilityService clean and leak-free.",
                    bounds = NodeBounds(140, 880, 1020, 1060)
                ),
                UiNode(text = "Repost", bounds = NodeBounds(320, 1180, 420, 1220))
            )
        )

        val root = UiNode(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 200, 1080, 2200),
                    children = listOf(promotedRow, organicRow)
                )
            )
        )

        val adapter = XPlatformAdapter()
        val posts = adapter.extractVisiblePosts(root, screenWidth = 1080, screenHeight = 2400)

        assertEquals(2, posts.size)
        assertEquals(SocialPlatform.X, posts[0].platform)
        assertTrue(posts[0].hasNativeAdMarker)
        assertEquals("@brand_ads", posts[0].author)
        assertFalse(posts[0].content.contains("Reply"))
        assertFalse(posts[0].content.contains("1.2K"))

        assertFalse(posts[1].hasNativeAdMarker)
        assertEquals("@kotlin_dev", posts[1].author)
        assertTrue(posts[1].content.contains("Coroutines structured concurrency"))
    }

    @Test
    fun xhsAdapter_detectsWaterfallGridWithTwoColumns() {
        val leftCard = UiNode(
            className = "android.widget.FrameLayout",
            isClickable = true,
            bounds = NodeBounds(16, 260, 524, 980),
            children = listOf(
                UiNode(text = "姐妹们听劝！这款修护精华真的绝了", bounds = NodeBounds(24, 780, 510, 880)),
                UiNode(text = "美妆小鹿", bounds = NodeBounds(24, 900, 220, 940)),
                UiNode(text = "广告", bounds = NodeBounds(420, 900, 500, 940))
            )
        )
        val rightCard = UiNode(
            className = "android.widget.FrameLayout",
            isClickable = true,
            bounds = NodeBounds(556, 260, 1064, 1020),
            children = listOf(
                UiNode(text = "周末川西三天徒步攻略，景色太震撼", bounds = NodeBounds(566, 800, 1048, 920)),
                UiNode(text = "户外阿明", bounds = NodeBounds(566, 940, 760, 980))
            )
        )

        val root = UiNode(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(leftCard, rightCard)
        )

        val adapter = XiaohongshuPlatformAdapter()
        val posts = adapter.extractVisiblePosts(root, screenWidth = 1080, screenHeight = 2400)

        assertEquals(2, posts.size)
        assertEquals(ScreenContext.WATERFALL_GRID, posts[0].screenContext)
        assertTrue(posts[0].hasNativeAdMarker)
        assertEquals("美妆小鹿", posts[0].author)

        assertEquals(ScreenContext.WATERFALL_GRID, posts[1].screenContext)
        assertFalse(posts[1].hasNativeAdMarker)
        assertEquals("户外阿明", posts[1].author)
    }

    @Test
    fun xhsAdapter_detectsNoteDetailAndImageHeavyShortText() {
        val root = UiNode(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(text = "薯条日记", bounds = NodeBounds(140, 140, 380, 200)),
                UiNode(text = "绝绝子！", bounds = NodeBounds(40, 1420, 1040, 1500)),
                UiNode(text = "说点什么...", bounds = NodeBounds(40, 2000, 1040, 2080))
            )
        )

        val adapter = XiaohongshuPlatformAdapter()
        val posts = adapter.extractVisiblePosts(root, screenWidth = 1080, screenHeight = 2400)

        assertEquals(1, posts.size)
        assertEquals(ScreenContext.POST_DETAIL, posts[0].screenContext)
        assertTrue(posts[0].isImageHeavyShortText)
        assertEquals("薯条日记", posts[0].author)
        assertFalse(posts[0].content.contains("说点什么"))
    }

    @Test
    fun xAdapter_preservesSingleCompositeContentDescAndNestedRows() {
        val singleDescTweet = UiNode(
            className = "android.view.View",
            contentDesc = "Alice @alice_dev · 1h. Building a fast open-source feed cleaner for Android.",
            bounds = NodeBounds(0, 300, 1080, 620)
        )
        val wrappedRoot = UiNode(
            className = "android.widget.FrameLayout",
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 200, 1080, 2200),
                    children = listOf(
                        UiNode(
                            className = "android.widget.FrameLayout",
                            bounds = NodeBounds(0, 200, 1080, 2200),
                            children = listOf(singleDescTweet)
                        )
                    )
                )
            )
        )

        val posts = XPlatformAdapter().extractVisiblePosts(wrappedRoot, 1080, 2400)
        assertEquals(1, posts.size)
        assertEquals("@alice_dev", posts[0].author)
        assertTrue(posts[0].content.contains("Building a fast open-source feed cleaner"))
    }

    @Test
    fun xhsAdapter_extractsNonClickableListChildAndSingleWaterfallCard() {
        val recycler = UiNode(
            className = "androidx.recyclerview.widget.RecyclerView",
            isScrollable = true,
            bounds = NodeBounds(0, 220, 1080, 2200),
            children = listOf(
                UiNode(
                    className = "android.widget.FrameLayout",
                    isClickable = false,
                    bounds = NodeBounds(16, 260, 524, 980),
                    children = listOf(
                        UiNode(text = "超好用的周末露营装备分享清单", bounds = NodeBounds(24, 780, 510, 880)),
                        UiNode(text = "露营阿凯", bounds = NodeBounds(24, 900, 220, 940))
                    )
                )
            )
        )
        val root = UiNode(bounds = NodeBounds(0, 0, 1080, 2400), children = listOf(recycler))

        val posts = XiaohongshuPlatformAdapter().extractVisiblePosts(root, 1080, 2400)
        assertEquals(1, posts.size)
        assertEquals(ScreenContext.WATERFALL_GRID, posts[0].screenContext)
        assertEquals("露营阿凯", posts[0].author)
    }

    @Test
    fun genericFeedAdapter_extractsRedditAndZhihuPosts() {
        val defaults = GenericFeedPlatformAdapter.defaultAdapters()
        val redditAdapter = defaults.first { it.platform == SocialPlatform.REDDIT }
        val zhihuAdapter = defaults.first { it.platform == SocialPlatform.ZHIHU }

        val redditRoot = UiNode(
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 200, 1080, 2200),
                    children = listOf(
                        UiNode(
                            bounds = NodeBounds(0, 280, 1080, 740),
                            children = listOf(
                                UiNode(text = "u/cloud_vendor", bounds = NodeBounds(32, 300, 320, 340)),
                                UiNode(text = "Promoted", bounds = NodeBounds(340, 300, 500, 340)),
                                UiNode(text = "Scale your cluster in 1 click today.", bounds = NodeBounds(32, 380, 1020, 500))
                            )
                        )
                    )
                )
            )
        )
        val redditPosts = redditAdapter.extractVisiblePosts(redditRoot, 1080, 2400)
        assertEquals(1, redditPosts.size)
        assertEquals("u/cloud_vendor", redditPosts[0].author)
        assertTrue(redditPosts[0].hasNativeAdMarker)

        val zhihuRoot = UiNode(
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 200, 1080, 2200),
                    children = listOf(
                        UiNode(
                            bounds = NodeBounds(0, 280, 1080, 740),
                            children = listOf(
                                UiNode(text = "如何评价 2026 年的开源桌面工具？", bounds = NodeBounds(32, 300, 1020, 360)),
                                UiNode(text = "盐选推荐", bounds = NodeBounds(32, 380, 220, 420)),
                                UiNode(text = "分享几个实测高效且免费的工具。", bounds = NodeBounds(32, 440, 1020, 560))
                            )
                        )
                    )
                )
            )
        )
        val zhihuPosts = zhihuAdapter.extractVisiblePosts(zhihuRoot, 1080, 2400)
        assertEquals(1, zhihuPosts.size)
        assertEquals(SocialPlatform.ZHIHU, zhihuPosts[0].platform)
        assertTrue(zhihuPosts[0].hasNativeAdMarker)
    }

    @Test
    fun adapters_stripVideoCountdownTimersAndExposeRawCardBounds() {
        fun makeXTree(timer: String): UiNode = UiNode(
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 150, 1080, 2250),
                    children = listOf(
                        UiNode(
                            bounds = NodeBounds(0, 300, 1080, 900),
                            children = listOf(
                                UiNode(text = "@video_ad", bounds = NodeBounds(140, 320, 400, 360)),
                                UiNode(text = "Promoted", bounds = NodeBounds(140, 365, 300, 395)),
                                UiNode(text = "Watch our product demo video now.", bounds = NodeBounds(140, 410, 1000, 470)),
                                UiNode(text = timer, bounds = NodeBounds(800, 780, 950, 820))
                            )
                        )
                    )
                )
            )
        )
        val xAdapter = XPlatformAdapter()
        val p1 = xAdapter.extractVisiblePosts(makeXTree("0:15"), 1080, 2400)
        val p2 = xAdapter.extractVisiblePosts(makeXTree("0:14"), 1080, 2400)
        assertEquals(1, p1.size)
        assertEquals(1, p2.size)
        assertEquals(p1[0].postIdHash, p2[0].postIdHash)
        assertFalse(p1[0].content.contains("0:15"))

        val emptyTextXhsRoot = UiNode(
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 150, 1080, 2250),
                    children = listOf(
                        UiNode(
                            isClickable = true,
                            bounds = NodeBounds(16, 200, 524, 500)
                        )
                    )
                )
            )
        )
        val rawBounds = XiaohongshuPlatformAdapter().extractVisibleCardBounds(emptyTextXhsRoot, 1080, 2400)
        assertEquals(1, rawBounds.size)
        assertEquals(NodeBounds(16, 200, 524, 500), rawBounds[0])
    }

    @Test
    fun xhsAdapter_skipsHalfBoundShortAuthorOnlyCardAfterRefresh() {
        val root = UiNode(
            bounds = NodeBounds(0, 0, 1080, 2400),
            children = listOf(
                UiNode(
                    className = "androidx.recyclerview.widget.RecyclerView",
                    isScrollable = true,
                    bounds = NodeBounds(0, 150, 1080, 2250),
                    children = listOf(
                        UiNode(
                            isClickable = true,
                            bounds = NodeBounds(16, 260, 524, 920),
                            children = listOf(
                                UiNode(text = "阿杰日常", bounds = NodeBounds(24, 860, 220, 900))
                            )
                        ),
                        UiNode(
                            isClickable = true,
                            bounds = NodeBounds(556, 260, 1064, 920),
                            children = listOf(
                                UiNode(text = "这是一个超过十个字符的完整笔记标题", bounds = NodeBounds(564, 820, 1040, 890))
                            )
                        )
                    )
                )
            )
        )

        val posts = XiaohongshuPlatformAdapter().extractVisiblePosts(root, 1080, 2400)
        assertEquals(1, posts.size)
        assertEquals("这是一个超过十个字符的完整笔记标题", posts[0].content)
    }
}
