package io.github.clearfeed.filter

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FactCheckStatus
import io.github.clearfeed.model.FilterVerdict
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
        settings: AppSettings
    ): Result<List<FilterVerdict>> = withContext(Dispatchers.IO) {
        if (posts.isEmpty()) return@withContext Result.success(emptyList())
        if (settings.openAiApiKey.isBlank() || settings.openAiBaseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 OpenAI 兼容接口地址或 API Key"))
        }

        val systemPrompt = PromptTemplates.buildScreeningSystemInstruction(settings) +
            "\n\n请只返回严格 JSON 对象：{\"results\":[{\"id\":\"...\",\"category\":\"NORMAL|HARD_AD|SOFT_AD|AFFILIATE_BAIT|SUSPECTED_MISINFO\",\"confidence\":0.9,\"reason\":\"14字内原因\"}]}"
        val userPrompt = PromptTemplates.buildBatchInputJson(posts)

        val contentResult = requestChatCompletion(
            baseUrl = settings.openAiBaseUrl,
            apiKey = settings.openAiApiKey,
            model = settings.openAiModel,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            includeJsonMode = true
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
                    reason = item.reason.trim().ifBlank { "AI 综合判定" }.take(28),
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
        settings: AppSettings
    ): Result<FilterVerdict> {
        return Result.failure(
            UnsupportedOperationException("多模态截图鉴广当前默认支持 Gemini API，请切换至 Gemini 提供商")
        )
    }

    override suspend fun factCheckPost(
        post: ExtractedPost,
        settings: AppSettings
    ): Result<FactCheckResult> = withContext(Dispatchers.IO) {
        if (settings.openAiApiKey.isBlank() || settings.openAiBaseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 OpenAI 兼容接口地址或 API Key"))
        }

        val systemPrompt = PromptTemplates.buildFactCheckSystemInstruction() +
            "\n\n注意：当前为无联网搜索的兼容接口，请仅依据逻辑与已知常识评估断言风险，并只返回 JSON：{\"verdict\":\"VERIFIED_TRUE|MISLEADING|FALSE_RUMOR|UNVERIFIABLE\",\"summary\":\"...\",\"sources\":[]}"

        val contentResult = requestChatCompletion(
            baseUrl = settings.openAiBaseUrl,
            apiKey = settings.openAiApiKey,
            model = settings.openAiModel,
            systemPrompt = systemPrompt,
            userPrompt = PromptTemplates.buildFactCheckInput(post),
            includeJsonMode = true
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
            parsed.copy(
                summary = "${parsed.summary}（提示：建议切换 Gemini 以启用 Google 实时联网核查）"
            )
        }
    }

    private fun requestChatCompletion(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        includeJsonMode: Boolean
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

        val firstAttempt = runCatching {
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
                            includeJsonMode = false
                        )
                    }
                    throw IllegalStateException(
                        LlmJsonHelpers.humanReadableHttpError(response.code, rawBody)
                    )
                }
                extractChoiceContent(rawBody)
            }
        }
        return firstAttempt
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

    private fun extractChoiceContent(rawJson: String): String {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val choices = root["choices"]?.jsonArray
            ?: throw IllegalStateException("兼容接口响应缺少 choices 字段")
        val content = choices.firstOrNull()
            ?.jsonObject?.get("message")
            ?.jsonObject?.get("content")
            ?.jsonPrimitive?.contentOrNull
        if (content.isNullOrBlank()) {
            throw IllegalStateException("兼容接口返回内容为空")
        }
        return content
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
