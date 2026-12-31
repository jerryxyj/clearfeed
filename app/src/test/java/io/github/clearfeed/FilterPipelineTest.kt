package io.github.clearfeed

import io.github.clearfeed.data.VerdictStore
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.filter.LlmFilterClient
import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.AuthorNormalization
import io.github.clearfeed.model.BlockedAuthor
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterStats
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.TokenUsage
import io.github.clearfeed.model.UsageStats
import io.github.clearfeed.model.VerdictSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterPipelineTest {

    private class FakeVerdictStore : VerdictStore {
        val map = LinkedHashMap<String, FilterVerdict>()
        val authorHits = LinkedHashMap<String, Pair<Int, Boolean>>()
        var usage = UsageStats()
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
            unblockAuthor(old.platform, old.author)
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

        override fun isAuthorBlocked(platform: SocialPlatform, author: String): Boolean {
            val key = AuthorNormalization.normalizeKey(platform, author) ?: return false
            return authorHits[key]?.second == true
        }

        override fun recordAuthorAdHit(
            platform: SocialPlatform,
            author: String,
            threshold: Int,
            enableAutoBlock: Boolean
        ): Boolean {
            val key = AuthorNormalization.normalizeKey(platform, author) ?: return false
            val current = authorHits[key] ?: (0 to false)
            val nextHits = current.first + 1
            val blocked = current.second || (enableAutoBlock && nextHits >= threshold)
            authorHits[key] = nextHits to blocked
            return blocked
        }

        override fun unblockAuthor(platform: SocialPlatform, author: String) {
            val key = AuthorNormalization.normalizeKey(platform, author) ?: return
            authorHits.remove(key)
        }

        override fun importBlockedAuthors(authors: List<Pair<SocialPlatform, String>>): Int {
            var count = 0
            for ((platform, author) in authors) {
                val key = AuthorNormalization.normalizeKey(platform, author) ?: continue
                val existing = authorHits[key]?.first ?: 0
                authorHits[key] = maxOf(existing, 3) to true
                count++
            }
            return count
        }

        override fun getBlockedAuthors(limit: Int): List<BlockedAuthor> {
            return authorHits.entries.take(limit).map { (key, state) ->
                val parts = key.split("|")
                BlockedAuthor(
                    authorKey = key,
                    platform = SocialPlatform.valueOf(parts[0]),
                    author = parts[1],
                    adHits = state.first,
                    isBlocked = state.second,
                    updatedAtMs = 0L
                )
            }
        }

        override fun recordTokenUsage(usage: TokenUsage) {
            this.usage = UsageStats(
                totalRequests = this.usage.totalRequests + 1,
                totalInputTokens = this.usage.totalInputTokens + usage.inputTokens,
                totalOutputTokens = this.usage.totalOutputTokens + usage.outputTokens,
                totalThoughtTokens = this.usage.totalThoughtTokens + usage.thoughtTokens,
                estimatedCostUsd = this.usage.estimatedCostUsd + usage.estimatedCostUsd
            )
        }

        override fun getUsageStats(): UsageStats = usage

        override fun resetUsageStats() {
            usage = UsageStats()
        }

        override fun clearAll() {
            map.clear()
            authorHits.clear()
            usage = UsageStats()
            hits = 0
        }
    }

    private class FakeLlmClient : LlmFilterClient {
        var batchCalls = 0
        val receivedIds = mutableListOf<String>()

        override suspend fun classifyBatch(
            posts: List<ExtractedPost>,
            settings: AppSettings,
            onUsage: ((TokenUsage) -> Unit)?
        ): Result<List<FilterVerdict>> {
            batchCalls++
            receivedIds.addAll(posts.map { it.postIdHash })
            onUsage?.invoke(TokenUsage(inputTokens = 100, outputTokens = 20, estimatedCostUsd = 0.0001))
            return Result.success(
                posts.map { p ->
                    FilterVerdict(
                        postIdHash = p.postIdHash,
                        category = FilterCategory.SOFT_AD,
                        confidence = 0.90f,
                        reason = "Soft ad pattern",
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
            settings: AppSettings,
            onUsage: ((TokenUsage) -> Unit)?
        ): Result<FilterVerdict> {
            onUsage?.invoke(TokenUsage(inputTokens = 260, outputTokens = 24, estimatedCostUsd = 0.0002))
            return Result.success(
                FilterVerdict(
                    postIdHash = post.postIdHash,
                    category = FilterCategory.SOFT_AD,
                    confidence = 0.94f,
                    reason = "Image ad copy detected",
                    source = VerdictSource.L2_MULTIMODAL,
                    platform = post.platform,
                    previewText = post.content,
                    author = post.author
                )
            )
        }

        override suspend fun factCheckPost(
            post: ExtractedPost,
            settings: AppSettings,
            onUsage: ((TokenUsage) -> Unit)?
        ): Result<FactCheckResult> = Result.success(
            FactCheckResult(FactCheckStatus.UNVERIFIABLE, "mock")
        )
    }

    @Test
    fun evaluatePosts_shortCircuitsL1CachesAndTracksUsage() = runTest {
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
        assertEquals(1, store.getUsageStats().totalRequests)
        assertEquals(100L, store.getUsageStats().totalInputTokens)

        // Second run hits cache for both posts with 0 LLM calls
        val secondRun = pipeline.evaluatePosts(listOf(adPost, softAdPost), settings)
        assertEquals(1, fakeLlm.batchCalls)
        assertEquals(0, secondRun.llmCalledCount)
        assertEquals(VerdictSource.CACHE, secondRun.verdicts["ad1"]?.source)
        assertEquals(VerdictSource.CACHE, secondRun.verdicts["soft1"]?.source)
    }

    @Test
    fun authorAutoBlock_blocksAfterThresholdAndUnblocksOnWhitelist() = runTest {
        assertNull(AuthorNormalization.normalizeKey(SocialPlatform.XIAOHONGSHU, "小红书用户"))
        assertNull(AuthorNormalization.normalizeKey(SocialPlatform.X, "X User"))

        val store = FakeVerdictStore()
        val fakeLlm = FakeLlmClient()
        val pipeline = FilterPipeline(store, geminiClient = fakeLlm, openAiClient = fakeLlm)
        val settings = AppSettings(
            appLanguage = AppLanguage.EN,
            geminiApiKey = "key-123",
            enableAuthorAutoBlock = true,
            authorAutoBlockThreshold = 3
        )

        fun post(id: String) = ExtractedPost(
            postIdHash = id,
            platform = SocialPlatform.X,
            screenContext = ScreenContext.SINGLE_COLUMN_FEED,
            author = "@SpammerHQ",
            content = "Buy my serum $id",
            bounds = NodeBounds(0, 0, 1080, 300)
        )

        pipeline.evaluatePosts(listOf(post("p1")), settings)
        pipeline.evaluatePosts(listOf(post("p2")), settings)
        assertFalse(store.isAuthorBlocked(SocialPlatform.X, "@SpammerHQ"))

        pipeline.evaluatePosts(listOf(post("p3")), settings)
        assertTrue(store.isAuthorBlocked(SocialPlatform.X, "@SpammerHQ"))
        assertEquals(3, fakeLlm.batchCalls)

        // 4th post short-circuits at 0ms / 0 LLM calls
        val fourth = pipeline.evaluatePosts(listOf(post("p4")), settings)
        assertEquals(3, fakeLlm.batchCalls)
        assertEquals(0, fourth.llmCalledCount)
        assertEquals(VerdictSource.AUTHOR_BLOCKLIST, fourth.verdicts["p4"]?.source)
        assertEquals("Blocked promo author", fourth.verdicts["p4"]?.reason)

        // Whitelisting a post unblocks the author
        store.markWhitelisted("p4")
        assertFalse(store.isAuthorBlocked(SocialPlatform.X, "@SpammerHQ"))
    }

    @Test
    fun evaluateWithScreenshot_cachesMultimodalVerdictTracksUsageAndAutoBlocks() = runTest {
        val store = FakeVerdictStore()
        val fakeLlm = FakeLlmClient()
        val pipeline = FilterPipeline(store, geminiClient = fakeLlm, openAiClient = fakeLlm)
        val settings = AppSettings(
            geminiApiKey = "key-123",
            enableAuthorAutoBlock = true,
            authorAutoBlockThreshold = 2
        )

        val imgPost1 = ExtractedPost(
            postIdHash = "img1",
            platform = SocialPlatform.XIAOHONGSHU,
            screenContext = ScreenContext.WATERFALL_GRID,
            author = "医美推荐官",
            content = "(图片内容)",
            bounds = NodeBounds(0, 0, 500, 600),
            isImageHeavyShortText = true,
            imageUrl = "https://example.com/1.jpg"
        )
        val imgPost2 = imgPost1.copy(postIdHash = "img2", imageUrl = "https://example.com/2.jpg")

        val res1 = pipeline.evaluateWithScreenshot(imgPost1, byteArrayOf(1, 2, 3), settings).getOrThrow()
        assertEquals(VerdictSource.L2_MULTIMODAL, res1.source)
        assertEquals(FilterCategory.SOFT_AD, res1.category)
        assertEquals(1, store.getUsageStats().totalRequests)
        assertEquals(260L, store.getUsageStats().totalInputTokens)
        assertFalse(store.isAuthorBlocked(SocialPlatform.XIAOHONGSHU, "医美推荐官"))

        pipeline.evaluateWithScreenshot(imgPost2, byteArrayOf(4, 5, 6), settings).getOrThrow()
        assertTrue(store.isAuthorBlocked(SocialPlatform.XIAOHONGSHU, "医美推荐官"))
        assertEquals(VerdictSource.CACHE, store.get("img1")?.source)
    }

    @Test
    fun evaluatePosts_processesMultipleChunksAndPreservesAllVerdicts() = runTest {
        val store = FakeVerdictStore()
        val fakeLlm = FakeLlmClient()
        val pipeline = FilterPipeline(store, geminiClient = fakeLlm, openAiClient = fakeLlm)
        val settings = AppSettings(geminiApiKey = "key-123")

        val posts = (1..8).map { i ->
            ExtractedPost(
                postIdHash = "batch_$i",
                platform = SocialPlatform.XIAOHONGSHU,
                screenContext = ScreenContext.WATERFALL_GRID,
                author = "博主$i",
                content = "测试批量并行分类内容第 $i 条",
                bounds = NodeBounds(0, 0, 500, 600)
            )
        }

        val res = pipeline.evaluatePosts(posts, settings)
        assertEquals(2, fakeLlm.batchCalls)
        assertEquals(8, res.llmCalledCount)
        assertEquals(8, res.verdicts.size)
        assertEquals(2, store.getUsageStats().totalRequests)
    }
}
