package io.github.clearfeed.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
data class RulePackAuthor(
    val platform: String,
    val author: String
)

@Serializable
data class RulePack(
    val schemaVersion: Int = 1,
    val name: String = "ClearFeed Rule Pack",
    val description: String = "",
    val keywords: List<String> = emptyList(),
    val customPrompt: String = "",
    val blockedAuthors: List<RulePackAuthor> = emptyList()
)

object RulePackCodec {
    private const val MAX_KEYWORDS = 200
    private const val MAX_PROMPT_LENGTH = 1000
    private const val MAX_AUTHORS = 500

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val parseJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Exports ONLY shareable rules (keywords, custom prompt, blocked promo authors).
     * Never includes API keys, base URLs, or personal settings.
     */
    fun exportToJson(
        name: String,
        settings: AppSettings,
        blockedAuthors: List<BlockedAuthor>
    ): String {
        val pack = RulePack(
            schemaVersion = 1,
            name = name.trim().ifBlank { "ClearFeed Rule Pack" },
            description = "Exported from ClearFeed (no API keys included)",
            keywords = settings.parsedBlockedKeywords().take(MAX_KEYWORDS),
            customPrompt = settings.customPromptInstructions.trim().take(MAX_PROMPT_LENGTH),
            blockedAuthors = blockedAuthors
                .filter { it.isBlocked }
                .take(MAX_AUTHORS)
                .map { RulePackAuthor(platform = it.platform.name, author = it.author.trim()) }
        )
        return prettyJson.encodeToString(pack)
    }

    fun parseFromJson(rawJson: String): Result<RulePack> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Rule pack JSON is empty"))
        }

        val parsed = runCatching {
            parseJson.decodeFromString<RulePack>(trimmed)
        }.getOrElse { err ->
            return Result.failure(IllegalArgumentException("Invalid JSON: ${err.message}"))
        }

        val cleanKeywords = dedupeKeywords(parsed.keywords).take(MAX_KEYWORDS)
        val cleanPrompt = parsed.customPrompt.trim().take(MAX_PROMPT_LENGTH)
        val cleanAuthors = parsed.blockedAuthors
            .mapNotNull { entry ->
                val platform = runCatching {
                    SocialPlatform.valueOf(entry.platform.trim().uppercase(Locale.ROOT))
                }.getOrNull() ?: return@mapNotNull null
                val author = entry.author.trim()
                if (AuthorNormalization.normalizeKey(platform, author) == null) return@mapNotNull null
                RulePackAuthor(platform = platform.name, author = author)
            }
            .distinctBy { "${it.platform}|${it.author.lowercase(Locale.ROOT)}" }
            .take(MAX_AUTHORS)

        if (cleanKeywords.isEmpty() && cleanPrompt.isEmpty() && cleanAuthors.isEmpty()) {
            return Result.failure(IllegalArgumentException("Rule pack contains no keywords, prompt, or blocked authors"))
        }

        return Result.success(
            parsed.copy(
                name = parsed.name.trim().ifBlank { "Imported Rule Pack" },
                keywords = cleanKeywords,
                customPrompt = cleanPrompt,
                blockedAuthors = cleanAuthors
            )
        )
    }

    fun mergeIntoSettings(
        current: AppSettings,
        pack: RulePack,
        replace: Boolean = false
    ): AppSettings {
        if (replace) {
            return current.copy(
                customBlockedKeywords = pack.keywords.joinToString(", "),
                customPromptInstructions = pack.customPrompt.trim()
            )
        }

        val mergedKeywords = dedupeKeywords(current.parsedBlockedKeywords() + pack.keywords)
            .take(MAX_KEYWORDS)
        val existingPrompt = current.customPromptInstructions.trim()
        val incomingPrompt = pack.customPrompt.trim()
        val mergedPrompt = when {
            incomingPrompt.isEmpty() -> existingPrompt
            existingPrompt.isEmpty() -> incomingPrompt
            existingPrompt.contains(incomingPrompt, ignoreCase = true) -> existingPrompt
            else -> "$existingPrompt\n$incomingPrompt"
        }.take(MAX_PROMPT_LENGTH)

        return current.copy(
            customBlockedKeywords = mergedKeywords.joinToString(", "),
            customPromptInstructions = mergedPrompt
        )
    }

    fun extractValidAuthors(pack: RulePack): List<Pair<SocialPlatform, String>> {
        return pack.blockedAuthors.mapNotNull { entry ->
            val platform = runCatching {
                SocialPlatform.valueOf(entry.platform.trim().uppercase(Locale.ROOT))
            }.getOrNull() ?: return@mapNotNull null
            val author = entry.author.trim()
            if (AuthorNormalization.normalizeKey(platform, author) == null) return@mapNotNull null
            platform to author
        }
    }

    fun builtInPresets(isZh: Boolean): List<RulePack> {
        return if (isZh) {
            listOf(
                RulePack(
                    name = "小红书/知乎 软广避雷包",
                    description = "拦截种草模板、带货话术与私域导流",
                    keywords = listOf("用空", "平替", "智商税", "按头安利", "抄作业", "闭眼入", "私信领", "评论区扣1", "团购券", "主页链接"),
                    customPrompt = "重点识别小红书/知乎伪装素人的软广测评、医美/留学中介推广、好物卡片带货及编故事引流卖课。"
                ),
                RulePack(
                    name = "X/Reddit 币圈与 SaaS 刷屏盾",
                    description = "屏蔽返佣空投与伪装用户推销",
                    keywords = listOf("返佣", "邀请码", "合约带单", "airdrop", "referral", "promo code", "DM me", "I built this"),
                    customPrompt = "重点拦截 X/Reddit 币圈喊单、空投返佣链接、以及伪装普通用户的 SaaS 产品软广刷屏（astroturfing）。"
                ),
                RulePack(
                    name = "防煽动与谣言净化包",
                    description = "过滤震惊体、制造焦虑与无信源传闻",
                    keywords = listOf("震惊", "内部消息", "刚刚宣布", "删前速看", "细思极恐", "紧急通知"),
                    customPrompt = "对缺乏权威信源的震惊体标题、煽动恐慌/对立情绪、伪科学健康误导内容提高敏感度并标记 SUSPECTED_MISINFO。"
                )
            )
        } else {
            listOf(
                RulePack(
                    name = "RedNote & Zhihu Soft-Ad Pack",
                    description = "Catch disguised product seeding and affiliate links",
                    keywords = listOf("link in bio", "dupe beats", "sponsored", "discount code", "comment YES", "DM for link", "平替", "按头安利", "私信领"),
                    customPrompt = "Flag disguised influencer seeding, affiliate shopping cards, clinic/agency promotions, and fabricated stories funneling to courses."
                ),
                RulePack(
                    name = "X & Reddit Crypto/SaaS Shield",
                    description = "Block rebate spam and SaaS astroturfing",
                    keywords = listOf("airdrop", "referral code", "promo code", "sign up bonus", "DM me", "check out my SaaS", "free signal"),
                    customPrompt = "Flag crypto referral/airdrop spam, affiliate signals, and disguised SaaS self-promo astroturfing on X and Reddit."
                ),
                RulePack(
                    name = "Anti-Ragebait & Rumor Pack",
                    description = "Flag sensational unsourced rumors and panic bait",
                    keywords = listOf("BREAKING:", "they don't want you to know", "deleted soon", "shocking leak", "100% proven cure"),
                    customPrompt = "Be extra strict on unsourced sensational headlines, outrage/panic bait, and pseudoscience health claims (flag as SUSPECTED_MISINFO)."
                )
            )
        }
    }

    private fun dedupeKeywords(raw: List<String>): List<String> {
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (item in raw) {
            val cleaned = item.trim()
            if (cleaned.length < 2) continue
            val key = cleaned.lowercase(Locale.ROOT)
            if (seen.add(key)) {
                result.add(cleaned)
            }
        }
        return result
    }
}
