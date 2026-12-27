package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.LocalCurrentUser
import me.lampu.lampcord.shared.ui.components.ChatInputBar
import me.lampu.lampcord.shared.ui.components.ForumPostList
import me.lampu.lampcord.shared.ui.components.MemberList
import me.lampu.lampcord.shared.ui.components.PlatformBackHandler
import me.lampu.lampcord.shared.ui.components.UnreadSeparator
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.utils.CleanUtils
import me.lampu.lampcord.shared.utils.PermissionHelper
import me.lampu.lampcord.shared.utils.showToast
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class QQUnreadJumpInfo(
    val firstUnreadMessageId: String,
    val firstUnreadIndex: Int,
    val unreadCountInCache: Int,
    val isEstimatedPlus: Boolean,
    val badgeText: String
)

fun computeQQUnreadJumpInfo(
    messagesDescending: List<Message>,
    ackMessageId: String?,
    hasMoreHistory: Boolean
): QQUnreadJumpInfo? {
    val ackLong = ackMessageId?.toLongOrNull() ?: return null
    if (ackLong <= 0L) return null

    var count = 0
    var oldestUnreadIdx = -1
    var oldestUnreadId: String? = null
    var oldestUnreadLong = Long.MAX_VALUE
    var hasAnyReadOrOlder = false

    messagesDescending.forEachIndexed { idx, msg ->
        if (msg.isPending) return@forEachIndexed
        val idLong = msg.id.toLongOrNull() ?: return@forEachIndexed
        if (idLong > ackLong) {
            count++
            if (idLong < oldestUnreadLong) {
                oldestUnreadLong = idLong
                oldestUnreadIdx = idx
                oldestUnreadId = msg.id
            }
        } else {
            hasAnyReadOrOlder = true
        }
    }

    val targetId = oldestUnreadId ?: return null
    if (count == 0 || oldestUnreadIdx < 0) return null

    val isEstimatedPlus = !hasAnyReadOrOlder && hasMoreHistory
    val badgeText = when {
        count > 99 -> "99+条新消息"
        isEstimatedPlus -> "${count}+条新消息"
        else -> "${count}条新消息"
    }
    return QQUnreadJumpInfo(
        firstUnreadMessageId = targetId,
        firstUnreadIndex = oldestUnreadIdx,
        unreadCountInCache = count,
        isEstimatedPlus = isEstimatedPlus,
        badgeText = badgeText
    )
}

/**
 * NTQQ 9.x Chat Room Screen:
 * - QQ-style top bar with back button + total unread pill, centered/clean title + online/server subtitle,
 *   search button, and hamburger menu opening chat details / members.
 * - Left/right speech bubbles with 5-minute centered time dividers.
 * - Full reuse of Lampcord's ChatInputBar, ForumPostList, MemberList, TypingIndicator, and ReadState auto-ack.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun QQChatScreen(
    channel: Channel,
    guild: Guild?,
    totalUnreadBadge: Int,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onSwitchGuildChannel: (Guild, Channel) -> Unit = { _, _ -> },
    messageStore: MessageStore = koinInject(),
    relationshipStore: RelationshipStore = koinInject(),
    navigationStore: NavigationStore = koinInject(),
    readStateStore: ReadStateStore = koinInject(),
    userStore: UserStore = koinInject(),
    guildStore: GuildStore = koinInject(),
    presenceStore: PresenceStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
    typingStore: TypingStore = koinInject(),
    favoritesStore: FavoritesStore = koinInject(),
    aiTranslationStore: AiTranslationStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val currentUser = LocalCurrentUser.current
    val allUsers by userStore.users.collectAsState()
    val presences by presenceStore.presences.collectAsState()
    val relationships by relationshipStore.relationships.collectAsState()
    val messagesState = messageStore.messages.collectAsState()
    val messages by messagesState
    val typingMap by typingStore.typingUsers.collectAsState()
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current

    var showMembersSheet by remember(channel.id) { mutableStateOf(false) }
    var showChannelSwitcherSheet by remember(channel.id) { mutableStateOf(false) }
    var showChannelStyleMenu by remember(channel.id) { mutableStateOf(false) }
    var showGlossaryExtractSheet by remember(channel.id) { mutableStateOf(false) }
    var showChatSummarySheet by remember(channel.id) { mutableStateOf(false) }
    var smartReplyTargetMessage by remember(channel.id) { mutableStateOf<Message?>(null) }
    var pendingMentionInsert by remember(channel.id) { mutableStateOf<Pair<String, String>?>(null) }
    var pendingQuickReplyInsert by remember(channel.id) { mutableStateOf<Pair<Long, String>?>(null) }
    val allGuildChannels by guildStore.allGuildChannels.collectAsState()
    val channelBadges by readStateStore.badges.collectAsState()

    PlatformBackHandler {
        if (showChannelSwitcherSheet) {
            showChannelSwitcherSheet = false
        } else if (showMembersSheet) {
            showMembersSheet = false
        } else if (navigationStore.selectedThread != null) {
            navigationStore.selectedThread = null
        } else {
            onBack()
        }
    }

    val activeChannel = navigationStore.selectedThread ?: channel
    val channelId = activeChannel.id
    val isDm = activeChannel.type == 1 || activeChannel.type == 3 || activeChannel.guild_id == null

    val scrollState = remember(channelId) { LazyListState() }
    var composerHeightPx by remember { mutableIntStateOf(0) }
    val composerBottomPadding = with(density) { composerHeightPx.toDp() }

    val peerUser = remember(activeChannel, allUsers, currentUser?.id) {
        if (activeChannel.type != 1) return@remember null
        val fallback = activeChannel.recipients?.associateBy { it.id }.orEmpty()
        val ids = activeChannel.recipients?.map { it.id }.orEmpty().ifEmpty { activeChannel.recipient_ids.orEmpty() }
        val resolved = ids.mapNotNull { id -> allUsers[id] ?: fallback[id] }
        resolved.firstOrNull { it.id != currentUser?.id } ?: resolved.firstOrNull()
    }
    val peerRemark = remember(peerUser?.id, relationships) {
        peerUser?.id?.let { uid ->
            relationships.firstOrNull { (it.user?.id ?: it.user_id ?: it.id) == uid }?.nickname?.takeIf { it.isNotBlank() }
        }
    }
    val peerStatus = peerUser?.let { presenceStore.getUserStatus(it.id, currentUser?.id, settingsStore.userSettings?.status) }
    val peerPresence = peerUser?.let { presences[it.id] }

    val headerTitle = remember(activeChannel, peerUser, peerRemark, allUsers, currentUser?.id) {
        when {
            activeChannel.type == 1 -> peerRemark ?: peerUser?.global_name ?: peerUser?.username ?: "私聊"
            activeChannel.type == 3 -> activeChannel.name?.takeIf { it.isNotBlank() }
                ?: (activeChannel.recipients?.mapNotNull { allUsers[it.id] ?: it }.orEmpty()
                    .filter { it.id != currentUser?.id }
                    .mapNotNull { it.global_name ?: it.username }
                    .joinToString("、").ifBlank { "群聊" })
            else -> CleanUtils.cleanChannelName(activeChannel.name ?: "频道")
        }
    }

    val typingUsersHere = remember(typingMap, channelId, currentUser?.id) {
        typingMap[channelId]?.keys?.filter { it != currentUser?.id }.orEmpty()
    }
    val typingSubtitle = remember(typingUsersHere, activeChannel.type, allUsers) {
        when {
            typingUsersHere.isEmpty() -> null
            activeChannel.type == 1 -> "对方正在输入..."
            typingUsersHere.size == 1 -> {
                val u = allUsers[typingUsersHere.first()]
                val n = u?.global_name ?: u?.username ?: "有人"
                "$n 正在输入..."
            }
            else -> "${typingUsersHere.size} 人正在输入..."
        }
    }

    val headerSubtitle = remember(activeChannel, guild, peerStatus, peerPresence, typingSubtitle) {
        if (typingSubtitle != null) return@remember typingSubtitle
        when {
            activeChannel.type == 1 -> formatQQPresenceLabel(peerStatus, peerPresence)
            activeChannel.type == 3 -> {
                val otherIds = (activeChannel.recipients?.map { it.id } ?: activeChannel.recipient_ids).orEmpty()
                    .filter { it != currentUser?.id }
                    .distinct()
                "${otherIds.size + 1} 位成员"
            }
            guild != null -> guild.name ?: "服务器"
            else -> null
        }
    }

    // Read-state lifecycle
    LaunchedEffect(channelId, messages.firstOrNull()?.id) {
        readStateStore.onHistory(channelId)
    }

    DisposableEffect(channelId) {
        navigationStore.setChatInteraction(channelId, true)
        readStateStore.selectChannel(channelId)
        onDispose {
            navigationStore.clearChatInteraction(channelId)
            readStateStore.deselectChannelIfCurrent(channelId)
        }
    }

    LaunchedEffect(channelId) {
        if (!messageStore.hasMessages(channelId)) {
            messageStore.loadMoreMessages(
                channelId,
                guild?.id ?: activeChannel.guild_id,
                navigationStore.selectedThread?.id
            )
        }
    }

    LaunchedEffect(scrollState) {
        snapshotFlow {
            val visibleItems = scrollState.layoutInfo.visibleItemsInfo
            val atBottom = scrollState.firstVisibleItemIndex == 0
            val lastVisible = visibleItems.lastOrNull()?.index
            atBottom to lastVisible
        }
            .distinctUntilChanged()
            .collect { (atBottom, lastVisible) ->
                if (lastVisible != null) {
                    navigationStore.setChatInteraction(channelId, atBottom)
                    readStateStore.setAtBottom(channelId, atBottom)
                    val total = scrollState.layoutInfo.totalItemsCount
                    if (total > 0 && lastVisible >= total - 5) {
                        messageStore.loadMoreMessages(
                            channelId,
                            guild?.id ?: activeChannel.guild_id,
                            navigationStore.selectedThread?.id
                        )
                    }
                }
            }
    }

    val latestMessageId = messages.firstOrNull()?.id

    val blockedAuthorIds = remember(relationships) {
        relationships.filter { it.type == 2 }
            .mapNotNull { it.id ?: it.user?.id ?: it.user_id }
            .toSet()
    }
    val hideBlocked = Settings.shared.hideBlockedMessages
    val filteredMessages = remember(messages, blockedAuthorIds, hideBlocked) {
        if (hideBlocked) messages.filter { it.author?.id?.let { id -> id !in blockedAuthorIds } ?: true }
        else messages
    }
    val filteredMessagesState = rememberUpdatedState(filteredMessages)
    val hasMoreHistory by messageStore.hasMoreHistory.collectAsState()
    val entryUnreadSnapshot by readStateStore.entryUnreadSnapshot.collectAsState()
    val activeEntrySnapshot = entryUnreadSnapshot?.takeIf { it.channelId == channelId && it.hadUnreadOnEntry }

    // Lock viewport onto the newest message when entering a channel until the user manually drags
    // or jumps to a specific message (prevents async REST pages from pushing the viewport into history).
    var initialLockToBottom by remember(channelId) {
        mutableStateOf(messageStore.scrollToMessageId == null)
    }
    LaunchedEffect(scrollState, channelId) {
        scrollState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                initialLockToBottom = false
            }
        }
    }

    val newestFilteredId = filteredMessages.firstOrNull()?.id
    var lastAutoScrolledNewestId by remember(channelId) { mutableStateOf<String?>(null) }
    LaunchedEffect(channelId, newestFilteredId, filteredMessages.size, initialLockToBottom, composerHeightPx) {
        if (filteredMessages.isEmpty()) return@LaunchedEffect
        if (messageStore.scrollToMessageId != null) {
            initialLockToBottom = false
            return@LaunchedEffect
        }
        if (initialLockToBottom) {
            if (scrollState.firstVisibleItemIndex != 0 || scrollState.firstVisibleItemScrollOffset != 0) {
                scrollState.scrollToItem(0, 0)
            }
            lastAutoScrolledNewestId = newestFilteredId
        } else if (
            newestFilteredId != null &&
            newestFilteredId != lastAutoScrolledNewestId &&
            !scrollState.isScrollInProgress &&
            scrollState.firstVisibleItemIndex <= 1
        ) {
            lastAutoScrolledNewestId = newestFilteredId
            scrollState.scrollToItem(0, 0)
        }
    }

    LaunchedEffect(messageStore.scrollToMessageId) {
        val targetId = messageStore.scrollToMessageId ?: return@LaunchedEffect
        initialLockToBottom = false
        val index = withTimeoutOrNull(5_000) {
            snapshotFlow { filteredMessagesState.value.indexOfFirst { it.id == targetId } }
                .first { it != -1 }
        } ?: -1
        if (index != -1) {
            messageStore.highlightedMessageId = targetId
            scrollState.animateScrollToItem(index)
        }
        messageStore.scrollToMessageId = null
    }

    // Top-right "↑ N条新消息" jump-to-first-unread pill state
    var entryUnreadPillDismissed by remember(channelId) { mutableStateOf(false) }
    var isJumpingToUnread by remember(channelId) { mutableStateOf(false) }

    val unreadJumpInfo = remember(filteredMessages, activeEntrySnapshot?.ackMessageId, hasMoreHistory) {
        computeQQUnreadJumpInfo(
            messagesDescending = filteredMessages,
            ackMessageId = activeEntrySnapshot?.ackMessageId,
            hasMoreHistory = hasMoreHistory
        )
    }

    val marker = readStateStore.newMarker(channelId)
    val firstUnreadMessageId = unreadJumpInfo?.firstUnreadMessageId ?: marker?.firstUnread

    val isFirstUnreadVisible by remember(scrollState, unreadJumpInfo) {
        derivedStateOf {
            val info = unreadJumpInfo ?: return@derivedStateOf true
            if (info.isEstimatedPlus) return@derivedStateOf false
            val visible = scrollState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf false
            visible.any { it.index == info.firstUnreadIndex }
        }
    }

    LaunchedEffect(isFirstUnreadVisible, unreadJumpInfo?.firstUnreadMessageId) {
        if (unreadJumpInfo != null && !unreadJumpInfo.isEstimatedPlus && isFirstUnreadVisible) {
            entryUnreadPillDismissed = true
        }
    }

    val showTopUnreadPill = !entryUnreadPillDismissed && unreadJumpInfo != null && !isFirstUnreadVisible

    // Bottom-right "↓" / "↓ M条新消息" return-to-bottom pill state
    var newIncomingWhileScrolledUp by remember(channelId) { mutableIntStateOf(0) }
    var lastSeenNewestId by remember(channelId) { mutableStateOf<String?>(null) }

    val showScrollToBottomPill by remember(scrollState) {
        derivedStateOf { scrollState.firstVisibleItemIndex >= 2 }
    }

    LaunchedEffect(showScrollToBottomPill) {
        if (!showScrollToBottomPill) {
            newIncomingWhileScrolledUp = 0
        }
    }

    LaunchedEffect(channelId, newestFilteredId, filteredMessages.size) {
        val currentNewest = newestFilteredId ?: return@LaunchedEffect
        val prevNewest = lastSeenNewestId
        lastSeenNewestId = currentNewest
        if (prevNewest != null && prevNewest != currentNewest) {
            val currLong = currentNewest.toLongOrNull() ?: 0L
            val prevLong = prevNewest.toLongOrNull() ?: 0L
            if (currLong > prevLong && !initialLockToBottom && scrollState.firstVisibleItemIndex >= 2) {
                val delta = filteredMessages
                    .asSequence()
                    .filterNot { it.isPending }
                    .takeWhile { (it.id.toLongOrNull() ?: 0L) > prevLong }
                    .count()
                    .coerceAtLeast(1)
                newIncomingWhileScrolledUp = (newIncomingWhileScrolledUp + delta).coerceAtMost(999)
            }
        }
    }

    val isFavorite = favoritesStore.isFavorite(channelId)

    Box(modifier = Modifier.fillMaxSize().background(palette.chatBackground)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // NTQQ 9.x Chat Top Bar
            Surface(
                color = palette.topBarBackground,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Back + Unread count pill (classic QQ detail)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                if (navigationStore.selectedThread != null) {
                                    navigationStore.selectedThread = null
                                } else {
                                    onBack()
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack(),
                            contentDescription = "返回",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                        if (totalUnreadBadge > 0) {
                            Spacer(Modifier.width(4.dp))
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 20.dp, minHeight = 18.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(palette.searchBarBackground)
                                    .padding(horizontal = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (totalUnreadBadge > 99) "99+" else totalUnreadBadge.toString(),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textPrimary
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(4.dp))

                    // Title + status/server subtitle (tapping title opens sibling channel quick-switcher for guild chats!)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (guild != null) {
                                    showChannelSwitcherSheet = true
                                } else {
                                    showMembersSheet = true
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = headerTitle,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (guild != null) {
                                Spacer(Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.Rounded.ExpandMore(),
                                    contentDescription = "切换频道",
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        if (!headerSubtitle.isNullOrBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (typingSubtitle == null && activeChannel.type == 1 && peerStatus != null) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(qqStatusColor(peerStatus, palette))
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(
                                    text = headerSubtitle,
                                    fontSize = 11.sp,
                                    color = if (typingSubtitle != null) palette.brandBlue else palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Per-channel quick auto-translate toggle (tap = toggle ON/OFF, long-press = pick translation style!)
                    val parentCategoryName = activeChannel.parent_id?.let { allGuildChannels[it]?.name }
                    val channelTranslationCtx = remember(
                        channelId,
                        guild?.name,
                        parentCategoryName,
                        activeChannel.name,
                        activeChannel.topic,
                        activeChannel.type
                    ) {
                        ChannelTranslationContext(
                            channelId = channelId,
                            guildName = guild?.name,
                            categoryName = parentCategoryName,
                            channelName = activeChannel.name,
                            channelTopic = activeChannel.topic,
                            channelType = activeChannel.type
                        )
                    }
                    val autoDetectedStyle = remember(channelTranslationCtx) {
                        AiTranslationService.detectChannelStyle(channelTranslationCtx)
                    }
                    val effectiveChannelStyle = remember(
                        channelTranslationCtx,
                        settingsStore.aiTranslateStyleMode,
                        settingsStore.aiTranslateChannelStylesJson
                    ) {
                        aiTranslationStore.resolveEffectiveStyle(channelTranslationCtx)
                    }
                    val channelStyleOverride = remember(channelId, settingsStore.aiTranslateChannelStylesJson) {
                        aiTranslationStore.channelStyleOverride(channelId)
                    }
                    val channelAutoTranslateOn = remember(
                        channelId,
                        settingsStore.aiTranslateEnabled,
                        settingsStore.aiTranslateAuto,
                        settingsStore.aiTranslateChannelOverridesJson
                    ) {
                        aiTranslationStore.isAutoTranslateEffective(channelId)
                    }
                    Box {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (channelAutoTranslateOn) palette.brandBlueSoft else Color.Transparent,
                            modifier = Modifier
                                .padding(horizontal = 2.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(
                                    onClick = {
                                        val nowOn = aiTranslationStore.toggleChannelAutoTranslate(channelId)
                                        if (nowOn && settingsStore.aiTranslateEngine == "AI_API" && settingsStore.aiTranslateApiKey.isBlank()) {
                                            showToast("已开启本频道翻译；请先在翻译设置填写 API Key 或切换免费谷歌翻译")
                                        } else {
                                            showToast(
                                                if (nowOn) "本频道自动翻译已开启（${effectiveChannelStyle.shortLabel}风）"
                                                else "本频道已切为手动翻译"
                                            )
                                        }
                                    },
                                    onLongClick = { showChannelStyleMenu = true }
                                )
                        ) {
                            Text(
                                text = if (channelAutoTranslateOn) "译·${effectiveChannelStyle.shortLabel}" else "译",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (channelAutoTranslateOn) palette.brandBlue else palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showChannelStyleMenu,
                            onDismissRequest = { showChannelStyleMenu = false }
                        ) {
                            val isAutoMode = channelStyleOverride.isNullOrBlank()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "${if (isAutoMode) "✓ " else ""}自动匹配（当前：${autoDetectedStyle.shortLabel}）",
                                        fontSize = 13.sp,
                                        fontWeight = if (isAutoMode) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    aiTranslationStore.setChannelStyleOverride(channelId, "AUTO")
                                    showChannelStyleMenu = false
                                    showToast("本频道已恢复自动风格匹配（${autoDetectedStyle.shortLabel}）")
                                }
                            )
                            listOf(
                                TranslationStyle.CASUAL,
                                TranslationStyle.TECH,
                                TranslationStyle.GAMING,
                                TranslationStyle.FORMAL
                            ).forEach { style ->
                                val selected = channelStyleOverride.equals(style.code, ignoreCase = true)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "${if (selected) "✓ " else ""}${style.label}",
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                                        )
                                    },
                                    onClick = {
                                        aiTranslationStore.setChannelStyleOverride(channelId, style.code)
                                        showChannelStyleMenu = false
                                        showToast("本频道翻译风格已固定为：${style.label}")
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "⚡ AI 爬楼速览（总结近期/未读要点）",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.brandBlue
                                    )
                                },
                                onClick = {
                                    showChannelStyleMenu = false
                                    showChatSummarySheet = true
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "✨ 总结本频道术语 / 黑话入库",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.brandBlue
                                    )
                                },
                                onClick = {
                                    showChannelStyleMenu = false
                                    showGlossaryExtractSheet = true
                                }
                            )
                        }
                    }

                    IconButton(onClick = { showChatSummarySheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome(),
                            contentDescription = "AI 爬楼速览",
                            tint = palette.brandBlue,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(onClick = { favoritesStore.toggle(channelId) }) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin(),
                            contentDescription = if (isFavorite) "取消收藏" else "收藏频道",
                            tint = if (isFavorite) palette.brandBlue else palette.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onOpenSearch) {
                        Icon(
                            imageVector = Icons.Rounded.Search(),
                            contentDescription = "搜索消息",
                            tint = palette.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    if (activeChannel.type != 15) {
                        IconButton(onClick = { showMembersSheet = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Menu(),
                                contentDescription = "聊天详情",
                                tint = palette.textPrimary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

            // Message feed or Forum post list + ChatInputBar
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (activeChannel.type == 15 && navigationStore.selectedThread == null) {
                    ForumPostList()
                } else {
                    LazyColumn(
                        state = scrollState,
                        modifier = Modifier.fillMaxSize(),
                        reverseLayout = true,
                        contentPadding = PaddingValues(
                            top = 12.dp,
                            bottom = composerBottomPadding + 14.dp
                        )
                    ) {
                        itemsIndexed(
                            items = filteredMessages,
                            key = { _, msg -> msg.id },
                            contentType = { _, msg -> msg.type ?: 0 }
                        ) { index, message ->
                            val priorMessage = filteredMessages.getOrNull(index + 1)
                            val showTimeDivider = remember(message, priorMessage) {
                                if (priorMessage == null) return@remember true
                                try {
                                    val curr = Instant.parse(message.timestamp)
                                    val prev = Instant.parse(priorMessage.timestamp)
                                    (curr - prev) >= 5.minutes
                                } catch (_: Exception) {
                                    false
                                }
                            }
                            val showSenderHeader = remember(message, priorMessage, showTimeDivider) {
                                showTimeDivider || priorMessage == null || priorMessage.author?.id != message.author?.id
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (showTimeDivider) {
                                    QQChatTimeDivider(message.timestamp)
                                }
                                if (message.id == firstUnreadMessageId) {
                                    UnreadSeparator()
                                }
                                val bubbleChannelCtx = remember(
                                    channelId,
                                    guild?.name,
                                    activeChannel.parent_id,
                                    activeChannel.name,
                                    activeChannel.topic,
                                    activeChannel.type,
                                    allGuildChannels
                                ) {
                                    ChannelTranslationContext(
                                        channelId = channelId,
                                        guildName = guild?.name,
                                        categoryName = activeChannel.parent_id?.let { allGuildChannels[it]?.name },
                                        channelName = activeChannel.name,
                                        channelTopic = activeChannel.topic,
                                        channelType = activeChannel.type
                                    )
                                }
                                val priorContextLines = remember(message.id, filteredMessages.size, index) {
                                    buildList {
                                        message.referenced_message?.content?.trim()?.takeIf { it.isNotEmpty() }?.let {
                                            val refName = message.referenced_message.author?.global_name
                                                ?: message.referenced_message.author?.username
                                            val prefix = if (!refName.isNullOrBlank()) "回复 $refName: " else "回复前文: "
                                            add(prefix + it.take(80))
                                        }
                                        val olderLines = mutableListOf<String>()
                                        for (offset in 1..2) {
                                            val older = filteredMessages.getOrNull(index + offset) ?: break
                                            val txt = older.content.trim()
                                            if (txt.isNotEmpty()) {
                                                val author = older.author?.global_name ?: older.author?.username
                                                val line = if (!author.isNullOrBlank()) "$author: ${txt.take(70)}" else txt.take(80)
                                                olderLines.add(line)
                                            }
                                        }
                                        // Reverse so context flows chronologically (oldest -> newest)
                                        addAll(olderLines.reversed())
                                    }
                                }
                                QQMessageBubble(
                                    message = message,
                                    showSenderHeader = showSenderHeader,
                                    channelContext = bubbleChannelCtx,
                                    recentContextLines = priorContextLines,
                                    onQuickMention = { uid, name ->
                                        pendingMentionInsert = uid to name
                                    },
                                    onRequestSmartReplies = { target ->
                                        smartReplyTargetMessage = target
                                    }
                                )
                            }
                        }

                        item(key = "chat_start_banner") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = palette.cardBackground.copy(alpha = 0.85f)
                                ) {
                                    Text(
                                        text = if (isDm) "已经到聊天记录顶部了" else "欢迎来到 #$headerTitle",
                                        fontSize = 12.sp,
                                        color = palette.textTertiary,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Top-Right QQ floating pill: "↑ N条新消息" -> jump to first unread message
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showTopUnreadPill,
                        enter = fadeIn() + slideInHorizontally(initialOffsetX = { it / 2 }),
                        exit = fadeOut() + slideOutHorizontally(targetOffsetX = { it / 2 }),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 12.dp, end = 0.dp)
                            .zIndex(2f)
                    ) {
                        Surface(
                            onClick = {
                                val ackId = activeEntrySnapshot?.ackMessageId ?: return@Surface
                                if (isJumpingToUnread) return@Surface
                                initialLockToBottom = false
                                coroutineScope.launch {
                                    isJumpingToUnread = true
                                    try {
                                        var info = computeQQUnreadJumpInfo(
                                            messagesDescending = filteredMessagesState.value,
                                            ackMessageId = ackId,
                                            hasMoreHistory = messageStore.hasMoreHistory.value
                                        )
                                        var capped = false
                                        if (info == null || info.isEstimatedPlus) {
                                            val result = messageStore.loadHistoryUntilAckId(
                                                channelId = channelId,
                                                guildId = guild?.id ?: activeChannel.guild_id,
                                                threadId = navigationStore.selectedThread?.id,
                                                ackMessageId = ackId,
                                                maxPages = 2,
                                                pageSize = 100
                                            )
                                            if (result == UnreadLoadResult.FAILED) {
                                                showToast("加载历史消息失败，请稍后重试")
                                                return@launch
                                            }
                                            capped = (result == UnreadLoadResult.CAPPED_AT_LIMIT)
                                            withFrameNanos { }
                                            info = computeQQUnreadJumpInfo(
                                                messagesDescending = filteredMessagesState.value,
                                                ackMessageId = ackId,
                                                hasMoreHistory = messageStore.hasMoreHistory.value
                                            )
                                        }
                                        val targetIdx = info?.firstUnreadIndex
                                        if (targetIdx != null && targetIdx in filteredMessagesState.value.indices) {
                                            val visibleCount = scrollState.layoutInfo.visibleItemsInfo.size.coerceIn(3, 8)
                                            val anchorIdx = (targetIdx - (visibleCount - 2)).coerceAtLeast(0)
                                            scrollState.animateScrollToItem(anchorIdx)
                                            val nowVisible = scrollState.layoutInfo.visibleItemsInfo.any { it.index == targetIdx }
                                            if (!nowVisible) {
                                                scrollState.animateScrollToItem(targetIdx)
                                            }
                                            val highlightId = info.firstUnreadMessageId
                                            messageStore.highlightedMessageId = highlightId
                                            launch {
                                                delay(1600)
                                                if (messageStore.highlightedMessageId == highlightId) {
                                                    messageStore.highlightedMessageId = null
                                                }
                                            }
                                            if (capped) {
                                                showToast("未读消息较多，已定位至较早位置")
                                            }
                                            entryUnreadPillDismissed = true
                                        } else if (filteredMessagesState.value.isNotEmpty()) {
                                            scrollState.animateScrollToItem(filteredMessagesState.value.lastIndex)
                                            if (capped) {
                                                showToast("未读消息较多，已定位至较早位置")
                                            }
                                            entryUnreadPillDismissed = true
                                        }
                                    } finally {
                                        isJumpingToUnread = false
                                    }
                                }
                            },
                            shape = RoundedCornerShape(topStart = 50.dp, bottomStart = 50.dp, topEnd = 0.dp, bottomEnd = 0.dp),
                            color = palette.cardBackground,
                            border = BorderStroke(0.8.dp, palette.divider),
                            shadowElevation = 4.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (isJumpingToUnread) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(13.dp),
                                        strokeWidth = 1.8.dp,
                                        color = palette.brandBlue
                                    )
                                    Text(
                                        text = "定位中...",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.brandBlue
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowUpward(),
                                        contentDescription = "回到第一条未读消息",
                                        tint = palette.brandBlue,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = unreadJumpInfo?.badgeText ?: "",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.brandBlue
                                    )
                                }
                            }
                        }
                    }

                    // Bottom-Right QQ floating pill: "↓" / "↓ M条新消息" -> back to newest message
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showScrollToBottomPill,
                        enter = fadeIn() + slideInHorizontally(initialOffsetX = { it / 2 }),
                        exit = fadeOut() + slideOutHorizontally(targetOffsetX = { it / 2 }),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = composerBottomPadding + 14.dp)
                            .zIndex(2f)
                    ) {
                        if (newIncomingWhileScrolledUp > 0) {
                            Surface(
                                onClick = {
                                    newIncomingWhileScrolledUp = 0
                                    coroutineScope.launch {
                                        scrollState.animateScrollToItem(0)
                                        readStateStore.setAtBottom(channelId, true)
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                color = palette.brandBlue,
                                shadowElevation = 4.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowDownward(),
                                        contentDescription = "回到最新消息",
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "${if (newIncomingWhileScrolledUp > 99) "99+" else newIncomingWhileScrolledUp}条新消息",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )
                                }
                            }
                        } else {
                            Surface(
                                onClick = {
                                    newIncomingWhileScrolledUp = 0
                                    coroutineScope.launch {
                                        scrollState.animateScrollToItem(0)
                                        readStateStore.setAtBottom(channelId, true)
                                    }
                                },
                                shape = CircleShape,
                                color = palette.cardBackground,
                                border = BorderStroke(0.8.dp, palette.divider),
                                shadowElevation = 4.dp,
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowDownward(),
                                        contentDescription = "回到底部",
                                        tint = palette.brandBlue,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Persist latest message preview for instant cold-start Home display
                    LaunchedEffect(channelId, filteredMessages.firstOrNull()?.id, currentUser?.id) {
                        val newest = filteredMessages.firstOrNull()
                        if (newest != null && currentUser?.id != null) {
                            QQPreviewCache.record(
                                channelId = channelId,
                                preview = formatMessagePreview(newest, showSenderName = !isDm),
                                accountId = currentUser?.id
                            )
                        }
                    }

                    // Reuse Lampcord's full-featured ChatInputBar (uploads, emoji/sticker/GIF, reply/edit, mentions)
                    val inputContextLines = remember(filteredMessages.firstOrNull()?.id, filteredMessages.size) {
                        filteredMessages.take(2)
                            .mapNotNull { it.content.trim().takeIf { s -> s.isNotEmpty() }?.take(80) }
                            .reversed()
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(palette.topBarBackground)
                    ) {
                        ChatInputBar(
                            channel = activeChannel,
                            pendingMentionInsert = pendingMentionInsert,
                            onMentionInserted = { pendingMentionInsert = null },
                            pendingQuickReplyInsert = pendingQuickReplyInsert,
                            onQuickReplyInserted = { pendingQuickReplyInsert = null },
                            recentContextLines = inputContextLines,
                            modifier = Modifier.fillMaxWidth(),
                            onHeightChanged = { h -> composerHeightPx = h }
                        )
                    }
                }
            }
        }

        // Slide-over Member List / Chat Details Panel
        if (showMembersSheet) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(8f),
                color = palette.pageBackground
            ) {
                MemberList(
                    overlapping = true,
                    onBack = { showMembersSheet = false }
                )
            }
        }

        // Half-screen Community Sibling Channel Quick-Switcher BottomSheet
        if (showChannelSwitcherSheet && guild != null) {
            val myMember = remember(guild.id, currentUser?.id) {
                currentUser?.id?.let { userStore.getMember(guild.id, it) }
            }
            val siblingChannels = remember(guild.id, allGuildChannels, myMember, currentUser?.id) {
                allGuildChannels.values
                    .filter { ch ->
                        ch.guild_id == guild.id &&
                            (ch.type ?: 0) in setOf(0, 5, 15) &&
                            (currentUser?.id == null || myMember == null || PermissionHelper.canViewChannel(myMember, guild, ch, currentUser.id))
                    }
                    .sortedWith(compareBy<Channel> { (it.type ?: 0) != 0 }.thenBy { it.position ?: Int.MAX_VALUE })
            }

            ModalBottomSheet(
                onDismissRequest = { showChannelSwitcherSheet = false },
                containerColor = palette.cardBackground,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                ) {
                    Text(
                        text = "${guild.name ?: "社区"} · 切换频道",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                    ) {
                        items(siblingChannels, key = { it.id }) { ch ->
                            val isCurrent = ch.id == activeChannel.id
                            val badge = channelBadges[ch.id]
                            val cleanName = remember(ch.name) { CleanUtils.cleanChannelName(ch.name ?: "频道") }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(if (isCurrent) palette.brandBlueSoft.copy(alpha = 0.55f) else Color.Transparent)
                                    .clickable {
                                        showChannelSwitcherSheet = false
                                        if (!isCurrent) {
                                            onSwitchGuildChannel(guild, ch)
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if ((ch.type ?: 0) == 5) "📢" else "#",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCurrent) palette.brandBlue else palette.textTertiary,
                                    modifier = Modifier.width(22.dp)
                                )
                                Text(
                                    text = cleanName,
                                    fontSize = 15.sp,
                                    fontWeight = if (isCurrent || badge?.unread == true) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCurrent) palette.brandBlue else palette.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (badge != null && (badge.mentions > 0 || badge.unread)) {
                                    QQUnreadBadge(
                                        mentionCount = badge.mentions,
                                        unreadCount = if (badge.mentions > 0) badge.mentions else 1,
                                        isUnread = badge.unread,
                                        isMuted = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Manual AI Glossary / Slang Summary Sheet for this channel
        if (showGlossaryExtractSheet) {
            val channelLines = remember(filteredMessages.size, filteredMessages.firstOrNull()?.id) {
                filteredMessages
                    .take(60)
                    .mapNotNull { it.content.trim().takeIf { s -> s.isNotEmpty() } }
                    .reversed()
            }
            val sheetCtx = remember(channelId, guild?.name, activeChannel.name, activeChannel.topic, activeChannel.type) {
                ChannelTranslationContext(
                    channelId = channelId,
                    guildName = guild?.name,
                    categoryName = activeChannel.parent_id?.let { allGuildChannels[it]?.name },
                    channelName = activeChannel.name,
                    channelTopic = activeChannel.topic,
                    channelType = activeChannel.type
                )
            }
            QQGlossaryExtractSheet(
                chatLines = channelLines,
                channelContext = sheetCtx,
                sourceLabel = if (isDm) headerTitle else "#$headerTitle 近期记录",
                onDismiss = { showGlossaryExtractSheet = false }
            )
        }

        // One-tap AI Unread / Catch-Up Summary Sheet
        if (showChatSummarySheet) {
            val summaryMessages = remember(channelId, filteredMessages.size, filteredMessages.firstOrNull()?.id) {
                filteredMessages
                    .filter { it.content.isNotBlank() && !it.isDeleted && !it.isPending && it.sendError == null }
                    .take(45)
                    .reversed()
                    .map { msg ->
                        val author = msg.author?.global_name ?: msg.author?.username ?: "成员"
                        Triple(msg.id, author, msg.content.trim())
                    }
            }
            val summaryCtx = remember(channelId, guild?.name, activeChannel.name, activeChannel.topic, activeChannel.type) {
                ChannelTranslationContext(
                    channelId = channelId,
                    guildName = guild?.name,
                    categoryName = activeChannel.parent_id?.let { allGuildChannels[it]?.name },
                    channelName = activeChannel.name,
                    channelTopic = activeChannel.topic,
                    channelType = activeChannel.type
                )
            }
            QQChatSummarySheet(
                messages = summaryMessages,
                currentUserName = currentUser?.global_name ?: currentUser?.username,
                channelContext = summaryCtx,
                sourceLabel = if (isDm) headerTitle else "#$headerTitle",
                onJumpToMessage = { targetId ->
                    messageStore.jumpToMessage(channelId, targetId)
                },
                onDismiss = { showChatSummarySheet = false }
            )
        }

        // Long-press AI Bilingual Smart Reply Sheet
        smartReplyTargetMessage?.let { targetMsg ->
            val replyCtxLines = remember(channelId, targetMsg.id, filteredMessages.size) {
                val idx = filteredMessages.indexOfFirst { it.id == targetMsg.id }
                if (idx < 0) emptyList()
                else filteredMessages.drop(idx + 1)
                    .filter { !it.isDeleted && !it.isPending && it.sendError == null && it.content.isNotBlank() }
                    .take(3)
                    .map { m ->
                        val a = m.author?.global_name ?: m.author?.username ?: "成员"
                        "$a: ${m.content.trim().take(80)}"
                    }
                    .reversed()
            }
            val replyCtx = remember(channelId, guild?.name, activeChannel.name, activeChannel.topic, activeChannel.type) {
                ChannelTranslationContext(
                    channelId = channelId,
                    guildName = guild?.name,
                    categoryName = activeChannel.parent_id?.let { allGuildChannels[it]?.name },
                    channelName = activeChannel.name,
                    channelTopic = activeChannel.topic,
                    channelType = activeChannel.type
                )
            }
            QQSmartReplySheet(
                targetMessage = targetMsg,
                recentContextLines = replyCtxLines,
                channelContext = replyCtx,
                onSelectReply = { replyText ->
                    messageStore.replyingTo = targetMsg
                    pendingQuickReplyInsert = me.lampu.lampcord.shared.utils.getCurrentTimeMillis() to replyText
                },
                onDismiss = { smartReplyTargetMessage = null }
            )
        }
    }
}

@Composable
private fun QQChatTimeDivider(timestamp: String) {
    val palette = LocalQQPalette.current
    val label = remember(timestamp) { formatQQChatTimeDivider(timestamp) }
    if (label.isBlank()) return

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = palette.textTertiary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
        )
    }
}
