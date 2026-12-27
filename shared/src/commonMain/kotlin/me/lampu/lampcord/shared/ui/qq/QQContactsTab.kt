package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.Channel
import me.lampu.lampcord.shared.model.Guild
import me.lampu.lampcord.shared.model.Relationship
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.ui.components.AsyncImage
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import org.koin.compose.koinInject

private enum class QQContactsSubTab(val label: String) {
    FRIENDS("好友"),
    GROUPS("分组"),
    COMMUNITIES("群聊/社区")
}

/**
 * NTQQ 9.x "联系人" Tab:
 * - New Friends entry (incoming/outgoing friend requests)
 * - Friends (collapsible Online / Offline groups with QQ presence labels & remarks)
 * - Custom local Friend Groups (QQ-style editable groups)
 * - Group DMs & Joined Discord Servers
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun QQContactsTab(
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAddFriend: () -> Unit,
    onOpenDmUser: (String) -> Unit,
    onOpenDmChannel: (Channel) -> Unit,
    onOpenServerFolder: (Guild) -> Unit,
    onOpenUserProfile: (String) -> Unit,
    relationshipStore: RelationshipStore = koinInject(),
    presenceStore: PresenceStore = koinInject(),
    guildStore: GuildStore = koinInject(),
    userStore: UserStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val currentUser by userStore.currentUser.collectAsState()
    val relationships by relationshipStore.relationships.collectAsState()
    val presences by presenceStore.presences.collectAsState()
    val guilds by guildStore.guilds.collectAsState()
    val privateChannels by guildStore.privateChannels.collectAsState()
    val allUsers by userStore.users.collectAsState()

    var selectedTab by remember { mutableStateOf(QQContactsSubTab.FRIENDS) }
    var onlineExpanded by remember { mutableStateOf(true) }
    var offlineExpanded by remember { mutableStateOf(false) }
    var groupDmExpanded by remember { mutableStateOf(true) }
    var serversExpanded by remember { mutableStateOf(true) }
    var ungroupedExpanded by remember { mutableStateOf(true) }

    var showNewFriendsSheet by remember { mutableStateOf(false) }
    var showCreateGroupDialog by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }
    var friendActionTarget by remember { mutableStateOf<Relationship?>(null) }
    var remarkTarget by remember { mutableStateOf<Relationship?>(null) }
    var remarkInput by remember { mutableStateOf("") }
    var assignGroupTarget by remember { mutableStateOf<Relationship?>(null) }

    val customGroups = remember(settingsStore.qqFriendGroupsJson) {
        QQPinnedPrefs.parseFriendGroups(settingsStore.qqFriendGroupsJson)
    }

    fun saveGroups(next: List<QQFriendGroup>) {
        settingsStore.qqFriendGroupsJson = QQPinnedPrefs.encodeFriendGroups(next)
    }

    val allFriends = remember(relationships) {
        relationships.filter { it.type == 1 && it.user != null }
    }
    val incomingRequests = remember(relationships) {
        relationships.filter { it.type == 3 }
    }
    val outgoingRequests = remember(relationships) {
        relationships.filter { it.type == 4 }
    }
    val groupDms = remember(privateChannels) {
        privateChannels.filter { it.type == 3 }
    }

    val onlineFriends = remember(allFriends, presences, currentUser?.id, settingsStore.userSettings?.status) {
        allFriends.filter { rel ->
            val uid = rel.user?.id ?: return@filter false
            val st = presenceStore.getUserStatus(uid, currentUser?.id, settingsStore.userSettings?.status)
            st != "offline" && st != "invisible"
        }.sortedBy { (it.nickname ?: it.user?.global_name ?: it.user?.username ?: "").lowercase() }
    }
    val offlineFriends = remember(allFriends, onlineFriends) {
        val onlineIds = onlineFriends.mapNotNull { it.user?.id }.toSet()
        allFriends.filter { it.user?.id !in onlineIds }
            .sortedBy { (it.nickname ?: it.user?.global_name ?: it.user?.username ?: "").lowercase() }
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
                text = "联系人",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onOpenAddFriend) {
                Icon(
                    imageVector = Icons.Rounded.PersonAdd(),
                    contentDescription = "添加好友",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(23.dp)
                )
            }
        }

        // Search Capsule
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.topBarBackground)
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Surface(
                onClick = onOpenSearch,
                modifier = Modifier
                    .fillMaxWidth()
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
                        contentDescription = null,
                        tint = palette.textTertiary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("搜索联系人", fontSize = 13.sp, color = palette.textTertiary)
                }
            }
        }

        // "新朋友" notification bar
        Surface(
            color = palette.cardBackground,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showNewFriendsSheet = true }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(palette.brandBlueSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PersonAdd(),
                        contentDescription = null,
                        tint = palette.brandBlue,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "新朋友",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (incomingRequests.isNotEmpty()) {
                    QQUnreadBadge(
                        mentionCount = incomingRequests.size,
                        unreadCount = incomingRequests.size,
                        isUnread = true,
                        isMuted = false
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight(),
                    contentDescription = null,
                    tint = palette.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Segmented NTQQ Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .background(palette.cardBackground)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            QQContactsSubTab.entries.forEach { tab ->
                val selected = selectedTab == tab
                Surface(
                    onClick = { selectedTab = tab },
                    shape = RoundedCornerShape(50),
                    color = if (selected) palette.brandBlueSoft else Color.Transparent
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) palette.brandBlue else palette.textSecondary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (selectedTab == QQContactsSubTab.GROUPS) {
                TextButton(
                    onClick = { showCreateGroupDialog = true },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(Icons.Rounded.Add(), null, tint = palette.brandBlue, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(2.dp))
                    Text("新建分组", fontSize = 12.sp, color = palette.brandBlue)
                }
            }
        }
        HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(palette.cardBackground),
            contentPadding = PaddingValues(bottom = 20.dp)
        ) {
            when (selectedTab) {
                QQContactsSubTab.FRIENDS -> {
                    item(key = "hdr_online") {
                        QQExpandableGroupHeader(
                            title = "在线好友",
                            countText = "${onlineFriends.size}/${allFriends.size}",
                            expanded = onlineExpanded,
                            onClick = { onlineExpanded = !onlineExpanded }
                        )
                    }
                    if (onlineExpanded) {
                        items(onlineFriends, key = { "on_${it.user?.id ?: it.id}" }) { rel ->
                            QQFriendRow(
                                relationship = rel,
                                status = presenceStore.getUserStatus(rel.user!!.id, currentUser?.id, settingsStore.userSettings?.status),
                                presence = presences[rel.user.id],
                                onClick = { onOpenDmUser(rel.user.id) },
                                onLongClick = { friendActionTarget = rel }
                            )
                        }
                    }

                    item(key = "hdr_offline") {
                        QQExpandableGroupHeader(
                            title = "离线好友",
                            countText = "${offlineFriends.size}/${allFriends.size}",
                            expanded = offlineExpanded,
                            onClick = { offlineExpanded = !offlineExpanded }
                        )
                    }
                    if (offlineExpanded) {
                        items(offlineFriends, key = { "off_${it.user?.id ?: it.id}" }) { rel ->
                            QQFriendRow(
                                relationship = rel,
                                status = "offline",
                                presence = null,
                                onClick = { onOpenDmUser(rel.user!!.id) },
                                onLongClick = { friendActionTarget = rel }
                            )
                        }
                    }
                }

                QQContactsSubTab.GROUPS -> {
                    val assignedUserIds = customGroups.flatMap { it.userIds }.toSet()
                    val ungrouped = allFriends.filter { it.user?.id !in assignedUserIds }

                    customGroups.forEach { group ->
                        val groupFriends = allFriends.filter { it.user?.id in group.userIds }
                        val onlineCount = groupFriends.count { rel ->
                            val st = presenceStore.getUserStatus(rel.user!!.id, currentUser?.id, settingsStore.userSettings?.status)
                            st != "offline" && st != "invisible"
                        }
                        item(key = "grp_${group.id}") {
                            QQExpandableGroupHeader(
                                title = group.name,
                                countText = "$onlineCount/${groupFriends.size}",
                                expanded = !group.collapsed,
                                onClick = {
                                    saveGroups(customGroups.map {
                                        if (it.id == group.id) it.copy(collapsed = !it.collapsed) else it
                                    })
                                }
                            )
                        }
                        if (!group.collapsed) {
                            items(groupFriends, key = { "g_${group.id}_${it.user?.id}" }) { rel ->
                                val st = presenceStore.getUserStatus(rel.user!!.id, currentUser?.id, settingsStore.userSettings?.status)
                                QQFriendRow(
                                    relationship = rel,
                                    status = st,
                                    presence = presences[rel.user.id],
                                    onClick = { onOpenDmUser(rel.user.id) },
                                    onLongClick = { friendActionTarget = rel }
                                )
                            }
                        }
                    }

                    item(key = "grp_default") {
                        val ungroupedOnline = ungrouped.count { rel ->
                            val st = presenceStore.getUserStatus(rel.user!!.id, currentUser?.id, settingsStore.userSettings?.status)
                            st != "offline" && st != "invisible"
                        }
                        QQExpandableGroupHeader(
                            title = "我的好友",
                            countText = "$ungroupedOnline/${ungrouped.size}",
                            expanded = ungroupedExpanded,
                            onClick = { ungroupedExpanded = !ungroupedExpanded }
                        )
                    }
                    if (ungroupedExpanded) {
                        items(ungrouped, key = { "ug_${it.user?.id ?: it.id}" }) { rel ->
                            val st = presenceStore.getUserStatus(rel.user!!.id, currentUser?.id, settingsStore.userSettings?.status)
                            QQFriendRow(
                                relationship = rel,
                                status = st,
                                presence = presences[rel.user.id],
                                onClick = { onOpenDmUser(rel.user.id) },
                                onLongClick = { friendActionTarget = rel }
                            )
                        }
                    }
                }

                QQContactsSubTab.COMMUNITIES -> {
                    item(key = "hdr_gdm") {
                        QQExpandableGroupHeader(
                            title = "多人私聊群",
                            countText = "${groupDms.size}",
                            expanded = groupDmExpanded,
                            onClick = { groupDmExpanded = !groupDmExpanded }
                        )
                    }
                    if (groupDmExpanded) {
                        items(groupDms, key = { "gdm_${it.id}" }) { ch ->
                            val recipients = ch.recipients?.mapNotNull { allUsers[it.id] ?: it }
                                ?: ch.recipient_ids?.mapNotNull { allUsers[it] }
                                ?: emptyList()
                            val title = ch.name?.takeIf { it.isNotBlank() }
                                ?: recipients.mapNotNull { it.global_name ?: it.username }.joinToString("、").ifBlank { "群聊" }
                            val iconUrl = ch.icon?.let { CdnUrls.getChannelIconUrl(ch.id, it, 96) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenDmChannel(ch) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (iconUrl != null) {
                                    AsyncImage(
                                        model = iconUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(42.dp).clip(CircleShape)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.size(42.dp).clip(CircleShape).background(palette.brandBlueSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Groups(), null, tint = palette.brandBlue, modifier = Modifier.size(22.dp))
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${recipients.size + 1} 位成员", fontSize = 12.sp, color = palette.textSecondary)
                                }
                            }
                        }
                    }

                    item(key = "hdr_servers") {
                        QQExpandableGroupHeader(
                            title = "我加入的服务器（社区）",
                            countText = "${guilds.size}",
                            expanded = serversExpanded,
                            onClick = { serversExpanded = !serversExpanded }
                        )
                    }
                    if (serversExpanded) {
                        items(guilds, key = { "srv_${it.id}" }) { guild ->
                            val iconUrl = CdnUrls.getGuildIconUrl(guild.id, guild.icon, 96)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenServerFolder(guild) }
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (iconUrl != null) {
                                    AsyncImage(
                                        model = iconUrl,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(42.dp).clip(CircleShape)
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier.size(42.dp).clip(CircleShape).background(palette.serverTagBackground),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = (guild.name ?: "?").take(2),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = palette.serverTagText
                                        )
                                    }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = guild.name ?: "服务器",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = palette.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = guild.member_count?.let { "${it}人" } ?: "点击进入频道列表",
                                        fontSize = 12.sp,
                                        color = palette.textSecondary
                                    )
                                }
                                Icon(Icons.Rounded.ChevronRight(), null, tint = palette.textTertiary, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    // New Friends BottomSheet
    if (showNewFriendsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showNewFriendsSheet = false },
            containerColor = palette.cardBackground,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("新朋友", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.textPrimary, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        showNewFriendsSheet = false
                        onOpenAddFriend()
                    }) {
                        Text("添加好友", color = palette.brandBlue)
                    }
                }
                HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
                Spacer(Modifier.height(8.dp))

                if (incomingRequests.isEmpty() && outgoingRequests.isEmpty()) {
                    Text(
                        text = "暂无新的好友申请",
                        fontSize = 14.sp,
                        color = palette.textTertiary,
                        modifier = Modifier.padding(vertical = 28.dp).align(Alignment.CenterHorizontally)
                    )
                } else {
                    incomingRequests.forEach { req ->
                        val u = req.user ?: return@forEach
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AvatarWithDecoration(
                                avatarUrl = CdnUrls.getUserAvatarUrl(u.id, u.avatar, 96),
                                decorationData = null,
                                size = 40.dp
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(u.global_name ?: u.username ?: "用户", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                                Text("请求添加你为好友", fontSize = 12.sp, color = palette.textSecondary)
                            }
                            Button(
                                onClick = { relationshipStore.addFriend(u.id) },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(containerColor = palette.brandBlue),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp)
                            ) {
                                Text("同意", fontSize = 12.sp, color = Color.White)
                            }
                            Spacer(Modifier.width(4.dp))
                            TextButton(onClick = { relationshipStore.removeFriend(u.id) }) {
                                Text("忽略", fontSize = 12.sp, color = palette.textSecondary)
                            }
                        }
                    }
                    outgoingRequests.forEach { req ->
                        val u = req.user ?: return@forEach
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AvatarWithDecoration(
                                avatarUrl = CdnUrls.getUserAvatarUrl(u.id, u.avatar, 96),
                                decorationData = null,
                                size = 40.dp
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(u.global_name ?: u.username ?: "用户", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = palette.textPrimary)
                                Text("等待对方验证", fontSize = 12.sp, color = palette.textTertiary)
                            }
                            TextButton(onClick = { relationshipStore.removeFriend(u.id) }) {
                                Text("撤回", fontSize = 12.sp, color = palette.textSecondary)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // Long-press Friend Action Sheet
    friendActionTarget?.let { rel ->
        val user = rel.user
        ModalBottomSheet(
            onDismissRequest = { friendActionTarget = null },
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
                    text = rel.nickname?.takeIf { it.isNotBlank() } ?: user?.global_name ?: user?.username ?: "好友",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

                if (user != null) {
                    QQContactActionItem(Icons.Rounded.Chat(), "发消息") {
                        friendActionTarget = null
                        onOpenDmUser(user.id)
                    }
                    QQContactActionItem(Icons.Rounded.AccountCircle(), "查看资料卡") {
                        friendActionTarget = null
                        onOpenUserProfile(user.id)
                    }
                    QQContactActionItem(Icons.Rounded.Edit(), "设置好友备注") {
                        remarkInput = rel.nickname.orEmpty()
                        remarkTarget = rel
                        friendActionTarget = null
                    }
                    QQContactActionItem(Icons.Rounded.Folder(), "移动到好友分组") {
                        assignGroupTarget = rel
                        friendActionTarget = null
                    }
                    QQContactActionItem(Icons.Rounded.PersonRemove(), "删除好友", tint = palette.unreadBadgeRed) {
                        relationshipStore.removeFriend(user.id)
                        friendActionTarget = null
                    }
                }
            }
        }
    }

    // Set Friend Remark Dialog
    remarkTarget?.let { rel ->
        val user = rel.user
        AlertDialog(
            onDismissRequest = { remarkTarget = null },
            containerColor = palette.cardBackground,
            title = { Text("设置备注名", color = palette.textPrimary) },
            text = {
                OutlinedTextField(
                    value = remarkInput,
                    onValueChange = { remarkInput = it },
                    placeholder = { Text("留空则恢复默认昵称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (user != null) {
                        relationshipStore.updateNickname(user.id, remarkInput.trim().ifBlank { null })
                    }
                    remarkTarget = null
                }) { Text("保存", color = palette.brandBlue) }
            },
            dismissButton = {
                TextButton(onClick = { remarkTarget = null }) { Text("取消", color = palette.textSecondary) }
            }
        )
    }

    // Create Friend Group Dialog
    if (showCreateGroupDialog) {
        AlertDialog(
            onDismissRequest = { showCreateGroupDialog = false },
            containerColor = palette.cardBackground,
            title = { Text("新建好友分组", color = palette.textPrimary) },
            text = {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    placeholder = { Text("例如：开黑好友 / 同学") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = newGroupName.trim()
                    if (trimmed.isNotEmpty()) {
                        val id = "grp_${kotlin.random.Random.nextLong().toString().replace("-", "")}"
                        saveGroups(customGroups + QQFriendGroup(id = id, name = trimmed))
                    }
                    newGroupName = ""
                    showCreateGroupDialog = false
                }) { Text("创建", color = palette.brandBlue) }
            },
            dismissButton = {
                TextButton(onClick = { showCreateGroupDialog = false }) { Text("取消", color = palette.textSecondary) }
            }
        )
    }

    // Assign Friend to Group Dialog
    assignGroupTarget?.let { rel ->
        val uid = rel.user?.id
        AlertDialog(
            onDismissRequest = { assignGroupTarget = null },
            containerColor = palette.cardBackground,
            title = { Text("选择分组", color = palette.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                if (uid != null) {
                                    saveGroups(customGroups.map { it.copy(userIds = it.userIds - uid) })
                                }
                                assignGroupTarget = null
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("我的好友（默认分组）", color = palette.textPrimary)
                    }
                    customGroups.forEach { grp ->
                        val inGroup = uid != null && uid in grp.userIds
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (uid != null) {
                                        saveGroups(customGroups.map { g ->
                                            val cleaned = g.userIds - uid
                                            if (g.id == grp.id) g.copy(userIds = cleaned + uid) else g.copy(userIds = cleaned)
                                        })
                                    }
                                    assignGroupTarget = null
                                }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(grp.name, color = palette.textPrimary, modifier = Modifier.weight(1f))
                            if (inGroup) {
                                Icon(Icons.Rounded.Check(), null, tint = palette.brandBlue, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (customGroups.isEmpty()) {
                        Text("还没有自定义分组，请先在「分组」页点击新建分组。", fontSize = 12.sp, color = palette.textSecondary)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { assignGroupTarget = null }) { Text("关闭", color = palette.textSecondary) }
            }
        )
    }
}

@Composable
private fun QQExpandableGroupHeader(
    title: String,
    countText: String,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandMore() else Icons.Rounded.ChevronRight(),
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = palette.textPrimary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = countText,
            fontSize = 12.sp,
            color = palette.textTertiary
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QQFriendRow(
    relationship: Relationship,
    status: String,
    presence: me.lampu.lampcord.shared.model.PresenceUpdate?,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    val user = relationship.user ?: return
    val displayName = relationship.nickname?.takeIf { it.isNotBlank() }
        ?: user.global_name
        ?: user.username
        ?: "好友"
    val statusLabel = formatQQPresenceLabel(status, presence)
    val isOnline = status != "offline" && status != "invisible"

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(44.dp)) {
            AvatarWithDecoration(
                avatarUrl = CdnUrls.getUserAvatarUrl(user.id, user.avatar, 96),
                decorationData = if (Settings.shared.showAvatarDecorations) user.avatar_decoration_data else null,
                size = 44.dp
            )
            if (isOnline) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(palette.cardBackground)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(qqStatusColor(status, palette))
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = displayName,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "[$statusLabel]",
                fontSize = 12.sp,
                color = if (isOnline) palette.textSecondary else palette.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun QQContactActionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    tint: Color? = null,
    onClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    val effectiveTint = tint ?: palette.textPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = effectiveTint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(title, fontSize = 15.sp, color = effectiveTint)
    }
}
