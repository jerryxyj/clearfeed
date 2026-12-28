package io.github.clearfeed.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.clearfeed.filter.GeminiInteractionsClient
import io.github.clearfeed.filter.OpenAiCompatibleClient
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.LlmProvider
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showApiKey by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testSucceeded by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "悬浮与模型配置",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Overlay Interaction Mode Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "悬浮交互模式（全部默认点击穿透）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                SwitchRow(
                    title = "顶部灵动岛胶囊提醒",
                    subtitle = "在状态栏下方轻量滑出原因提示，适合小红书详情页",
                    checked = settings.enableTopCapsule,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableTopCapsule = checked) } }
                )

                if (settings.enableTopCapsule) {
                    val sec = settings.topCapsuleDurationMs / 1000f
                    Text(
                        text = "胶囊自动收起时长：${"%.1f".format(sec)} 秒",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = sec,
                        onValueChange = { value ->
                            onUpdateSettings { it.copy(topCapsuleDurationMs = (value * 1000f).roundToInt().toLong()) }
                        },
                        valueRange = 1.5f..5.0f
                    )
                }

                HorizontalDivider()

                Text(
                    text = "帖子位置贴合提示（滑动即隐，停顿才显）",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AnchoredOverlayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.anchoredOverlayMode == mode,
                            onClick = { onUpdateSettings { it.copy(anchoredOverlayMode = mode) } },
                            label = { Text(mode.displayName) }
                        )
                    }
                }
                Text(
                    text = settings.anchoredOverlayMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                SwitchRow(
                    title = "疑似不实显示「🔍 联网核查」按钮",
                    subtitle = "仅命中疑似谣言时胶囊上的小按钮可点击，其余区域依旧完全穿透",
                    checked = settings.enableFactCheckButton,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableFactCheckButton = checked) } }
                )
                SwitchRow(
                    title = "高置信度广告自动上滑跳过（实验性）",
                    subtitle = "仅在详情页置信度 >= 90% 时触发，2.5s 冷却防误滑",
                    checked = settings.enableAutoSwipeAds,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableAutoSwipeAds = checked) } }
                )

                val pct = (settings.confidenceThreshold * 100).roundToInt()
                Text(
                    text = "触发灵敏度阈值：$pct%（越高越保守、误杀越少）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = settings.confidenceThreshold,
                    onValueChange = { v -> onUpdateSettings { it.copy(confidenceThreshold = v) } },
                    valueRange = 0.50f..0.95f
                )
            }
        }

        // LLM Provider BYOK Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "大模型 API 配置（BYOK 本地直连）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "API Key 仅保存在本机应用私有存储中，直接请求官方接口，不经过任何第三方服务器。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LlmProvider.entries.forEach { provider ->
                        FilterChip(
                            selected = settings.llmProvider == provider,
                            onClick = { onUpdateSettings { it.copy(llmProvider = provider) } },
                            label = {
                                Text(if (provider == LlmProvider.GEMINI) "Gemini API (推荐)" else "OpenAI 兼容接口")
                            }
                        )
                    }
                }

                if (settings.llmProvider == LlmProvider.GEMINI) {
                    OutlinedTextField(
                        value = settings.geminiApiKey,
                        onValueChange = { v -> onUpdateSettings { it.copy(geminiApiKey = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Gemini API Key") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "隐藏" else "显示")
                            }
                        }
                    )

                    Text("极速初筛模型（L2）", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppSettings.GEMINI_FAST_MODEL_PRESETS.forEach { model ->
                            FilterChip(
                                selected = settings.geminiFastModel == model,
                                onClick = { onUpdateSettings { it.copy(geminiFastModel = model) } },
                                label = { Text(model) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = settings.geminiFastModel,
                        onValueChange = { v -> onUpdateSettings { it.copy(geminiFastModel = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("自定义初筛模型 ID") },
                        singleLine = true
                    )

                    Text("联网事实核查模型（L3 Search Grounding）", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppSettings.GEMINI_FACT_CHECK_MODEL_PRESETS.forEach { model ->
                            FilterChip(
                                selected = settings.geminiFactCheckModel == model,
                                onClick = { onUpdateSettings { it.copy(geminiFactCheckModel = model) } },
                                label = { Text(model) }
                            )
                        }
                    }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.openAiBaseUrl.contains("deepseek"),
                            onClick = {
                                onUpdateSettings {
                                    it.copy(
                                        openAiBaseUrl = "https://api.deepseek.com/v1",
                                        openAiModel = "deepseek-chat"
                                    )
                                }
                            },
                            label = { Text("DeepSeek") }
                        )
                        FilterChip(
                            selected = settings.openAiBaseUrl.contains("api.openai.com"),
                            onClick = {
                                onUpdateSettings {
                                    it.copy(
                                        openAiBaseUrl = "https://api.openai.com/v1",
                                        openAiModel = "gpt-4o-mini"
                                    )
                                }
                            },
                            label = { Text("OpenAI") }
                        )
                    }

                    OutlinedTextField(
                        value = settings.openAiBaseUrl,
                        onValueChange = { v -> onUpdateSettings { it.copy(openAiBaseUrl = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Base URL") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = settings.openAiApiKey,
                        onValueChange = { v -> onUpdateSettings { it.copy(openAiApiKey = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("API Key") },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showApiKey = !showApiKey }) {
                                Text(if (showApiKey) "隐藏" else "显示")
                            }
                        }
                    )
                    OutlinedTextField(
                        value = settings.openAiModel,
                        onValueChange = { v -> onUpdateSettings { it.copy(openAiModel = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("模型名称") },
                        singleLine = true
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = !testing,
                        onClick = {
                            testing = true
                            testStatus = "正在发送 1 条测试请求..."
                            scope.launch {
                                val start = System.currentTimeMillis()
                                val sample = ExtractedPost(
                                    postIdHash = "conn_test_01",
                                    platform = SocialPlatform.X,
                                    screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                                    author = "@test",
                                    content = "姐妹们听劝！别再用某大牌精华了，我刚换了XX小众瓶直接嫩回18岁，链接放主页了",
                                    bounds = NodeBounds(0, 0, 1080, 300)
                                )
                                val client = if (settings.llmProvider == LlmProvider.GEMINI) {
                                    GeminiInteractionsClient()
                                } else {
                                    OpenAiCompatibleClient()
                                }
                                val result = client.classifyBatch(listOf(sample), settings)
                                val elapsed = System.currentTimeMillis() - start
                                testing = false
                                result.onSuccess { list ->
                                    val first = list.firstOrNull()
                                    testSucceeded = true
                                    testStatus = if (first != null) {
                                        "连接成功 (${elapsed}ms)：判定为「${first.category.displayLabel}」· ${first.reason}"
                                    } else {
                                        "连接成功 (${elapsed}ms)，但未解析到结果项"
                                    }
                                }.onFailure { err ->
                                    testSucceeded = false
                                    testStatus = "测试失败 (${elapsed}ms)：${err.message}"
                                }
                            }
                        }
                    ) {
                        Text(if (testing) "测试中..." else "测试 API 连接")
                    }
                }

                testStatus?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testSucceeded) Color(0xFF10B981) else Color(0xFFEF4444)
                    )
                }
            }
        }

        // Custom Keywords & Prompt
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "自定义规则与补充偏好",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedTextField(
                    value = settings.customBlockedKeywords,
                    onValueChange = { v -> onUpdateSettings { it.copy(customBlockedKeywords = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("本地秒杀关键词（逗号或换行分隔）") },
                    minLines = 2
                )
                OutlinedTextField(
                    value = settings.customPromptInstructions,
                    onValueChange = { v -> onUpdateSettings { it.copy(customPromptInstructions = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("补充给 AI 的个性化过滤要求（可选）") },
                    placeholder = { Text("例如：重点屏蔽 AI 卖课、情感鸡汤与币圈带单") },
                    minLines = 2
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
