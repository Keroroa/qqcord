package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.state.AiTranslationStore
import me.lampu.lampcord.shared.state.ChannelTranslationContext
import me.lampu.lampcord.shared.state.ChatSummaryBullet
import me.lampu.lampcord.shared.state.SmartReplyCandidate
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import org.koin.compose.koinInject

/**
 * One-tap "AI 爬楼 / 未读速览" ModalBottomSheet:
 * Summarizes recent/unread channel messages into clickable Chinese bullets that jump straight to original messages.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQChatSummarySheet(
    messages: List<Triple<String, String, String>>,
    currentUserName: String?,
    channelContext: ChannelTranslationContext?,
    sourceLabel: String,
    onJumpToMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    aiTranslationStore: AiTranslationStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(messages.isNotEmpty()) }
    var bullets by remember { mutableStateOf<List<ChatSummaryBullet>>(emptyList()) }
    var errorMsg by remember { mutableStateOf<String?>(if (messages.isEmpty()) "当前频道没有可供总结的文字消息" else null) }

    fun runSummary() {
        if (messages.isEmpty()) {
            isLoading = false
            errorMsg = "当前频道没有可供总结的文字消息"
            return
        }
        isLoading = true
        errorMsg = null
        scope.launch {
            val res = aiTranslationStore.summarizeChannelMessages(
                messages = messages,
                currentUserName = currentUserName,
                channelContext = channelContext
            )
            res.fold(
                onSuccess = { list ->
                    bullets = list
                    errorMsg = null
                },
                onFailure = { err ->
                    errorMsg = err.message ?: "总结失败，请检查 AI API 配置"
                }
            )
            isLoading = false
        }
    }

    LaunchedEffect(Unit) { runSummary() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.cardBackground,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome(),
                    contentDescription = null,
                    tint = palette.brandBlue,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI 爬楼速览",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "$sourceLabel · 已分析 ${messages.size} 条消息",
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TextButton(onClick = { if (!isLoading) runSummary() }, enabled = !isLoading) {
                    Text("重新总结", fontSize = 12.sp, color = palette.brandBlue)
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
            Spacer(Modifier.height(12.dp))

            when {
                isLoading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.2.dp, color = palette.brandBlue)
                        Spacer(Modifier.width(10.dp))
                        Text("正在提炼关键结论与 @ 提及...", fontSize = 13.sp, color = palette.textSecondary)
                    }
                }
                errorMsg != null -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.unreadBadgeRed.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg!!,
                            fontSize = 13.sp,
                            color = palette.unreadBadgeRed,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(bullets) { bullet ->
                            val isMention = bullet.category.contains("提") || bullet.category.contains("@")
                            val pillColor = if (isMention) palette.unreadBadgeRed else palette.brandBlue
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.searchBarBackground,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (bullet.messageId != null) {
                                            Modifier.clickable {
                                                onDismiss()
                                                onJumpToMessage(bullet.messageId)
                                            }
                                        } else Modifier
                                    )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = pillColor.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = bullet.category,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = pillColor,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = bullet.summary,
                                        fontSize = 13.sp,
                                        color = palette.textPrimary,
                                        lineHeight = 19.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (bullet.messageId != null) {
                                        Spacer(Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.ChevronRight(),
                                            contentDescription = "定位原文",
                                            tint = palette.textTertiary,
                                            modifier = Modifier.size(16.dp).padding(top = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Long-press "AI 快捷回复（3条候选）" ModalBottomSheet:
 * Generates 3 natural bilingual reply options; tapping one inserts it into ChatInputBar and sets replyingTo.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQSmartReplySheet(
    targetMessage: Message,
    recentContextLines: List<String>,
    channelContext: ChannelTranslationContext?,
    onSelectReply: (String) -> Unit,
    onDismiss: () -> Unit,
    aiTranslationStore: AiTranslationStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val scope = rememberCoroutineScope()
    val authorName = targetMessage.author?.global_name ?: targetMessage.author?.username ?: "对方"
    var isLoading by remember { mutableStateOf(true) }
    var candidates by remember { mutableStateOf<List<SmartReplyCandidate>>(emptyList()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun loadCandidates() {
        isLoading = true
        errorMsg = null
        scope.launch {
            val res = aiTranslationStore.generateSmartRepliesForMessage(
                targetMessage = targetMessage.content,
                targetAuthor = authorName,
                recentContextLines = recentContextLines,
                channelContext = channelContext
            )
            res.fold(
                onSuccess = { list ->
                    candidates = list
                    errorMsg = null
                },
                onFailure = { err ->
                    errorMsg = err.message ?: "生成候选回复失败，请检查 AI API 配置"
                }
            )
            isLoading = false
        }
    }

    LaunchedEffect(targetMessage.id) { loadCandidates() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = palette.cardBackground,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome(),
                    contentDescription = null,
                    tint = palette.brandBlue,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "AI 快捷回复（点击填入输入框）",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { if (!isLoading) loadCandidates() }, enabled = !isLoading) {
                    Text("换一批", fontSize = 12.sp, color = palette.brandBlue)
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.searchBarBackground,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                Text(
                    text = "$authorName：${targetMessage.content.trim()}",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }

            when {
                isLoading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.brandBlue)
                        Spacer(Modifier.width(10.dp))
                        Text("正在生成 3 条地道双语回复...", fontSize = 13.sp, color = palette.textSecondary)
                    }
                }
                errorMsg != null -> {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = palette.unreadBadgeRed.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = errorMsg!!,
                            fontSize = 13.sp,
                            color = palette.unreadBadgeRed,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        candidates.forEach { cand ->
                            Surface(
                                onClick = {
                                    onDismiss()
                                    onSelectReply(cand.reply)
                                },
                                shape = RoundedCornerShape(13.dp),
                                color = palette.pageBackground,
                                border = BorderStroke(0.8.dp, palette.divider),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = palette.brandBlueSoft
                                    ) {
                                        Text(
                                            text = cand.tone,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.brandBlue,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = cand.reply,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                        lineHeight = 20.sp
                                    )
                                    if (cand.zhMeaning.isNotBlank()) {
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            text = "中文释义：${cand.zhMeaning}",
                                            fontSize = 12.sp,
                                            color = palette.textSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
