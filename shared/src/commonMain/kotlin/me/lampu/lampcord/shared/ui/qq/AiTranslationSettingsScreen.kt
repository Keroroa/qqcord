package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.lampu.lampcord.shared.state.AI_GLOSSARY_PRESETS
import me.lampu.lampcord.shared.state.AI_TRANSLATE_PRESETS
import me.lampu.lampcord.shared.state.AiProviderImport
import me.lampu.lampcord.shared.state.AiTranslationService
import me.lampu.lampcord.shared.state.AiTranslationStore
import me.lampu.lampcord.shared.state.ChannelTranslationContext
import me.lampu.lampcord.shared.state.ExtractedGlossaryEntry
import me.lampu.lampcord.shared.state.MessageStore
import me.lampu.lampcord.shared.state.NavigationStore
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.state.TranslationStyle
import me.lampu.lampcord.shared.ui.components.PlatformBackHandler
import me.lampu.lampcord.shared.ui.components.settings.Material3SettingsGroup
import me.lampu.lampcord.shared.ui.components.settings.SettingsSubScreen
import me.lampu.lampcord.shared.ui.components.settings.switchSettingsItem
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.utils.showToast
import org.koin.compose.koinInject

/**
 * Settings screen for configuring OpenAI-compatible AI API automatic message translation to Chinese.
 */
@Composable
fun AiTranslationSettingsScreen(
    onBack: () -> Unit,
    settingsStore: SettingsStore = koinInject(),
    aiTranslationStore: AiTranslationStore = koinInject(),
) {
    PlatformBackHandler(onBack = onBack)

    SettingsSubScreen(
        title = "AI 自动翻译",
        onNavigateBack = onBack
    ) {
        AiTranslationSettingsContent(
            settingsStore = settingsStore,
            aiTranslationStore = aiTranslationStore
        )
    }
}

@Composable
fun AiTranslationSettingsContent(
    settingsStore: SettingsStore = koinInject(),
    aiTranslationStore: AiTranslationStore = koinInject(),
    messageStore: MessageStore = koinInject(),
    navigationStore: NavigationStore = koinInject(),
) {
    val scope = rememberCoroutineScope()
    var importDraft by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<AiProviderImport?>(null) }
    var showApiKey by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var testResultSuccess by remember { mutableStateOf(false) }
    var showGlossaryExtractSheet by remember { mutableStateOf(false) }
    var showModelPickerSheet by remember { mutableStateOf(false) }
    var isFetchingModels by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelFetchError by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Material3SettingsGroup(
            title = "翻译开关",
            items = listOf(
                switchSettingsItem(
                    title = "开启 AI 消息翻译",
                    description = "支持接收外语消息自动翻译为中文，以及在聊天输入框点击「译EN」一键将发送内容翻译为自然英文（优先使用已配置的 API Key）。",
                    checked = settingsStore.aiTranslateEnabled,
                    onCheckedChange = { settingsStore.aiTranslateEnabled = it }
                ),
                switchSettingsItem(
                    title = "自动翻译外语消息",
                    description = "打开聊天时自动识别并翻译屏幕内的非中文消息；关闭时仍可长按单条消息手动翻译。",
                    checked = settingsStore.aiTranslateAuto,
                    onCheckedChange = { settingsStore.aiTranslateAuto = it }
                ),
                switchSettingsItem(
                    title = "双语对照（同时显示原文与译文）",
                    description = "默认直接显示中文并在底部提供「显示原文」点击切换；开启后改为上下同时展示原文和中文译文。",
                    checked = settingsStore.aiTranslateShowOriginal,
                    onCheckedChange = { settingsStore.aiTranslateShowOriginal = it }
                ),
                switchSettingsItem(
                    title = "也自动翻译自己发的消息",
                    description = "默认仅自动翻译他人发送的外语消息，避免浪费额度。",
                    checked = settingsStore.aiTranslateIncludeSelf,
                    onCheckedChange = { settingsStore.aiTranslateIncludeSelf = it }
                )
            )
        )

        // Engine Selector: Zero-key Free Google Translate vs AI LLM API
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "翻译引擎选择",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val isFree = settingsStore.aiTranslateEngine == "FREE_GOOGLE"
                    FilterChip(
                        selected = isFree,
                        onClick = {
                            settingsStore.aiTranslateEngine = "FREE_GOOGLE"
                            testResultText = null
                        },
                        label = { Text("免费谷歌翻译（免 Key）", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = !isFree,
                        onClick = {
                            settingsStore.aiTranslateEngine = "AI_API"
                            testResultText = null
                        },
                        label = { Text("AI 大模型 API", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = if (settingsStore.aiTranslateEngine == "FREE_GOOGLE") {
                        "无需密钥。Google 限流期间会暂停请求，可选择 AI 大模型 API 使用其他服务。"
                    } else {
                        "接入 DeepSeek / OpenAI / Gemini 等大模型，对游戏黑话、长句和上下文理解更自然。"
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Provider quick presets & API fields (shown when AI API mode selected, or test/cache actions always shown)
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (settingsStore.aiTranslateEngine == "AI_API") {
                Text(
                    text = "AI API 接口配置（OpenAI 兼容格式）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                OutlinedButton(
                    onClick = { importDraft = "" },
                    enabled = !isFetchingModels && !isTesting,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("粘贴导入提供商配置") }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AI_TRANSLATE_PRESETS.forEach { preset ->
                        val isSelected = settingsStore.aiTranslateApiBaseUrl.trim().trimEnd('/') ==
                            preset.baseUrl.trimEnd('/')
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (!isSelected) settingsStore.aiTranslateApiKey = ""
                                showApiKey = false
                                modelFetchError = null
                                settingsStore.aiTranslateApiBaseUrl = preset.baseUrl
                                settingsStore.aiTranslateModel = preset.defaultModel
                                testResultText = null
                            },
                            label = { Text(preset.name, fontSize = 12.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = settingsStore.aiTranslateApiBaseUrl,
                    onValueChange = {
                        if ('\n' in it || '\r' in it || it.trim().any { ch -> ch.isWhitespace() }) {
                            importDraft = it.take(4096)
                        } else {
                            settingsStore.aiTranslateApiBaseUrl = it.trim()
                        }
                        modelFetchError = null
                        testResultText = null
                    },
                    label = { Text("API Base URL") },
                    placeholder = { Text("https://api.deepseek.com/v1") },
                    supportingText = {
                        Text(
                            text = "实际请求地址：${AiTranslationService.resolveChatCompletionsUrl(settingsStore.aiTranslateApiBaseUrl)}",
                            fontSize = 11.sp
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = settingsStore.aiTranslateApiKey,
                    onValueChange = {
                        settingsStore.aiTranslateApiKey = it.trim()
                        modelFetchError = null
                        testResultText = null
                    },
                    label = { Text("API Key") },
                    placeholder = { Text("sk-...") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Rounded.VisibilityOff() else Icons.Rounded.Visibility(),
                                contentDescription = if (showApiKey) "隐藏 Key" else "显示 Key"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = settingsStore.aiTranslateModel,
                    onValueChange = {
                        settingsStore.aiTranslateModel = it
                        testResultText = null
                    },
                    label = { Text("模型名称 (Model)") },
                    placeholder = { Text("deepseek-chat / gpt-4o-mini / gemini-2.5-flash") },
                    singleLine = true,
                    trailingIcon = {
                        TextButton(
                            onClick = {
                                if (isFetchingModels) return@TextButton
                                isFetchingModels = true
                                modelFetchError = null
                                scope.launch {
                                    val res = aiTranslationStore.fetchModels(
                                        baseUrl = settingsStore.aiTranslateApiBaseUrl,
                                        apiKey = settingsStore.aiTranslateApiKey,
                                        forceRefresh = false
                                    )
                                    res.fold(
                                        onSuccess = { list ->
                                            fetchedModels = list
                                            showModelPickerSheet = true
                                        },
                                        onFailure = { err ->
                                            modelFetchError = err.message ?: "获取模型列表失败"
                                        }
                                    )
                                    isFetchingModels = false
                                }
                            },
                            enabled = !isFetchingModels && settingsStore.aiTranslateApiKey.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            if (isFetchingModels) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Text("获取列表", fontSize = 12.sp)
                            }
                        }
                    },
                    supportingText = {
                        Text(
                            text = modelFetchError ?: "模型列表地址：${AiTranslationService.resolveModelsUrl(settingsStore.aiTranslateApiBaseUrl)}",
                            fontSize = 11.sp,
                            color = if (modelFetchError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                }

                OutlinedTextField(
                    value = settingsStore.aiTranslateTargetLang,
                    onValueChange = { settingsStore.aiTranslateTargetLang = it },
                    label = { Text("目标语言") },
                    placeholder = { Text("简体中文") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            if (isTesting) return@Button
                            isTesting = true
                            testResultText = null
                            scope.launch {
                                val res = aiTranslationStore.testConnection()
                                res.fold(
                                    onSuccess = { translated ->
                                        testResultSuccess = true
                                        testResultText = "连接成功！示例译文：$translated"
                                    },
                                    onFailure = { err ->
                                        testResultSuccess = false
                                        testResultText = err.message ?: "连接失败"
                                    }
                                )
                                isTesting = false
                            }
                        },
                        enabled = !isTesting,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("测试中...")
                        } else {
                            Icon(Icons.Rounded.Language(), null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("测试 API 连接")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            aiTranslationStore.clearCache()
                            testResultSuccess = true
                            testResultText = "已清空本地译文缓存"
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("清缓存 (${aiTranslationStore.cachedCount})")
                    }
                }

                testResultText?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (testResultSuccess) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                        } else {
                            MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            fontSize = 13.sp,
                            color = if (testResultSuccess) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }

        // Translation Quality Enhancement Card (Auto Channel Style + Context + On-Demand Glossary)
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "翻译质量增强（AI 大模型生效）",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "上下文感知翻译",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "附带社区/频道主题及前 2~3 条对话作为只读参考，消除指代不明与断章取义（微批共享语境，几乎不涨 Token）",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settingsStore.aiTranslateContextEnabled,
                        onCheckedChange = { settingsStore.aiTranslateContextEnabled = it }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "关闭模型思考（省 Token & 提速）",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "推荐开启：自动向 Gemini / OpenRouter / 硅基流动 / Qwen3 等关闭推理思考链（不支持时自动回退），显著省 Token 提速且几乎不影响聊天翻译质量",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settingsStore.aiTranslateDisableThinking,
                        onCheckedChange = { settingsStore.aiTranslateDisableThinking = it }
                    )
                }

                HorizontalDivider()

                Text(
                    text = "翻译风格策略（在聊天页点「⋯」→「翻译风格」可单独设置当前频道）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val styleOptions = listOf(
                    "AUTO" to "智能自动匹配",
                    TranslationStyle.CASUAL.code to "自然口语",
                    TranslationStyle.TECH.code to "技术开发",
                    TranslationStyle.GAMING.code to "游戏开黑",
                    TranslationStyle.FORMAL.code to "公告严谨",
                    TranslationStyle.CUSTOM.code to "自定义"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    styleOptions.forEach { (code, label) ->
                        val selected = settingsStore.aiTranslateStyleMode.equals(code, ignoreCase = true)
                        FilterChip(
                            selected = selected,
                            onClick = { settingsStore.aiTranslateStyleMode = code },
                            label = { Text(label, fontSize = 12.sp) }
                        )
                    }
                }

                Text(
                    text = when (settingsStore.aiTranslateStyleMode.uppercase()) {
                        "AUTO" -> "默认零消耗本地识别社区名、频道名与主题：技术群自动切严谨开发风、游戏群自动切黑话风、公告自动切条理风、闲聊自动切网感口语。"
                        TranslationStyle.CASUAL.code -> "全局使用网感口语意译，自然转化 fr / ngl / no cap / cooked 等欧美俚语。"
                        TranslationStyle.TECH.code -> "全局偏向技术开发语境，保留 API / PR / SDK / 代码参数名。"
                        TranslationStyle.GAMING.code -> "全局偏向游戏社区语境，地道转换 buff / nerf / meta / clutch 等玩家术语。"
                        TranslationStyle.FORMAL.code -> "全局偏向准确克制的公告/资讯翻译风格。"
                        else -> "使用下方自定义提示词控制翻译语气与规则。"
                    },
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (settingsStore.aiTranslateStyleMode.equals(TranslationStyle.CUSTOM.code, ignoreCase = true)) {
                    OutlinedTextField(
                        value = settingsStore.aiTranslateCustomPrompt,
                        onValueChange = { settingsStore.aiTranslateCustomPrompt = it },
                        label = { Text("自定义翻译风格提示词") },
                        placeholder = { Text("例如：请用轻松幽默的中文社区口吻翻译，保留所有英文产品名...") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                HorizontalDivider()

                Text(
                    text = "个人术语词库（按需匹配，仅当消息出现词条时注入，零额外 Token）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AI_GLOSSARY_PRESETS.forEach { (presetName, presetLines) ->
                        AssistChip(
                            onClick = {
                                val parsed = AiTranslationService.parseGlossary(presetLines).map { (k, v) ->
                                    ExtractedGlossaryEntry(term = k, translation = v)
                                }
                                val (merged, added) = AiTranslationService.mergeGlossaryEntries(
                                    settingsStore.aiTranslateGlossary,
                                    parsed
                                )
                                settingsStore.aiTranslateGlossary = merged
                                showToast(if (added > 0) "已添加 $added 条「$presetName」词条" else "「$presetName」词条均已存在")
                            },
                            label = { Text("+ $presetName", fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = settingsStore.aiTranslateGlossary,
                    onValueChange = { settingsStore.aiTranslateGlossary = it },
                    label = { Text("术语表（每行一条：原文=译文）") },
                    placeholder = { Text("cooked=寄了\nno cap=说真的\nLoRA=LoRA") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                FilledTonalButton(
                    onClick = { showGlossaryExtractSheet = true },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.AutoAwesome(), null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("从聊天记录归纳总结术语 / 黑话入库", fontSize = 13.sp)
                }
            }
        }
    }

    importDraft?.let { initialText ->
        ProviderImportDialog(
            initialText = initialText,
            onDismiss = { importDraft = null },
            onVerified = { candidate, models ->
                pendingImport = candidate
                fetchedModels = models
                importDraft = null
                showModelPickerSheet = true
            }
        )
    }
    if (showModelPickerSheet) {
        val candidate = pendingImport
        QQModelPickerSheet(
            models = fetchedModels,
            currentModel = if (candidate == null) settingsStore.aiTranslateModel else "",
            onRefresh = {
                scope.launch {
                    isFetchingModels = true
                    aiTranslationStore.fetchModels(
                        baseUrl = candidate?.baseUrl ?: settingsStore.aiTranslateApiBaseUrl,
                        apiKey = candidate?.apiKey ?: settingsStore.aiTranslateApiKey,
                        forceRefresh = true
                    ).onSuccess { fetchedModels = it }
                        .onFailure { showToast(it.message ?: "刷新失败") }
                    isFetchingModels = false
                }
            },
            isRefreshing = isFetchingModels,
            onSelect = { modelId ->
                if (candidate != null) {
                    showApiKey = false
                    settingsStore.aiTranslateApiKey = ""
                    settingsStore.aiTranslateApiBaseUrl = candidate.baseUrl
                    settingsStore.aiTranslateApiKey = candidate.apiKey
                    pendingImport = null
                }
                settingsStore.aiTranslateModel = modelId
                testResultText = null
                modelFetchError = null
                showModelPickerSheet = false
            },
            onDismiss = { pendingImport = null; showModelPickerSheet = false }
        )
    }

    if (showGlossaryExtractSheet) {
        val activeChannel = navigationStore.selectedChannel
        val activeGuild = navigationStore.selectedGuild
        val recentMsgs = remember(showGlossaryExtractSheet, activeChannel?.id) {
            val fromActive = activeChannel?.id?.let { cid ->
                messageStore.cachedMessages(cid).mapNotNull { it.content.trim().takeIf { s -> s.isNotEmpty() } }
            }.orEmpty()
            if (fromActive.isNotEmpty()) fromActive
            else messageStore.messages.value.mapNotNull { it.content.trim().takeIf { s -> s.isNotEmpty() } }
        }
        val ctx = activeChannel?.let { ch ->
            ChannelTranslationContext(
                channelId = ch.id,
                guildName = activeGuild?.name,
                channelName = ch.name,
                channelTopic = ch.topic,
                channelType = ch.type
            )
        }
        QQGlossaryExtractSheet(
            chatLines = recentMsgs.take(60),
            channelContext = ctx,
            sourceLabel = activeChannel?.name?.let { "#$it 近期记录" } ?: "近期聊天记录",
            onDismiss = { showGlossaryExtractSheet = false }
        )
    }
}

/**
 * Manual AI Glossary & Slang Extraction BottomSheet:
 * Analyzes recent channel chat history (or pasted text) ONLY when the user explicitly taps "开始总结",
 * lets the user review & select extracted terms, and merges them cleanly into the persistent glossary.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQGlossaryExtractSheet(
    chatLines: List<String>,
    channelContext: ChannelTranslationContext?,
    sourceLabel: String,
    onDismiss: () -> Unit,
    aiTranslationStore: AiTranslationStore = koinInject(),
) {
    val scope = rememberCoroutineScope()
    var customPasteInput by remember { mutableStateOf("") }
    var isExtracting by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var extractedList by remember { mutableStateOf<List<ExtractedGlossaryEntry>>(emptyList()) }
    var selectedTerms by remember { mutableStateOf<Set<String>>(emptySet()) }
    var hasRunOnce by remember { mutableStateOf(false) }

    val effectiveLines = remember(chatLines, customPasteInput) {
        if (customPasteInput.isNotBlank()) {
            customPasteInput.lines().map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            chatLines
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome(),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI 归纳专业术语与黑话",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "来源：$sourceLabel（已准备 ${effectiveLines.size} 条，点击下方按钮手动开始）",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (chatLines.size < 3) {
                OutlinedTextField(
                    value = customPasteInput,
                    onValueChange = { customPasteInput = it },
                    label = { Text("粘贴需要总结术语的聊天片段或资料") },
                    placeholder = { Text("当前频道消息较少，可直接粘贴一段外语聊天记录后点击开始总结...") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Button(
                onClick = {
                    if (isExtracting) return@Button
                    isExtracting = true
                    errorMsg = null
                    scope.launch {
                        val res = aiTranslationStore.extractGlossaryFromMessages(
                            chatLines = effectiveLines,
                            channelContext = channelContext
                        )
                        res.fold(
                            onSuccess = { list ->
                                extractedList = list
                                selectedTerms = list.map { it.term }.toSet()
                                hasRunOnce = true
                                if (list.isEmpty()) {
                                    errorMsg = "未发现新的专业术语或黑话（可能已在词库中或内容偏日常基础词）"
                                }
                            },
                            onFailure = { err ->
                                errorMsg = err.message ?: "总结失败，请检查 AI API Key 与网络"
                            }
                        )
                        isExtracting = false
                    }
                },
                enabled = !isExtracting && effectiveLines.isNotEmpty(),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isExtracting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("AI 正在分析提取术语与黑话...")
                } else {
                    Text(if (hasRunOnce) "重新总结" else "开始总结 (${effectiveLines.size} 条记录)")
                }
            }

            errorMsg?.let { err ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (extractedList.isNotEmpty()) {
                Text(
                    text = "勾选需要加入术语库的词条（后续翻译命中时自动生效）：",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(extractedList, key = { it.term }) { entry ->
                        val checked = entry.term in selectedTerms
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedTerms = if (checked) selectedTerms - entry.term else selectedTerms + entry.term
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedTerms = if (isChecked) selectedTerms + entry.term else selectedTerms - entry.term
                                    }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${entry.term}  →  ${entry.translation}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (entry.reason.isNotBlank()) {
                                        Text(
                                            text = entry.reason,
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val selectedList = extractedList.filter { it.term in selectedTerms }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("取消")
                    }
                    Button(
                        onClick = {
                            val added = aiTranslationStore.mergeIntoGlossary(selectedList)
                            showToast(if (added > 0) "已写入 $added 条术语/黑话到词库" else "选中词条已存在词库中")
                            onDismiss()
                        },
                        enabled = selectedList.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        Text("写入术语库 (${selectedList.size} 条)")
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderImportDialog(
    initialText: String,
    onDismiss: () -> Unit,
    onVerified: (AiProviderImport, List<String>) -> Unit
) {
    val scope = rememberCoroutineScope()
    var raw by remember { mutableStateOf(initialText) }
    var fetching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val config = remember(raw) { AiProviderImport.parse(raw) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入模型提供商") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("粘贴 Workbuddy2API 等兼容服务的配置。请确认下方地址可信，再发送密钥获取模型。选中模型后才会保存。")
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it.take(4096); error = null },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !fetching,
                    minLines = 3,
                    maxLines = 5,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("服务名称（选填）\nhttps://example.com/v1\nKey：你的密钥") }
                )
                if (config != null) {
                    Text("将连接 ${AiTranslationService.resolveModelsUrl(config.baseUrl)}", style = MaterialTheme.typography.bodySmall)
                } else if (raw.isNotBlank()) {
                    Text("请粘贴一个服务地址和一行 Key，公网地址会使用 HTTPS。", color = MaterialTheme.colorScheme.error)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = config != null && !fetching,
                onClick = {
                    val candidate = config ?: return@TextButton
                    fetching = true
                    error = null
                    scope.launch {
                        val result = AiTranslationService.fetchAvailableModels(candidate.baseUrl, candidate.apiKey)
                        fetching = false
                        result.fold(
                            onSuccess = { onVerified(candidate, it) },
                            onFailure = { error = it.message ?: "无法获取模型，请检查服务地址和密钥。" }
                        )
                    }
                }
            ) { Text(if (fetching) "正在验证…" else "验证并选择模型") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

/**
 * Searchable BottomSheet listing models fetched from `<baseUrl>/models`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QQModelPickerSheet(
    models: List<String>,
    currentModel: String,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(models, query) {
        if (query.isBlank()) models
        else models.filter { it.contains(query.trim(), ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "选择翻译模型 (${filtered.size}/${models.size})",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onRefresh, enabled = !isRefreshing) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh(), contentDescription = "刷新模型列表")
                    }
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索模型名（如 flash / deepseek / qwen / mini）", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search(), null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filtered, key = { it }) { modelId ->
                    val isSelected = modelId.equals(currentModel.trim(), ignoreCase = true)
                    Surface(
                        onClick = { onSelect(modelId) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = modelId,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check(),
                                    contentDescription = "已选中",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
