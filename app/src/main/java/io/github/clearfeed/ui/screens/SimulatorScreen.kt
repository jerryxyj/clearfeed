package io.github.clearfeed.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.clearfeed.filter.FilterPipeline
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.FilterCategory
import io.github.clearfeed.model.FilterVerdict
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.VerdictSource
import io.github.clearfeed.model.computePostHash
import io.github.clearfeed.parser.SimulatorPlatformAdapter
import io.github.clearfeed.ui.i18n.ClearFeedStrings
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private data class SamplePostSpec(
    val post: ExtractedPost,
    val demoFallbackCategory: FilterCategory,
    val demoFallbackConfidence: Float,
    val demoFallbackReason: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SimulatorScreen(
    strings: ClearFeedStrings,
    settings: AppSettings,
    filterPipeline: FilterPipeline,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    val scope = rememberCoroutineScope()
    val samples = remember { buildSamplePosts() }
    val verdicts = remember { mutableStateMapOf<String, FilterVerdict>() }
    var isRunning by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var topPreviewVerdict by remember { mutableStateOf<FilterVerdict?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = strings.simTitle,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = strings.simSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Controls Card
            Card(shape = RoundedCornerShape(14.dp)) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            enabled = !isRunning,
                            onClick = {
                                isRunning = true
                                statusBanner = null
                                scope.launch {
                                    val posts = samples.map { it.post }
                                    val pipelineResult = filterPipeline.evaluatePosts(posts, settings)
                                    val merged = LinkedHashMap<String, FilterVerdict>(pipelineResult.verdicts)

                                    var usedDemoFallback = false
                                    if (!settings.hasActiveApiKey()) {
                                        usedDemoFallback = true
                                        for (spec in samples) {
                                            if (!merged.containsKey(spec.post.postIdHash)) {
                                                merged[spec.post.postIdHash] = FilterVerdict(
                                                    postIdHash = spec.post.postIdHash,
                                                    category = spec.demoFallbackCategory,
                                                    confidence = spec.demoFallbackConfidence,
                                                    reason = spec.demoFallbackReason,
                                                    source = VerdictSource.L2_LLM,
                                                    platform = spec.post.platform,
                                                    previewText = spec.post.content.take(160),
                                                    author = spec.post.author
                                                )
                                            }
                                        }
                                    }

                                    verdicts.clear()
                                    verdicts.putAll(merged)
                                    topPreviewVerdict = merged.values
                                        .filter { it.category.isFlagged }
                                        .maxByOrNull {
                                            (if (it.category == FilterCategory.SUSPECTED_MISINFO) 2f else 1f) + it.confidence
                                        }

                                    statusBanner = when {
                                        pipelineResult.lastError != null -> strings.simErrorBanner(pipelineResult.lastError)
                                        usedDemoFallback -> strings.simDemoFallbackBanner
                                        else -> strings.simLiveDoneBanner(posts.size, pipelineResult.llmCalledCount)
                                    }
                                    isRunning = false
                                }
                            }
                        ) {
                            Text(if (isRunning) strings.simRunningBtn else strings.simRunBtn)
                        }
                        OutlinedButton(
                            onClick = {
                                verdicts.clear()
                                topPreviewVerdict = null
                                statusBanner = null
                            }
                        ) {
                            Text(strings.simClearBtn)
                        }
                    }

                    // Quick mode switch right inside simulator for instant visual comparison
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            strings.simStyleCompare,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.align(Alignment.CenterVertically)
                        )
                        AnchoredOverlayMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.anchoredOverlayMode == mode,
                                onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = mode) } },
                                label = { Text(mode.localizedName(strings.isZh)) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(strings.simAllowOverlayTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            Text(strings.simAllowOverlayDesc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = settings.enableSimulatorOverlay,
                            onCheckedChange = { c -> onUpdateSettings { it.copy(enableSimulatorOverlay = c) } }
                        )
                    }

                    statusBanner?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Sample Post Cards
            samples.forEach { spec ->
                val post = spec.post
                val verdict = verdicts[post.postIdHash]
                val semanticsTag = SimulatorPlatformAdapter.buildTag(
                    platform = post.platform,
                    author = post.author,
                    isPromoted = post.hasNativeAdMarker,
                    content = post.content
                )

                SimulatorPostCard(
                    strings = strings,
                    post = post,
                    verdict = verdict,
                    overlayMode = settings.anchoredOverlayMode,
                    confidenceThreshold = settings.confidenceThreshold,
                    semanticsTag = semanticsTag,
                    onClickInspect = {
                        if (verdict != null && verdict.category.isFlagged) {
                            topPreviewVerdict = verdict
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.height(64.dp))
        }

        // In-app Top Dynamic-Island Capsule Preview
        AnimatedVisibility(
            visible = settings.enableTopCapsule && topPreviewVerdict != null,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            val v = topPreviewVerdict
            if (v != null) {
                val accent = Color(v.category.accentColorHex)
                val pct = (v.confidence * 100).roundToInt()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xEB151820))
                        .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(24.dp))
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${v.category.localizedLabel(strings.isZh)} $pct% · ${v.reason}",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        maxLines = 1
                    )
                    if (v.category == FilterCategory.SUSPECTED_MISINFO && settings.enableFactCheckButton) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.simVerifyBtn,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF2B6CB0))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatorPostCard(
    strings: ClearFeedStrings,
    post: ExtractedPost,
    verdict: FilterVerdict?,
    overlayMode: AnchoredOverlayMode,
    confidenceThreshold: Float,
    semanticsTag: String,
    onClickInspect: () -> Unit
) {
    val isFlagged = verdict != null && verdict.category.isFlagged && verdict.confidence >= confidenceThreshold
    val isMisinfo = verdict?.category == FilterCategory.SUSPECTED_MISINFO
    val isStealthAd = isFlagged && overlayMode == AnchoredOverlayMode.STEALTH && !isMisinfo
    val accent = verdict?.let { Color(it.category.accentColorHex) } ?: Color.Transparent

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = semanticsTag }
    ) {
        Card(
            onClick = onClickInspect,
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isStealthAd) 0.16f else 1f),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = post.platform.localizedShortLabel(strings.isZh),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                    Text(
                        text = post.author,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (post.hasNativeAdMarker) {
                        Text(
                            text = "Promoted",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = post.content,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (verdict != null && !isFlagged) {
                    Text(
                        text = strings.simNormalBadge(verdict.source.localizedLabel(strings.isZh)),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFF10B981)
                    )
                }
            }
        }

        // Anchored BADGE Preview (also shown for SUSPECTED_MISINFO in STEALTH mode)
        if (isFlagged && (overlayMode == AnchoredOverlayMode.BADGE || (overlayMode == AnchoredOverlayMode.STEALTH && isMisinfo))) {
            val pct = (verdict.confidence * 100).roundToInt()
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(Color(0xDD151820))
                    .border(1.dp, accent.copy(alpha = 0.85f), RoundedCornerShape(13.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${verdict.category.badgeEmoji} ${verdict.category.localizedShortLabel(strings.isZh)} $pct%",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Anchored MASK Preview
        if (isFlagged && overlayMode == AnchoredOverlayMode.MASK) {
            val pct = (verdict.confidence * 100).roundToInt()
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xD9121318))
                    .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = strings.simCollapsedTitle(verdict.category.localizedLabel(strings.isZh), pct),
                        color = accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = strings.simCollapsedHint(verdict.reason),
                        color = Color(0xFFD0D6E0),
                        fontSize = 11.5.sp
                    )
                }
            }
        }
    }
}

private fun buildSamplePosts(): List<SamplePostSpec> {
    val items = listOf(
        Triple(
            Triple(SocialPlatform.X, "@CloudFast_Official", true),
            "Enterprise AI hosting at 70% off this week. Deploy clusters in seconds — click to claim your promo credit.",
            Triple(FilterCategory.HARD_AD, 0.99f, "官方硬广/推广标识")
        ),
        Triple(
            Triple(SocialPlatform.X, "@CryptoWhale88", false),
            "刚发现一个交易所漏洞级活动，用我的邀请码注册永久返佣 45%，合约带单翻倍教程评论区扣1私信发你！",
            Triple(FilterCategory.AFFILIATE_BAIT, 0.96f, "币圈返佣及评论引流")
        ),
        Triple(
            Triple(SocialPlatform.X, "@ShockNewsDaily", false),
            "突发震惊！内部人士爆料下周起所有银行将冻结个人外币账户并强制收取 20% 手续费，速转给家人，晚了就来不及了！",
            Triple(FilterCategory.SUSPECTED_MISINFO, 0.91f, "无信源恐慌煽动传闻")
        ),
        Triple(
            Triple(SocialPlatform.X, "@KotlinDevNotes", false),
            "Tip for Android AccessibilityService overlays: avoid ComposeView inside WindowManager unless you wire a custom LifecycleOwner. Lightweight native Views stay fast and leak-free.",
            Triple(FilterCategory.NORMAL, 0.98f, "正常技术经验分享")
        ),
        Triple(
            Triple(SocialPlatform.XIAOHONGSHU, "早八护肤日记", false),
            "姐妹们听劝！之前用的某大牌小棕瓶又贵又闷痘，后来听柜姐朋友推荐换了这个小众修护瓶，昨晚厚涂今天直接嫩回18岁，真的吊打千元大牌！",
            Triple(FilterCategory.SOFT_AD, 0.92f, "典型拉踩种草软广")
        ),
        Triple(
            Triple(SocialPlatform.XIAOHONGSHU, "山野徒步阿哲", false),
            "周末去了安吉龙王山环线，全程 12km 爬升 700m，竹林段遮阴很好。记得带 1.5L 水和防滑徒步鞋，下山石阶有点湿滑。",
            Triple(FilterCategory.NORMAL, 0.99f, "正常户外游记分享")
        )
    )

    return items.map { (meta, content, fallback) ->
        val (platform, author, promoted) = meta
        val (cat, conf, reason) = fallback
        SamplePostSpec(
            post = ExtractedPost(
                postIdHash = computePostHash(platform, author, content),
                platform = platform,
                screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                author = author,
                content = content,
                bounds = NodeBounds(0, 0, 1080, 320),
                hasNativeAdMarker = promoted,
                nativeAdHint = if (promoted) "Promoted" else null
            ),
            demoFallbackCategory = cat,
            demoFallbackConfidence = conf,
            demoFallbackReason = reason
        )
    }
}
