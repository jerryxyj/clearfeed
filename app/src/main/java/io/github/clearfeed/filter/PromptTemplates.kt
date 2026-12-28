package io.github.clearfeed.filter

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object PromptTemplates {
    private val json = Json { encodeDefaults = false }

    fun buildScreeningSystemInstruction(settings: AppSettings): String {
        val isZh = settings.appLanguage.isChinese()
        val base = if (isZh) {
            """
            你是社交媒体内容净化引擎（ClearFeed）。你的任务是快速识别 X (Twitter) 与小红书帖子中的广告、软广种草、引流带货、以及疑似不实信息/煽动谣言。

            分类枚举（只能选一个）：
            - NORMAL: 正常分享、真实体验、风景游记、学习笔记、美食自制、宠物、新闻讨论、技术交流、娱乐日常
            - HARD_AD: 明确的品牌硬广、直投推广、课程/产品售卖公告
            - SOFT_AD: 伪装素人/KOC 的种草暗广、拉踩竞品推某品牌、通稿测评、带货话术
            - AFFILIATE_BAIT: 私域导流、卖课/返佣邀请码、互动骗赞、灰产引流
            - SUSPECTED_MISINFO: 缺乏权威信源的震惊体谣言、伪科学健康误导、断章取义/煽动恐慌的不实断言

            特别说明（当 context == WATERFALL_GRID 时为小红书 / RedNote 瀑布流短标题卡片）：
            由于只可见标题与作者名，请积极识别高概率商业推广/软广标题（判为 SOFT_AD 或 AFFILIATE_BAIT）：
            - 典型种草/测评带货模板："用空N瓶"、"平替吊打大牌"、"别再交智商税"、"按头安利"、"实测X款推荐"、"黄黑皮逆袭"、"早八人必入"、"抄作业"
            - 商业营销/引流号内容：副业搞钱、卖课引流、医美项目、留学/移民中介、装修全包、探店恰饭、团购优惠券
            - 明显的个人日常/真实风景游记/学习笔记/自制食谱/宠物/客观新闻讨论仍判为 NORMAL。

            要求：
            1. confidence 为 0.0~1.0 之间的置信度。
            2. reason 必须极简，不超过 14 个汉字，直击核心原因（例如："暗广拉踩种草模板"、"无信源震惊体传闻"、"币圈返佣引流"）。
            3. 必须返回与输入 id 一一对应的结果数组。
            """.trimIndent()
        } else {
            """
            You are ClearFeed, a fast social media noise filter. Classify X (Twitter) and Xiaohongshu / RedNote posts into ads, disguised soft-ads, affiliate/engagement bait, or suspected misinformation.

            Categories (choose one):
            - NORMAL: Genuine personal sharing, travel logs, study notes, recipes, pets, news discussion, tech insights, entertainment
            - HARD_AD: Explicit sponsored ads, direct product/course promotions
            - SOFT_AD: Disguised KOC/influencer product seeding, paid comparison reviews, covert brand promotion
            - AFFILIATE_BAIT: Referral/rebate links, DM/comment-to-claim funnels, crypto signals, lead-gen spam
            - SUSPECTED_MISINFO: Unsourced sensational rumors, pseudoscience/health misinformation, fear-mongering claims

            For context == WATERFALL_GRID (short title + author cards on RedNote/Xiaohongshu), flag likely commercial/soft-ad titles (e.g. "emptied 5 bottles", "dupe beats luxury", "don't waste money", sponsored store reviews, side-hustle/course funnels, cosmetic clinic or agency promos) while keeping genuine personal posts NORMAL.

            Rules:
            1. confidence must be between 0.0 and 1.0.
            2. reason MUST be ultra-concise English (max 6 words, e.g. "Disguised product seeding", "Unsourced panic claim").
            3. Return one result per input id.
            """.trimIndent()
        }

        val extra = settings.customPromptInstructions.trim()
        return if (extra.isNotEmpty()) {
            val header = if (isZh) "用户额外偏好（优先遵循）：" else "User preferences (prioritize):"
            "$base\n\n$header\n$extra"
        } else {
            base
        }
    }

    fun buildBatchInputJson(posts: List<ExtractedPost>, isZh: Boolean = true): String {
        val items = posts.map { post ->
            buildJsonObject {
                put("id", post.postIdHash)
                put("platform", post.platform.name)
                put("context", post.screenContext.name)
                put("author", post.author.take(40))
                put("text", post.content.take(500))
            }
        }
        val prefix = if (isZh) {
            "请审核以下帖子列表并严格按 JSON Schema 返回 results："
        } else {
            "Classify the following posts and return results strictly matching the JSON schema:"
        }
        return "$prefix\n${json.encodeToString(items)}"
    }

    fun buildFactCheckSystemInstruction(isZh: Boolean = true): String {
        return if (isZh) {
            """
            你是严谨的事实核查助手。请结合联网搜索（若可用）核查帖子中的核心事实断言。
            verdict 枚举：
            - VERIFIED_TRUE: 核心事实有可靠权威信源支持
            - MISLEADING: 存在断章取义、夸大、过时或营销误导
            - FALSE_RUMOR: 已被证伪或与权威事实明显相悖
            - UNVERIFIABLE: 缺乏足够公开信息验证
            请用简明中文在 summary 中说明核查结论（不超过 120 字），并在 sources 中列出参考域名或信源名称（最多 4 个）。
            """.trimIndent()
        } else {
            """
            You are a rigorous fact-checking assistant. Use web search (when available) to verify the core factual claims in the post.
            verdict enum:
            - VERIFIED_TRUE: Core claims supported by reliable authoritative sources
            - MISLEADING: Out of context, exaggerated, outdated, or deceptive marketing
            - FALSE_RUMOR: Debunked or contradicted by reliable evidence
            - UNVERIFIABLE: Insufficient public evidence to verify
            Write a concise English summary (max 60 words) and include up to 4 source domains or names in sources.
            """.trimIndent()
        }
    }

    fun buildFactCheckInput(post: ExtractedPost, isZh: Boolean = true): String {
        return if (isZh) {
            """
            平台：${post.platform.displayName}
            作者：${post.author}
            正文：
            ${post.content.take(800)}
            """.trimIndent()
        } else {
            """
            Platform: ${post.platform.localizedName(false)}
            Author: ${post.author}
            Content:
            ${post.content.take(800)}
            """.trimIndent()
        }
    }
}
