package io.github.clearfeed.filter

import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.VerdictSource

class LocalRuleFilter {
    fun evaluate(post: ExtractedPost, settings: AppSettings): FilterVerdict? {
        if (post.hasNativeAdMarker) {
            return FilterVerdict(
                postIdHash = post.postIdHash,
                category = FilterCategory.HARD_AD,
                confidence = 0.99f,
                reason = "官方硬广/推广标识",
                source = VerdictSource.L1_LOCAL_RULE,
                platform = post.platform,
                previewText = post.content.take(200),
                author = post.author
            )
        }

        val haystack = "${post.author}\n${post.content}"
        val normalized = haystack.lowercase()

        // Check user-configured blocked keywords
        for (keyword in settings.parsedBlockedKeywords()) {
            if (keyword.length >= 2 && normalized.contains(keyword.lowercase())) {
                return FilterVerdict(
                    postIdHash = post.postIdHash,
                    category = FilterCategory.AFFILIATE_BAIT,
                    confidence = 0.94f,
                    reason = "命中规则词「${keyword.take(6)}」",
                    source = VerdictSource.L1_LOCAL_RULE,
                    platform = post.platform,
                    previewText = post.content.take(200),
                    author = post.author
                )
            }
        }

        // Built-in high-precision diversion & rebate spam patterns
        for ((pattern, reason) in BUILT_IN_RULES) {
            if (pattern.containsMatchIn(haystack)) {
                return FilterVerdict(
                    postIdHash = post.postIdHash,
                    category = FilterCategory.AFFILIATE_BAIT,
                    confidence = 0.93f,
                    reason = reason,
                    source = VerdictSource.L1_LOCAL_RULE,
                    platform = post.platform,
                    previewText = post.content.take(200),
                    author = post.author
                )
            }
        }

        return null
    }

    companion object {
        private val BUILT_IN_RULES: List<Pair<Regex, String>> = listOf(
            Regex("(邀请码|注册码|返佣).{0,20}(币安|okx|欧易|bybit|合约|手续费|u商)", RegexOption.IGNORE_CASE) to "币圈返佣引流",
            Regex("(币安|okx|欧易|bybit|合约带单).{0,24}(返佣|邀请码|跟单|暴富|稳赚)", RegexOption.IGNORE_CASE) to "币圈带单/返佣",
            Regex("(私信|评论区).{0,8}(扣\\s*1|回复\\s*1|领资料|领模板|领安装包|免费领)") to "评论/私信诱导引流",
            Regex("(加|联系|戳).{0,4}(微|薇|威|v信|wx)\\s*[:：]?\\s*[a-zA-Z0-9_-]{4,}", RegexOption.IGNORE_CASE) to "疑似私域导流",
            Regex("(扫码|主页).{0,8}(进群|领取|领福利|看同款)") to "私域引流话术"
        )
    }
}
