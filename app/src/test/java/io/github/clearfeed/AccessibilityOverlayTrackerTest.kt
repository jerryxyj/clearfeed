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
}
