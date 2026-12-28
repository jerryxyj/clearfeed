package io.github.clearfeed.model

import java.util.Locale

enum class AppLanguage {
    SYSTEM,
    EN,
    ZH;

    fun isChinese(locale: Locale = Locale.getDefault()): Boolean {
        return when (this) {
            ZH -> true
            EN -> false
            SYSTEM -> locale.language.lowercase(Locale.ROOT).startsWith("zh")
        }
    }
}

enum class LlmProvider(val displayName: String) {
    GEMINI("Gemini API (推荐 · 支持联网辟谣)"),
    OPENAI_COMPATIBLE("OpenAI 兼容接口 (DeepSeek / Ollama)");

    fun localizedName(isZh: Boolean): String = when (this) {
        GEMINI -> if (isZh) "Gemini API (推荐 · 支持联网辟谣)" else "Gemini API (Recommended · Search Grounding)"
        OPENAI_COMPATIBLE -> if (isZh) "OpenAI 兼容接口 (DeepSeek / Ollama)" else "OpenAI-Compatible (DeepSeek / Ollama)"
    }
}

enum class AnchoredOverlayMode(val displayName: String, val description: String) {
    STEALTH("静默净化", "单列流广告直接隐身、小红书淡灰模糊无横幅；仅疑似谣言保留提示与核查"),
    MASK("极简折叠", "用低对比浅灰条折叠命中帖子，手指可照常划过"),
    BADGE("右上角微角标", "在命中帖子右上角贴合半透明标签"),
    OFF("关闭", "仅使用顶部灵动岛提醒");

    fun localizedName(isZh: Boolean): String = when (this) {
        STEALTH -> if (isZh) "静默净化" else "Stealth"
        MASK -> if (isZh) "极简折叠" else "Minimal Mask"
        BADGE -> if (isZh) "右上角微角标" else "Corner Badge"
        OFF -> if (isZh) "关闭" else "Off"
    }

    fun localizedDescription(isZh: Boolean): String = when (this) {
        STEALTH -> if (isZh) "单列流广告直接隐身、小红书淡灰模糊无横幅；仅疑似谣言保留提示与核查" else "Hides ads on single-column feeds & ghost-blurs RedNote cards with no banners; keeps alerts for misinfo"
        MASK -> if (isZh) "用低对比浅灰条折叠命中帖子，手指可照常划过" else "Collapses flagged posts into a muted minimal gray bar"
        BADGE -> if (isZh) "在命中帖子右上角贴合半透明标签" else "Show a compact badge over flagged posts"
        OFF -> if (isZh) "仅使用顶部灵动岛提醒" else "Only show top capsule notifications"
    }
}

data class AppSettings(
    val appLanguage: AppLanguage = AppLanguage.SYSTEM,
    val enableX: Boolean = true,
    val enableXiaohongshu: Boolean = true,
    val enableReddit: Boolean = true,
    val enableThreads: Boolean = true,
    val enableBluesky: Boolean = true,
    val enableZhihu: Boolean = true,
    val enableSimulatorOverlay: Boolean = true,
    val enableMultimodalScreenshot: Boolean = false,
    val enableBrowserVision: Boolean = true,
    val enableTopCapsule: Boolean = true,
    val topCapsuleDurationMs: Long = 2800L,
    val anchoredOverlayMode: AnchoredOverlayMode = AnchoredOverlayMode.STEALTH,
    val enableFactCheckButton: Boolean = true,
    val enableAutoSwipeAds: Boolean = false,
    val enableAuthorAutoBlock: Boolean = true,
    val authorAutoBlockThreshold: Int = 3,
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

    fun isPlatformEnabled(platform: SocialPlatform): Boolean = when (platform) {
        SocialPlatform.X -> enableX
        SocialPlatform.XIAOHONGSHU -> enableXiaohongshu
        SocialPlatform.REDDIT -> enableReddit
        SocialPlatform.THREADS -> enableThreads
        SocialPlatform.BLUESKY -> enableBluesky
        SocialPlatform.ZHIHU -> enableZhihu
        SocialPlatform.SIMULATOR -> enableSimulatorOverlay
    }

    fun enabledBrowserPlatforms(): List<SocialPlatform> {
        val candidates = listOf(
            SocialPlatform.X,
            SocialPlatform.XIAOHONGSHU,
            SocialPlatform.REDDIT,
            SocialPlatform.THREADS,
            SocialPlatform.BLUESKY,
            SocialPlatform.ZHIHU
        )
        return candidates.filter { isPlatformEnabled(it) }.ifEmpty { listOf(SocialPlatform.X) }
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
