package io.github.clearfeed.ui.screens

import android.content.Intent
import android.net.Uri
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.github.clearfeed.BuildConfig
import io.github.clearfeed.filter.GeminiInteractionsClient
import io.github.clearfeed.filter.OpenAiCompatibleClient
import io.github.clearfeed.model.AnchoredOverlayMode
import io.github.clearfeed.model.AppLanguage
import io.github.clearfeed.model.AppSettings
import io.github.clearfeed.model.BlockedAuthor
import io.github.clearfeed.model.ExtractedPost
import io.github.clearfeed.model.LlmProvider
import io.github.clearfeed.model.NodeBounds
import io.github.clearfeed.model.RulePackCodec
import io.github.clearfeed.model.ScreenContext
import io.github.clearfeed.model.SocialPlatform
import io.github.clearfeed.ui.i18n.ClearFeedStrings
import io.github.clearfeed.update.GitHubUpdateChecker
import io.github.clearfeed.update.ReleaseInfo
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    strings: ClearFeedStrings,
    settings: AppSettings,
    blockedAuthors: List<BlockedAuthor> = emptyList(),
    onUpdateSettings: ((AppSettings) -> AppSettings) -> Unit,
    onImportBlockedAuthors: (List<Pair<SocialPlatform, String>>) -> Int = { 0 }
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var showApiKey by remember { mutableStateOf(false) }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testSucceeded by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }

    var rulePackStatus by remember { mutableStateOf<String?>(null) }
    var rulePackError by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importJsonInput by remember { mutableStateOf("") }
    var importReplaceMode by remember { mutableStateOf(false) }

    var checkingUpdate by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateFailed by remember { mutableStateOf(false) }
    var latestRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
    val updateChecker = remember { GitHubUpdateChecker() }
    val presets = remember(strings.isZh) { RulePackCodec.builtInPresets(strings.isZh) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = strings.settingsTitle,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        // Language Switcher Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = strings.languageTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.appLanguage == AppLanguage.SYSTEM,
                        onClick = { onUpdateSettings { it.copy(appLanguage = AppLanguage.SYSTEM) } },
                        label = { Text(strings.langSystem) }
                    )
                    FilterChip(
                        selected = settings.appLanguage == AppLanguage.EN,
                        onClick = { onUpdateSettings { it.copy(appLanguage = AppLanguage.EN) } },
                        label = { Text(strings.langEn) }
                    )
                    FilterChip(
                        selected = settings.appLanguage == AppLanguage.ZH,
                        onClick = { onUpdateSettings { it.copy(appLanguage = AppLanguage.ZH) } },
                        label = { Text(strings.langZh) }
                    )
                }
            }
        }

        // Overlay Interaction & Auto-Block Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = strings.overlayCardTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                SwitchRow(
                    title = strings.topCapsuleTitle,
                    subtitle = strings.topCapsuleDesc,
                    checked = settings.enableTopCapsule,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableTopCapsule = checked) } }
                )

                if (settings.enableTopCapsule) {
                    val sec = settings.topCapsuleDurationMs / 1000f
                    Text(
                        text = strings.capsuleDurationLabel("%.1f".format(sec)),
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
                    text = strings.anchoredModeTitle,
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
                            label = { Text(mode.localizedName(strings.isZh)) }
                        )
                    }
                }
                Text(
                    text = settings.anchoredOverlayMode.localizedDescription(strings.isZh),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                SwitchRow(
                    title = strings.authorBlockTitle,
                    subtitle = strings.authorBlockDesc,
                    checked = settings.enableAuthorAutoBlock,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableAuthorAutoBlock = checked) } }
                )

                if (settings.enableAuthorAutoBlock) {
                    Text(
                        text = strings.authorBlockThresholdLabel(settings.authorAutoBlockThreshold),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = settings.authorAutoBlockThreshold.toFloat(),
                        onValueChange = { v ->
                            onUpdateSettings { it.copy(authorAutoBlockThreshold = v.roundToInt().coerceIn(2, 10)) }
                        },
                        valueRange = 2f..10f,
                        steps = 7
                    )
                }

                HorizontalDivider()

                SwitchRow(
                    title = strings.factCheckBtnTitle,
                    subtitle = strings.factCheckBtnDesc,
                    checked = settings.enableFactCheckButton,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableFactCheckButton = checked) } }
                )
                SwitchRow(
                    title = strings.autoSwipeTitle,
                    subtitle = strings.autoSwipeDesc,
                    checked = settings.enableAutoSwipeAds,
                    onCheckedChange = { checked -> onUpdateSettings { it.copy(enableAutoSwipeAds = checked) } }
                )

                val pct = (settings.confidenceThreshold * 100).roundToInt()
                Text(
                    text = strings.confidenceLabel(pct),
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
                    text = strings.llmCardTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.llmCardDesc,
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
                                Text(
                                    if (provider == LlmProvider.GEMINI) strings.providerGeminiShort
                                    else strings.providerOpenAiShort
                                )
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
                                Text(if (showApiKey) strings.hideKey else strings.showKey)
                            }
                        }
                    )

                    Text(strings.fastModelTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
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
                        label = { Text(strings.customFastModelLabel) },
                        singleLine = true
                    )

                    Text(strings.factCheckModelTitle, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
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
                        label = { Text(strings.baseUrlLabel) },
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
                                Text(if (showApiKey) strings.hideKey else strings.showKey)
                            }
                        }
                    )
                    OutlinedTextField(
                        value = settings.openAiModel,
                        onValueChange = { v -> onUpdateSettings { it.copy(openAiModel = v) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(strings.modelNameLabel) },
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
                            testStatus = strings.testingStatus
                            scope.launch {
                                val start = System.currentTimeMillis()
                                val sample = ExtractedPost(
                                    postIdHash = "conn_test_01",
                                    platform = SocialPlatform.X,
                                    screenContext = ScreenContext.SINGLE_COLUMN_FEED,
                                    author = "@test",
                                    content = if (strings.isZh) {
                                        "姐妹们听劝！别再用某大牌精华了，我刚换了XX小众瓶直接嫩回18岁，链接放主页了"
                                    } else {
                                        "Stop wasting money on luxury serums! This hidden dupe completely changed my skin—link in bio!"
                                    },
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
                                        strings.testOkResult(
                                            elapsed,
                                            first.category.localizedLabel(strings.isZh),
                                            first.reason
                                        )
                                    } else {
                                        strings.testOkEmpty(elapsed)
                                    }
                                }.onFailure { err ->
                                    testSucceeded = false
                                    testStatus = strings.testFailed(elapsed, err.message ?: "Unknown")
                                }
                            }
                        }
                    ) {
                        Text(if (testing) strings.testingApiBtn else strings.testApiBtn)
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
                    text = strings.customRulesTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedTextField(
                    value = settings.customBlockedKeywords,
                    onValueChange = { v -> onUpdateSettings { it.copy(customBlockedKeywords = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.keywordsLabel) },
                    minLines = 2
                )
                OutlinedTextField(
                    value = settings.customPromptInstructions,
                    onValueChange = { v -> onUpdateSettings { it.copy(customPromptInstructions = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(strings.customPromptLabel) },
                    placeholder = { Text(strings.customPromptPlaceholder) },
                    minLines = 2
                )
            }
        }

        // Shareable Rule Packs Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = strings.rulePacksTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.rulePacksDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = strings.presetsLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { preset ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                onUpdateSettings { current ->
                                    RulePackCodec.mergeIntoSettings(current, preset, replace = false)
                                }
                                rulePackError = false
                                rulePackStatus = strings.presetAppliedMsg(preset.name, preset.keywords.size)
                            },
                            label = { Text(preset.name) }
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val json = RulePackCodec.exportToJson(
                                name = "ClearFeed Rules",
                                settings = settings,
                                blockedAuthors = blockedAuthors
                            )
                            clipboard.setText(AnnotatedString(json))
                            rulePackError = false
                            rulePackStatus = strings.rulesCopiedMsg
                        }
                    ) {
                        Text(strings.copyRulesBtn)
                    }
                    OutlinedButton(
                        onClick = {
                            val json = RulePackCodec.exportToJson(
                                name = "ClearFeed Rules",
                                settings = settings,
                                blockedAuthors = blockedAuthors
                            )
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClearFeed Rule Pack")
                                putExtra(Intent.EXTRA_TEXT, json)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(sendIntent, strings.shareRulesBtn))
                            }
                        }
                    ) {
                        Text(strings.shareRulesBtn)
                    }
                    Button(
                        onClick = {
                            importReplaceMode = false
                            showImportDialog = true
                        }
                    ) {
                        Text(strings.importRulesBtn)
                    }
                }
                rulePackStatus?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (rulePackError) Color(0xFFEF4444) else Color(0xFF10B981)
                    )
                }
            }
        }

        // About & GitHub Update Checker Card
        Card(shape = RoundedCornerShape(16.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = strings.aboutUpdatesTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = strings.currentVersionLabel(BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        enabled = !checkingUpdate,
                        onClick = {
                            checkingUpdate = true
                            updateStatus = null
                            latestRelease = null
                            scope.launch {
                                val result = updateChecker.checkForUpdate(BuildConfig.VERSION_NAME)
                                checkingUpdate = false
                                result.onSuccess { info ->
                                    updateFailed = false
                                    latestRelease = info
                                    updateStatus = if (info != null) {
                                        strings.updateAvailable(info.tagName)
                                    } else {
                                        strings.updateUpToDate(BuildConfig.VERSION_NAME)
                                    }
                                }.onFailure { err ->
                                    updateFailed = true
                                    updateStatus = strings.updateCheckFailed(err.message ?: "Network error")
                                }
                            }
                        }
                    ) {
                        Text(if (checkingUpdate) strings.checkingUpdateBtn else strings.checkUpdateBtn)
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(GitHubUpdateChecker.REPO_URL))
                                )
                            }
                        }
                    ) {
                        Text(strings.openGithubBtn)
                    }
                    latestRelease?.let { info ->
                        OutlinedButton(
                            onClick = {
                                val targetUrl = info.apkDownloadUrl ?: info.releaseUrl
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                                }
                            }
                        ) {
                            Text(strings.downloadUpdateBtn)
                        }
                    }
                }
                updateStatus?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            updateFailed -> Color(0xFFEF4444)
                            latestRelease != null -> MaterialTheme.colorScheme.primary
                            else -> Color(0xFF10B981)
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text(strings.importDialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.importDialogHint,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                clipboard.getText()?.text?.let { text ->
                                    importJsonInput = text
                                }
                            }
                        ) {
                            Text(strings.pasteClipboardBtn)
                        }
                    }
                    OutlinedTextField(
                        value = importJsonInput,
                        onValueChange = { importJsonInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 5,
                        maxLines = 9
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !importReplaceMode,
                            onClick = { importReplaceMode = false },
                            label = { Text(strings.importModeMerge) }
                        )
                        FilterChip(
                            selected = importReplaceMode,
                            onClick = { importReplaceMode = true },
                            label = { Text(strings.importModeReplace) }
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        RulePackCodec.parseFromJson(importJsonInput)
                            .onSuccess { pack ->
                                onUpdateSettings { current ->
                                    RulePackCodec.mergeIntoSettings(current, pack, replace = importReplaceMode)
                                }
                                val authorCount = onImportBlockedAuthors(RulePackCodec.extractValidAuthors(pack))
                                rulePackError = false
                                rulePackStatus = strings.importSuccessMsg(
                                    pack.name,
                                    pack.keywords.size,
                                    authorCount
                                )
                                importJsonInput = ""
                                showImportDialog = false
                            }
                            .onFailure { err ->
                                rulePackError = true
                                rulePackStatus = strings.importFailedMsg(err.message ?: "Invalid JSON")
                                showImportDialog = false
                            }
                    }
                ) {
                    Text(strings.importConfirmBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text(strings.cancelBtn)
                }
            }
        )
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
