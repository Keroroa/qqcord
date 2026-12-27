@file:OptIn(ExperimentalFoundationApi::class)
package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.lampu.lampcord.shared.api.GuildApi
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.LocalCurrentUser
import me.lampu.lampcord.shared.ui.LocalGuilds
import me.lampu.lampcord.shared.ui.components.ContextMenu
import me.lampu.lampcord.shared.ui.components.ContextMenuItem
import me.lampu.lampcord.shared.ui.components.DiscordMarkdownText
import me.lampu.lampcord.shared.ui.components.ForwardedMessage
import me.lampu.lampcord.shared.ui.components.chat.DeleteMessageDialog
import me.lampu.lampcord.shared.ui.components.chat.ReactionPickerSheet
import me.lampu.lampcord.shared.ui.components.chat.SystemMessage
import me.lampu.lampcord.shared.ui.components.messagebody.ComponentInteractionHandler
import me.lampu.lampcord.shared.ui.components.messagebody.LocalComponentInteraction
import me.lampu.lampcord.shared.ui.components.messagebody.MessageBody
import me.lampu.lampcord.shared.ui.components.messagebody.ReactionsView
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.ui.kit.UserAvatar
import me.lampu.lampcord.shared.ui.kit.pointerClickable
import me.lampu.lampcord.shared.utils.*
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

/**
 * NTQQ 9.x Left/Right Chat Message Bubble:
 * - Own messages aligned right in QQ Blue with white text.
 * - Other messages aligned left in crisp white / dark card with avatar & QQ group role title pill.
 * - Reuses Lampcord's Markdown, Media/Attachments/Embeds/Stickers, Reactions, ContextMenu & Reply jump.
 */
@Composable
fun QQMessageBubble(
    message: Message,
    showSenderHeader: Boolean,
    messageStore: MessageStore = koinInject(),
    userStore: UserStore = koinInject(),
    navigationStore: NavigationStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
    profileStore: ProfileStore = koinInject(),
    guildApi: GuildApi = koinInject(),
    commandStore: CommandStore = koinInject(),
    aiTranslationStore: AiTranslationStore = koinInject(),
    channelContext: ChannelTranslationContext? = null,
    recentContextLines: List<String> = emptyList(),
    onQuickMention: ((userId: String, displayName: String) -> Unit)? = null,
    onRequestSmartReplies: ((Message) -> Unit)? = null,
) {
    if (message.type != null && message.type != 0 && message.type != 19 && message.type != 20) {
        SystemMessage(message)
        return
    }

    val palette = LocalQQPalette.current
    val currentUser = LocalCurrentUser.current
    val guilds = LocalGuilds.current
    val userSettings = settingsStore.userSettings
    val scope = rememberCoroutineScope()

    val guildId = remember(message, navigationStore.selectedGuild) {
        message.guild_id ?: navigationStore.selectedGuild?.id
    }
    val guild = remember(guildId, guilds, navigationStore.selectedGuild) {
        (guildId?.let { id -> guilds.firstOrNull { it.id == id } }) ?: navigationStore.selectedGuild
    }

    val authorId = message.author?.id
    val isMe = authorId != null && authorId == currentUser?.id
    val cAuthor = remember(message.author, currentUser, isMe) {
        if (isMe) currentUser ?: message.author else message.author
    }

    val memberState = remember(guildId, authorId) {
        if (guildId != null && authorId != null) userStore.memberState(guildId, authorId) else null
    }
    val cMember = message.member ?: memberState?.value

    LaunchedEffect(authorId, guildId) {
        if (!RustCoreMode.enabled && authorId != null && guildId != null && message.member == null) {
            if (userStore.getMember(guildId, authorId) == null) {
                runCatching {
                    guildApi.getGuildMember(guildId, authorId)?.let {
                        userStore.cacheMember(guildId, authorId, it)
                    }
                }
            }
        }
    }

    val currentMember = remember(guildId, currentUser?.id) {
        val gid = guildId ?: return@remember null
        val uid = currentUser?.id ?: return@remember null
        userStore.memberState(gid, uid)
    }?.value

    val channel = navigationStore.selectedThread ?: navigationStore.selectedChannel
    val canAddReaction = remember(guild, currentMember, channel, currentUser?.id) {
        if (guild == null || currentMember == null) true
        else PermissionHelper.hasPermission(currentMember, guild, channel, Permission.ADD_REACTIONS, currentUser?.id)
    }
    val canManageMessages = remember(guild, currentMember, channel, currentUser?.id) {
        if (guild == null || currentMember == null) false
        else PermissionHelper.hasPermission(currentMember, guild, channel, Permission.MANAGE_MESSAGES, currentUser?.id)
    }

    var showReactionPicker by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var longPressRequest by remember { mutableIntStateOf(0) }

    val isHighlighted = messageStore.highlightedMessageId == message.id
    LaunchedEffect(isHighlighted) {
        if (isHighlighted) {
            delay(2000.milliseconds)
            messageStore.highlightedMessageId = null
        }
    }

    // Resolve QQ-style Group Title badge from Discord guild roles / owner
    val roleTitleBadge: Pair<String, Color>? = remember(guild, cAuthor?.id, cMember?.roles) {
        if (guild == null || cAuthor == null) return@remember null
        if (guild.owner_id == cAuthor.id) {
            return@remember "群主" to Color(0xFFFFA726)
        }
        val memberRoles = cMember?.roles.orEmpty()
        if (memberRoles.isEmpty()) return@remember null
        val topRole = guild.roles
            .filter { it.id in memberRoles && it.id != guild.id }
            .maxByOrNull { it.position }
            ?: return@remember null
        val roleColorInt = topRole.colors?.primary_color ?: topRole.color
        val badgeColor = if (roleColorInt != 0) {
            Color(roleColorInt or 0xFF000000.toInt())
        } else {
            Color(0xFF42A5F5)
        }
        topRole.name.take(8) to badgeColor
    }

    val displayName = remember(cMember, cAuthor) {
        cMember?.nick?.takeIf { it.isNotBlank() }
            ?: cAuthor?.global_name?.takeIf { it.isNotBlank() }
            ?: cAuthor?.username
            ?: "用户"
    }

    val translationState by remember(message.id, message.content, channelContext?.channelId) {
        aiTranslationStore.stateFor(message.id, message.content, channelContext)
    }
    LaunchedEffect(
        message.id,
        message.content,
        settingsStore.aiTranslateEnabled,
        settingsStore.aiTranslateEngine,
        settingsStore.aiTranslateAuto,
        settingsStore.aiTranslateApiKey,
        settingsStore.aiTranslateIncludeSelf,
        settingsStore.aiTranslateModel,
        settingsStore.aiTranslateTargetLang,
        settingsStore.aiTranslateChannelOverridesJson,
        settingsStore.aiTranslateStyleMode,
        settingsStore.aiTranslateChannelStylesJson
    ) {
        // Skip messages that leave the visible list during a quick scroll.
        if (settingsStore.aiTranslateEngine == "FREE_GOOGLE") kotlinx.coroutines.delay(350)
        aiTranslationStore.requestAutoTranslation(
            message = message,
            isMe = isMe,
            channelContext = channelContext,
            recentContextLines = recentContextLines
        )
    }

    val errorColor = MaterialTheme.colorScheme.error
    val isReplyLaterQueued = QQReplyLaterStore.isQueued(message.id)
    val contextMenuItems = remember(message, isMe, canAddReaction, canManageMessages, cAuthor, errorColor, translationState, isReplyLaterQueued, onRequestSmartReplies) {
        if (message.isPending) {
            return@remember listOf(
                ContextMenuItem("取消发送", { Icons.Rounded.Delete() }, onClick = { messageStore.deletePendingMessage(message) }, color = errorColor, group = "Destructive")
            )
        }
        buildList {
            add(ContextMenuItem("回复", { Icons.Rounded.Reply() }, onClick = { messageStore.replyingTo = message }, group = "Primary"))
            if (message.content.isNotBlank() && !message.isDeleted && !message.isPending && message.sendError == null && onRequestSmartReplies != null) {
                add(ContextMenuItem("AI 快捷回复（3条候选）", { Icons.Rounded.AutoAwesome() }, onClick = {
                    onRequestSmartReplies(message)
                }, group = "Primary"))
            }
            add(ContextMenuItem(if (isReplyLaterQueued) "移出稍后回复" else "稍后回复", { Icons.Rounded.PushPin() }, onClick = {
                val authorLabel = cAuthor?.global_name ?: cAuthor?.username ?: "用户"
                val chLabel = channelContext?.let { ctx ->
                    val chName = ctx.channelName?.let { "#${CleanUtils.cleanChannelName(it)}" } ?: "私聊"
                    if (!ctx.guildName.isNullOrBlank()) "${ctx.guildName} · $chName" else chName
                } ?: "聊天"
                val added = QQReplyLaterStore.toggle(
                    item = ReplyLaterItem(
                        messageId = message.id,
                        channelId = message.channel_id,
                        guildId = guildId,
                        authorName = authorLabel,
                        authorAvatarUrl = cAuthor?.let { me.lampu.lampcord.shared.api.CdnUrls.getUserAvatarUrl(it.id, it.avatar, 64) },
                        channelLabel = chLabel,
                        preview = formatMessagePreview(message, showSenderName = false) ?: "[消息]"
                    ),
                    accountId = currentUser?.id
                )
                showToast(if (added) "已加入「动态 → 稍后回复」待办" else "已移出稍后回复")
            }, group = "Primary"))
            if (message.content.isNotBlank()) {
                add(ContextMenuItem("复制文本", { Icons.Rounded.ContentCopy() }, onClick = { setClipboardText(message.content) }, group = "Primary"))
                val curTrans = translationState
                if (curTrans is AiTranslationState.Translated) {
                    if (!curTrans.hidden) {
                        add(ContextMenuItem("显示原文", { Icons.Rounded.VisibilityOff() }, onClick = { aiTranslationStore.toggleHidden(message.id) }, group = "Primary"))
                        add(ContextMenuItem("复制译文", { Icons.Rounded.ContentCopy() }, onClick = { setClipboardText(curTrans.text) }, group = "Primary"))
                    } else {
                        add(ContextMenuItem("显示译文", { Icons.Rounded.Language() }, onClick = { aiTranslationStore.toggleHidden(message.id) }, group = "Primary"))
                    }
                    add(ContextMenuItem("AI 精翻并解释黑话", { Icons.Rounded.AutoAwesome() }, onClick = {
                        aiTranslationStore.deepTranslateManually(message, channelContext, recentContextLines)
                    }, group = "Primary"))
                    add(ContextMenuItem("重新翻译", { Icons.Rounded.Refresh() }, onClick = {
                        aiTranslationStore.translateManually(message, force = true, channelContext = channelContext, recentContextLines = recentContextLines)
                    }, group = "Primary"))
                } else {
                    add(ContextMenuItem("翻译为中文", { Icons.Rounded.Language() }, onClick = {
                        aiTranslationStore.translateManually(message, force = false, channelContext = channelContext, recentContextLines = recentContextLines)
                    }, group = "Primary"))
                    add(ContextMenuItem("AI 精翻并解释黑话", { Icons.Rounded.AutoAwesome() }, onClick = {
                        aiTranslationStore.deepTranslateManually(message, channelContext, recentContextLines)
                    }, group = "Primary"))
                }
            }
            if (canAddReaction) {
                add(ContextMenuItem("添加表情回应", { Icons.Rounded.AddReaction() }, onClick = { showReactionPicker = true }, group = "Primary"))
            }
            add(ContextMenuItem("转发", { Icons.Rounded.Forward() }, onClick = { navigationStore.forwardingMessage = message }, group = "Primary"))
            if (isMe) {
                add(ContextMenuItem("编辑消息", { Icons.Rounded.Edit() }, onClick = { messageStore.editingMessage = message }, group = "Primary"))
            }
            cAuthor?.let { a ->
                add(ContextMenuItem("查看资料", { Icons.Rounded.AccountCircle() }, onClick = {
                    profileStore.showProfile(a.id, guildId)
                }, group = "Primary"))
            }
            if (isMe || canManageMessages) {
                add(ContextMenuItem("撤回 / 删除", { Icons.Rounded.Delete() }, onClick = { showDeleteDialog = true }, color = errorColor, group = "Destructive"))
            }
        }
    }

    val highlightBg by animateColorAsState(
        targetValue = if (isHighlighted) palette.brandBlue.copy(alpha = 0.14f) else Color.Transparent,
        label = "qqBubbleHighlight"
    )

    val bubbleBg = when {
        message.isDeleted -> palette.unreadBadgeRed.copy(alpha = 0.14f)
        isMe -> palette.bubbleSelfBackground
        else -> palette.bubbleOtherBackground
    }
    val bubbleTextColor = when {
        message.isDeleted -> palette.unreadBadgeRed
        isMe -> palette.bubbleSelfContent
        else -> palette.bubbleOtherContent
    }
    val bubbleShape = when {
        !showSenderHeader -> RoundedCornerShape(16.dp)
        isMe -> RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
        else -> RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    }

    val hasSnapshots = !message.message_snapshots.isNullOrEmpty()
    val snapshotContent = message.message_snapshots?.firstOrNull()?.message?.content
    val isDuplicateForward = hasSnapshots && message.content.trim() == snapshotContent?.trim()
    val shouldShowContent = (!hasSnapshots || (message.content.isNotEmpty() && !isDuplicateForward)) &&
        !isOnlyEmbeddedMediaUrl(message)

    val hasRichMedia = !message.attachments.isNullOrEmpty() ||
        !message.embeds.isNullOrEmpty() ||
        !message.sticker_items.isNullOrEmpty() ||
        !message.components.isNullOrEmpty() ||
        message.poll != null

    val isPureVisualMedia = !shouldShowContent &&
        message.referenced_message == null &&
        !hasSnapshots &&
        !message.isDeleted &&
        message.embeds.isNullOrEmpty() &&
        message.components.isNullOrEmpty() &&
        message.poll == null &&
        (!message.attachments.isNullOrEmpty() || !message.sticker_items.isNullOrEmpty())

    val rowPaddingTop = if (showSenderHeader) 10.dp else 2.dp
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val maxSwipePx = with(density) { 62.dp.toPx() }
    val triggerSwipePx = with(density) { 42.dp.toPx() }
    var rawDragPx by remember(message.id) { mutableFloatStateOf(0f) }
    var hapticFired by remember(message.id) { mutableStateOf(false) }
    val animatedDragPx by animateFloatAsState(targetValue = rawDragPx, label = "qqSwipeReply")
    val replyProgress = (abs(animatedDragPx) / triggerSwipePx).coerceIn(0f, 1f)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(highlightBg)
            .alpha(if (message.isPending) 0.55f else 1f)
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .padding(top = rowPaddingTop)
    ) {
        val responsiveBubbleMaxWidth = (maxWidth * 0.72f).coerceIn(220.dp, 340.dp)

        // Subtle QQ swipe-to-reply icon indicator behind the bubble
        if (replyProgress > 0.08f && !message.isPending) {
            Box(
                modifier = Modifier
                    .align(if (isMe) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 8.dp)
                    .size(28.dp)
                    .alpha(replyProgress)
                    .clip(CircleShape)
                    .background(if (replyProgress >= 1f) palette.brandBlue else palette.searchBarBackground),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Reply(),
                    contentDescription = "引用回复",
                    tint = if (replyProgress >= 1f) Color.White else palette.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        ContextMenu(
            items = contextMenuItems,
            respectChildGestures = true,
            openRequest = longPressRequest
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(animatedDragPx.roundToInt(), 0) }
                    .pointerInput(message.id, isMe, message.isPending) {
                        if (message.isPending) return@pointerInput
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (abs(rawDragPx) >= triggerSwipePx) {
                                    messageStore.replyingTo = message
                                }
                                rawDragPx = 0f
                                hapticFired = false
                            },
                            onDragCancel = {
                                rawDragPx = 0f
                                hapticFired = false
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                val candidate = if (isMe) {
                                    (rawDragPx + dragAmount * 0.65f).coerceIn(-maxSwipePx, 0f)
                                } else {
                                    (rawDragPx + dragAmount * 0.65f).coerceIn(0f, maxSwipePx)
                                }
                                if (candidate != rawDragPx) {
                                    change.consume()
                                    rawDragPx = candidate
                                    if (!hapticFired && abs(candidate) >= triggerSwipePx) {
                                        hapticFired = true
                                        haptic.performIfEnabled(HapticFeedbackType.LongPress)
                                    }
                                }
                            }
                        )
                    }
                    .pointerInput(message.id) {
                        detectTapGestures(
                            onLongPress = {
                                haptic.performIfEnabled(HapticFeedbackType.LongPress)
                                longPressRequest++
                            }
                        )
                    },
                horizontalArrangement = if (isMe) Arrangement.End else Arrangement.Start,
                verticalAlignment = Alignment.Top
            ) {
                // Other user's avatar on left (tap = profile, long-press = @TA)
                if (!isMe) {
                    if (cAuthor != null) {
                        var avatarPos by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .onGloballyPositioned { avatarPos = it.positionInRoot() }
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = { profileStore.showProfile(cAuthor.id, guildId, avatarPos) },
                                    onLongClick = {
                                        haptic.performIfEnabled(HapticFeedbackType.LongPress)
                                        onQuickMention?.invoke(cAuthor.id, displayName)
                                    }
                                )
                        ) {
                            UserAvatar(
                                user = cAuthor,
                                size = 38.dp,
                                guildId = guildId,
                                memberAvatar = cMember?.avatar
                            )
                        }
                    } else {
                        Spacer(Modifier.width(38.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                }

                // Bubble column
                Column(
                    modifier = Modifier.widthIn(max = responsiveBubbleMaxWidth),
                    horizontalAlignment = if (isMe) Alignment.End else Alignment.Start
                ) {
                    // Sender name + QQ Group Role Badge (for guild channels / group DMs)
                    if (!isMe && showSenderHeader && guild != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp)
                        ) {
                            if (roleTitleBadge != null) {
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = roleTitleBadge.second.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = roleTitleBadge.first,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = roleTitleBadge.second,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                    )
                                }
                                Spacer(Modifier.width(5.dp))
                            }
                            Text(
                                text = displayName,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable {
                                    cAuthor?.let { profileStore.showProfile(it.id, guildId) }
                                }
                            )
                            if (cAuthor?.bot == true) {
                                Spacer(Modifier.width(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = palette.brandBlueSoft
                                ) {
                                    Text(
                                        text = "BOT",
                                        fontSize = 9.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = palette.brandBlue,
                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                    )
                                }
                            }
                        }
                    } else if (!isMe && showSenderHeader && channel?.type == 3) {
                        Text(
                            text = displayName,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp)
                        )
                    }

                    // Speech bubble surface (frameless rounded media for pure images / GIFs / stickers)
                    Surface(
                        shape = if (isPureVisualMedia) RoundedCornerShape(14.dp) else bubbleShape,
                        color = if (isPureVisualMedia) Color.Transparent else bubbleBg,
                        shadowElevation = if (!isPureVisualMedia && !isMe && !palette.isDark) 0.5.dp else 0.dp
                    ) {
                        Column(
                            modifier = if (isPureVisualMedia) Modifier else Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            // QQ-style inline quote card for replied messages (shares cached Chinese translation!)
                            message.referenced_message?.let { ref ->
                                val refAuthor = ref.author?.global_name ?: ref.author?.username ?: "用户"
                                val refCachedTrans = remember(ref.id, ref.content, aiTranslationStore.cachedCount, channelContext?.channelId) {
                                    if (ref.content.isNotBlank()) aiTranslationStore.peekCachedTranslation(ref.content, channelContext) else null
                                }
                                val refText = refCachedTrans?.replace('\n', ' ')?.trim()
                                    ?: formatMessagePreview(ref, showSenderName = false)
                                    ?: "[消息]"
                                Surface(
                                    onClick = { messageStore.jumpToMessage(ref.channel_id, ref.id) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (isMe) palette.quoteBackgroundSelf else palette.quoteBackgroundOther,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp)
                                ) {
                                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                        Text(
                                            text = refAuthor,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isMe) Color.White.copy(alpha = 0.88f) else palette.brandBlue,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = refText,
                                            fontSize = 12.sp,
                                            color = if (isMe) Color.White.copy(alpha = 0.78f) else palette.textSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (shouldShowContent) {
                                val trans = translationState
                                val replaceWithTranslation = trans is AiTranslationState.Translated &&
                                    !trans.hidden &&
                                    !settingsStore.aiTranslateShowOriginal

                                if (!replaceWithTranslation) {
                                    if (message.oldContent != null) {
                                        Text(
                                            text = message.oldContent,
                                            fontSize = 13.sp,
                                            color = bubbleTextColor.copy(alpha = 0.55f),
                                            textDecoration = TextDecoration.LineThrough,
                                            modifier = Modifier.padding(bottom = 2.dp)
                                        )
                                    }
                                    DiscordMarkdownText(
                                        content = message.content,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontSize = 15.sp * settingsStore.chatboxFontSize,
                                            lineHeight = 21.sp * settingsStore.chatboxFontSize
                                        ),
                                        color = bubbleTextColor
                                    )
                                }

                                when (trans) {
                                    is AiTranslationState.Loading -> {
                                        Text(
                                            text = "AI 翻译中...",
                                            fontSize = 11.sp,
                                            color = if (isMe) Color.White.copy(alpha = 0.72f) else palette.textTertiary,
                                            modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                    is AiTranslationState.Translated -> {
                                        if (!trans.hidden) {
                                            if (!replaceWithTranslation) {
                                                HorizontalDivider(
                                                    color = if (isMe) Color.White.copy(alpha = 0.24f) else palette.divider,
                                                    thickness = 0.5.dp,
                                                    modifier = Modifier.padding(vertical = 6.dp)
                                                )
                                            }
                                            DiscordMarkdownText(
                                                content = trans.text,
                                                style = MaterialTheme.typography.bodyLarge.copy(
                                                    fontSize = 15.sp * settingsStore.chatboxFontSize,
                                                    lineHeight = 21.sp * settingsStore.chatboxFontSize
                                                ),
                                                color = bubbleTextColor
                                            )
                                            if (!trans.note.isNullOrBlank()) {
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = if (isMe) Color.White.copy(alpha = 0.16f) else palette.brandBlueSoft.copy(alpha = 0.7f),
                                                    modifier = Modifier.padding(top = 5.dp)
                                                ) {
                                                    Text(
                                                        text = "💡 ${trans.note}",
                                                        fontSize = 11.sp,
                                                        lineHeight = 15.sp,
                                                        color = if (isMe) Color.White.copy(alpha = 0.92f) else palette.textSecondary,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                            Row(
                                                modifier = Modifier.padding(top = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = if (replaceWithTranslation) "显示原文" else "隐藏译文",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (isMe) Color.White.copy(alpha = 0.88f) else palette.brandBlue,
                                                    modifier = Modifier.clickable {
                                                        aiTranslationStore.toggleHidden(message.id)
                                                    }
                                                )
                                            }
                                        } else {
                                            Row(
                                                modifier = Modifier.padding(top = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text(
                                                    text = "显示译文",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = if (isMe) Color.White.copy(alpha = 0.88f) else palette.brandBlue,
                                                    modifier = Modifier.clickable {
                                                        aiTranslationStore.toggleHidden(message.id)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    is AiTranslationState.Error -> {
                                        if (!trans.silent) {
                                            Row(
                                                modifier = Modifier.padding(top = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = trans.message,
                                                    fontSize = 11.sp,
                                                    color = if (isMe) Color.White.copy(alpha = 0.85f) else palette.unreadBadgeRed,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                Text(
                                                    text = "重试",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (isMe) Color.White else palette.brandBlue,
                                                    modifier = Modifier.clickable {
                                                        aiTranslationStore.translateManually(
                                                            message = message,
                                                            force = true,
                                                            channelContext = channelContext,
                                                            recentContextLines = recentContextLines
                                                        )
                                                    }
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = "译↻",
                                                fontSize = 10.sp,
                                                color = if (isMe) Color.White.copy(alpha = 0.72f) else palette.textTertiary,
                                                modifier = Modifier
                                                    .padding(top = 3.dp)
                                                    .clickable {
                                                        aiTranslationStore.translateManually(
                                                            message = message,
                                                            force = false,
                                                            channelContext = channelContext,
                                                            recentContextLines = recentContextLines
                                                        )
                                                    }
                                            )
                                        }
                                    }
                                    AiTranslationState.Idle -> Unit
                                }
                            }

                            if (hasRichMedia) {
                                if (shouldShowContent) Spacer(Modifier.height(6.dp))
                                CompositionLocalProvider(
                                    LocalComponentInteraction provides ComponentInteractionHandler { customId, componentType, values ->
                                        if (!message.isPending) {
                                            commandStore.sendComponentInteraction(
                                                message = message,
                                                customId = customId,
                                                componentType = componentType,
                                                values = values
                                            )
                                        }
                                    }
                                ) {
                                    MessageBody(message)
                                }
                            }

                            if (hasSnapshots) {
                                ForwardedMessage(message)
                            }

                            if (message.isDeleted) {
                                Text(
                                    text = "（已撤回）",
                                    fontSize = 11.sp,
                                    color = palette.unreadBadgeRed,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                    }

                    // Send failure indicator
                    if (message.sendError != null) {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("发送失败", fontSize = 11.sp, color = palette.unreadBadgeRed)
                            Text(
                                text = "重发",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.brandBlue,
                                modifier = Modifier.clickable { messageStore.retryMessage(message) }
                            )
                            Text(
                                text = "删除",
                                fontSize = 11.sp,
                                color = palette.unreadBadgeRed,
                                modifier = Modifier.clickable { messageStore.deletePendingMessage(message) }
                            )
                        }
                    }

                    // Reactions below bubble
                    if (userSettings?.render_reactions != false && !message.reactions.isNullOrEmpty()) {
                        Box(modifier = Modifier.padding(top = 4.dp)) {
                            ReactionsView(message, onAddReaction = { showReactionPicker = true })
                        }
                    }
                }

                // Own avatar on right
                if (isMe) {
                    Spacer(Modifier.width(8.dp))
                    if (cAuthor != null) {
                        var avatarPos by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .onGloballyPositioned { avatarPos = it.positionInRoot() }
                        ) {
                            UserAvatar(
                                user = cAuthor,
                                size = 38.dp,
                                guildId = guildId,
                                memberAvatar = cMember?.avatar,
                                modifier = Modifier.pointerClickable {
                                    profileStore.showProfile(cAuthor.id, guildId, avatarPos)
                                }
                            )
                        }
                    } else {
                        Spacer(Modifier.width(38.dp))
                    }
                }
            }
        }
    }

    if (showReactionPicker) {
        ReactionPickerSheet(
            onDismiss = { showReactionPicker = false },
            onEmojiSelected = { emoji ->
                messageStore.toggleReaction(message, emoji)
            }
        )
    }

    if (showDeleteDialog) {
        DeleteMessageDialog(
            onDismiss = { showDeleteDialog = false },
            onConfirm = {
                messageStore.deleteMessage(message)
                showDeleteDialog = false
            }
        )
    }
}

private fun isOnlyEmbeddedMediaUrl(message: Message): Boolean {
    val trimmed = message.content.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.any { it.isWhitespace() }) return false
    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
    return !message.embeds.isNullOrEmpty() && message.embeds.any { embed ->
        embed.type == "image" || embed.type == "gifv" || embed.type == "video"
    }
}
