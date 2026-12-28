package io.github.clearfeed.model

enum class LlmProvider(val displayName: String) {
    GEMINI("Gemini API (推荐 · 支持联网辟谣)"),
    OPENAI_COMPATIBLE("OpenAI 兼容接口 (DeepSeek / Ollama)")
}

enum class AnchoredOverlayMode(val displayName: String, val description: String) {
    OFF("关闭", "仅使用顶部灵动岛提醒"),
    BADGE("右上角微角标", "在命中帖子右上角贴合半透明标签"),
    MASK("整帖半透明遮罩", "用深色遮罩折叠命中帖子，手指可照常划过")
}

data class AppSettings(
    val enableX: Boolean = true,
    val enableXiaohongshu: Boolean = true,
    val enableSimulatorOverlay: Boolean = true,
    val enableMultimodalScreenshot: Boolean = false,
    val enableTopCapsule: Boolean = true,
    val topCapsuleDurationMs: Long = 2800L,
    val anchoredOverlayMode: AnchoredOverlayMode = AnchoredOverlayMode.BADGE,
    val enableFactCheckButton: Boolean = true,
    val enableAutoSwipeAds: Boolean = false,
    val confidenceThreshold: Float = 0.72f,
    val llmProvider: LlmProvider = LlmProvider.GEMINI,
    val geminiApiKey: String = "",
    val geminiFastModel: String = DEFAULT_GEMINI_FAST_MODEL,
    val geminiFactCheckModel: String = DEFAULT_GEMINI_FACT_CHECK_MODEL,
    val openAiBaseUrl: String = DEFAULT_OPENAI_BASE_URL,
    val openAiApiKey: String = "",
    val openAiModel: String = DEFAULT_OPENAI_MODEL,
    val customBlockedKeywords: String = DEFAULT_BLOCKED_KEYWORDS,
    val customPromptInstructions: String = ""
) {
    fun hasActiveApiKey(): Boolean {
        return when (llmProvider) {
            LlmProvider.GEMINI -> geminiApiKey.isNotBlank()
            LlmProvider.OPENAI_COMPATIBLE -> openAiApiKey.isNotBlank() && openAiBaseUrl.isNotBlank()
        }
    }

    fun parsedBlockedKeywords(): List<String> {
        return customBlockedKeywords
            .split(',', '，', '\n', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    companion object {
        const val DEFAULT_GEMINI_FAST_MODEL = "gemini-3.5-flash-lite"
        const val DEFAULT_GEMINI_FACT_CHECK_MODEL = "gemini-helium"
        const val DEFAULT_OPENAI_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_OPENAI_MODEL = "deepseek-chat"
        const val DEFAULT_BLOCKED_KEYWORDS = "返佣,邀请码,合约带单,私信领,评论区扣1,加薇,V信"

        val GEMINI_FAST_MODEL_PRESETS = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-helium"
        )

        val GEMINI_FACT_CHECK_MODEL_PRESETS = listOf(
            "gemini-helium",
            "gemini-4-neon"
        )
    }
}
