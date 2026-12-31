package io.github.clearfeed.filter

import io.github.clearfeed.data.VerdictStore
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.LlmProvider
import io.github.clearfeed.model.TokenUsage
import io.github.clearfeed.model.VerdictSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class PipelineResult(
    val verdicts: Map<String, FilterVerdict>,
    val llmCalledCount: Int = 0,
    val lastError: String? = null
)

class FilterPipeline(
    private val verdictStore: VerdictStore,
    private val localRuleFilter: LocalRuleFilter = LocalRuleFilter(),
    private val geminiClient: LlmFilterClient = GeminiInteractionsClient(),
    private val openAiClient: LlmFilterClient = OpenAiCompatibleClient()
) {
    fun evaluateLocalAndCache(
        posts: List<ExtractedPost>,
        settings: AppSettings
    ): Pair<Map<String, FilterVerdict>, List<ExtractedPost>> {
        val isZh = settings.appLanguage.isChinese()
        val resolved = LinkedHashMap<String, FilterVerdict>()
        val pendingForLlm = ArrayList<ExtractedPost>()
        val newLocalVerdicts = ArrayList<FilterVerdict>()

        for (post in posts) {
            val cached = verdictStore.get(post.postIdHash)
            if (cached != null) {
                resolved[post.postIdHash] = cached
                continue
            }

            if (settings.enableAuthorAutoBlock && verdictStore.isAuthorBlocked(post.platform, post.author)) {
                val blockedVerdict = FilterVerdict(
                    postIdHash = post.postIdHash,
                    category = FilterCategory.SOFT_AD,
                    confidence = 0.96f,
                    reason = if (isZh) "已拉黑营销博主" else "Blocked promo author",
                    source = VerdictSource.AUTHOR_BLOCKLIST,
                    platform = post.platform,
                    previewText = post.content.take(200),
                    author = post.author
                )
                resolved[post.postIdHash] = blockedVerdict
                newLocalVerdicts.add(blockedVerdict)
                continue
            }

            val localVerdict = localRuleFilter.evaluate(post, settings)
            if (localVerdict != null) {
                resolved[post.postIdHash] = localVerdict
                newLocalVerdicts.add(localVerdict)
                if (localVerdict.category.isAdOrBait) {
                    verdictStore.recordAuthorAdHit(
                        platform = localVerdict.platform,
                        author = localVerdict.author,
                        threshold = settings.authorAutoBlockThreshold,
                        enableAutoBlock = settings.enableAuthorAutoBlock
                    )
                }
                continue
            }

            pendingForLlm.add(post)
        }

        if (newLocalVerdicts.isNotEmpty()) {
            verdictStore.putAll(newLocalVerdicts)
        }

        return resolved to pendingForLlm
    }

    suspend fun evaluatePosts(
        posts: List<ExtractedPost>,
        settings: AppSettings
    ): PipelineResult {
        val (resolvedInitial, pendingForLlm) = evaluateLocalAndCache(posts, settings)
        val combined = LinkedHashMap<String, FilterVerdict>(resolvedInitial)

        if (pendingForLlm.isEmpty() || !settings.hasActiveApiKey()) {
            return PipelineResult(verdicts = combined, llmCalledCount = 0)
        }

        val client = activeClient(settings)
        var lastError: String? = null
        val chunks = pendingForLlm.chunked(BATCH_SIZE)
        val llmCount = pendingForLlm.size

        fun applyChunkOutcome(result: Result<List<FilterVerdict>>) {
            result.onSuccess { verdicts ->
                if (verdicts.isNotEmpty()) {
                    verdictStore.putAll(verdicts)
                    verdicts.forEach { verdict ->
                        combined[verdict.postIdHash] = verdict
                        if (verdict.category.isAdOrBait && verdict.confidence >= settings.confidenceThreshold) {
                            verdictStore.recordAuthorAdHit(
                                platform = verdict.platform,
                                author = verdict.author,
                                threshold = settings.authorAutoBlockThreshold,
                                enableAutoBlock = settings.enableAuthorAutoBlock
                            )
                        }
                    }
                }
            }.onFailure { err ->
                lastError = err.message ?: "LLM request failed"
            }
        }

        if (chunks.size == 1) {
            val result = client.classifyBatch(
                posts = chunks[0],
                settings = settings,
                onUsage = { usage -> verdictStore.recordTokenUsage(usage) }
            )
            applyChunkOutcome(result)
        } else {
            val outcomes = coroutineScope {
                chunks.map { chunk ->
                    async {
                        val usages = ArrayList<TokenUsage>(1)
                        val res = client.classifyBatch(
                            posts = chunk,
                            settings = settings,
                            onUsage = { usage -> usages.add(usage) }
                        )
                        res to usages
                    }
                }.awaitAll()
            }
            for ((res, usages) in outcomes) {
                usages.forEach { verdictStore.recordTokenUsage(it) }
                applyChunkOutcome(res)
            }
        }

        return PipelineResult(
            verdicts = combined,
            llmCalledCount = llmCount,
            lastError = lastError
        )
    }

    suspend fun evaluateWithScreenshot(
        post: ExtractedPost,
        jpegBytes: ByteArray,
        settings: AppSettings
    ): Result<FilterVerdict> {
        if (!settings.hasActiveApiKey()) {
            return Result.failure(IllegalStateException("Missing API Key"))
        }
        val result = activeClient(settings).classifyPostWithImage(
            post = post,
            jpegBytes = jpegBytes,
            settings = settings,
            onUsage = { usage -> verdictStore.recordTokenUsage(usage) }
        )
        result.onSuccess { verdict ->
            verdictStore.putAll(listOf(verdict))
            if (verdict.category.isAdOrBait && verdict.confidence >= settings.confidenceThreshold) {
                verdictStore.recordAuthorAdHit(
                    platform = verdict.platform,
                    author = verdict.author,
                    threshold = settings.authorAutoBlockThreshold,
                    enableAutoBlock = settings.enableAuthorAutoBlock
                )
            }
        }
        return result
    }

    suspend fun factCheck(
        post: ExtractedPost,
        settings: AppSettings
    ): Result<FactCheckResult> {
        if (!settings.hasActiveApiKey()) {
            return Result.failure(IllegalStateException("Missing API Key for live fact-checking"))
        }
        return activeClient(settings).factCheckPost(
            post = post,
            settings = settings,
            onUsage = { usage -> verdictStore.recordTokenUsage(usage) }
        )
    }

    fun activeClient(settings: AppSettings): LlmFilterClient {
        return when (settings.llmProvider) {
            LlmProvider.GEMINI -> geminiClient
            LlmProvider.OPENAI_COMPATIBLE -> openAiClient
        }
    }

    companion object {
        const val BATCH_SIZE = 6
    }
}
