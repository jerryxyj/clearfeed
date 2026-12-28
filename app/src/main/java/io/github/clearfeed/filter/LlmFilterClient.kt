package io.github.clearfeed.filter

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FactCheckResult
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.TokenUsage
import kotlinx.serialization.Serializable

interface LlmFilterClient {
    suspend fun classifyBatch(
        posts: List<ExtractedPost>,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)? = null
    ): Result<List<FilterVerdict>>

    suspend fun classifyPostWithImage(
        post: ExtractedPost,
        jpegBytes: ByteArray,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)? = null
    ): Result<FilterVerdict>

    suspend fun factCheckPost(
        post: ExtractedPost,
        settings: AppSettings,
        onUsage: ((TokenUsage) -> Unit)? = null
    ): Result<FactCheckResult>
}

@Serializable
internal data class BatchVerdictEnvelope(
    val results: List<RawVerdictItem> = emptyList()
)

@Serializable
internal data class RawVerdictItem(
    val id: String = "",
    val category: String = "NORMAL",
    val confidence: Float = 0.0f,
    val reason: String = ""
)

internal object LlmJsonHelpers {
    fun stripMarkdownFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        return trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    fun parseCategory(raw: String): FilterCategory {
        val normalized = raw.trim().uppercase()
        return runCatching { FilterCategory.valueOf(normalized) }.getOrDefault(FilterCategory.NORMAL)
    }

    fun humanReadableHttpError(code: Int, body: String): String {
        return when (code) {
            400 -> "请求参数无效 (HTTP 400)：请检查模型名称或接口格式"
            401, 403 -> "API Key 无效或无权限 (HTTP $code)"
            404 -> "接口或模型不存在 (HTTP 404)：请确认模型名与 Base URL"
            429 -> "触发限流或额度不足 (HTTP 429)：请稍后重试"
            in 500..599 -> "模型服务端异常 (HTTP $code)"
            else -> "请求失败 (HTTP $code): ${body.take(100)}"
        }
    }
}
