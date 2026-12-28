package io.github.clearfeed.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.FilterStats
import io.github.clearfeed.web.WebUrlPolicy

@Composable
fun DashboardScreen(
    isServiceRunning: Boolean,
    settings: AppSettings,
    stats: FilterStats,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToSimulator: () -> Unit,
    onOpenBrowser: (String) -> Unit
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "净流 AI · ClearFeed",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "双引擎净化 X 与小红书：内置 AI 净化浏览器（免无障碍）+ 可选原生无障碍",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // Built-in AI Clean Browser Card (Primary, Zero-Accessibility)
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            ),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "🌐 AI 净化浏览器（免无障碍 · 推荐）",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = "无需无障碍或悬浮窗权限，企业托管手机可用。直接在网页流内折叠广告、软广与疑似不实内容，并支持点击「🔍 核查」联网辟谣。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onOpenBrowser(WebUrlPolicy.X_URL) }) {
                        Text("刷 X (Twitter)")
                    }
                    Button(onClick = { onOpenBrowser(WebUrlPolicy.XHS_URL) }) {
                        Text("刷小红书")
                    }
                }
            }
        }

        // Accessibility Service Status Banner (Optional)
        Card(
            colors = CardDefaults.cardColors(
                containerColor = if (isServiceRunning) {
                    Color(0xFF143D2B)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (isServiceRunning) Color(0xFF4ADE80) else Color(0xFF9E9E9E))
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isServiceRunning) "原生无障碍守护运行中" else "原生无障碍模式（可选）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isServiceRunning) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = if (isServiceRunning) {
                        "打开原生 X 或小红书并停顿浏览时，将自动在后台分析当前屏幕帖子并弹出不挡手的穿透式提示。"
                    } else {
                        "如公司管理员策略禁用了无障碍权限，直接使用上方「AI 净化浏览器」即可完整体验自动折叠。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isServiceRunning) Color(0xFFD1FAE5) else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    ) {
                        Text(if (isServiceRunning) "管理无障碍权限" else "开启无障碍")
                    }
                    OutlinedButton(onClick = onNavigateToSimulator) {
                        Text("去模拟场体验")
                    }
                }
            }
        }

        // API Readiness Banner
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (settings.hasActiveApiKey()) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    Color(0xFFFFF3E0)
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (settings.hasActiveApiKey()) {
                            "大模型已就绪 · ${settings.llmProvider.name}"
                        } else {
                            "尚未填写 API Key（当前仅启用 L1 本地规则）"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (settings.hasActiveApiKey()) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            Color(0xFF9A3412)
                        }
                    )
                    Text(
                        text = if (settings.hasActiveApiKey()) {
                            "直连客户端 BYOK 模式，零中间服务器"
                        } else {
                            "填写 Gemini Key 可识别暗广/软广并开启联网事实核查"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (settings.hasActiveApiKey()) {
                            MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                        } else {
                            Color(0xFF9A3412).copy(alpha = 0.85f)
                        }
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(onClick = onNavigateToSettings) {
                    Text("配置")
                }
            }
        }

        // 2x2 Stats Grid
        Text(
            text = "净化统计",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatCard(
                modifier = Modifier.weight(1f),
                title = "已扫描帖子",
                value = stats.totalScanned.toString(),
                accent = MaterialTheme.colorScheme.primary
            )
            StatCard(
                modifier = Modifier.weight(1f),
                title = "已拦截广告/引流",
                value = stats.adsFlagged.toString(),
                accent = Color(0xFFF59E0B)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatCard(
                modifier = Modifier.weight(1f),
                title = "预警疑似不实",
                value = stats.misinfoFlagged.toString(),
                accent = Color(0xFFEF4444)
            )
            StatCard(
                modifier = Modifier.weight(1f),
                title = "缓存秒杀次数",
                value = stats.cacheHits.toString(),
                accent = Color(0xFF10B981)
            )
        }

        // Platform Toggles
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "守护平台开关",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))

                PlatformToggleRow(
                    title = "X (Twitter)",
                    subtitle = "单列全文流 · 自动识别推广硬广、软广与煽动谣言",
                    checked = settings.enableX,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableX = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = "小红书",
                    subtitle = "双列瀑布流标题初筛 + 笔记详情页长文深度避雷",
                    checked = settings.enableXiaohongshu,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableXiaohongshu = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = "纯图笔记看图鉴广 (Android 11+)",
                    subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        "正文极短时自动截取缩略图发给 Gemini 多模态识别图中广告字"
                    } else {
                        "当前系统低于 Android 11，暂不支持静默截屏"
                    },
                    checked = settings.enableMultimodalScreenshot,
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(enableMultimodalScreenshot = checked) }
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun StatCard(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    accent: Color
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = accent
            )
        }
    }
}

@Composable
private fun PlatformToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}
