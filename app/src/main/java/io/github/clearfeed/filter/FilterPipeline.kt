package io.github.clearfeed.filter

import io.github.clearfeed.data.VerdictStore
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.LlmProvider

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
        val resolved = LinkedHashMap<String, FilterVerdict>()
        val pendingForLlm = ArrayList<ExtractedPost>()
        val newLocalVerdicts = ArrayList<FilterVerdict>()

        for (post in posts) {
            val cached = verdictStore.get(post.postIdHash)
            if (cached != null) {
                resolved[post.postIdHash] = cached
                continue
            }

            val localVerdict = localRuleFilter.evaluate(post, settings)
            if (localVerdict != null) {
                resolved[post.postIdHash] = localVerdict
                newLocalVerdicts.add(localVerdict)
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
        var llmCount = 0

        for (chunk in pendingForLlm.chunked(BATCH_SIZE)) {
            llmCount += chunk.size
            val result = client.classifyBatch(chunk, settings)
            result.onSuccess { verdicts ->
                if (verdicts.isNotEmpty()) {
                    verdictStore.putAll(verdicts)
                    verdicts.forEach { combined[it.postIdHash] = it }
                }
            }.onFailure { err ->
                lastError = err.message ?: "LLM 调用失败"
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
            return Result.failure(IllegalStateException("未配置 API Key"))
        }
        val result = activeClient(settings).classifyPostWithImage(post, jpegBytes, settings)
        result.onSuccess { verdict ->
            verdictStore.putAll(listOf(verdict))
        }
        return result
    }

    suspend fun factCheck(
        post: ExtractedPost,
        settings: AppSettings
    ): Result<FactCheckResult> {
        if (!settings.hasActiveApiKey()) {
            return Result.failure(IllegalStateException("未配置 API Key，无法执行联网核查"))
        }
        return activeClient(settings).factCheckPost(post, settings)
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
