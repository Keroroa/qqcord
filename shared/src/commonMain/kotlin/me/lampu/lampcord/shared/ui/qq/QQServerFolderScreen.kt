package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.LocalCurrentUser
import me.lampu.lampcord.shared.ui.components.AsyncImage
import me.lampu.lampcord.shared.ui.components.PlatformBackHandler
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.utils.CleanUtils
import me.lampu.lampcord.shared.utils.PermissionHelper
import org.koin.compose.koinInject

/**
 * NTQQ Server Folder Screen:
 * Opened when tapping a collapsed Discord Server row in the QQ Messages tab.
 * Presents categories and channels as collapsible QQ-style channel groups.
 */
@Composable
fun QQServerFolderScreen(
    guild: Guild,
    onBack: () -> Unit,
    onSelectChannel: (Channel) -> Unit,
    onOpenServerMenu: (Guild) -> Unit,
    onOpenSearch: () -> Unit,
    guildStore: GuildStore = koinInject(),
    userStore: UserStore = koinInject(),
    readStateStore: ReadStateStore = koinInject(),
    userGuildSettingsStore: UserGuildSettingsStore = koinInject(),
    messageStore: MessageStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
) {
    PlatformBackHandler(onBack = onBack)

    val palette = LocalQQPalette.current
    val currentUser = LocalCurrentUser.current
    val storeGuilds by guildStore.guilds.collectAsState()
    val resolvedGuild = remember(guild, storeGuilds) {
        storeGuilds.firstOrNull { it.id == guild.id } ?: guild
    }

    val memberState = remember(resolvedGuild.id, currentUser?.id) {
        val uid = currentUser?.id ?: return@remember null
        userStore.memberState(resolvedGuild.id, uid)
    }
    val member = memberState?.value

    val guildChannels by remember(resolvedGuild.id) {
        guildStore.channelsForGuild(resolvedGuild.id)
    }.collectAsState()

    val badges by readStateStore.badges.collectAsState()
    val recentIds by readStateStore.recentIds.collectAsState()
    val userGuildSettings by userGuildSettingsStore.userGuildSettings.collectAsState()
    val showHidden = settingsStore.showHiddenChannels

    val visibleChannels = remember(resolvedGuild, member, showHidden, guildChannels, userGuildSettings) {
        guildChannels.filter { channel ->
            if (channel.name.equals("server-hub", ignoreCase = true)) return@filter false
            if (showHidden) return@filter true
            val currentMember = member ?: return@filter true
            if (!PermissionHelper.canViewChannel(currentMember, resolvedGuild, channel, currentUser?.id)) return@filter false
            val optIn = guildStore.isOptInChannelsEnabled(resolvedGuild.id)
            val browsable = channel.type != 4 && channel.type != 14
            if (optIn && browsable && !guildStore.isChannelOptedIn(resolvedGuild.id, channel.id, channel.parent_id)) {
                return@filter false
            }
            true
        }
    }

    val visibleIds = remember(visibleChannels) { visibleChannels.map { it.id }.toSet() }
    val categories = remember(guildChannels, visibleIds, visibleChannels) {
        guildChannels
            .filter { it.type == 4 && !it.name.equals("server-hub", ignoreCase = true) }
            .distinctBy { it.id }
            .filter { cat -> cat.id in visibleIds || visibleChannels.any { it.parent_id == cat.id } }
            .sortedBy { it.position ?: 0 }
    }
    val rootChannels = remember(visibleChannels) {
        visibleChannels
            .filter { it.parent_id == null && it.type != 4 }
            .distinctBy { it.id }
            .sortedWith(compareBy({ it.type == 2 || it.type == 13 }, { it.position ?: 0 }))
    }

    var collapsedCategoryIds by remember(resolvedGuild.id) { mutableStateOf(setOf<String>()) }
    var searchQuery by remember { mutableStateOf("") }

    val filteredRoot = remember(rootChannels, searchQuery) {
        if (searchQuery.isBlank()) rootChannels
        else rootChannels.filter { (it.name ?: "").contains(searchQuery, ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBackground)
            .statusBarsPadding()
    ) {
        // NTQQ Top Navigation Bar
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
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack(),
                        contentDescription = "返回",
                        tint = palette.textPrimary
                    )
                }

                val iconUrl = remember(resolvedGuild.id, resolvedGuild.icon) {
                    CdnUrls.getGuildIconUrl(resolvedGuild.id, resolvedGuild.icon, 96)
                }
                if (iconUrl != null) {
                    AsyncImage(
                        model = iconUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                    )
                    Spacer(Modifier.width(8.dp))
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = resolvedGuild.name ?: "服务器",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val memberText = resolvedGuild.member_count?.let { "${it}人" }
                        ?: "${visibleChannels.count { it.type != 4 }}个频道"
                    Text(
                        text = memberText,
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                        maxLines = 1
                    )
                }

                IconButton(onClick = onOpenSearch) {
                    Icon(
                        imageVector = Icons.Rounded.Search(),
                        contentDescription = "搜索",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(onClick = { onOpenServerMenu(resolvedGuild) }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreHoriz(),
                        contentDescription = "服务器菜单",
                        tint = palette.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Quick local filter inside server
        Surface(
            color = palette.topBarBackground,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text("筛选子频道...", fontSize = 13.sp, color = palette.textTertiary)
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search(),
                        contentDescription = null,
                        tint = palette.textTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close(), null, tint = palette.textTertiary, modifier = Modifier.size(16.dp))
                        }
                    }
                } else null,
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = palette.searchBarBackground,
                    unfocusedContainerColor = palette.searchBarBackground,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    focusedTextColor = palette.textPrimary,
                    unfocusedTextColor = palette.textPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .height(46.dp)
            )
        }

        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp, start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (filteredRoot.isNotEmpty()) {
                item(key = "root_channels") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            filteredRoot.forEachIndexed { idx, channel ->
                                QQChannelListItem(
                                    channel = channel,
                                    guild = resolvedGuild,
                                    badge = badges[channel.id],
                                    recentId = recentIds[channel.id],
                                    isMuted = userGuildSettingsStore.isChannelMuted(resolvedGuild.id, channel.id),
                                    previewText = formatMessagePreview(messageStore.cachedMessages(channel.id).firstOrNull(), showSenderName = true),
                                    onClick = { onSelectChannel(channel) }
                                )
                                if (idx < filteredRoot.lastIndex) {
                                    HorizontalDivider(
                                        color = palette.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = 52.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            items(
                items = categories,
                key = { it.id }
            ) { category ->
                val children = remember(visibleChannels, category.id, searchQuery) {
                    visibleChannels
                        .filter { it.parent_id == category.id && it.type != 4 }
                        .distinctBy { it.id }
                        .filter { searchQuery.isBlank() || (it.name ?: "").contains(searchQuery, ignoreCase = true) }
                        .sortedWith(compareBy({ it.type == 2 || it.type == 13 }, { it.position ?: 0 }))
                }

                if (children.isEmpty() && searchQuery.isNotBlank()) return@items

                val isCollapsed = category.id in collapsedCategoryIds && searchQuery.isBlank()
                val categoryUnreadCount = children.count { ch ->
                    val b = badges[ch.id]
                    b != null && (b.unread || b.mentions > 0) && !userGuildSettingsStore.isChannelMuted(resolvedGuild.id, ch.id)
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardBackground,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    collapsedCategoryIds = if (isCollapsed) {
                                        collapsedCategoryIds - category.id
                                    } else {
                                        collapsedCategoryIds + category.id
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isCollapsed) Icons.Rounded.ChevronRight() else Icons.Rounded.ExpandMore(),
                                contentDescription = null,
                                tint = palette.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = CleanUtils.cleanChannelName(category.name ?: "分类"),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isCollapsed && categoryUnreadCount > 0) {
                                QQUnreadBadge(
                                    mentionCount = 0,
                                    unreadCount = categoryUnreadCount,
                                    isUnread = true,
                                    isMuted = false
                                )
                            } else {
                                Text(
                                    text = "${children.size}",
                                    fontSize = 12.sp,
                                    color = palette.textTertiary
                                )
                            }
                        }

                        AnimatedVisibility(visible = !isCollapsed) {
                            Column {
                                children.forEachIndexed { idx, channel ->
                                    HorizontalDivider(
                                        color = palette.divider,
                                        thickness = 0.5.dp,
                                        modifier = Modifier.padding(start = if (idx == 0) 0.dp else 52.dp)
                                    )
                                    QQChannelListItem(
                                        channel = channel,
                                        guild = resolvedGuild,
                                        badge = badges[channel.id],
                                        recentId = recentIds[channel.id],
                                        isMuted = userGuildSettingsStore.isChannelMuted(resolvedGuild.id, channel.id),
                                        previewText = formatMessagePreview(messageStore.cachedMessages(channel.id).firstOrNull(), showSenderName = true),
                                        onClick = { onSelectChannel(channel) }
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

@Composable
private fun QQChannelListItem(
    channel: Channel,
    guild: Guild,
    badge: ChannelBadge?,
    recentId: String?,
    isMuted: Boolean,
    previewText: String?,
    onClick: () -> Unit,
) {
    val palette = LocalQQPalette.current
    val isVoice = channel.type == 2 || channel.type == 13
    val isForum = channel.type == 15
    val isAnnouncement = channel.type == 5
    val isPrivate = remember(channel, guild) { PermissionHelper.isChannelPrivate(guild, channel) }
    val mentionCount = badge?.mentions ?: 0
    val isUnread = !isVoice && (badge?.unread == true || mentionCount > 0)

    val latestMs = remember(recentId, channel.last_message_id) {
        val sn = listOfNotNull(recentId, channel.lastMessageId()).maxByOrNull { it.toLongOrNull() ?: 0L }
        snowflakeToEpochMillis(sn)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (isMuted) 0.6f else 1f)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        isVoice -> palette.searchBarBackground
                        isUnread && !isMuted -> palette.brandBlueSoft
                        else -> palette.searchBarBackground
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = when {
                    isVoice -> Icons.AutoMirrored.Filled.VolumeUp()
                    isForum -> Icons.Rounded.Forum()
                    isAnnouncement -> Icons.Rounded.Campaign()
                    isPrivate -> Icons.Rounded.Lock()
                    else -> Icons.Filled.Tag()
                },
                contentDescription = null,
                tint = when {
                    isVoice -> palette.textSecondary
                    isUnread && !isMuted -> palette.brandBlue
                    else -> palette.textSecondary
                },
                modifier = Modifier.size(18.dp)
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = CleanUtils.cleanChannelName(channel.name ?: "频道"),
                    fontSize = 15.sp,
                    fontWeight = if (isUnread && !isMuted) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (latestMs > 0L && !isVoice) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatQQListTime(latestMs),
                        fontSize = 11.sp,
                        color = palette.textTertiary
                    )
                }
            }

            val sub = when {
                isVoice -> "语音频道（点击查看频道文字）"
                previewText != null -> previewText
                !channel.topic.isNullOrBlank() -> channel.topic
                else -> null
            }
            if (sub != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sub,
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(8.dp))

        if (isMuted) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.VolumeOff(),
                contentDescription = "免打扰",
                tint = palette.textTertiary,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
        }

        QQUnreadBadge(
            mentionCount = mentionCount,
            unreadCount = if (mentionCount > 0) mentionCount else 0,
            isUnread = isUnread,
            isMuted = isMuted
        )
    }
}
