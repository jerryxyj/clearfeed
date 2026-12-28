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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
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
import java.util.Base64
import java.util.concurrent.TimeUnit

class GeminiInteractionsClient(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) : LlmFilterClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun classifyBatch(
        posts: List<ExtractedPost>,
        settings: AppSettings
    ): Result<List<FilterVerdict>> = withContext(Dispatchers.IO) {
        if (posts.isEmpty()) return@withContext Result.success(emptyList())
        if (settings.geminiApiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 Gemini API Key"))
        }

        val payload = buildJsonObject {
            put("model", settings.geminiFastModel)
            put("store", false)
            put("system_instruction", PromptTemplates.buildScreeningSystemInstruction(settings))
            put("input", PromptTemplates.buildBatchInputJson(posts))
            putJsonObject("generation_config") {
                put("max_output_tokens", 700)
                if (!settings.geminiFastModel.contains("flash-lite", ignoreCase = true)) {
                    put("thinking_level", "low")
                }
            }
            put("response_format", buildBatchVerdictSchema())
        }

        val factCheckClient = httpClient.newBuilder()
            .readTimeout(50, TimeUnit.SECONDS)
            .build()
        val textResult = postInteraction(payload, settings.geminiApiKey, client = factCheckClient)
        textResult.mapCatching { outputText ->
            val clean = LlmJsonHelpers.stripMarkdownFence(outputText)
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
    ): Result<FilterVerdict> = withContext(Dispatchers.IO) {
        if (settings.geminiApiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 Gemini API Key"))
        }

        val base64Image = Base64.getEncoder().encodeToString(jpegBytes)
        val inputArray = buildJsonArray {
            addJsonObject {
                put("type", "text")
                put(
                    "text",
                    "请结合截图中的文字与图文内容，判断该小红书笔记是否为软广/硬广/引流/疑似不实信息。id=\"${post.postIdHash}\", 文字预览=\"${post.content.take(180)}\""
                )
            }
            addJsonObject {
                put("type", "image")
                put("data", base64Image)
                put("mime_type", "image/jpeg")
            }
        }

        val payload = buildJsonObject {
            put("model", settings.geminiFastModel)
            put("store", false)
            put("system_instruction", PromptTemplates.buildScreeningSystemInstruction(settings))
            put("input", inputArray)
            putJsonObject("generation_config") {
                put("max_output_tokens", 350)
                if (!settings.geminiFastModel.contains("flash-lite", ignoreCase = true)) {
                    put("thinking_level", "low")
                }
            }
            put("response_format", buildBatchVerdictSchema())
        }

        val factCheckClient = httpClient.newBuilder()
            .readTimeout(50, TimeUnit.SECONDS)
            .build()
        val textResult = postInteraction(payload, settings.geminiApiKey, client = factCheckClient)
        textResult.mapCatching { outputText ->
            val clean = LlmJsonHelpers.stripMarkdownFence(outputText)
            val envelope = json.decodeFromString<BatchVerdictEnvelope>(clean)
            val item = envelope.results.firstOrNull { it.id == post.postIdHash }
                ?: envelope.results.firstOrNull()
                ?: throw IllegalStateException("多模态响应未返回判定项")
            FilterVerdict(
                postIdHash = post.postIdHash,
                category = LlmJsonHelpers.parseCategory(item.category),
                confidence = item.confidence.coerceIn(0f, 1f),
                reason = item.reason.trim().ifBlank { "截图图文鉴广" }.take(28),
                source = VerdictSource.L2_MULTIMODAL,
                platform = post.platform,
                previewText = post.content.take(200),
                author = post.author
            )
        }
    }

    override suspend fun factCheckPost(
        post: ExtractedPost,
        settings: AppSettings
    ): Result<FactCheckResult> = withContext(Dispatchers.IO) {
        if (settings.geminiApiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("未配置 Gemini API Key"))
        }

        val payload = buildJsonObject {
            put("model", settings.geminiFactCheckModel)
            put("store", false)
            put("system_instruction", PromptTemplates.buildFactCheckSystemInstruction())
            put("input", PromptTemplates.buildFactCheckInput(post))
            putJsonArray("tools") {
                addJsonObject {
                    put("type", "google_search")
                }
            }
            putJsonObject("generation_config") {
                put("max_output_tokens", 500)
            }
            put("response_format", buildFactCheckSchema())
        }

        val factCheckClient = httpClient.newBuilder()
            .readTimeout(50, TimeUnit.SECONDS)
            .build()
        val textResult = postInteraction(payload, settings.geminiApiKey, client = factCheckClient)
        textResult.mapCatching { outputText ->
            val clean = LlmJsonHelpers.stripMarkdownFence(outputText)
            runCatching {
                json.decodeFromString<FactCheckResult>(clean)
            }.getOrElse {
                FactCheckResult(
                    verdict = FactCheckStatus.UNVERIFIABLE,
                    summary = clean.take(180),
                    sources = emptyList()
                )
            }
        }
    }

    private fun postInteraction(
        payload: JsonObject,
        apiKey: String,
        client: OkHttpClient = httpClient
    ): Result<String> {
        val url = "${baseUrl.trimEnd('/')}/v1beta/interactions"
        val body = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey.trim())
            .addHeader("Content-Type", "application/json")
            .addHeader("Api-Revision", API_REVISION)
            .post(body)
            .build()

        return runCatching {
            client.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(
                        LlmJsonHelpers.humanReadableHttpError(response.code, rawBody)
                    )
                }
                extractModelOutputText(rawBody)
            }
        }
    }

    internal fun extractModelOutputText(rawJson: String): String {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val steps = root["steps"]?.jsonArray
            ?: throw IllegalStateException("Gemini 响应缺少 steps 字段")

        // Collect text from trailing model_output step(s)
        val modelSteps = steps.filter { step ->
            step.jsonObject["type"]?.jsonPrimitive?.contentOrNull == "model_output"
        }
        val targetStep = modelSteps.lastOrNull()?.jsonObject
            ?: throw IllegalStateException("Gemini 响应未包含 model_output")

        val contentArray = targetStep["content"]?.jsonArray ?: JsonArray(emptyList())
        val text = contentArray.mapNotNull { item ->
            val obj = item.jsonObject
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "text") {
                obj["text"]?.jsonPrimitive?.contentOrNull
            } else {
                null
            }
        }.joinToString("")

        if (text.isBlank()) {
            throw IllegalStateException("Gemini 返回文本为空")
        }
        return text
    }

    private fun buildBatchVerdictSchema(): JsonObject = buildJsonObject {
        put("type", "text")
        put("mime_type", "application/json")
        putJsonObject("schema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("results") {
                    put("type", "array")
                    putJsonObject("items") {
                        put("type", "object")
                        putJsonObject("properties") {
                            putJsonObject("id") { put("type", "string") }
                            putJsonObject("category") {
                                put("type", "string")
                                putJsonArray("enum") {
                                    add("NORMAL")
                                    add("HARD_AD")
                                    add("SOFT_AD")
                                    add("AFFILIATE_BAIT")
                                    add("SUSPECTED_MISINFO")
                                }
                            }
                            putJsonObject("confidence") { put("type", "number") }
                            putJsonObject("reason") { put("type", "string") }
                        }
                        putJsonArray("required") {
                            add("id")
                            add("category")
                            add("confidence")
                            add("reason")
                        }
                    }
                }
            }
            putJsonArray("required") {
                add("results")
            }
        }
    }

    private fun buildFactCheckSchema(): JsonObject = buildJsonObject {
        put("type", "text")
        put("mime_type", "application/json")
        putJsonObject("schema") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("verdict") {
                    put("type", "string")
                    putJsonArray("enum") {
                        add("VERIFIED_TRUE")
                        add("MISLEADING")
                        add("FALSE_RUMOR")
                        add("UNVERIFIABLE")
                    }
                }
                putJsonObject("summary") { put("type", "string") }
                putJsonObject("sources") {
                    put("type", "array")
                    putJsonObject("items") { put("type", "string") }
                }
            }
            putJsonArray("required") {
                add("verdict")
                add("summary")
                add("sources")
            }
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val API_REVISION = "2026-05-20"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
