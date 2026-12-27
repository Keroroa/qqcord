package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import me.lampu.lampcord.shared.gateway.GatewayManager
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.ProfileCollectibles
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.settings.ThemeMode
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.AboutContent
import me.lampu.lampcord.shared.ui.LoginScreen
import me.lampu.lampcord.shared.ui.SettingsScreen
import me.lampu.lampcord.shared.ui.components.*
import me.lampu.lampcord.shared.ui.components.chat.ChannelSettingsScreen
import me.lampu.lampcord.shared.ui.components.chat.PinnedMessagesScreen
import me.lampu.lampcord.shared.ui.components.chat.SearchScreen
import me.lampu.lampcord.shared.ui.components.guilds.AddServerPage
import me.lampu.lampcord.shared.ui.components.guilds.ChannelsAndRoles
import me.lampu.lampcord.shared.ui.components.guilds.ServerBottomSheet
import me.lampu.lampcord.shared.ui.components.guilds.ServerSettings
import me.lampu.lampcord.shared.ui.components.profiles.*
import me.lampu.lampcord.shared.ui.components.settings.SettingsSubScreen
import me.lampu.lampcord.shared.ui.components.sheet.*
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.ui.navigation.Screen
import me.lampu.lampcord.shared.ui.settings.*
import org.koin.compose.koinInject

private enum class QQBottomTab(val label: String) {
    MESSAGES("消息"),
    CONTACTS("联系人"),
    DYNAMIC("动态")
}

private sealed class QQPage {
    data object RootTabs : QQPage()
    data class ServerFolder(val guild: Guild) : QQPage()
    data class Chat(val channelId: String, val guildId: String?) : QQPage()
    data object GlobalSearch : QQPage()
    data object ChannelSearch : QQPage()
    data object AddFriend : QQPage()
    data object AddServer : QQPage()
    data object OwnProfile : QQPage()
    data object Pins : QQPage()
    data object ServerSettingsPage : QQPage()
    data object ChannelSettingsPage : QQPage()
    data object ChannelsAndRolesPage : QQPage()
    data class SettingsPage(val sub: Screen = Screen.Settings) : QQPage()
}

/**
 * NTQQ (QQ 9.x) Mobile Baseplate:
 * Drop-in replacement for MobileBaseplate when settingsStore.qqUiEnabled is true.
 * Preserves 100% of Lampcord's Discord gateway, auth, stores, pickers, profile cards, and settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQMobileBaseplate(
    navigationStore: NavigationStore = koinInject(),
    profileStore: ProfileStore = koinInject(),
    userStore: UserStore = koinInject(),
    voiceStore: VoiceStore = koinInject(),
    onExitApp: () -> Unit = {}
) {
    val sheetState = rememberKeyboardSheetState()
    val sheetProgress by sheetState.progress
    val portal = remember { CustomKeyboardPortal() }
    val (minimum, maximum) = rememberKeyboardSheetDetents(navigationStore.isChatInputFocused)
    val geometry = remember(minimum, maximum) { CustomKeyboardGeometry(minimum, maximum) }

    CompositionLocalProvider(
        LocalCustomKeyboardSheetState provides sheetState,
        LocalCustomKeyboardPortal provides portal,
        LocalCustomKeyboardGeometry provides geometry
    ) {
        QQMobileBaseplateRoot(
            navigationStore = navigationStore,
            profileStore = profileStore,
            userStore = userStore,
            voiceStore = voiceStore,
            onExitApp = onExitApp,
            onCloseCustomPicker = {
                sheetState.collapse()
                navigationStore.closeCustomKeyboardPicker()
            }
        )

        if (navigationStore.isCustomKeyboardPickerVisible) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.BottomCenter
            ) {
                if (sheetProgress > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                MaterialTheme.colorScheme.scrim.copy(
                                    alpha = KeyboardSheetPolicy.backdropAlpha(sheetProgress)
                                )
                            )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { sheetState.collapse() }
                    )
                }
                DraggableKeyboardSheet(
                    modifier = Modifier.align(Alignment.BottomCenter),
                    state = sheetState,
                    peekHeight = geometry.minimum,
                    expandedHeight = geometry.maximum,
                    onBackdropClick = { sheetState.collapse() }
                ) { expanded ->
                    portal.content?.invoke(expanded)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QQMobileBaseplateRoot(
    navigationStore: NavigationStore,
    profileStore: ProfileStore,
    userStore: UserStore,
    voiceStore: VoiceStore,
    onExitApp: () -> Unit,
    onCloseCustomPicker: () -> Unit,
) {
    val palette = LocalQQPalette.current
    val presenceStore: PresenceStore = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val sessionManager: SessionManager = koinInject()
    val gatewayManager: GatewayManager = koinInject()
    val guildStore: GuildStore = koinInject()
    val readStateStore: ReadStateStore = koinInject()
    val relationshipStore: RelationshipStore = koinInject()
    val messageStore: MessageStore = koinInject()
    val channelNavigator: ChannelNavigator = koinInject()

    val currentUser by userStore.currentUser.collectAsState()
    val guilds by guildStore.guilds.collectAsState()
    val privateChannels by guildStore.privateChannels.collectAsState()
    val allChannels by guildStore.allGuildChannels.collectAsState()
    val channelBadges by readStateStore.badges.collectAsState()
    val guildBadges by readStateStore.guildBadges.collectAsState()
    val relationships by relationshipStore.relationships.collectAsState()

    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    var selectedTab by remember { mutableStateOf(QQBottomTab.MESSAGES) }
    var jumpUnreadSignal by remember { mutableIntStateOf(0) }
    val pageStack = remember { mutableStateListOf<QQPage>(QQPage.RootTabs) }
    val currentPage = pageStack.lastOrNull() ?: QQPage.RootTabs

    var showUserStatusSheet by remember { mutableStateOf(false) }
    var showAccountSwitcherSheet by remember { mutableStateOf(false) }
    var showCustomStatusDialog by remember { mutableStateOf(false) }
    var showAddAccountDialog by remember { mutableStateOf(false) }
    var addAccountInitialLogin by remember { mutableStateOf("") }
    var reauthAccountName by remember { mutableStateOf("") }

    fun pushPage(page: QQPage) {
        if (pageStack.lastOrNull() != page) {
            pageStack.add(page)
        }
    }

    fun popPage() {
        if (pageStack.size > 1) {
            val popped = pageStack.removeLastOrNull()
            if (popped is QQPage.Chat) {
                onCloseCustomPicker()
                navigationStore.selectedThread = null
                // If popping Chat B reveals Chat A beneath it, re-select A so Chat A never displays B's messages
                val revealed = pageStack.lastOrNull()
                if (revealed is QQPage.Chat && navigationStore.selectedChannel?.id != revealed.channelId) {
                    navigationStore.selectChannelById(revealed.channelId, explicitlySelected = false)
                }
            }
            if (popped is QQPage.SettingsPage && pageStack.none { it is QQPage.SettingsPage }) {
                navigationStore.isSettingsVisible = false
            }
            if (popped is QQPage.ChannelSearch) {
                navigationStore.isSearchVisible = false
            }
            if (popped is QQPage.Pins) {
                navigationStore.isPinsVisible = false
            }
            if (popped is QQPage.ServerSettingsPage) {
                navigationStore.isServerSettingsVisible = false
            }
            if (popped is QQPage.ChannelSettingsPage) {
                navigationStore.closeChannelSettings()
            }
            if (popped is QQPage.ChannelsAndRolesPage) {
                navigationStore.closeOnboarding(dismissed = true)
                navigationStore.isChannelsAndRolesVisible = false
            }
        }
    }

    fun openDmChannel(channel: Channel) {
        navigationStore.selectedGuild = null
        navigationStore.isFavoritesSelected = false
        navigationStore.selectChannel(channel, explicitlySelected = true)
        pushPage(QQPage.Chat(channel.id, null))
    }

    fun openGuildChannel(guild: Guild, channel: Channel) {
        if (navigationStore.selectedGuild?.id != guild.id) {
            navigationStore.selectGuild(guild, targetChannelId = channel.id) {
                gatewayManager.sendSubscription(it)
            }
        } else {
            navigationStore.selectChannel(channel, explicitlySelected = true)
        }
        pushPage(QQPage.Chat(channel.id, guild.id))
    }

    fun openServerFolder(guild: Guild) {
        // Do NOT mutate navigationStore.selectedGuild directly here; otherwise openGuildChannel
        // skips navigationStore.selectGuild(...) (leaving slash commands & member permissions unloaded).
        gatewayManager.sendSubscription(guild.id)
        pushPage(QQPage.ServerFolder(guild))
    }

    // Bridge external NavigationStore triggers (notifications, deep links, profile card message clicks)
    LaunchedEffect(Unit) {
        navigationStore.focusChatRequest.collect {
            navigationStore.consumeFocusChatRequest()
            val ch = navigationStore.selectedChannel ?: return@collect
            profileStore.selectedProfile = null
            profileStore.isProfileExpanded = false
            profileStore.isProfileLoading = false
            val gId = ch.guild_id ?: navigationStore.selectedGuild?.id
            val top = pageStack.lastOrNull()
            if (top !is QQPage.Chat || top.channelId != ch.id) {
                pushPage(QQPage.Chat(ch.id, gId))
            }
        }
    }
    LaunchedEffect(navigationStore.isSettingsVisible) {
        if (navigationStore.isSettingsVisible && currentPage !is QQPage.SettingsPage) {
            pushPage(QQPage.SettingsPage(Screen.Settings))
        }
    }
    LaunchedEffect(navigationStore.isSearchVisible) {
        if (navigationStore.isSearchVisible && currentPage !is QQPage.ChannelSearch) {
            pushPage(QQPage.ChannelSearch)
        }
    }
    LaunchedEffect(navigationStore.isPinsVisible) {
        if (navigationStore.isPinsVisible && currentPage !is QQPage.Pins) {
            pushPage(QQPage.Pins)
        }
    }
    LaunchedEffect(navigationStore.isServerSettingsVisible) {
        if (navigationStore.isServerSettingsVisible && currentPage !is QQPage.ServerSettingsPage) {
            pushPage(QQPage.ServerSettingsPage)
        }
    }
    LaunchedEffect(navigationStore.channelSettingsChannel) {
        if (navigationStore.channelSettingsChannel != null && currentPage !is QQPage.ChannelSettingsPage) {
            pushPage(QQPage.ChannelSettingsPage)
        }
    }
    LaunchedEffect(navigationStore.isChannelsAndRolesVisible) {
        if (navigationStore.isChannelsAndRolesVisible && currentPage !is QQPage.ChannelsAndRolesPage) {
            pushPage(QQPage.ChannelsAndRolesPage)
        }
    }
    LaunchedEffect(currentUser?.id) {
        profileStore.preloadOwnProfile(currentUser?.id)
    }

    // Aggregate unread CHAT message counts for QQ bottom tab (exclude spam/muted DMs and Announcement channels)
    val userGuildSettingsStore: UserGuildSettingsStore = koinInject()
    val userGuildSettings by userGuildSettingsStore.userGuildSettings.collectAsState()
    val totalMessageBadge = remember(privateChannels, allChannels, channelBadges, userGuildSettings) {
        val dmCount = privateChannels.sumOf { ch ->
            if (ch.is_message_request == true || ch.is_spam == true) return@sumOf 0
            if (userGuildSettingsStore.isChannelMuted(null, ch.id)) return@sumOf 0
            val b = channelBadges[ch.id]
            when {
                b == null -> 0
                b.unreadCount > 0 -> b.unreadCount
                b.unread -> 1
                else -> 0
            }
        }
        val guildChatCount = allChannels.values.sumOf { ch ->
            val gid = ch.guild_id ?: return@sumOf 0
            if (isQQAnnouncementOrNonChatChannel(ch)) return@sumOf 0
            if (userGuildSettingsStore.isGuildMuted(gid) || userGuildSettingsStore.isChannelMuted(gid, ch.id)) return@sumOf 0
            val b = channelBadges[ch.id] ?: return@sumOf 0
            b.unreadCount
        }
        dmCount + guildChatCount
    }
    val hasAnyUnread = remember(privateChannels, allChannels, channelBadges, userGuildSettings) {
        privateChannels.any { ch ->
            ch.is_message_request != true && ch.is_spam != true &&
                !userGuildSettingsStore.isChannelMuted(null, ch.id) &&
                channelBadges[ch.id]?.let { it.unread || it.unreadCount > 0 } == true
        } || allChannels.values.any { ch ->
            val gid = ch.guild_id ?: return@any false
            !isQQAnnouncementOrNonChatChannel(ch) &&
                !userGuildSettingsStore.isGuildMuted(gid) &&
                !userGuildSettingsStore.isChannelMuted(gid, ch.id) &&
                channelBadges[ch.id]?.let { it.unread || it.unreadCount > 0 } == true
        }
    }
    val incomingFriendCount = remember(relationships) {
        relationships.count { it.type == 3 }
    }
    val replyLaterCount = QQReplyLaterStore.items.size

    // Restore last visited chat page when switching accounts (survives MainScreen Connected(epoch) rebuilds)
    var sessionSnapshotReady by remember(currentUser?.id) { mutableStateOf(false) }
    LaunchedEffect(currentUser?.id, allChannels.size, privateChannels.size) {
        val uid = currentUser?.id ?: return@LaunchedEffect
        if (allChannels.isEmpty() && privateChannels.isEmpty()) return@LaunchedEffect
        if (!sessionSnapshotReady) {
            val shouldRestore = QQAccountSnapshotStore.consumeShouldRestoreOnSwitch(uid)
            if (shouldRestore && pageStack.size == 1 && pageStack.lastOrNull() == QQPage.RootTabs) {
                val snap = QQAccountSnapshotStore.get(uid)
                val savedChId = snap?.lastChannelId
                if (!savedChId.isNullOrBlank()) {
                    val dm = privateChannels.firstOrNull { it.id == savedChId }
                    val gch = allChannels[savedChId]
                    val targetGuild = (snap.lastGuildId ?: gch?.guild_id)?.let { gid -> guilds.firstOrNull { it.id == gid } }
                    when {
                        dm != null -> openDmChannel(dm)
                        gch != null && targetGuild != null -> openGuildChannel(targetGuild, gch)
                    }
                }
            }
            sessionSnapshotReady = true
        }
    }

    // Continuously save lightweight unread + last-chat snapshot only after READY populates channels
    LaunchedEffect(sessionSnapshotReady, currentUser?.id, totalMessageBadge, currentPage, allChannels, privateChannels) {
        val uid = currentUser?.id ?: return@LaunchedEffect
        if (!sessionSnapshotReady) return@LaunchedEffect
        val chatPage = currentPage as? QQPage.Chat
        val lastChId = chatPage?.channelId
        val lastGId = chatPage?.guildId
        val lastLabel = if (chatPage != null) {
            val ch = allChannels[chatPage.channelId] ?: privateChannels.firstOrNull { it.id == chatPage.channelId }
            when {
                ch == null -> null
                ch.guild_id != null -> "#${me.lampu.lampcord.shared.utils.CleanUtils.cleanChannelName(ch.name ?: "频道")}"
                ch.type == 3 -> ch.name?.takeIf { it.isNotBlank() } ?: "群聊"
                else -> ch.recipients?.firstOrNull { it.id != uid }?.let { it.global_name ?: it.username } ?: "私聊"
            }
        } else null
        QQAccountSnapshotStore.record(
            accountId = uid,
            unreadCount = totalMessageBadge,
            lastChannelId = lastChId,
            lastGuildId = lastGId,
            lastChannelLabel = lastLabel,
            clearLastChannel = (currentPage == QQPage.RootTabs)
        )
    }

    // System back handling
    PlatformRootBackHandler(
        enabled = true,
        onBack = {
            when {
                drawerState.isOpen -> {
                    scope.launch { drawerState.close() }
                    true
                }
                navigationStore.isAttachmentViewerVisible -> {
                    navigationStore.closeAttachmentViewer()
                    true
                }
                navigationStore.isCustomKeyboardPickerVisible -> {
                    onCloseCustomPicker()
                    true
                }
                profileStore.selectedProfile != null || profileStore.isProfileLoading -> {
                    profileStore.selectedProfile = null
                    profileStore.isProfileExpanded = false
                    profileStore.isProfileLoading = false
                    true
                }
                navigationStore.isServerMenuVisible -> {
                    navigationStore.isServerMenuVisible = false
                    true
                }
                navigationStore.isThreadPanelVisible -> {
                    navigationStore.isThreadPanelVisible = false
                    true
                }
                pageStack.size > 1 -> {
                    popPage()
                    true
                }
                selectedTab != QQBottomTab.MESSAGES -> {
                    selectedTab = QQBottomTab.MESSAGES
                    true
                }
                else -> false
            }
        },
        onExit = onExitApp
    )

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = currentPage is QQPage.RootTabs,
        drawerContent = {
            QQProfileDrawerContent(
                currentUser = currentUser,
                presenceStore = presenceStore,
                settingsStore = settingsStore,
                onCloseDrawer = { scope.launch { drawerState.close() } },
                onOpenProfile = { pushPage(QQPage.OwnProfile) },
                onOpenAccountSwitcher = { showAccountSwitcherSheet = true },
                onOpenStatusPicker = { showUserStatusSheet = true },
                onOpenCustomStatus = { showCustomStatusDialog = true },
                onOpenSettings = {
                    navigationStore.isSettingsVisible = true
                    pushPage(QQPage.SettingsPage(Screen.Settings))
                },
                onOpenAppearanceSettings = {
                    pushPage(QQPage.SettingsPage(Screen.AppearanceSettings))
                },
                onOpenAiTranslateSettings = {
                    pushPage(QQPage.SettingsPage(Screen.AiTranslationSettings))
                },
                onOpenClashAccelerator = {
                    pushPage(QQPage.SettingsPage(Screen.ClashAccelerator))
                },
                onOpenQrScan = {
                    pushPage(QQPage.SettingsPage(Screen.QrScanSettings))
                },
                onToggleDarkMode = {
                    val isCurrentlyDark = palette.isDark
                    settingsStore.themeMode = if (isCurrentlyDark) ThemeMode.LIGHT else ThemeMode.DARK
                },
                onSwitchToDiscordUi = {
                    settingsStore.qqUiEnabled = false
                }
            )
        }
    ) {
        val edgeBackDensity = LocalDensity.current
        val edgeBackHaptic = LocalHapticFeedback.current
        val edgeBackZonePx = with(edgeBackDensity) { 28.dp.toPx() }
        val edgeBackThresholdPx = with(edgeBackDensity) { 72.dp.toPx() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.pageBackground)
                .pointerInput(pageStack.size) {
                    if (pageStack.size <= 1) return@pointerInput
                    var startedInEdge = false
                    var dragAccumX = 0f
                    var poppedThisGesture = false
                    detectHorizontalDragGestures(
                        onDragStart = { startOffset ->
                            startedInEdge = startOffset.x <= edgeBackZonePx
                            dragAccumX = 0f
                            poppedThisGesture = false
                        },
                        onDragEnd = {
                            startedInEdge = false
                            dragAccumX = 0f
                            poppedThisGesture = false
                        },
                        onDragCancel = {
                            startedInEdge = false
                            dragAccumX = 0f
                            poppedThisGesture = false
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            if (!startedInEdge || poppedThisGesture) return@detectHorizontalDragGestures
                            dragAccumX += dragAmount
                            if (dragAccumX >= edgeBackThresholdPx) {
                                poppedThisGesture = true
                                edgeBackHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                popPage()
                            }
                        }
                    )
                }
        ) {
            AnimatedContent(
                targetState = currentPage,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "QQPageTransition"
            ) { page ->
                when (page) {
                    QQPage.RootTabs -> {
                        Scaffold(
                            contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            containerColor = palette.pageBackground,
                            bottomBar = {
                                QQBottomNavigationBar(
                                    selectedTab = selectedTab,
                                    messageBadgeCount = totalMessageBadge,
                                    hasUnreadDot = hasAnyUnread,
                                    contactsBadgeCount = incomingFriendCount,
                                    dynamicBadgeCount = replyLaterCount,
                                    onSelectTab = { tab ->
                                        if (tab == QQBottomTab.MESSAGES && selectedTab == QQBottomTab.MESSAGES) {
                                            jumpUnreadSignal++
                                        } else {
                                            selectedTab = tab
                                        }
                                    }
                                )
                            }
                        ) { innerPadding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(bottom = innerPadding.calculateBottomPadding())
                            ) {
                                when (selectedTab) {
                                    QQBottomTab.MESSAGES -> QQMessagesTab(
                                        onOpenDrawer = { scope.launch { drawerState.open() } },
                                        onOpenStatusSheet = { showUserStatusSheet = true },
                                        onOpenAccountSwitcher = { showAccountSwitcherSheet = true },
                                        onOpenSearch = { pushPage(QQPage.GlobalSearch) },
                                        onOpenAddFriend = { pushPage(QQPage.AddFriend) },
                                        onOpenJoinServer = { pushPage(QQPage.AddServer) },
                                        onOpenDmChannel = ::openDmChannel,
                                        onOpenGuildChannel = ::openGuildChannel,
                                        onOpenServerFolder = ::openServerFolder,
                                        onOpenServerMenu = { g ->
                                            navigationStore.selectedGuild = g
                                            navigationStore.isServerMenuVisible = true
                                        },
                                        onOpenUserProfile = { uid -> profileStore.showProfile(uid) },
                                        jumpUnreadSignal = jumpUnreadSignal
                                    )
                                    QQBottomTab.CONTACTS -> QQContactsTab(
                                        onOpenDrawer = { scope.launch { drawerState.open() } },
                                        onOpenSearch = { pushPage(QQPage.GlobalSearch) },
                                        onOpenAddFriend = { pushPage(QQPage.AddFriend) },
                                        onOpenDmUser = { uid -> navigationStore.openDm(uid) },
                                        onOpenDmChannel = ::openDmChannel,
                                        onOpenServerFolder = ::openServerFolder,
                                        onOpenUserProfile = { uid -> profileStore.showProfile(uid) }
                                    )
                                    QQBottomTab.DYNAMIC -> QQDynamicTab(
                                        onOpenDrawer = { scope.launch { drawerState.open() } },
                                        onOpenSearch = { pushPage(QQPage.GlobalSearch) },
                                        onOpenSettings = {
                                            navigationStore.isSettingsVisible = true
                                            pushPage(QQPage.SettingsPage(Screen.Settings))
                                        },
                                        onJumpToMention = { msg, chan, guild ->
                                            if (chan != null) {
                                                if (guild != null) {
                                                    openGuildChannel(guild, chan)
                                                } else {
                                                    openDmChannel(chan)
                                                }
                                                messageStore.jumpToMessage(chan.id, msg.id)
                                            } else {
                                                channelNavigator.navigateToChannel(msg.channel_id, msg.guild_id)
                                                messageStore.jumpToMessage(msg.channel_id, msg.id)
                                            }
                                        },
                                        onOpenChannel = { ch, guild ->
                                            if (guild != null) openGuildChannel(guild, ch) else openDmChannel(ch)
                                        },
                                        onJumpToReplyLater = { todo ->
                                            val ch = allChannels[todo.channelId] ?: privateChannels.firstOrNull { it.id == todo.channelId }
                                            val g = (todo.guildId ?: ch?.guild_id)?.let { gid -> guilds.firstOrNull { it.id == gid } }
                                            if (ch != null) {
                                                if (g != null) openGuildChannel(g, ch) else openDmChannel(ch)
                                                messageStore.jumpToMessage(ch.id, todo.messageId)
                                            } else {
                                                channelNavigator.navigateToChannel(todo.channelId, todo.guildId)
                                                messageStore.jumpToMessage(todo.channelId, todo.messageId)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }

                    is QQPage.ServerFolder -> {
                        QQServerFolderScreen(
                            guild = page.guild,
                            onBack = ::popPage,
                            onSelectChannel = { ch -> openGuildChannel(page.guild, ch) },
                            onOpenServerMenu = { g ->
                                navigationStore.selectedGuild = g
                                navigationStore.isServerMenuVisible = true
                            },
                            onOpenSearch = {
                                navigationStore.selectedGuild = page.guild
                                navigationStore.searchScopeToChannel = false
                                navigationStore.isSearchVisible = true
                            }
                        )
                    }

                    is QQPage.Chat -> {
                        val resolvedChannel = allChannels[page.channelId]
                            ?: privateChannels.firstOrNull { it.id == page.channelId }
                            ?: navigationStore.selectedChannel
                        val resolvedGuild = (page.guildId ?: resolvedChannel?.guild_id)?.let { gid ->
                            guilds.firstOrNull { it.id == gid } ?: navigationStore.selectedGuild
                        }
                        if (resolvedChannel != null) {
                            QQChatScreen(
                                channel = resolvedChannel,
                                guild = resolvedGuild,
                                totalUnreadBadge = totalMessageBadge,
                                onBack = ::popPage,
                                onOpenSearch = {
                                    navigationStore.searchScopeToChannel = true
                                    navigationStore.isSearchVisible = true
                                },
                                onSwitchGuildChannel = { g, ch ->
                                    onCloseCustomPicker()
                                    navigationStore.selectedThread = null
                                    navigationStore.selectedGuild = g
                                    navigationStore.selectChannel(ch, explicitlySelected = true)
                                    val nextChat = QQPage.Chat(channelId = ch.id, guildId = g.id)
                                    if (pageStack.lastOrNull() is QQPage.Chat) {
                                        pageStack[pageStack.lastIndex] = nextChat
                                    } else {
                                        pushPage(nextChat)
                                    }
                                }
                            )
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                ContainedLoadingIndicator()
                            }
                        }
                    }

                    QQPage.GlobalSearch -> {
                        PlatformBackHandler(onBack = ::popPage)
                        GlobalSearchScreen(onDismiss = ::popPage)
                    }

                    QQPage.ChannelSearch -> {
                        PlatformBackHandler(onBack = ::popPage)
                        SearchScreen(onDismiss = {
                            navigationStore.isSearchVisible = false
                            popPage()
                        })
                    }

                    QQPage.AddFriend -> {
                        PlatformBackHandler(onBack = ::popPage)
                        SettingsSubScreen(title = "添加好友", onNavigateBack = ::popPage) {
                            AddFriendUI()
                        }
                    }

                    QQPage.AddServer -> {
                        PlatformBackHandler(onBack = ::popPage)
                        AddServerPage(
                            onBack = ::popPage,
                            onJoined = { guild ->
                                guildStore.joinCompleted(guild)
                                popPage()
                                openServerFolder(guild)
                            }
                        )
                    }

                    QQPage.OwnProfile -> {
                        PlatformBackHandler(onBack = ::popPage)
                        val profile = profileStore.ownProfile?.takeIf { it.user.id == currentUser?.id }
                        LaunchedEffect(currentUser?.id, profile) {
                            if (currentUser?.id != null && profile == null) {
                                profileStore.preloadOwnProfile(currentUser!!.id)
                            }
                        }
                        Box(Modifier.fillMaxSize().statusBarsPadding()) {
                            if (profile != null) {
                                ProfileCard(
                                    profile = profile,
                                    modifier = Modifier.fillMaxSize(),
                                    isExpanded = true,
                                    fillAvailableHeight = true,
                                    showBorder = false,
                                    showFrameArt = false,
                                    showMemberSince = true,
                                    onClose = ::popPage
                                )
                            } else {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    ContainedLoadingIndicator()
                                }
                            }
                        }
                    }

                    QQPage.Pins -> {
                        PlatformBackHandler(onBack = ::popPage)
                        PinnedMessagesScreen(onDismiss = {
                            navigationStore.isPinsVisible = false
                            popPage()
                        })
                    }

                    QQPage.ServerSettingsPage -> {
                        PlatformBackHandler(onBack = ::popPage)
                        ServerSettings(onDismiss = {
                            navigationStore.isServerSettingsVisible = false
                            popPage()
                        })
                    }

                    QQPage.ChannelSettingsPage -> {
                        PlatformBackHandler(onBack = ::popPage)
                        ChannelSettingsScreen(onDismiss = {
                            navigationStore.closeChannelSettings()
                            popPage()
                        })
                    }

                    QQPage.ChannelsAndRolesPage -> {
                        PlatformBackHandler(onBack = ::popPage)
                        SettingsSubScreen(title = "频道与身份组", onNavigateBack = {
                            navigationStore.closeOnboarding(dismissed = true)
                            navigationStore.isChannelsAndRolesVisible = false
                            popPage()
                        }) {
                            ChannelsAndRoles()
                        }
                    }

                    is QQPage.SettingsPage -> {
                        PlatformBackHandler(onBack = ::popPage)
                        QQSettingsRouter(
                            screen = page.sub,
                            onNavigate = { next -> pushPage(QQPage.SettingsPage(next)) },
                            onBack = ::popPage
                        )
                    }
                }
            }

            // Global Overlays (Thread panel, AttachmentViewer, Profile Sheet, Status Sheet, Server Sheet, Snackbar)
            if (navigationStore.isThreadPanelVisible) {
                Surface(
                    modifier = Modifier.fillMaxSize().zIndex(10f).statusBarsPadding(),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    ThreadPanel(onDismiss = { navigationStore.isThreadPanelVisible = false })
                }
            }

            if (navigationStore.isAttachmentViewerVisible) {
                AttachmentViewer(
                    items = navigationStore.attachmentViewerItems,
                    selectedIndex = navigationStore.attachmentViewerIndex,
                    onIndexChange = { navigationStore.attachmentViewerIndex = it },
                    onDismiss = { navigationStore.closeAttachmentViewer() }
                )
            }

            if (profileStore.isProfileLoading || profileStore.selectedProfile != null) {
                val sheetState = rememberDiscordSheetState()
                DiscordBottomSheet(
                    fillHeight = true,
                    fullBleed = true,
                    dragHandle = {},
                    onDismissRequest = {
                        profileStore.selectedProfile = null
                        profileStore.isProfileExpanded = false
                        profileStore.isProfileLoading = false
                    },
                    sheetState = sheetState,
                ) {
                    val p = profileStore.selectedProfile
                    val cardShape = RoundedCornerShape(topStart = DiscordSheetCornerRadius, topEnd = DiscordSheetCornerRadius)
                    Box(Modifier.fillMaxSize()) {
                        val cardLayout = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxHeight(0.88f)
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                        Box(
                            modifier = cardLayout
                                .clip(cardShape)
                                .background(MaterialTheme.colorScheme.surface)
                        ) {
                            if (p != null) {
                                ProfileCard(
                                    profile = p,
                                    modifier = Modifier.fillMaxSize(),
                                    showBorder = false,
                                    isExpanded = true,
                                    fillAvailableHeight = true,
                                    showBoardTab = true,
                                    showFrameArt = false,
                                    onExpand = null,
                                    onDismiss = {
                                        profileStore.selectedProfile = null
                                        profileStore.isProfileExpanded = false
                                        profileStore.isProfileLoading = false
                                    }
                                )
                            } else {
                                ProfileCardSkeleton(
                                    modifier = Modifier.fillMaxSize(),
                                    isExpanded = true,
                                    fillAvailableHeight = true
                                )
                            }
                        }
                    }
                }
            }

            if (showUserStatusSheet) {
                UserStatusBottomSheet(
                    onDismiss = { showUserStatusSheet = false },
                    onSwitchAccount = { account -> sessionManager.switchToAccount(account.user.id) },
                    onSetCustomStatus = { showCustomStatusDialog = true },
                    onAddAccount = {
                        addAccountInitialLogin = ""
                        reauthAccountName = ""
                        showAddAccountDialog = true
                    },
                    onOpenAccountSwitcher = { showAccountSwitcherSheet = true }
                )
            }

            if (showAccountSwitcherSheet) {
                QQAccountSwitcherSheet(
                    onDismiss = { showAccountSwitcherSheet = false },
                    onAddAccount = {
                        addAccountInitialLogin = ""
                        reauthAccountName = ""
                        showAddAccountDialog = true
                    },
                    onReauthAccount = { expiredAcc ->
                        // Discord /auth/login accepts email or phone (not username)
                        addAccountInitialLogin = expiredAcc.user.email?.takeIf { it.isNotBlank() }.orEmpty()
                        reauthAccountName = expiredAcc.user.global_name?.takeIf { it.isNotBlank() }
                            ?: expiredAcc.user.username.orEmpty()
                        showAddAccountDialog = true
                    },
                    showSignOutAction = true
                )
            }

            if (showCustomStatusDialog) {
                CustomStatusDialog(
                    initialText = settingsStore.userSettings?.custom_status?.text ?: "",
                    onDismiss = { showCustomStatusDialog = false },
                    onSave = { text ->
                        scope.launch {
                            presenceStore.updateCustomStatus(text.ifBlank { null })
                            showCustomStatusDialog = false
                        }
                    }
                )
            }

            if (showAddAccountDialog) {
                androidx.compose.ui.window.Dialog(
                    onDismissRequest = { showAddAccountDialog = false },
                    properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                        LoginScreen(
                            onBack = { showAddAccountDialog = false },
                            isAddAccountMode = true,
                            initialLogin = addAccountInitialLogin,
                            reauthAccountName = reauthAccountName,
                            onLoginSuccess = { showAddAccountDialog = false }
                        )
                    }
                }
            }

            if (navigationStore.isServerMenuVisible) {
                navigationStore.selectedGuild?.let { guild ->
                    val sheetState = rememberDiscordSheetState()
                    ServerBottomSheet(
                        guild = guild,
                        onDismiss = { navigationStore.isServerMenuVisible = false },
                        sheetState = sheetState
                    )
                }
            }

            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.BottomCenter
            ) {
                GlobalSnackbarHost(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 72.dp)
                )
            }
        }
    }
}

@Composable
private fun QQBottomNavigationBar(
    selectedTab: QQBottomTab,
    messageBadgeCount: Int,
    hasUnreadDot: Boolean,
    contactsBadgeCount: Int,
    dynamicBadgeCount: Int = 0,
    onSelectTab: (QQBottomTab) -> Unit,
) {
    val palette = LocalQQPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.bottomBarBackground)
            .navigationBarsPadding()
    ) {
        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QQBottomTab.entries.forEach { tab ->
                val selected = selectedTab == tab
                val tint = if (selected) palette.brandBlue else palette.textSecondary
                val icon = when (tab) {
                    QQBottomTab.MESSAGES -> if (selected) Icons.Filled.ChatBubble() else Icons.Rounded.ChatBubble()
                    QQBottomTab.CONTACTS -> if (selected) Icons.Filled.Group() else Icons.Rounded.Group()
                    QQBottomTab.DYNAMIC -> if (selected) Icons.Filled.AutoAwesome() else Icons.Rounded.AutoAwesome()
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelectTab(tab) }
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = icon,
                            contentDescription = tab.label,
                            tint = tint,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp).size(24.dp)
                        )
                        if (tab == QQBottomTab.MESSAGES) {
                            if (messageBadgeCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = 2.dp, y = (-2).dp)
                                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(palette.unreadBadgeRed)
                                        .padding(horizontal = 4.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (messageBadgeCount > 99) "99+" else messageBadgeCount.toString(),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        lineHeight = 12.sp
                                    )
                                }
                            } else if (hasUnreadDot) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = (-1).dp, y = 1.dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(palette.unreadBadgeRed)
                                )
                            }
                        } else if (tab == QQBottomTab.CONTACTS && contactsBadgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .offset(x = 2.dp, y = (-2).dp)
                                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.unreadBadgeRed)
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (contactsBadgeCount > 99) "99+" else contactsBadgeCount.toString(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    lineHeight = 12.sp
                                )
                            }
                        } else if (tab == QQBottomTab.DYNAMIC && dynamicBadgeCount > 0) {
                            Box(
                                modifier = Modifier
                                    .offset(x = 2.dp, y = (-2).dp)
                                    .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(palette.brandBlue)
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (dynamicBadgeCount > 99) "99+" else dynamicBadgeCount.toString(),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    lineHeight = 12.sp
                                )
                            }
                        }
                    }
                    Text(
                        text = tab.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = tint
                    )
                }
            }
        }
    }
}

@Composable
private fun QQSettingsRouter(
    screen: Screen,
    onNavigate: (Screen) -> Unit,
    onBack: () -> Unit,
) {
    when (screen) {
        Screen.Settings -> SettingsScreen(
            onNavigateToAccount = { onNavigate(Screen.AccountSettings) },
            onNavigateToProfiles = { onNavigate(Screen.ProfilesSettings) },
            onNavigateToPrivacy = { onNavigate(Screen.PrivacySettings) },
            onNavigateToConnections = { onNavigate(Screen.ConnectionsSettings) },
            onNavigateToQrScan = { onNavigate(Screen.QrScanSettings) },
            onNavigateToDevices = { onNavigate(Screen.DevicesSettings) },
            onNavigateToAppearance = { onNavigate(Screen.AppearanceSettings) },
            onNavigateToAccessibility = { onNavigate(Screen.AccessibilitySettings) },
            onNavigateToLanguage = { onNavigate(Screen.LanguageSettings) },
            onNavigateToVoice = { onNavigate(Screen.VoiceSettings) },
            onNavigateToChat = { onNavigate(Screen.ChatSettings) },
            onNavigateToNotifications = { onNavigate(Screen.NotificationsSettings) },
            onNavigateToAdvanced = { onNavigate(Screen.AdvancedSettings) },
            onNavigateToAdditional = { onNavigate(Screen.AdditionalSettings) },
            onNavigateToAbout = { onNavigate(Screen.AboutSettings) },
            onNavigateToDevTools = { onNavigate(Screen.DevToolsSettings) },
            onNavigateToUpdates = { onNavigate(Screen.UpdatesSettings) },
            onNavigateToTheming = { onNavigate(Screen.Theming) },
            onNavigateToNavigation = { onNavigate(Screen.NavigationSettings) },
            onNavigateToGuildList = { onNavigate(Screen.GuildListSettings) },
            onDismiss = onBack
        )
        Screen.AccountSettings -> AccountSettings(onBack = onBack, userStore = koinInject())
        Screen.ProfilesSettings -> ProfilesSettings(onBack = onBack, userStore = koinInject())
        Screen.AppearanceSettings -> AppearanceSettings(
            onNavigateToTheming = { onNavigate(Screen.Theming) },
            onNavigateToNavigation = { onNavigate(Screen.NavigationSettings) },
            onNavigateToGuildList = { onNavigate(Screen.GuildListSettings) },
            onBack = onBack
        )
        Screen.Theming -> ThemeSettings(
            onNavigateToEditor = { onNavigate(Screen.ThemeEditor(it)) },
            onBack = onBack
        )
        is Screen.ThemeEditor -> ThemeEditorScreen(themeJson = screen.themeJson, onBack = onBack)
        Screen.AccessibilitySettings -> AccessibilitySettings(onBack = onBack)
        Screen.LanguageSettings -> LanguageSettings(onBack = onBack)
        Screen.PrivacySettings -> PrivacySettings(onBack = onBack)
        Screen.ConnectionsSettings -> ConnectionsSettings(onBack = onBack)
        Screen.QrScanSettings -> QrScanSettings(onBack = onBack)
        Screen.DevicesSettings -> DevicesSettings(onBack = onBack)
        Screen.VoiceSettings -> VoiceSettings(onBack = onBack)
        Screen.ChatSettings -> ChatSettings(onBack = onBack)
        Screen.NotificationsSettings -> NotificationsSettings(onBack = onBack)
        Screen.NavigationSettings -> NavigationSettings(onBack = onBack)
        Screen.GuildListSettings -> GuildListSettings(onBack = onBack)
        Screen.AiTranslationSettings -> AiTranslationSettingsScreen(onBack = onBack)
        Screen.ClashAccelerator -> ClashAcceleratorScreen(onBack = onBack)
        Screen.AdvancedSettings -> AdvancedSettings(onBack = onBack)
        Screen.AdditionalSettings -> AdditionalSettings(onBack = onBack)
        Screen.UpdatesSettings -> UpdatesSettingsScreen(
            onBack = onBack,
            onOpenDetails = { onNavigate(Screen.UpdateDetails) }
        )
        Screen.UpdateDetails -> UpdateDetailsScreen(onBack = onBack)
        Screen.AboutSettings -> {
            val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
            SettingsSubScreen(title = "关于", onNavigateBack = onBack) {
                AboutContent(version = me.lampu.lampcord.shared.update.APP_VERSION, onOpenUrl = { uriHandler.openUri(it) })
            }
        }
        Screen.DevToolsSettings -> DevToolsSettingsScreen(onBack = onBack)
        else -> onBack()
    }
}
