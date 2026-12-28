package io.github.clearfeed.filter

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.TokenCostEstimator
import io.github.clearfeed.model.TokenUsage
import io.github.clearfeed.model.VerdictSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class OpenAiCompatibleClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) : LlmFilterClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun classifyBatch(
        posts: List<ExtractedPost>,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)?
    ): Result<List<FilterVerdict>> = withContext(Dispatchers.IO) {
        if (posts.isEmpty()) return@withContext Result.success(emptyList())
        if (settings.openAiApiKey.isBlank() || settings.openAiBaseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing OpenAI-compatible Base URL or API Key"))
        }

        val isZh = settings.appLanguage.isChinese()
        val formatHint = if (isZh) {
            "\n\n请只返回严格 JSON 对象：{\"results\":[{\"id\":\"...\",\"category\":\"NORMAL|HARD_AD|SOFT_AD|AFFILIATE_BAIT|SUSPECTED_MISINFO\",\"confidence\":0.9,\"reason\":\"14字内原因\"}]}"
        } else {
            "\n\nReturn strictly valid JSON: {\"results\":[{\"id\":\"...\",\"category\":\"NORMAL|HARD_AD|SOFT_AD|AFFILIATE_BAIT|SUSPECTED_MISINFO\",\"confidence\":0.9,\"reason\":\"max 6 words\"}]}"
        }
        val systemPrompt = PromptTemplates.buildScreeningSystemInstruction(settings) + formatHint
        val userPrompt = PromptTemplates.buildBatchInputJson(posts, isZh)

        val contentResult = requestChatCompletion(
            baseUrl = settings.openAiBaseUrl,
            apiKey = settings.openAiApiKey,
            model = settings.openAiModel,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            includeJsonMode = true,
            onUsage = onUsage
        )

        contentResult.mapCatching { content ->
            val clean = LlmJsonHelpers.stripMarkdownFence(content)
            val envelope = json.decodeFromString<BatchVerdictEnvelope>(clean)
            val postById = posts.associateBy { it.postIdHash }
            envelope.results.mapNotNull { item ->
                val post = postById[item.id] ?: return@mapNotNull null
                FilterVerdict(
                    postIdHash = post.postIdHash,
                    category = LlmJsonHelpers.parseCategory(item.category),
                    confidence = item.confidence.coerceIn(0f, 1f),
                    reason = item.reason.trim().ifBlank { if (isZh) "AI 综合判定" else "AI verdict" }.take(36),
                    source = VerdictSource.L2_LLM,
                    platform = post.platform,
                    previewText = post.content.take(200),
                    author = post.author
                )
            }
        }
    }

    override suspend fun classifyPostWithImage(
        post: ExtractedPost,
        jpegBytes: ByteArray,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)?
    ): Result<FilterVerdict> {
        return Result.failure(
            UnsupportedOperationException("Vision check is supported on Gemini API; please switch provider to Gemini.")
        )
    }

    override suspend fun factCheckPost(
        post: ExtractedPost,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)?
    ): Result<FactCheckResult> = withContext(Dispatchers.IO) {
        if (settings.openAiApiKey.isBlank() || settings.openAiBaseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing OpenAI-compatible Base URL or API Key"))
        }

        val isZh = settings.appLanguage.isChinese()
        val systemPrompt = PromptTemplates.buildFactCheckSystemInstruction(isZh) + if (isZh) {
            "\n\n注意：当前为无联网搜索的兼容接口，请仅依据逻辑与已知常识评估断言风险，并只返回 JSON：{\"verdict\":\"VERIFIED_TRUE|MISLEADING|FALSE_RUMOR|UNVERIFIABLE\",\"summary\":\"...\",\"sources\":[]}"
        } else {
            "\n\nNote: Live web search is unavailable on this provider. Assess plausibility only and return JSON: {\"verdict\":\"VERIFIED_TRUE|MISLEADING|FALSE_RUMOR|UNVERIFIABLE\",\"summary\":\"...\",\"sources\":[]}"
        }

        val contentResult = requestChatCompletion(
            baseUrl = settings.openAiBaseUrl,
            apiKey = settings.openAiApiKey,
            model = settings.openAiModel,
            systemPrompt = systemPrompt,
            userPrompt = PromptTemplates.buildFactCheckInput(post, isZh),
            includeJsonMode = true,
            onUsage = onUsage
        )

        contentResult.mapCatching { content ->
            val clean = LlmJsonHelpers.stripMarkdownFence(content)
            val parsed = runCatching {
                json.decodeFromString<FactCheckResult>(clean)
            }.getOrElse {
                FactCheckResult(
                    verdict = FactCheckStatus.UNVERIFIABLE,
                    summary = clean.take(160),
                    sources = emptyList()
                )
            }
            val tip = if (isZh) {
                "（提示：建议切换 Gemini 以启用 Google 实时联网核查）"
            } else {
                " (Tip: switch to Gemini for live Google Search grounding.)"
            }
            parsed.copy(summary = "${parsed.summary}$tip")
        }
    }

    private fun requestChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        includeJsonMode: Boolean,
        onUsage: ((TokenUsage) -> Unit)?
    ): Result<String> {
        val normalizedBase = baseUrl.trimEnd('/')
        val url = if (normalizedBase.endsWith("/chat/completions")) {
            normalizedBase
        } else {
            "$normalizedBase/chat/completions"
        }

        val payload = buildChatPayload(model, systemPrompt, userPrompt, includeJsonMode)
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return runCatching {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    if (includeJsonMode && response.code == 400 && rawBody.contains("response_format", ignoreCase = true)) {
                        return requestChatCompletion(
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            model = model,
                            systemPrompt = systemPrompt,
                            userPrompt = userPrompt,
                            includeJsonMode = false,
                            onUsage = onUsage
                        )
                    }
                    throw IllegalStateException(
                        LlmJsonHelpers.humanReadableHttpError(response.code, rawBody)
                    )
                }
                val root = json.parseToJsonElement(rawBody).jsonObject
                extractUsage(root, model)?.let { usage ->
                    onUsage?.invoke(usage)
                }
                extractChoiceContent(root)
            }
        }
    }

    internal fun extractUsage(root: JsonObject, modelName: String): TokenUsage? {
        val usageObj = root["usage"]?.jsonObject ?: return null
        val input = usageObj["prompt_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
        val output = usageObj["completion_tokens"]?.jsonPrimitive?.longOrNull ?: 0L
        if (input + output <= 0L) return null
        val cost = TokenCostEstimator.estimateUsd(modelName, input, output, 0L)
        return TokenUsage(
            inputTokens = input,
            outputTokens = output,
            thoughtTokens = 0L,
            estimatedCostUsd = cost
        )
    }

    private fun buildChatPayload(
        model: String,
        systemPrompt: String,
        userPrompt: String,
        includeJsonMode: Boolean
    ): JsonObject = buildJsonObject {
        put("model", model.trim())
        put("max_tokens", 700)
        putJsonArray("messages") {
            addJsonObject {
                put("role", "system")
                put("content", systemPrompt)
            }
            addJsonObject {
                put("role", "user")
                put("content", userPrompt)
            }
        }
        if (includeJsonMode) {
            putJsonObject("response_format") {
                put("type", "json_object")
            }
        }
    }

    private fun extractChoiceContent(root: JsonObject): String {
        val choices = root["choices"]?.jsonArray
            ?: throw IllegalStateException("Response missing choices field")
        val content = choices.firstOrNull()
            ?.jsonObject?.get("message")
            ?.jsonObject?.get("content")
            ?.jsonPrimitive?.contentOrNull
        if (content.isNullOrBlank()) {
            throw IllegalStateException("OpenAI-compatible endpoint returned empty content")
        }
        return content
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
