package io.github.clearfeed.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.model.UsageStats
import io.github.clearfeed.ui.i18n.ClearFeedStrings
import io.github.clearfeed.web.WebUrlPolicy
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    strings: ClearFeedStrings,
    isServiceRunning: Boolean,
    settings: AppSettings,
    stats: FilterStats,
    usageStats: UsageStats,
    blockedAuthorsCount: Int,
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onResetUsageStats: () -> Unit,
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
            text = strings.appTitle,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = strings.appSubtitle,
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
                    text = strings.browserCardTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Text(
                    text = strings.browserCardDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                )
                val enabledPlatforms = settings.enabledBrowserPlatforms()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    enabledPlatforms.forEach { platform ->
                        Button(onClick = { onOpenBrowser(WebUrlPolicy.defaultUrlFor(platform)) }) {
                            Text(platform.localizedShortLabel(strings.isZh))
                        }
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
                        text = if (isServiceRunning) strings.a11yRunning else strings.a11yOptional,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isServiceRunning) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = if (isServiceRunning) strings.a11yRunningDesc else strings.a11yOptionalDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isServiceRunning) Color(0xFFD1FAE5) else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    ) {
                        Text(if (isServiceRunning) strings.manageA11yBtn else strings.enableA11yBtn)
                    }
                    OutlinedButton(onClick = onNavigateToSimulator) {
                        Text(strings.goSimulatorBtn)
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
                            "${strings.apiReadyPrefix}${settings.llmProvider.name}"
                        } else {
                            strings.apiMissingTitle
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
                        text = if (settings.hasActiveApiKey()) strings.apiReadyDesc else strings.apiMissingDesc,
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
                    Text(strings.configureBtn)
                }
            }
        }

        // 2x2 Stats Grid
        Text(
            text = strings.statsTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatCard(
                modifier = Modifier.weight(1f),
                title = strings.statScanned,
                value = stats.totalScanned.toString(),
                accent = MaterialTheme.colorScheme.primary
            )
            StatCard(
                modifier = Modifier.weight(1f),
                title = strings.statAds,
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
                title = strings.statMisinfo,
                value = stats.misinfoFlagged.toString(),
                accent = Color(0xFFEF4444)
            )
            StatCard(
                modifier = Modifier.weight(1f),
                title = strings.statCacheHits,
                value = stats.cacheHits.toString(),
                accent = Color(0xFF10B981)
            )
        }

        // Token Usage & Estimated Cost Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = strings.usageCardTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (usageStats.totalRequests > 0 || usageStats.totalTokens > 0L) {
                        TextButton(onClick = onResetUsageStats) {
                            Text(strings.usageResetBtn)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MiniMetric(
                        modifier = Modifier.weight(1f),
                        label = strings.usageCalls,
                        value = usageStats.totalRequests.toString()
                    )
                    MiniMetric(
                        modifier = Modifier.weight(1f),
                        label = strings.usageTokens,
                        value = "${formatTokenCount(usageStats.totalInputTokens)} / ${formatTokenCount(usageStats.totalOutputTokens + usageStats.totalThoughtTokens)}"
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MiniMetric(
                        modifier = Modifier.weight(1f),
                        label = strings.usageCost,
                        value = String.format(Locale.US, "~$%.4f", usageStats.estimatedCostUsd),
                        valueColor = Color(0xFF10B981)
                    )
                    MiniMetric(
                        modifier = Modifier.weight(1f),
                        label = strings.usageBlockedAuthors,
                        value = blockedAuthorsCount.toString(),
                        valueColor = Color(0xFFF59E0B)
                    )
                }
            }
        }

        // Platform Toggles
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = strings.platformTogglesTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))

                PlatformToggleRow(
                    title = SocialPlatform.X.localizedName(strings.isZh),
                    subtitle = strings.platformXDesc,
                    checked = settings.enableX,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableX = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = SocialPlatform.XIAOHONGSHU.localizedName(strings.isZh),
                    subtitle = strings.platformXhsDesc,
                    checked = settings.enableXiaohongshu,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableXiaohongshu = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = SocialPlatform.REDDIT.localizedName(strings.isZh),
                    subtitle = strings.platformRedditDesc,
                    checked = settings.enableReddit,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableReddit = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = SocialPlatform.THREADS.localizedName(strings.isZh),
                    subtitle = strings.platformThreadsDesc,
                    checked = settings.enableThreads,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableThreads = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = SocialPlatform.BLUESKY.localizedName(strings.isZh),
                    subtitle = strings.platformBlueskyDesc,
                    checked = settings.enableBluesky,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableBluesky = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = SocialPlatform.ZHIHU.localizedName(strings.isZh),
                    subtitle = strings.platformZhihuDesc,
                    checked = settings.enableZhihu,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableZhihu = checked) } }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = strings.browserVisionTitle,
                    subtitle = strings.browserVisionDesc,
                    checked = settings.enableBrowserVision,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(enableBrowserVision = checked) }
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                PlatformToggleRow(
                    title = strings.platformVisionTitle,
                    subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        strings.platformVisionDescSupported
                    } else {
                        strings.platformVisionDescUnsupported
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
private fun MiniMetric(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = valueColor
        )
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

private fun formatTokenCount(tokens: Long): String {
    return when {
        tokens >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
        tokens >= 1_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
        else -> tokens.toString()
    }
}
