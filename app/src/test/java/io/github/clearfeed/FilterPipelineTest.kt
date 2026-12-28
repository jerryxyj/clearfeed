package io.github.clearfeed

import io.github.clearfeed.data.VerdictStore
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.filter.LlmFilterClient
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterStats
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FilterPipelineTest {

    private class FakeVerdictStore : VerdictStore {
        val map = LinkedHashMap<String, FilterVerdict>()
        var hits = 0

        override fun get(postHash: String): FilterVerdict? {
            val v = map[postHash] ?: return null
            if (v.category.isFlagged) hits++
            return v.copy(source = VerdictSource.CACHE)
        }

        override fun putAll(verdicts: List<FilterVerdict>) {
            verdicts.forEach { map[it.postIdHash] = it }
        }

        override fun markWhitelisted(postHash: String) {
            val old = map[postHash] ?: return
            map[postHash] = old.copy(category = FilterCategory.NORMAL, source = VerdictSource.USER_WHITELIST)
        }

        override fun getRecentFlagged(limit: Int): List<FilterVerdict> {
            return map.values.filter { it.category.isFlagged }.take(limit)
        }

        override fun getStats(): FilterStats {
            return FilterStats(
                totalScanned = map.size,
                adsFlagged = map.values.count { it.category.isAdOrBait },
                misinfoFlagged = map.values.count { it.category == FilterCategory.SUSPECTED_MISINFO },
                cacheHits = hits
            )
        }

        override fun clearAll() {
            map.clear()
            hits = 0
        }
    }

    private class FakeLlmClient : LlmFilterClient {
        var batchCalls = 0
        val receivedIds = mutableListOf<String>()

        override suspend fun classifyBatch(
            posts: List<ExtractedPost>,
            settings: AppSettings
        ): Result<List<FilterVerdict>> {
            batchCalls++
            receivedIds.addAll(posts.map { it.postIdHash })
            return Result.success(
                posts.map { p ->
                    FilterVerdict(
                        postIdHash = p.postIdHash,
                        category = FilterCategory.SOFT_AD,
                        confidence = 0.90f,
                        reason = "模拟软广识别",
                        source = VerdictSource.L2_LLM,
                        platform = p.platform,
                        previewText = p.content,
                        author = p.author
                    )
                }
            )
        }

        override suspend fun classifyPostWithImage(
            post: ExtractedPost,
            jpegBytes: ByteArray,
            settings: AppSettings
        ): Result<FilterVerdict> = Result.failure(UnsupportedOperationException())

        override suspend fun factCheckPost(
            post: ExtractedPost,
            settings: AppSettings
        ): Result<FactCheckResult> = Result.success(
            FactCheckResult(FactCheckStatus.UNVERIFIABLE, "mock")
        )
    }

    @Test
    fun evaluatePosts_shortCircuitsL1AndCachesResults() = runTest {
        val store = FakeVerdictStore()
        val fakeLlm = FakeLlmClient()
        val pipeline = FilterPipeline(store, geminiClient = fakeLlm, openAiClient = fakeLlm)
        val settings = AppSettings(geminiApiKey = "key-123")

        val adPost = ExtractedPost(
            postIdHash = "ad1",
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@brand",
            content = "Official promo",
            bounds = NodeBounds(0, 0, 1080, 300),
            hasNativeAdMarker = true
        )
        val softAdPost = ExtractedPost(
            postIdHash = "soft1",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.POST_DETAIL,
            author = "博主A",
            content = "换了这个小众面霜真的绝了，吊打大牌！",
            bounds = NodeBounds(0, 0, 1080, 900)
        )

        val firstRun = pipeline.evaluatePosts(listOf(adPost, softAdPost), settings)
        assertEquals(1, fakeLlm.batchCalls)
        assertEquals(listOf("soft1"), fakeLlm.receivedIds)
        assertEquals(VerdictSource.L1_LOCAL_RULE, firstRun.verdicts["ad1"]?.source)
        assertEquals(VerdictSource.L2_LLM, firstRun.verdicts["soft1"]?.source)

        // Second run should hit cache for BOTH posts with 0 LLM calls
        val secondRun = pipeline.evaluatePosts(listOf(adPost, softAdPost), settings)
        assertEquals(1, fakeLlm.batchCalls)
        assertEquals(0, secondRun.llmCalledCount)
        assertEquals(VerdictSource.CACHE, secondRun.verdicts["ad1"]?.source)
        assertEquals(VerdictSource.CACHE, secondRun.verdicts["soft1"]?.source)
    }
}
