package io.github.clearfeed.data

import android.content.Context
import android.content.SharedPreferences
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.LlmProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(readFromPrefs())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        writeToPrefs(next)
        _settings.value = next
    }

    fun getCurrent(): AppSettings = _settings.value

    private fun readFromPrefs(): AppSettings {
        val language = runCatching {
            AppLanguage.valueOf(prefs.getString(KEY_APP_LANGUAGE, AppLanguage.SYSTEM.name) ?: AppLanguage.SYSTEM.name)
        }.getOrDefault(AppLanguage.SYSTEM)

        val provider = runCatching {
            LlmProvider.valueOf(prefs.getString(KEY_LLM_PROVIDER, LlmProvider.GEMINI.name) ?: LlmProvider.GEMINI.name)
        }.getOrDefault(LlmProvider.GEMINI)

        if (!prefs.getBoolean(KEY_STEALTH_DEFAULT_MIGRATED, false)) {
            val storedMode = prefs.getString(KEY_ANCHORED_MODE, null)
            val editor = prefs.edit().putBoolean(KEY_STEALTH_DEFAULT_MIGRATED, true)
            if (storedMode == null ||
                storedMode == AnchoredOverlayMode.BADGE.name ||
                storedMode == AnchoredOverlayMode.MASK.name
            ) {
                editor.putString(KEY_ANCHORED_MODE, AnchoredOverlayMode.STEALTH.name)
            }
            editor.apply()
        }

        val anchoredMode = runCatching {
            AnchoredOverlayMode.valueOf(
                prefs.getString(KEY_ANCHORED_MODE, AnchoredOverlayMode.STEALTH.name)
                    ?: AnchoredOverlayMode.STEALTH.name
            )
        }.getOrDefault(AnchoredOverlayMode.STEALTH)

        return AppSettings(
            appLanguage = language,
            enableX = prefs.getBoolean(KEY_ENABLE_X, true),
            enableXiaohongshu = prefs.getBoolean(KEY_ENABLE_XHS, true),
            enableReddit = prefs.getBoolean(KEY_ENABLE_REDDIT, true),
            enableThreads = prefs.getBoolean(KEY_ENABLE_THREADS, true),
            enableBluesky = prefs.getBoolean(KEY_ENABLE_BLUESKY, true),
            enableZhihu = prefs.getBoolean(KEY_ENABLE_ZHIHU, true),
            enableSimulatorOverlay = prefs.getBoolean(KEY_ENABLE_SIM_OVERLAY, true),
            enableMultimodalScreenshot = prefs.getBoolean(KEY_ENABLE_MULTIMODAL, false),
            enableBrowserVision = prefs.getBoolean(KEY_ENABLE_BROWSER_VISION, true),
            enableTopCapsule = prefs.getBoolean(KEY_ENABLE_TOP_CAPSULE, true),
            topCapsuleDurationMs = prefs.getLong(KEY_TOP_CAPSULE_DURATION_MS, 2800L).coerceIn(1500L, 5000L),
            anchoredOverlayMode = anchoredMode,
            enableFactCheckButton = prefs.getBoolean(KEY_ENABLE_FACT_CHECK_BTN, true),
            enableAutoSwipeAds = prefs.getBoolean(KEY_ENABLE_AUTO_SWIPE, false),
            enableAuthorAutoBlock = prefs.getBoolean(KEY_ENABLE_AUTHOR_AUTO_BLOCK, true),
            authorAutoBlockThreshold = prefs.getInt(KEY_AUTHOR_AUTO_BLOCK_THRESHOLD, 3).coerceIn(2, 10),
            confidenceThreshold = prefs.getFloat(KEY_CONFIDENCE_THRESHOLD, 0.72f).coerceIn(0.50f, 0.95f),
            llmProvider = provider,
            geminiApiKey = prefs.getString(KEY_GEMINI_API_KEY, "") ?: "",
            geminiFastModel = prefs.getString(KEY_GEMINI_FAST_MODEL, AppSettings.DEFAULT_GEMINI_FAST_MODEL)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_GEMINI_FAST_MODEL,
            geminiFactCheckModel = prefs.getString(KEY_GEMINI_FACT_CHECK_MODEL, AppSettings.DEFAULT_GEMINI_FACT_CHECK_MODEL)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_GEMINI_FACT_CHECK_MODEL,
            openAiBaseUrl = prefs.getString(KEY_OPENAI_BASE_URL, AppSettings.DEFAULT_OPENAI_BASE_URL)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_OPENAI_BASE_URL,
            openAiApiKey = prefs.getString(KEY_OPENAI_API_KEY, "") ?: "",
            openAiModel = prefs.getString(KEY_OPENAI_MODEL, AppSettings.DEFAULT_OPENAI_MODEL)
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_OPENAI_MODEL,
            customBlockedKeywords = prefs.getString(KEY_CUSTOM_KEYWORDS, AppSettings.DEFAULT_BLOCKED_KEYWORDS)
                ?: AppSettings.DEFAULT_BLOCKED_KEYWORDS,
            customPromptInstructions = prefs.getString(KEY_CUSTOM_PROMPT, "") ?: ""
        )
    }

    private fun writeToPrefs(s: AppSettings) {
        prefs.edit()
            .putString(KEY_APP_LANGUAGE, s.appLanguage.name)
            .putBoolean(KEY_ENABLE_X, s.enableX)
            .putBoolean(KEY_ENABLE_XHS, s.enableXiaohongshu)
            .putBoolean(KEY_ENABLE_REDDIT, s.enableReddit)
            .putBoolean(KEY_ENABLE_THREADS, s.enableThreads)
            .putBoolean(KEY_ENABLE_BLUESKY, s.enableBluesky)
            .putBoolean(KEY_ENABLE_ZHIHU, s.enableZhihu)
            .putBoolean(KEY_ENABLE_SIM_OVERLAY, s.enableSimulatorOverlay)
            .putBoolean(KEY_ENABLE_MULTIMODAL, s.enableMultimodalScreenshot)
            .putBoolean(KEY_ENABLE_BROWSER_VISION, s.enableBrowserVision)
            .putBoolean(KEY_ENABLE_TOP_CAPSULE, s.enableTopCapsule)
            .putLong(KEY_TOP_CAPSULE_DURATION_MS, s.topCapsuleDurationMs)
            .putString(KEY_ANCHORED_MODE, s.anchoredOverlayMode.name)
            .putBoolean(KEY_ENABLE_FACT_CHECK_BTN, s.enableFactCheckButton)
            .putBoolean(KEY_ENABLE_AUTO_SWIPE, s.enableAutoSwipeAds)
            .putBoolean(KEY_ENABLE_AUTHOR_AUTO_BLOCK, s.enableAuthorAutoBlock)
            .putInt(KEY_AUTHOR_AUTO_BLOCK_THRESHOLD, s.authorAutoBlockThreshold.coerceIn(2, 10))
            .putFloat(KEY_CONFIDENCE_THRESHOLD, s.confidenceThreshold)
            .putString(KEY_LLM_PROVIDER, s.llmProvider.name)
            .putString(KEY_GEMINI_API_KEY, s.geminiApiKey)
            .putString(KEY_GEMINI_FAST_MODEL, s.geminiFastModel)
            .putString(KEY_GEMINI_FACT_CHECK_MODEL, s.geminiFactCheckModel)
            .putString(KEY_OPENAI_BASE_URL, s.openAiBaseUrl)
            .putString(KEY_OPENAI_API_KEY, s.openAiApiKey)
            .putString(KEY_OPENAI_MODEL, s.openAiModel)
            .putString(KEY_CUSTOM_KEYWORDS, s.customBlockedKeywords)
            .putString(KEY_CUSTOM_PROMPT, s.customPromptInstructions)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "clearfeed_settings"
        private const val KEY_APP_LANGUAGE = "app_language"
        private const val KEY_ENABLE_X = "enable_x"
        private const val KEY_ENABLE_XHS = "enable_xhs"
        private const val KEY_ENABLE_REDDIT = "enable_reddit"
        private const val KEY_ENABLE_THREADS = "enable_threads"
        private const val KEY_ENABLE_BLUESKY = "enable_bluesky"
        private const val KEY_ENABLE_ZHIHU = "enable_zhihu"
        private const val KEY_ENABLE_SIM_OVERLAY = "enable_sim_overlay"
        private const val KEY_ENABLE_MULTIMODAL = "enable_multimodal"
        private const val KEY_ENABLE_BROWSER_VISION = "enable_browser_vision"
        private const val KEY_ENABLE_TOP_CAPSULE = "enable_top_capsule"
        private const val KEY_TOP_CAPSULE_DURATION_MS = "top_capsule_duration_ms"
        private const val KEY_ANCHORED_MODE = "anchored_mode"
        private const val KEY_STEALTH_DEFAULT_MIGRATED = "migrated_stealth_default_v5"
        private const val KEY_ENABLE_FACT_CHECK_BTN = "enable_fact_check_btn"
        private const val KEY_ENABLE_AUTO_SWIPE = "enable_auto_swipe"
        private const val KEY_ENABLE_AUTHOR_AUTO_BLOCK = "enable_author_auto_block"
        private const val KEY_AUTHOR_AUTO_BLOCK_THRESHOLD = "author_auto_block_threshold"
        private const val KEY_CONFIDENCE_THRESHOLD = "confidence_threshold"
        private const val KEY_LLM_PROVIDER = "llm_provider"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_GEMINI_FAST_MODEL = "gemini_fast_model"
        private const val KEY_GEMINI_FACT_CHECK_MODEL = "gemini_fact_check_model"
        private const val KEY_OPENAI_BASE_URL = "openai_base_url"
        private const val KEY_OPENAI_API_KEY = "openai_api_key"
        private const val KEY_OPENAI_MODEL = "openai_model"
        private const val KEY_CUSTOM_KEYWORDS = "custom_keywords"
        private const val KEY_CUSTOM_PROMPT = "custom_prompt"

        @Volatile
        private var instance: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return instance ?: synchronized(this) {
                instance ?: SettingsRepository(context).also { instance = it }
            }
        }
    }
}
