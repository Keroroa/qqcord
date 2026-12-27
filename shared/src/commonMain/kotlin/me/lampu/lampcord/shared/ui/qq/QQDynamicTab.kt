package me.lampu.lampcord.shared.ui.qq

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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.Message
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.components.ContainedLoadingIndicator
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.utils.CleanUtils
import org.koin.compose.koinInject

/**
 * NTQQ 9.x "动态" Tab:
 * Bridges QQ's Dynamic feed with Discord's Mentions (@我) + Starred Favorite Channels + Quick Actions.
 */
@Composable
fun QQDynamicTab(
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onJumpToMention: (Message, Channel?, Guild?) -> Unit,
    onOpenChannel: (Channel, Guild?) -> Unit,
    onJumpToReplyLater: (ReplyLaterItem) -> Unit = {},
    mentionsStore: MentionsStore = koinInject(),
    favoritesStore: FavoritesStore = koinInject(),
    guildStore: GuildStore = koinInject(),
    userStore: UserStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val currentUser by userStore.currentUser.collectAsState()
    val allChannels by guildStore.allGuildChannels.collectAsState()
    val privateChannels by guildStore.privateChannels.collectAsState()
    val guilds by guildStore.guilds.collectAsState()

    LaunchedEffect(Unit) {
        mentionsStore.loadMentions(refresh = true)
    }

    val favoriteChannels = remember(favoritesStore.favoriteChannelIds.toList(), allChannels, privateChannels) {
        favoritesStore.favoriteChannelIds.mapNotNull { id ->
            allChannels[id] ?: privateChannels.firstOrNull { it.id == id }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.pageBackground)
            .statusBarsPadding()
    ) {
        // NTQQ Top Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.topBarBackground)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenDrawer)
            ) {
                AvatarWithDecoration(
                    avatarUrl = currentUser?.let { CdnUrls.getUserAvatarUrl(it.id, it.avatar, 96) },
                    decorationData = if (Settings.shared.showAvatarDecorations) currentUser?.avatar_decoration_data else null,
                    size = 36.dp
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = "动态",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onOpenSearch) {
                Icon(Icons.Rounded.Search(), contentDescription = "全局搜索", tint = palette.textPrimary)
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings(), contentDescription = "设置", tint = palette.textPrimary)
            }
        }

        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

        val replyLaterOwnerId = currentUser?.id
        val replyLaterItems = QQReplyLaterStore.items.toList()

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Reply-Later To-Do Card ("稍后回复")
            if (replyLaterItems.isNotEmpty()) {
                item(key = "reply_later_card") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(vertical = 8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "📌 稍后回复待办 (${replyLaterItems.size})",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.brandBlue,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "点击跳转 · 点勾完成",
                                    fontSize = 11.sp,
                                    color = palette.textTertiary
                                )
                            }
                            replyLaterItems.forEachIndexed { index, todo ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onJumpToReplyLater(todo) }
                                        .padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AvatarWithDecoration(
                                        avatarUrl = todo.authorAvatarUrl,
                                        decorationData = null,
                                        size = 34.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = todo.authorName,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = palette.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = todo.channelLabel,
                                                fontSize = 11.sp,
                                                color = palette.textTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = todo.preview,
                                            fontSize = 13.sp,
                                            color = palette.textSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    IconButton(
                                        onClick = { QQReplyLaterStore.remove(todo.messageId, replyLaterOwnerId) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Check(),
                                            contentDescription = "标记完成",
                                            tint = Color(0xFF23C559),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (index < replyLaterItems.lastIndex) {
                                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 58.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Favorite / Starred Channels Card
            if (favoriteChannels.isNotEmpty()) {
                item(key = "fav_channels_card") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(vertical = 8.dp)) {
                            Text(
                                text = "常用收藏频道",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textSecondary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                            favoriteChannels.forEachIndexed { index, ch ->
                                val guild = ch.guild_id?.let { gid -> guilds.firstOrNull { it.id == gid } }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenChannel(ch, guild) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(palette.brandBlueSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Tag(),
                                            contentDescription = null,
                                            tint = palette.brandBlue,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = CleanUtils.cleanChannelName(ch.name ?: "频道"),
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (guild?.name != null) {
                                            Text(
                                                text = guild.name,
                                                fontSize = 12.sp,
                                                color = palette.textTertiary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    Icon(Icons.Rounded.ChevronRight(), null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                                }
                                if (index < favoriteChannels.lastIndex) {
                                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 58.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Mentions Feed Header
            item(key = "mentions_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AlternateEmail(),
                        contentDescription = null,
                        tint = palette.brandBlue,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "与我相关（@提及与回复）",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { mentionsStore.loadMentions(refresh = true) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                    ) {
                        Text("刷新", fontSize = 12.sp, color = palette.brandBlue)
                    }
                }
            }

            if (mentionsStore.isLoading && mentionsStore.mentions.isEmpty()) {
                item(key = "mentions_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ContainedLoadingIndicator()
                    }
                }
            } else if (mentionsStore.mentions.isEmpty()) {
                item(key = "mentions_empty") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Notifications(),
                                contentDescription = null,
                                tint = palette.textTertiary.copy(alpha = 0.5f),
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text("暂时还没有人 @ 你", fontSize = 14.sp, color = palette.textTertiary)
                        }
                    }
                }
            } else {
                items(mentionsStore.mentions, key = { it.id }) { message ->
                    val chan = allChannels[message.channel_id] ?: privateChannels.firstOrNull { it.id == message.channel_id }
                    val guild = guilds.firstOrNull { it.id == message.guild_id }
                    val author = message.author

                    Surface(
                        onClick = { onJumpToMention(message, chan, guild) },
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AvatarWithDecoration(
                                    avatarUrl = author?.let { CdnUrls.getUserAvatarUrl(it.id, it.avatar, 64) },
                                    decorationData = null,
                                    size = 34.dp
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = author?.global_name ?: author?.username ?: "用户",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sourceText = buildString {
                                        if (guild?.name != null) append(guild.name).append(" · ")
                                        append(chan?.name?.let { "#${CleanUtils.cleanChannelName(it)}" } ?: "私聊")
                                    }
                                    Text(
                                        text = sourceText,
                                        fontSize = 11.sp,
                                        color = palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = formatQQChatTimeDivider(message.timestamp),
                                    fontSize = 11.sp,
                                    color = palette.textTertiary
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = palette.searchBarBackground,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = formatMessagePreview(message, showSenderName = false) ?: "[消息]",
                                    fontSize = 14.sp,
                                    color = palette.textPrimary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
