package io.github.clearfeed

import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import io.github.clearfeed.model.computePostHash
import io.github.clearfeed.service.AccessibilityPackagePolicy
import io.github.clearfeed.service.PackageEventDecision
import io.github.clearfeed.service.ScrollDeltaTracker
import io.github.clearfeed.service.SpatialOverlayTracker
import io.github.clearfeed.service.VerdictMemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AccessibilityOverlayTrackerTest {

    @Test
    fun packagePolicy_ignoresSelfOverlayEventsWhileAnotherAppIsInForeground() {
        val decision = AccessibilityPackagePolicy.decidePackageAction(
            eventPkg = "io.github.clearfeed",
            selfPkg = "io.github.clearfeed",
            activeMonitoredPkg = "com.xingin.xhs",
            foregroundAppPkg = "com.xingin.xhs",
            isEventPkgMonitored = true,
            isWindowStateChanged = true
        )
        assertEquals(PackageEventDecision.IGNORE_NOISE, decision)
    }

    @Test
    fun packagePolicy_allowsSimulatorWhenClearFeedIsForegroundApp() {
        val decision = AccessibilityPackagePolicy.decidePackageAction(
            eventPkg = "io.github.clearfeed",
            selfPkg = "io.github.clearfeed",
            activeMonitoredPkg = "",
            foregroundAppPkg = "io.github.clearfeed",
            isEventPkgMonitored = true,
            isWindowStateChanged = true
        )
        assertEquals(PackageEventDecision.PROCESS_TARGET, decision)
    }

    @Test
    fun packagePolicy_ignoresSystemUiAndKeyboardNoise() {
        assertEquals(
            PackageEventDecision.IGNORE_NOISE,
            AccessibilityPackagePolicy.decidePackageAction(
                eventPkg = "com.android.systemui",
                selfPkg = "io.github.clearfeed",
                activeMonitoredPkg = "com.twitter.android",
                foregroundAppPkg = "com.twitter.android",
                isEventPkgMonitored = false,
                isWindowStateChanged = true
            )
        )
        assertEquals(
            PackageEventDecision.IGNORE_NOISE,
            AccessibilityPackagePolicy.decidePackageAction(
                eventPkg = "com.google.android.inputmethod.latin",
                selfPkg = "io.github.clearfeed",
                activeMonitoredPkg = "com.twitter.android",
                foregroundAppPkg = "com.twitter.android",
                isEventPkgMonitored = false,
                isWindowStateChanged = true
            )
        )
    }

    @Test
    fun packagePolicy_clearsOverlaysWhenSwitchingToLauncher() {
        val decision = AccessibilityPackagePolicy.decidePackageAction(
            eventPkg = "com.google.android.apps.nexuslauncher",
            selfPkg = "io.github.clearfeed",
            activeMonitoredPkg = "com.xingin.xhs",
            foregroundAppPkg = "com.google.android.apps.nexuslauncher",
            isEventPkgMonitored = false,
            isWindowStateChanged = true
        )
        assertEquals(PackageEventDecision.CLEAR_ON_APP_EXIT, decision)
    }

    @Test
    fun memoryCache_matchesExactHashAndPartialScrollContentFallback() {
        val cache = VerdictMemoryCache()
        val fullPost = ExtractedPost(
            postIdHash = computePostHash(SocialPlatform.X, "@brand_ads", "Try our cloud hosting today with 50% off"),
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@brand_ads",
            content = "Try our cloud hosting today with 50% off",
            bounds = NodeBounds(0, 300, 1080, 700),
            hasNativeAdMarker = true
        )
        val verdict = FilterVerdict(
            postIdHash = fullPost.postIdHash,
            category = FilterCategory.HARD_AD,
            confidence = 0.98f,
            reason = "官方推广标记",
            source = VerdictSource.L1_LOCAL_RULE,
            platform = SocialPlatform.X,
            previewText = fullPost.content,
            author = fullPost.author
        )
        cache.putVerdict(fullPost, verdict)

        val exactHit = cache.getForPost(fullPost)
        assertNotNull(exactHit)
        assertEquals(fullPost.postIdHash, exactHit?.postIdHash)

        // Simulate author scrolled off top edge during scroll
        val partiallyScrolled = fullPost.copy(
            author = "X 用户",
            postIdHash = computePostHash(SocialPlatform.X, "X 用户", fullPost.content)
        )
        val fallbackHit = cache.getForPost(partiallyScrolled)
        assertNotNull(fallbackHit)
        assertEquals(partiallyScrolled.postIdHash, fallbackHit?.postIdHash)
        assertEquals(FilterCategory.HARD_AD, fallbackHit?.category)

        val unrelated = fullPost.copy(
            author = "@other",
            content = "A completely different organic post about Kotlin coroutines",
            postIdHash = "deadbeef"
        )
        assertNull(cache.getForPost(unrelated))
    }

    @Test
    fun memoryCache_matchesPrefixWhenTrailingLinesAreClipped() {
        val cache = VerdictMemoryCache()
        val fullContent = "Sponsored launch event: Try our new developer platform with 50% off for teams worldwide."
        val fullPost = ExtractedPost(
            postIdHash = computePostHash(SocialPlatform.X, "@vendor", fullContent),
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@vendor",
            content = fullContent,
            bounds = NodeBounds(0, 200, 1080, 900)
        )
        val verdict = FilterVerdict(
            postIdHash = fullPost.postIdHash,
            category = FilterCategory.HARD_AD,
            confidence = 0.95f,
            reason = "品牌推广",
            source = VerdictSource.L2_LLM,
            platform = SocialPlatform.X,
            previewText = fullContent,
            author = "@vendor"
        )
        cache.putVerdict(fullPost, verdict)

        val clippedContent = fullContent.take(28)
        val clippedPost = fullPost.copy(
            author = "X 用户",
            content = clippedContent,
            postIdHash = computePostHash(SocialPlatform.X, "X 用户", clippedContent)
        )
        val hit = cache.getForPost(clippedPost)
        assertNotNull(hit)
        assertEquals(clippedPost.postIdHash, hit?.postIdHash)
        assertEquals(FilterCategory.HARD_AD, hit?.category)
    }

    @Test
    fun spatialTracker_tracksUnmatchedSameColumnCardAndSkipsOccupiedOrOffscreen() {
        val tracker = SpatialOverlayTracker(maxAgeMs = 1400L)
        val adPost = ExtractedPost(
            postIdHash = "ad_1",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.WATERFALL_GRID,
            author = "好物种草",
            content = "超好用精华推荐链接",
            bounds = NodeBounds(16, 400, 524, 980)
        )
        val adVerdict = FilterVerdict(
            postIdHash = "ad_1",
            category = FilterCategory.SOFT_AD,
            confidence = 0.92f,
            reason = "软广引流",
            source = VerdictSource.L2_LLM,
            platform = SocialPlatform.XIAOHONGSHU,
            previewText = adPost.content,
            author = adPost.author
        )
        // Seed active track
        val initial = tracker.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(adPost),
            matchedPairs = listOf(adPost to adVerdict),
            rawCardBounds = listOf(adPost.bounds),
            screenHeight = 2400,
            nowMs = 1000L
        )
        assertEquals(1, initial.size)

        // Frame 2: ad text scrolled off top, card shifted up by 180px; right column has an organic post
        val organicRight = ExtractedPost(
            postIdHash = "org_1",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.WATERFALL_GRID,
            author = "旅行达人",
            content = "周末海边露营记录",
            bounds = NodeBounds(556, 320, 1064, 900)
        )
        val shiftedLeftCard = NodeBounds(16, 220, 524, 800)
        val kept = tracker.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(organicRight),
            matchedPairs = emptyList(),
            rawCardBounds = listOf(shiftedLeftCard, organicRight.bounds),
            screenHeight = 2400,
            nowMs = 1100L
        )
        assertEquals(1, kept.size)
        assertEquals(shiftedLeftCard, kept[0].first.bounds)

        // Frame 3: left card is gone, only organic right card remains -> should NOT attach to organic card!
        val dropped = tracker.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(organicRight),
            matchedPairs = emptyList(),
            rawCardBounds = listOf(organicRight.bounds),
            screenHeight = 2400,
            nowMs = 1200L
        )
        assertEquals(0, dropped.size)
    }

    @Test
    fun scrollDeltaTracker_andShiftActiveTracks_computeInstantVerticalShifts() {
        val tracker = ScrollDeltaTracker()
        assertEquals(
            0,
            tracker.onScrollEvent(-1, -1, -1, -1, "androidx.recyclerview.widget.RecyclerView", 2400, 1000L)
        )
        assertEquals(
            0,
            tracker.onScrollEvent(0, 120, 120, 5000, "androidx.viewpager2.widget.ViewPager2", 2400, 1010L)
        )
        assertEquals(
            0,
            tracker.onScrollEvent(90, 10, 10, 5000, "androidx.recyclerview.widget.RecyclerView", 2400, 1020L)
        )
        assertEquals(
            -80,
            tracker.onScrollEvent(0, 80, 100, 5000, "androidx.recyclerview.widget.RecyclerView", 2400, 1030L)
        )
        assertEquals(-80L, tracker.cumulativeShiftY)

        // Legacy scrollY fallback when scrollDeltaX/Y are both -1
        val legacy = ScrollDeltaTracker()
        assertEquals(0, legacy.onScrollEvent(-1, -1, 200, 4000, "android.widget.ListView", 2400, 1000L))
        assertEquals(-65, legacy.onScrollEvent(-1, -1, 265, 4000, "android.widget.ListView", 2400, 1050L))
        assertEquals(-65L, legacy.cumulativeShiftY)

        val spatial = SpatialOverlayTracker()
        val adPost = ExtractedPost(
            postIdHash = "ad_shift",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@promo",
            content = "Instant shift test ad post content",
            bounds = NodeBounds(0, 500, 1080, 900)
        )
        val verdict = FilterVerdict(
            postIdHash = "ad_shift",
            category = FilterCategory.HARD_AD,
            confidence = 0.96f,
            reason = "广告",
            source = VerdictSource.L1_LOCAL_RULE,
            platform = SocialPlatform.X,
            previewText = adPost.content,
            author = adPost.author
        )
        spatial.reconcile(SocialPlatform.X, listOf(adPost), listOf(adPost to verdict), listOf(adPost.bounds), 2400, 1000L)
        spatial.shiftActiveTracks(-80)
        val afterShift = spatial.reconcile(
            SocialPlatform.X,
            emptyList(),
            emptyList(),
            listOf(NodeBounds(0, 420, 1080, 820)),
            2400,
            1050L
        )
        assertEquals(1, afterShift.size)
        assertEquals(NodeBounds(0, 420, 1080, 820), afterShift[0].first.bounds)
    }

    @Test
    fun scrollDeltaTracker_estimatesVelocityLeadClampingDecayAndScrollYWithoutMax() {
        val tracker = ScrollDeltaTracker()
        // scrollY fallback works even when maxScrollY == -1
        assertEquals(0, tracker.onScrollEvent(-1, -1, 100, -1, "android.widget.ScrollView", 2400, 1000L))
        assertEquals(-40, tracker.onScrollEvent(-1, -1, 140, -1, "android.widget.ScrollView", 2400, 1020L))
        assertEquals(-40L, tracker.cumulativeShiftY)

        // Lead is negative (upward card shift) and decays to 0 after ACTIVE_VELOCITY_WINDOW_MS (48ms)
        val leadActive = tracker.computeLeadOffsetPx(nowMs = 1030L, leadMs = 14f, maxLeadPx = 36)
        assertEquals(true, leadActive < 0 && leadActive >= -36)
        assertEquals(0f, tracker.currentVelocityPxPerMs(nowMs = 1070L), 0.001f)
        assertEquals(0, tracker.computeLeadOffsetPx(nowMs = 1070L))

        // Extreme delta clamps lead to maxLeadPx
        val fast = ScrollDeltaTracker()
        fast.onScrollEvent(0, 600, 600, 5000, "androidx.recyclerview.widget.RecyclerView", 2400, 2000L)
        fast.onScrollEvent(0, 600, 1200, 5000, "androidx.recyclerview.widget.RecyclerView", 2400, 2010L)
        assertEquals(-36, fast.computeLeadOffsetPx(nowMs = 2012L, leadMs = 14f, maxLeadPx = 36))
    }

    @Test
    fun scrollDeltaTracker_recordMeasuredCardShiftFallbackFreshGuardAndStop() {
        val tracker = ScrollDeltaTracker()
        // Fallback works when no scrollDeltaY events arrived
        assertEquals(true, tracker.recordMeasuredCardShift(dyPx = -32, dtMs = 16L, nowMs = 1000L))
        assertEquals(true, tracker.currentVelocityPxPerMs(nowMs = 1010L) < -1.0f)

        // Direct scrollDeltaY marks delta fresh; measured shift within 34ms is ignored
        tracker.onScrollEvent(0, 10, 100, 5000, "androidx.recyclerview.widget.RecyclerView", 2400, 1020L)
        assertEquals(false, tracker.recordMeasuredCardShift(dyPx = -90, dtMs = 16L, nowMs = 1040L))

        // Physical stop (abs(dyPx) <= 1 over dt >= 12ms) zeroes velocity once delta isn't fresh (<12ms)
        assertEquals(true, tracker.recordMeasuredCardShift(dyPx = 0, dtMs = 16L, nowMs = 1040L))
        assertEquals(0f, tracker.currentVelocityPxPerMs(nowMs = 1041L), 0.001f)
    }

    @Test
    fun spatialTracker_preservesRawBoundsAndReportsUnshiftedMeasuredDisplacement() {
        val spatial = SpatialOverlayTracker()
        val raw1 = NodeBounds(16, -120, 524, 520)
        val clamped1 = raw1.clampVertical(140, 2260)
        val post1 = ExtractedPost(
            postIdHash = "edge_ad",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.WATERFALL_GRID,
            author = "品牌方",
            content = "屏幕边缘未裁剪卡片测试内容",
            bounds = clamped1,
            rawBounds = raw1
        )
        val verdict = FilterVerdict(
            postIdHash = "edge_ad",
            category = FilterCategory.SOFT_AD,
            confidence = 0.9f,
            reason = "软广",
            source = VerdictSource.L2_LLM,
            platform = SocialPlatform.XIAOHONGSHU,
            previewText = post1.content,
            author = post1.author
        )
        val first = spatial.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(post1),
            matchedPairs = listOf(post1 to verdict),
            rawCardBounds = listOf(raw1),
            screenHeight = 2400,
            nowMs = 1000L,
            appliedDriftPx = 0,
            snapshotAtMs = 1000L
        )
        assertEquals(raw1, first[0].first.rawBounds)

        // Next snapshot: physical card moved -50px (to -170), plus drift compensation of -20px (to -190)
        val raw2Compensated = NodeBounds(16, -190, 524, 450)
        val post2 = post1.copy(bounds = raw2Compensated.clampVertical(140, 2260), rawBounds = raw2Compensated)
        val second = spatial.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(post2),
            matchedPairs = listOf(post2 to verdict),
            rawCardBounds = listOf(raw2Compensated),
            screenHeight = 2400,
            nowMs = 1020L,
            appliedDriftPx = -20,
            snapshotAtMs = 1016L
        )
        assertEquals(raw2Compensated, second[0].first.rawBounds)
        // Uncompensated displacement: (-190 - (-20)) - (-120) = -50 over 16ms
        assertEquals(-50, spatial.lastObservedShiftPx)
        assertEquals(16L, spatial.lastObservedDtMs)
    }

    @Test
    fun spatialTracker_doesNotStealNewlyEnteringCardBelowScrolledOffAd() {
        val spatial = SpatialOverlayTracker()
        val adPost = ExtractedPost(
            postIdHash = "departing_ad",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.WATERFALL_GRID,
            author = "品牌方",
            content = "即将滑出顶部的广告卡片测试",
            bounds = NodeBounds(16, -450, 524, 150)
        )
        val verdict = FilterVerdict(
            postIdHash = "departing_ad",
            category = FilterCategory.HARD_AD,
            confidence = 0.95f,
            reason = "硬广",
            source = VerdictSource.L1_LOCAL_RULE,
            platform = SocialPlatform.XIAOHONGSHU,
            previewText = adPost.content,
            author = adPost.author
        )
        spatial.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = listOf(adPost),
            matchedPairs = listOf(adPost to verdict),
            rawCardBounds = listOf(adPost.bounds),
            screenHeight = 2400,
            nowMs = 1000L
        )

        // Adjacent organic card enters right below in the same column (no overlap, jump 620px)
        val nextOrganicBounds = NodeBounds(16, 170, 524, 770)
        val kept = spatial.reconcile(
            platform = SocialPlatform.XIAOHONGSHU,
            allExtractedPosts = emptyList(),
            matchedPairs = emptyList(),
            rawCardBounds = listOf(nextOrganicBounds),
            screenHeight = 2400,
            nowMs = 1020L
        )
        assertEquals(0, kept.size)
    }

    @Test
    fun scrollDeltaTracker_usesEventTimeMsAndComputesDynamicLeadMs() {
        val tracker = ScrollDeltaTracker()
        // Arrival is delayed by 8ms behind eventTimeMs; consecutive eventTime delta is 10ms
        tracker.onScrollEvent(
            scrollDeltaX = 0,
            scrollDeltaY = 40,
            scrollY = 100,
            maxScrollY = 5000,
            className = "androidx.recyclerview.widget.RecyclerView",
            screenHeight = 2400,
            nowMs = 1008L,
            eventTimeMs = 1000L
        )
        tracker.onScrollEvent(
            scrollDeltaX = 0,
            scrollDeltaY = 40,
            scrollY = 140,
            maxScrollY = 5000,
            className = "androidx.recyclerview.widget.RecyclerView",
            screenHeight = 2400,
            nowMs = 1018L,
            eventTimeMs = 1010L
        )
        assertEquals(8L, tracker.lastDeliveryLagMs)
        assertEquals(19f, tracker.recommendedLeadMs(), 0.01f)
        // Velocity should be close to -40 / 10 = -4.0 px/ms (unaffected by arrival lag)
        assertEquals(-3.8f, tracker.currentVelocityPxPerMs(nowMs = 1020L), 0.35f)
    }

    @Test
    fun packagePolicy_clearsOverlaysWhenScreenLockedOrCoveredEvenOnSystemUiEvent() {
        assertEquals(
            PackageEventDecision.CLEAR_ON_APP_EXIT,
            AccessibilityPackagePolicy.decidePackageAction(
                eventPkg = "com.android.systemui",
                selfPkg = "io.github.clearfeed",
                activeMonitoredPkg = "com.xingin.xhs",
                foregroundAppPkg = null,
                isEventPkgMonitored = false,
                isWindowStateChanged = true,
                isScreenLockedOrCovered = true
            )
        )
        assertEquals(
            PackageEventDecision.CLEAR_ON_APP_EXIT,
            AccessibilityPackagePolicy.decidePackageAction(
                eventPkg = "com.xingin.xhs",
                selfPkg = "io.github.clearfeed",
                activeMonitoredPkg = "com.xingin.xhs",
                foregroundAppPkg = "com.xingin.xhs",
                isEventPkgMonitored = true,
                isWindowStateChanged = false,
                isScreenLockedOrCovered = true
            )
        )
        // Unlocked SystemUI noise remains ignored
        assertEquals(
            PackageEventDecision.IGNORE_NOISE,
            AccessibilityPackagePolicy.decidePackageAction(
                eventPkg = "com.android.systemui",
                selfPkg = "io.github.clearfeed",
                activeMonitoredPkg = "com.xingin.xhs",
                foregroundAppPkg = "com.xingin.xhs",
                isEventPkgMonitored = false,
                isWindowStateChanged = true,
                isScreenLockedOrCovered = false
            )
        )
    }
}
