package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.components.AsyncImage
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import org.koin.compose.koinInject

private enum class QQMessageFilter(val label: String) {
    ALL("全部"),
    CHANNELS("文字频道"),
    UNREAD("未读"),
    DIRECT("私聊"),
    SERVERS("社区目录")
}

/**
 * NTQQ 9.x "消息" Tab:
 * Unified chronological feed mixing DMs, Group DMs, and collapsed Discord Server rows.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun QQMessagesTab(
    onOpenDrawer: () -> Unit,
    onOpenStatusSheet: () -> Unit,
    onOpenAccountSwitcher: () -> Unit = onOpenStatusSheet,
    onOpenSearch: () -> Unit,
    onOpenAddFriend: () -> Unit,
    onOpenJoinServer: () -> Unit,
    onOpenDmChannel: (Channel) -> Unit,
    onOpenGuildChannel: (Guild, Channel) -> Unit = { _, _ -> },
    onOpenServerFolder: (Guild) -> Unit,
    onOpenServerMenu: (Guild) -> Unit,
    onOpenUserProfile: (String) -> Unit,
    jumpUnreadSignal: Int = 0,
    guildStore: GuildStore = koinInject(),
    userStore: UserStore = koinInject(),
    readStateStore: ReadStateStore = koinInject(),
    userGuildSettingsStore: UserGuildSettingsStore = koinInject(),
    relationshipStore: RelationshipStore = koinInject(),
    presenceStore: PresenceStore = koinInject(),
    messageStore: MessageStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
    navigationStore: NavigationStore = koinInject(),
    tokenStore: TokenStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val haptic = LocalHapticFeedback.current
    val currentUser by userStore.currentUser.collectAsState()
    val savedAccounts by tokenStore.accountsFlow.collectAsState()
    val allUsers by userStore.users.collectAsState()
    val privateChannels by guildStore.privateChannels.collectAsState()
    val guilds by guildStore.guilds.collectAsState()
    val allChannels by guildStore.allGuildChannels.collectAsState()
    val channelBadges by readStateStore.badges.collectAsState()
    val guildBadges by readStateStore.guildBadges.collectAsState()
    val recentIds by readStateStore.recentIds.collectAsState()
    val userGuildSettings by userGuildSettingsStore.userGuildSettings.collectAsState()
    val relationships by relationshipStore.relationships.collectAsState()
    val presences by presenceStore.presences.collectAsState()
    val pinnedRaw = settingsStore.qqPinnedConversationsJson

    var selectedFilter by remember { mutableStateOf(QQMessageFilter.ALL) }
    var showPlusMenu by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<QQConversationItem?>(null) }
    var revealedRowKey by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var lastUnreadJumpIdx by remember { mutableIntStateOf(-1) }
    var isRefreshing by remember { mutableStateOf(false) }
    var refreshEpoch by remember { mutableIntStateOf(0) }
    val persistedPreviews = remember(refreshEpoch, currentUser?.id) {
        QQPreviewCache.snapshot(currentUser?.id)
    }

    val pinnedKeys = remember(pinnedRaw) { QQPinnedPrefs.parsePinnedKeys(pinnedRaw) }

    val mutedChannelIds = remember(userGuildSettings, privateChannels, allChannels) {
        buildSet {
            privateChannels.forEach { ch ->
                if (userGuildSettingsStore.isChannelMuted(null, ch.id)) add(ch.id)
            }
            allChannels.values.forEach { ch ->
                if (ch.guild_id != null && userGuildSettingsStore.isChannelMuted(ch.guild_id, ch.id)) {
                    add(ch.id)
                }
            }
        }
    }
    val mutedGuildIds = remember(userGuildSettings, guilds) {
        guilds.filter { userGuildSettingsStore.isGuildMuted(it.id) }.map { it.id }.toSet()
    }

    val dmPeerIds = remember(privateChannels) {
        privateChannels.flatMap { ch ->
            ch.recipients?.map { it.id }.orEmpty() + ch.recipient_ids.orEmpty()
        }.toSet()
    }
    val dmPeerUsers = remember(allUsers, dmPeerIds) {
        dmPeerIds.mapNotNull { id -> allUsers[id]?.let { id to it } }.toMap()
    }
    val dmPeerPresences = remember(presences, dmPeerIds) {
        dmPeerIds.mapNotNull { id -> presences[id]?.let { id to it } }.toMap()
    }

    var conversations by remember { mutableStateOf<List<QQConversationItem>>(emptyList()) }
    var lastRebuildAtMs by remember { mutableLongStateOf(0L) }

    val draftSnapshot = messageStore.draftMessages.toMap()

    LaunchedEffect(
        privateChannels,
        guilds,
        allChannels,
        channelBadges,
        guildBadges,
        recentIds,
        mutedChannelIds,
        mutedGuildIds,
        pinnedKeys,
        dmPeerUsers,
        relationships,
        dmPeerPresences,
        currentUser?.id,
        settingsStore.userSettings?.status,
        draftSnapshot,
        refreshEpoch
    ) {
        if (conversations.isNotEmpty()) {
            // Bounded throttle (max 140ms wait) avoids debounce starvation during high-frequency Gateway bursts
            val nowMs = me.lampu.lampcord.shared.utils.getCurrentTimeMillis()
            val remaining = 140L - (nowMs - lastRebuildAtMs)
            if (remaining > 0L) {
                delay(remaining)
            }
            if (listState.isScrollInProgress) {
                snapshotFlow { listState.isScrollInProgress }.first { !it }
            }
        }
        lastRebuildAtMs = me.lampu.lampcord.shared.utils.getCurrentTimeMillis()
        val uid = currentUser?.id
        val userStatus = settingsStore.userSettings?.status
        val memberByGuild = if (uid != null) {
            guilds.mapNotNull { g -> userStore.getMember(g.id, uid)?.let { g.id to it } }.toMap()
        } else {
            emptyMap()
        }
        val built = withContext(Dispatchers.Default) {
            buildQQConversationList(
                privateChannels = privateChannels,
                guilds = guilds,
                allChannels = allChannels,
                channelBadges = channelBadges,
                guildBadges = guildBadges,
                recentIds = recentIds,
                mutedChannelIds = mutedChannelIds,
                mutedGuildIds = mutedGuildIds,
                localPinnedKeys = pinnedKeys,
                users = dmPeerUsers,
                relationships = relationships,
                presences = dmPeerPresences,
                currentUserId = uid,
                latestCachedMessage = { chId -> messageStore.cachedMessages(chId).firstOrNull() },
                persistedPreviews = persistedPreviews,
                draftMessages = draftSnapshot,
                channelViewableFilter = { g, ch ->
                    val m = memberByGuild[g.id]
                    if (uid == null || m == null) true
                    else me.lampu.lampcord.shared.utils.PermissionHelper.canViewChannel(m, g, ch, uid)
                },
                statusResolver = { targetUid ->
                    presenceStore.getUserStatus(targetUid, uid, userStatus)
                }
            )
        }
        conversations = built
    }

    val displayedConversations = remember(conversations, selectedFilter) {
        when (selectedFilter) {
            // Home strictly shows text chat items (community text chat channels prioritized first, then text DMs/Group DMs);
            // non-text channels and collapsed server folders never clutter the Home feed.
            QQMessageFilter.ALL -> conversations.filter { it !is QQConversationItem.ServerFolder }
            QQMessageFilter.CHANNELS -> conversations.filterIsInstance<QQConversationItem.ServerTextChannel>()
            QQMessageFilter.UNREAD -> conversations.filter {
                it !is QQConversationItem.ServerFolder && (it.isUnread || it.mentionCount > 0)
            }
            QQMessageFilter.DIRECT -> conversations.filter { it is QQConversationItem.DirectMessage || it is QQConversationItem.GroupDm }
            QQMessageFilter.SERVERS -> conversations.filterIsInstance<QQConversationItem.ServerFolder>()
        }
    }

    // Gently prefetch unread visible chat channels so their exact unread chat message counts
    // populate on Home without marking any channel as read.
    val prefetchedUnreadCountIds = remember(currentUser?.id) { mutableSetOf<String>() }
    LaunchedEffect(displayedConversations.take(10).map { "${it.key}:${it.isUnread}:${it.unreadCount}" }, currentUser?.id) {
        if (currentUser?.id == null) return@LaunchedEffect
        val candidates = displayedConversations.take(10).mapNotNull { item ->
            if (!item.isUnread || item.unreadCount > 0 || item.isMuted) return@mapNotNull null
            when (item) {
                is QQConversationItem.DirectMessage -> item.channel.id to null
                is QQConversationItem.GroupDm -> item.channel.id to null
                is QQConversationItem.ServerTextChannel -> item.channel.id to item.guild.id
                is QQConversationItem.ServerFolder -> null
            }
        }.filter { (chId, _) -> chId !in prefetchedUnreadCountIds }.take(5)

        for ((chId, gid) in candidates) {
            prefetchedUnreadCountIds.add(chId)
            if (messageStore.hasMessages(chId)) {
                readStateStore.onHistory(chId)
            } else {
                messageStore.loadMoreMessages(chId, gid, null)
                delay(450)
                if (messageStore.hasMessages(chId)) {
                    readStateStore.onHistory(chId)
                }
            }
        }
    }

    val myStatus = presenceStore.getUserStatus(
        currentUser?.id ?: "",
        currentUser?.id,
        settingsStore.userSettings?.status
    )
    val myCustomStatus = settingsStore.userSettings?.custom_status?.text?.takeIf { it.isNotBlank() }

    // Classic QQ double-tap / re-tap on bottom "消息" tab: jump smoothly to next unread conversation
    LaunchedEffect(jumpUnreadSignal) {
        if (jumpUnreadSignal <= 0 || displayedConversations.isEmpty()) return@LaunchedEffect
        val unreadIndices = displayedConversations.mapIndexedNotNull { idx, item ->
            if (item.isUnread || item.mentionCount > 0) idx else null
        }
        if (unreadIndices.isEmpty()) {
            listState.animateScrollToItem(0)
            lastUnreadJumpIdx = -1
        } else {
            val nextIdx = unreadIndices.firstOrNull { it > lastUnreadJumpIdx } ?: unreadIndices.first()
            lastUnreadJumpIdx = nextIdx
            listState.animateScrollToItem(nextIdx)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.cardBackground)
            .statusBarsPadding()
    ) {
        // NTQQ 9.x Top Bar: Left avatar + Nickname & Online status, Right '+' action
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.topBarBackground)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClick = onOpenDrawer,
                        onLongClick = {
                            if (Settings.shared.hapticFeedback) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                            onOpenAccountSwitcher()
                        }
                    )
            ) {
                AvatarWithDecoration(
                    avatarUrl = currentUser?.let { CdnUrls.getUserAvatarUrl(it.id, it.avatar, 96) },
                    decorationData = if (Settings.shared.showAvatarDecorations) currentUser?.avatar_decoration_data else null,
                    size = 38.dp
                )
            }

            Spacer(Modifier.width(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenStatusSheet)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Text(
                    text = currentUser?.global_name ?: currentUser?.username ?: "QQCord",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(qqStatusColor(myStatus, palette))
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = myCustomStatus ?: qqStatusText(myStatus),
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (savedAccounts.size > 1) {
                Surface(
                    onClick = onOpenAccountSwitcher,
                    shape = RoundedCornerShape(50),
                    color = palette.searchBarBackground,
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwitchAccount(),
                            contentDescription = "切换账号",
                            tint = palette.brandBlue,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "切号",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.brandBlue
                        )
                    }
                }
            }

            Box {
                IconButton(onClick = { showPlusMenu = true }) {
                    Icon(
                        imageVector = Icons.Rounded.Add(),
                        contentDescription = "更多",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(26.dp)
                    )
                }
                DropdownMenu(
                    expanded = showPlusMenu,
                    onDismissRequest = { showPlusMenu = false },
                    containerColor = palette.cardBackground,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    DropdownMenuItem(
                        text = { Text("添加好友", color = palette.textPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.PersonAdd(), null, tint = palette.brandBlue) },
                        onClick = {
                            showPlusMenu = false
                            onOpenAddFriend()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("加入 / 创建服务器", color = palette.textPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Groups(), null, tint = palette.brandBlue) },
                        onClick = {
                            showPlusMenu = false
                            onOpenJoinServer()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("全部标为已读", color = palette.textPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.CheckCircle(), null, tint = palette.onlineGreen) },
                        onClick = {
                            showPlusMenu = false
                            readStateStore.markAllRead()
                        }
                    )
                }
            }
        }

        // NTQQ Capsule Search Bar
        Surface(
            onClick = onOpenSearch,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .height(36.dp),
            shape = RoundedCornerShape(18.dp),
            color = palette.searchBarBackground
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search(),
                    contentDescription = "搜索",
                    tint = palette.textTertiary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "搜索好友、聊天记录、服务器",
                    fontSize = 13.sp,
                    color = palette.textTertiary
                )
            }
        }

        // Lightweight filter pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QQMessageFilter.entries.forEach { filter ->
                val selected = selectedFilter == filter
                Surface(
                    onClick = { selectedFilter = filter },
                    shape = RoundedCornerShape(50),
                    color = if (selected) palette.brandBlueSoft else palette.searchBarBackground
                ) {
                    Text(
                        text = filter.label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) palette.brandBlue else palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }

        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

        val pullRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = {
                if (isRefreshing) return@PullToRefreshBox
                revealedRowKey = null
                coroutineScope.launch {
                    isRefreshing = true
                    try {
                        val unreadCandidates = displayedConversations
                            .asSequence()
                            .filter { it.isUnread || it.mentionCount > 0 }
                            .mapNotNull { item ->
                                when (item) {
                                    is QQConversationItem.ServerTextChannel -> item.channel
                                    is QQConversationItem.DirectMessage -> item.channel
                                    is QQConversationItem.GroupDm -> item.channel
                                    is QQConversationItem.ServerFolder -> item.latestChannel
                                }
                            }
                            .distinctBy { it.id }
                            .take(6)
                            .toList()
                        val didRestRefresh = navigationStore.refreshHomeFeed(
                            unreadChannelCandidates = unreadCandidates,
                            onAfterRestRefresh = { relationshipStore.fetchRelationships() }
                        )
                        refreshEpoch++
                        if (!didRestRefresh) {
                            delay(350)
                        }
                    } finally {
                        isRefreshing = false
                    }
                }
            },
            state = pullRefreshState,
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = isRefreshing,
                    containerColor = palette.cardBackground,
                    color = palette.brandBlue,
                    modifier = Modifier.align(Alignment.TopCenter)
                )
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (displayedConversations.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubble(),
                            contentDescription = null,
                            tint = palette.textTertiary.copy(alpha = 0.45f),
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = when (selectedFilter) {
                                QQMessageFilter.CHANNELS -> "暂无社区文字频道"
                                QQMessageFilter.UNREAD -> "暂时没有未读消息"
                                QQMessageFilter.DIRECT -> "还没有私聊会话"
                                QQMessageFilter.SERVERS -> "还没有加入任何社区"
                                QQMessageFilter.ALL -> "暂无文字聊天会话"
                            },
                            fontSize = 14.sp,
                            color = palette.textTertiary
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    items(
                        items = displayedConversations,
                        key = { it.key },
                        contentType = { it::class }
                    ) { item ->
                        QQSwipeableConversationRow(
                            item = item,
                            isCurrentlyRevealed = revealedRowKey == item.key,
                            onRevealChanged = { opened ->
                                if (opened) {
                                    revealedRowKey = item.key
                                } else if (revealedRowKey == item.key) {
                                    revealedRowKey = null
                                }
                            },
                            onTogglePin = {
                                when (item) {
                                    is QQConversationItem.DirectMessage -> {
                                        val nextPinned = !item.isPinned
                                        navigationStore.setDmPinned(item.channel.id, nextPinned)
                                        settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.setPinnedKey(
                                            settingsStore.qqPinnedConversationsJson,
                                            item.key,
                                            nextPinned
                                        )
                                    }
                                    is QQConversationItem.GroupDm -> {
                                        val nextPinned = !item.isPinned
                                        navigationStore.setDmPinned(item.channel.id, nextPinned)
                                        settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.setPinnedKey(
                                            settingsStore.qqPinnedConversationsJson,
                                            item.key,
                                            nextPinned
                                        )
                                    }
                                    is QQConversationItem.ServerTextChannel -> {
                                        settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.togglePinnedKey(
                                            settingsStore.qqPinnedConversationsJson,
                                            item.key
                                        )
                                    }
                                    is QQConversationItem.ServerFolder -> {
                                        settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.togglePinnedKey(
                                            settingsStore.qqPinnedConversationsJson,
                                            item.key
                                        )
                                    }
                                }
                            },
                            onMarkRead = {
                                when (item) {
                                    is QQConversationItem.DirectMessage -> readStateStore.markChannelRead(item.channel.id)
                                    is QQConversationItem.GroupDm -> readStateStore.markChannelRead(item.channel.id)
                                    is QQConversationItem.ServerTextChannel -> readStateStore.markChannelRead(item.channel.id)
                                    is QQConversationItem.ServerFolder -> guildStore.markGuildAsRead(item.guild.id)
                                }
                            },
                            onToggleMute = {
                                when (item) {
                                    is QQConversationItem.DirectMessage -> guildStore.toggleMuteChannel("@me", item.channel.id)
                                    is QQConversationItem.GroupDm -> guildStore.toggleMuteChannel("@me", item.channel.id)
                                    is QQConversationItem.ServerTextChannel -> guildStore.toggleMuteChannel(item.guild.id, item.channel.id)
                                    is QQConversationItem.ServerFolder -> guildStore.toggleMuteGuild(item.guild.id)
                                }
                            },
                            onClick = {
                                when (item) {
                                    is QQConversationItem.DirectMessage -> onOpenDmChannel(item.channel)
                                    is QQConversationItem.GroupDm -> onOpenDmChannel(item.channel)
                                    is QQConversationItem.ServerTextChannel -> onOpenGuildChannel(item.guild, item.channel)
                                    is QQConversationItem.ServerFolder -> onOpenServerFolder(item.guild)
                                }
                            },
                            onLongClick = { actionTarget = item }
                        )
                    }
                }
            }
        }
    }

    // Long-press QQ Action BottomSheet
    actionTarget?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { actionTarget = null },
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
                    text = target.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

                QQSheetActionRow(
                    icon = Icons.Rounded.PushPin(),
                    title = if (target.isPinned) "取消置顶" else "置顶会话",
                    onClick = {
                        when (target) {
                            is QQConversationItem.DirectMessage -> {
                                val nextPinned = !target.isPinned
                                navigationStore.setDmPinned(target.channel.id, nextPinned)
                                settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.setPinnedKey(
                                    settingsStore.qqPinnedConversationsJson,
                                    target.key,
                                    nextPinned
                                )
                            }
                            is QQConversationItem.GroupDm -> {
                                val nextPinned = !target.isPinned
                                navigationStore.setDmPinned(target.channel.id, nextPinned)
                                settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.setPinnedKey(
                                    settingsStore.qqPinnedConversationsJson,
                                    target.key,
                                    nextPinned
                                )
                            }
                            is QQConversationItem.ServerTextChannel -> {
                                settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.togglePinnedKey(
                                    settingsStore.qqPinnedConversationsJson,
                                    target.key
                                )
                            }
                            is QQConversationItem.ServerFolder -> {
                                settingsStore.qqPinnedConversationsJson = QQPinnedPrefs.togglePinnedKey(
                                    settingsStore.qqPinnedConversationsJson,
                                    target.key
                                )
                            }
                        }
                        actionTarget = null
                    }
                )

                QQSheetActionRow(
                    icon = Icons.Rounded.Check(),
                    title = "标为已读",
                    onClick = {
                        when (target) {
                            is QQConversationItem.DirectMessage -> readStateStore.markChannelRead(target.channel.id)
                            is QQConversationItem.GroupDm -> readStateStore.markChannelRead(target.channel.id)
                            is QQConversationItem.ServerTextChannel -> readStateStore.markChannelRead(target.channel.id)
                            is QQConversationItem.ServerFolder -> guildStore.markGuildAsRead(target.guild.id)
                        }
                        actionTarget = null
                    }
                )

                QQSheetActionRow(
                    icon = if (target.isMuted) Icons.Rounded.Notifications() else Icons.AutoMirrored.Filled.VolumeOff(),
                    title = if (target.isMuted) "关闭消息免打扰" else "消息免打扰",
                    onClick = {
                        when (target) {
                            is QQConversationItem.DirectMessage -> guildStore.toggleMuteChannel("@me", target.channel.id)
                            is QQConversationItem.GroupDm -> guildStore.toggleMuteChannel("@me", target.channel.id)
                            is QQConversationItem.ServerTextChannel -> guildStore.toggleMuteChannel(target.guild.id, target.channel.id)
                            is QQConversationItem.ServerFolder -> guildStore.toggleMuteGuild(target.guild.id)
                        }
                        actionTarget = null
                    }
                )

                when (target) {
                    is QQConversationItem.DirectMessage -> {
                        target.peer?.let { peer ->
                            QQSheetActionRow(
                                icon = Icons.Rounded.AccountCircle(),
                                title = "查看好友资料",
                                onClick = {
                                    actionTarget = null
                                    onOpenUserProfile(peer.id)
                                }
                            )
                        }
                    }
                    is QQConversationItem.ServerTextChannel -> {
                        QQSheetActionRow(
                            icon = Icons.Rounded.Folder(),
                            title = "查看该社区全部频道",
                            onClick = {
                                actionTarget = null
                                onOpenServerFolder(target.guild)
                            }
                        )
                        QQSheetActionRow(
                            icon = Icons.Rounded.Settings(),
                            title = "社区菜单与设置",
                            onClick = {
                                actionTarget = null
                                onOpenServerMenu(target.guild)
                            }
                        )
                    }
                    is QQConversationItem.ServerFolder -> {
                        QQSheetActionRow(
                            icon = Icons.Rounded.Settings(),
                            title = "服务器菜单与设置",
                            onClick = {
                                actionTarget = null
                                onOpenServerMenu(target.guild)
                            }
                        )
                    }
                    is QQConversationItem.GroupDm -> Unit
                }
            }
        }
    }
}

private enum class QQSwipeAnchor { Closed, Revealed }

/**
 * Classic QQ swipe-left action container (modeled on Compose Foundation AnchoredDraggable / compose-swipeBox):
 * Reveals [置顶] / [已读] / [免打扰] action tiles behind each conversation row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QQSwipeableConversationRow(
    item: QQConversationItem,
    isCurrentlyRevealed: Boolean,
    onRevealChanged: (Boolean) -> Unit,
    onTogglePin: () -> Unit,
    onMarkRead: () -> Unit,
    onToggleMute: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val palette = LocalQQPalette.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val revealWidthDp = 204.dp
    val revealWidthPx = with(density) { revealWidthDp.toPx() }

    val dragState = remember(item.key, revealWidthPx) {
        AnchoredDraggableState(
            initialValue = QQSwipeAnchor.Closed,
            anchors = DraggableAnchors {
                QQSwipeAnchor.Closed at 0f
                QQSwipeAnchor.Revealed at -revealWidthPx
            }
        )
    }

    LaunchedEffect(dragState.currentValue) {
        onRevealChanged(dragState.currentValue == QQSwipeAnchor.Revealed)
    }
    LaunchedEffect(isCurrentlyRevealed) {
        if (!isCurrentlyRevealed && dragState.currentValue == QQSwipeAnchor.Revealed) {
            dragState.animateTo(QQSwipeAnchor.Closed)
        }
    }

    val showActionTiles by remember(dragState) {
        derivedStateOf {
            val offset = dragState.offset
            (!offset.isNaN() && offset < -1f) || dragState.currentValue == QQSwipeAnchor.Revealed
        }
    }

    // Fixed 72.dp row height eliminates Compose IntrinsicSize.Min double-measure scroll jank!
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clipToBounds()
    ) {
        // Right-aligned QQ swipe action tiles (only composed when actively swiped/open)
        if (showActionTiles) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(revealWidthDp)
                    .fillMaxHeight()
            ) {
                QQSwipeTile(
                    label = if (item.isPinned) "取消置顶" else "置顶",
                    background = palette.brandBlue,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        scope.launch { dragState.animateTo(QQSwipeAnchor.Closed) }
                        onTogglePin()
                    }
                )
                QQSwipeTile(
                    label = "标已读",
                    background = Color(0xFFFF9F0A),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        scope.launch { dragState.animateTo(QQSwipeAnchor.Closed) }
                        onMarkRead()
                    }
                )
                QQSwipeTile(
                    label = if (item.isMuted) "提醒" else "免打扰",
                    background = Color(0xFF8E95A2),
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onClick = {
                        scope.launch { dragState.animateTo(QQSwipeAnchor.Closed) }
                        onToggleMute()
                    }
                )
            }
        }

        // Foreground draggable conversation row
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset {
                    val x = dragState.offset
                    IntOffset(if (x.isNaN()) 0 else x.roundToInt(), 0)
                }
                .anchoredDraggable(
                    state = dragState,
                    orientation = Orientation.Horizontal
                )
        ) {
            QQConversationRow(
                item = item,
                onClick = {
                    if (dragState.currentValue == QQSwipeAnchor.Revealed) {
                        scope.launch { dragState.animateTo(QQSwipeAnchor.Closed) }
                    } else {
                        onClick()
                    }
                },
                onLongClick = onLongClick
            )
        }
    }
}

@Composable
private fun QQSwipeTile(
    label: String,
    background: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QQConversationRow(
    item: QQConversationItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val palette = LocalQQPalette.current
    val rowBg = if (item.isPinned) palette.pinnedRowBackground else palette.cardBackground

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(rowBg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Avatar
            Box(modifier = Modifier.size(50.dp)) {
                when (item) {
                    is QQConversationItem.DirectMessage -> {
                        AvatarWithDecoration(
                            avatarUrl = item.avatarUrl,
                            decorationData = if (Settings.shared.showAvatarDecorations) item.peer?.avatar_decoration_data else null,
                            size = 50.dp
                        )
                        if (item.onlineStatus != "offline" && item.onlineStatus != "invisible") {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(rowBg)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(qqStatusColor(item.onlineStatus, palette))
                            )
                        }
                    }
                    is QQConversationItem.GroupDm -> {
                        if (item.avatarUrl != null) {
                            AsyncImage(
                                model = item.avatarUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(palette.brandBlueSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Groups(),
                                    contentDescription = null,
                                    tint = palette.brandBlue,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                    is QQConversationItem.ServerTextChannel -> {
                        if (item.avatarUrl != null) {
                            AsyncImage(
                                model = item.avatarUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .border(0.5.dp, palette.divider, CircleShape)
                            )
                        } else {
                            val initials = remember(item.guildName) {
                                item.guildName.split(" ").mapNotNull { it.firstOrNull() }.take(2).joinToString("")
                                    .ifBlank { item.guildName.take(2) }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(palette.serverTagBackground),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = initials,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.serverTagText,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(17.dp)
                                .clip(CircleShape)
                                .background(rowBg)
                                .padding(1.5.dp)
                                .clip(CircleShape)
                                .background(palette.brandBlue),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "#",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                lineHeight = 10.sp
                            )
                        }
                    }
                    is QQConversationItem.ServerFolder -> {
                        if (item.avatarUrl != null) {
                            AsyncImage(
                                model = item.avatarUrl,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .border(0.5.dp, palette.divider, CircleShape)
                            )
                        } else {
                            val initials = remember(item.title) {
                                item.title.split(" ").mapNotNull { it.firstOrNull() }.take(2).joinToString("")
                                    .ifBlank { item.title.take(2) }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .background(palette.serverTagBackground),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = initials,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.serverTagText,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                        }
                        // Tiny folder indicator on bottom-end of server avatar
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(17.dp)
                                .clip(CircleShape)
                                .background(rowBg)
                                .padding(1.5.dp)
                                .clip(CircleShape)
                                .background(palette.brandBlue),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Folder(),
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(10.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            // Middle: Title + Tag + Subtitle
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = item.title,
                            fontSize = 16.sp,
                            fontWeight = if (item.isUnread && !item.isMuted) FontWeight.SemiBold else FontWeight.Medium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (item is QQConversationItem.ServerTextChannel) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = palette.brandBlueSoft
                            ) {
                                Text(
                                    text = "#${item.channelDisplayName}",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.brandBlue,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        } else if (item is QQConversationItem.ServerFolder) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = palette.serverTagBackground
                            ) {
                                Text(
                                    text = "社区",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.serverTagText,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        } else if (item is QQConversationItem.GroupDm) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = palette.searchBarBackground
                            ) {
                                Text(
                                    text = "群聊",
                                    fontSize = 10.sp,
                                    color = palette.textSecondary,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(8.dp))

                    val timeLabel = remember(item.lastActivityMillis) {
                        formatQQListTime(item.lastActivityMillis)
                    }
                    if (timeLabel.isNotEmpty()) {
                        Text(
                            text = timeLabel,
                            fontSize = 11.sp,
                            color = palette.textTertiary
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (item.mentionPrefix != null) {
                        val subtitleAnnotated = remember(item.mentionPrefix, item.subtitle, palette.mentionHighlight, palette.textSecondary) {
                            buildAnnotatedString {
                                withStyle(SpanStyle(color = palette.mentionHighlight, fontWeight = FontWeight.SemiBold)) {
                                    append(item.mentionPrefix)
                                    append(" ")
                                }
                                withStyle(SpanStyle(color = palette.textSecondary)) {
                                    append(item.subtitle)
                                }
                            }
                        }
                        Text(
                            text = subtitleAnnotated,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Text(
                            text = item.subtitle,
                            fontSize = 13.sp,
                            color = palette.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(Modifier.width(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (item.isMuted) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeOff(),
                                contentDescription = "免打扰",
                                tint = palette.textTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        QQUnreadBadge(
                            mentionCount = item.mentionCount,
                            unreadCount = item.unreadCount,
                            isUnread = item.isUnread,
                            isMuted = item.isMuted
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            color = palette.divider,
            thickness = 0.5.dp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 78.dp)
        )
    }
}

@Composable
fun QQUnreadBadge(
    mentionCount: Int,
    unreadCount: Int,
    isUnread: Boolean,
    isMuted: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalQQPalette.current
    val displayNumber = when {
        !isMuted && unreadCount > 0 -> unreadCount
        isMuted && mentionCount > 0 -> maxOf(unreadCount, mentionCount)
        else -> 0
    }
    when {
        displayNumber > 0 -> {
            val text = if (displayNumber > 99) "99+" else displayNumber.toString()
            Box(
                modifier = modifier
                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isMuted && mentionCount == 0) palette.mutedBadgeGray else palette.unreadBadgeRed)
                    .padding(horizontal = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = text,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    lineHeight = 13.sp
                )
            }
        }
        isUnread -> {
            Box(
                modifier = modifier
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(if (isMuted) palette.mutedBadgeGray else palette.unreadBadgeRed)
            )
        }
    }
}

@Composable
private fun QQSheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.textPrimary,
            modifier = Modifier.size(21.dp)
        )
        Spacer(Modifier.width(14.dp))
        Text(
            text = title,
            fontSize = 15.sp,
            color = palette.textPrimary
        )
    }
}
