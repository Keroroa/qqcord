package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.SavedAccount
import me.lampu.lampcord.shared.state.SessionManager
import me.lampu.lampcord.shared.state.TokenStore
import me.lampu.lampcord.shared.state.UserStore
import me.lampu.lampcord.shared.state.VoiceStore
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import org.koin.compose.koinInject

/**
 * NTQQ 9.x styled Fast Account Switcher & Account Manager bottom sheet.
 * - Active account pinned at top; valid accounts sorted by MRU; expired accounts clearly badged.
 * - Manage mode prevents accidental deletion; requires explicit confirmation dialogs.
 * - Strictly separates "移出本地列表" (local only) from "退出当前账号" (remote logout).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQAccountSwitcherSheet(
    onDismiss: () -> Unit,
    onAddAccount: () -> Unit,
    onReauthAccount: (SavedAccount) -> Unit = { onAddAccount() },
    showSignOutAction: Boolean = true,
    allowInterruptSwitch: Boolean = false,
    sessionManager: SessionManager = koinInject(),
    tokenStore: TokenStore = koinInject(),
    userStore: UserStore = koinInject(),
    voiceStore: VoiceStore = koinInject(),
) {
    val palette = LocalQQPalette.current
    val currentUser by userStore.currentUser.collectAsState()
    val rawAccounts by tokenStore.accountsFlow.collectAsState()
    val isSwitching by sessionManager.isSwitchingAccount.collectAsState()
    val connectingAccount by sessionManager.connectingAccount.collectAsState()

    val activeUserId = currentUser?.id ?: connectingAccount?.user?.id
    val orderedAccounts = remember(rawAccounts, activeUserId) {
        tokenStore.orderedAccounts(
            activeUserId = activeUserId,
            activeToken = Settings.shared.discordToken
        )
    }

    var isManageMode by remember { mutableStateOf(false) }
    var actionDispatched by remember { mutableStateOf(false) }
    var pendingRemoveAccount by remember { mutableStateOf<SavedAccount?>(null) }
    var pendingVoiceSwitchTarget by remember { mutableStateOf<SavedAccount?>(null) }
    var showSignOutConfirm by remember { mutableStateOf(false) }
    val controlsLocked = (isSwitching && !allowInterruptSwitch) || actionDispatched

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun performSwitch(target: SavedAccount) {
        if (controlsLocked) return
        if (target.isExpired || target.token.isBlank()) {
            actionDispatched = true
            onDismiss()
            onReauthAccount(target)
            return
        }
        if (target.user.id == activeUserId) {
            onDismiss()
            return
        }
        if (voiceStore.activeChannel != null) {
            pendingVoiceSwitchTarget = target
            return
        }
        actionDispatched = true
        onDismiss()
        sessionManager.switchToAccount(target.user.id)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.pageBackground,
        contentColor = palette.textPrimary,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = palette.textTertiary.copy(alpha = 0.45f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp)
        ) {
            // Header row: Title + Manage toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isManageMode) "管理已保存账号" else "切换账号",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        text = when {
                            isSwitching && allowInterruptSwitch -> "连接中可随时改选其他账号"
                            isSwitching -> "正在安全切换账号..."
                            isManageMode -> "移除仅清除本机快捷记录，不会注销远端登录"
                            orderedAccounts.size <= 1 -> "已登录 1 个账号，可添加备用号一键秒切"
                            else -> "共 ${orderedAccounts.size} 个账号 · 点击即可一键切换"
                        },
                        fontSize = 12.sp,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (orderedAccounts.isNotEmpty()) {
                    TextButton(
                        onClick = { isManageMode = !isManageMode },
                        enabled = !controlsLocked
                    ) {
                        Text(
                            text = if (isManageMode) "完成" else "管理",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.brandBlue
                        )
                    }
                }
            }

            if (isSwitching) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = palette.brandBlue
                )
            } else {
                Spacer(Modifier.height(10.dp))
            }

            // Account list (scrollable when >= 5 accounts so footer stays pinned)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (orderedAccounts.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = palette.cardBackground,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "暂无已保存的账号，点击下方按钮登录或添加账号。",
                            fontSize = 13.sp,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    orderedAccounts.forEach { account ->
                        val isActive = account.user.id == activeUserId
                        QQAccountRowCard(
                            account = account,
                            isActive = isActive,
                            isManageMode = isManageMode,
                            enabled = !controlsLocked,
                            onClick = {
                                if (!isManageMode) {
                                    performSwitch(account)
                                }
                            },
                            onRequestRemove = { pendingRemoveAccount = account }
                        )
                    }

                    if (orderedAccounts.size == 1 && !isManageMode) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = palette.brandBlue.copy(alpha = if (palette.isDark) 0.14f else 0.08f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(enabled = !controlsLocked) {
                                    actionDispatched = true
                                    onDismiss()
                                    onAddAccount()
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PersonAdd(),
                                    contentDescription = null,
                                    tint = palette.brandBlue,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "添加另一个 Discord 账号，以后长按主页左上角头像即可 1 秒切换",
                                    fontSize = 12.sp,
                                    color = palette.textPrimary,
                                    lineHeight = 17.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // Pinned bottom primary action: Add Account
            Button(
                onClick = {
                    if (controlsLocked) return@Button
                    actionDispatched = true
                    onDismiss()
                    onAddAccount()
                },
                enabled = !controlsLocked,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.brandBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add(),
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "添加新账号",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Secondary subtle danger action: Sign out current account (distinct from local remove)
            if (showSignOutAction && activeUserId != null) {
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = { showSignOutConfirm = true },
                    enabled = !controlsLocked,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Logout(),
                        contentDescription = null,
                        tint = palette.unreadBadgeRed,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "退出当前账号",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.unreadBadgeRed
                    )
                }
            }
        }
    }

    // Confirmation 1: Switching while in an active voice channel
    pendingVoiceSwitchTarget?.let { target ->
        val label = target.user.global_name ?: target.user.username ?: "目标账号"
        AlertDialog(
            onDismissRequest = { pendingVoiceSwitchTarget = null },
            title = { Text("当前正在语音频道中", fontWeight = FontWeight.Bold) },
            text = { Text("切换至「$label」将自动断开当前语音连接，是否继续？") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingVoiceSwitchTarget = null
                        onDismiss()
                        sessionManager.switchToAccount(target.user.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.brandBlue)
                ) { Text("断开并切换") }
            },
            dismissButton = {
                TextButton(onClick = { pendingVoiceSwitchTarget = null }) { Text("取消") }
            }
        )
    }

    // Confirmation 2: Remove saved account from local list (NO remote logout)
    pendingRemoveAccount?.let { target ->
        val isCurrent = target.user.id == activeUserId
        val label = target.user.global_name ?: target.user.username ?: "该账号"
        AlertDialog(
            onDismissRequest = { pendingRemoveAccount = null },
            title = { Text("移出本地账号列表", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (isCurrent) {
                        "将清除「$label」在本设备的快捷登录记录并断开当前连接，但不会注销远端登录状态。"
                    } else {
                        "仅清除「$label」在本设备保存的快捷登录记录，不会注销远端登录状态，也不影响当前会话。"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRemoveAccount = null
                        sessionManager.removeSavedAccount(target.user.id, switchToNextIfCurrent = false)
                        if (isCurrent) onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.unreadBadgeRed,
                        contentColor = Color.White
                    )
                ) { Text("确认移出") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveAccount = null }) { Text("取消") }
            }
        )
    }

    // Confirmation 3: Sign out current account (WITH remote logout)
    if (showSignOutConfirm) {
        val currentLabel = currentUser?.let { it.global_name ?: it.username } ?: "当前账号"
        val nextValid = remember(orderedAccounts, activeUserId) {
            orderedAccounts.firstOrNull { !it.isExpired && it.token.isNotBlank() && it.user.id != activeUserId }
        }
        AlertDialog(
            onDismissRequest = { showSignOutConfirm = false },
            title = { Text("退出当前账号", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (nextValid != null) {
                        val nextLabel = nextValid.user.global_name ?: nextValid.user.username ?: "备用账号"
                        "将断开「$currentLabel」的连接、注销本端登录状态，并从本地列表移除。你也可以退出后直接切到「$nextLabel」。"
                    } else {
                        "将断开「$currentLabel」的连接、注销本端登录状态，并从本地列表移除，随后返回登录页。"
                    }
                )
            },
            confirmButton = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (nextValid != null) {
                        val nextLabel = nextValid.user.global_name ?: nextValid.user.username ?: "下一个账号"
                        Button(
                            onClick = {
                                showSignOutConfirm = false
                                onDismiss()
                                sessionManager.signOut(switchToNext = true)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.brandBlue,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("退出并切到「$nextLabel」", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Button(
                        onClick = {
                            showSignOutConfirm = false
                            onDismiss()
                            sessionManager.signOut(switchToNext = false)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.unreadBadgeRed,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (nextValid != null) "仅退出并返回登录页" else "确认退出")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutConfirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun QQAccountRowCard(
    account: SavedAccount,
    isActive: Boolean,
    isManageMode: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onRequestRemove: () -> Unit,
) {
    val palette = LocalQQPalette.current
    val expired = account.isExpired || account.token.isBlank()
    val displayName = account.user.global_name?.takeIf { it.isNotBlank() }
        ?: account.user.username
        ?: "Discord 用户"
    val usernameText = account.user.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: account.user.id

    Surface(
        shape = RoundedCornerShape(15.dp),
        color = palette.cardBackground,
        border = when {
            isActive -> BorderStroke(1.2.dp, palette.brandBlue.copy(alpha = 0.7f))
            expired -> BorderStroke(0.8.dp, palette.unreadBadgeRed.copy(alpha = 0.4f))
            else -> null
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(15.dp))
            .clickable(enabled = enabled && !isManageMode, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .alpha(if (expired) 0.55f else 1f)
                    .then(
                        if (isActive) {
                            Modifier.border(1.8.dp, palette.brandBlue, CircleShape).padding(2.dp)
                        } else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                AvatarWithDecoration(
                    avatarUrl = CdnUrls.getUserAvatarUrl(account.user.id, account.user.avatar, 128),
                    decorationData = if (Settings.shared.showAvatarDecorations) account.user.avatar_decoration_data else null,
                    size = if (isActive) 40.dp else 42.dp
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (expired) palette.textSecondary else palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = palette.brandBlue.copy(alpha = if (palette.isDark) 0.24f else 0.13f)
                        ) {
                            Text(
                                text = "当前使用",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.brandBlue,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    } else if (expired) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = palette.unreadBadgeRed.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "登录已失效",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.unreadBadgeRed,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                val snap = remember(account.user.id) { QQAccountSnapshotStore.get(account.user.id) }
                val subLine = when {
                    expired -> "$usernameText · 点击重新登录"
                    !isActive && snap != null && !snap.lastChannelLabel.isNullOrBlank() ->
                        "$usernameText · 上次：${snap.lastChannelLabel}"
                    else -> usernameText
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = subLine,
                        fontSize = 12.sp,
                        color = if (expired) palette.unreadBadgeRed.copy(alpha = 0.85f) else palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!isActive && !expired && snap != null && snap.unreadCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = palette.unreadBadgeRed.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = if (snap.unreadCount > 99) "99+ 未读" else "${snap.unreadCount} 未读",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.unreadBadgeRed,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            when {
                isManageMode -> {
                    Surface(
                        onClick = onRequestRemove,
                        enabled = enabled,
                        shape = RoundedCornerShape(50),
                        color = palette.unreadBadgeRed.copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete(),
                                contentDescription = "移出列表",
                                tint = palette.unreadBadgeRed,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "移出",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.unreadBadgeRed
                            )
                        }
                    }
                }
                isActive -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle(),
                        contentDescription = "当前账号",
                        tint = palette.brandBlue,
                        modifier = Modifier.size(22.dp)
                    )
                }
                expired -> {
                    Icon(
                        imageVector = Icons.Rounded.Refresh(),
                        contentDescription = "重新登录",
                        tint = palette.unreadBadgeRed,
                        modifier = Modifier.size(20.dp)
                    )
                }
                else -> {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight(),
                        contentDescription = "切换至此账号",
                        tint = palette.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

/**
 * Compact saved-accounts quick-login block shown at the top of LoginScreen
 * when signed out and local accounts exist, enabling 1-tap recovery or switching.
 */
@Composable
fun QQSavedAccountsQuickList(
    accounts: List<SavedAccount>,
    enabled: Boolean,
    onSelectAccount: (SavedAccount) -> Unit,
    onRequestRemove: (SavedAccount) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (accounts.isEmpty()) return
    val brandBlue = Color(0xFF0099FF)
    val errorRed = Color(0xFFF74C30)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwitchAccount(),
                    contentDescription = null,
                    tint = brandBlue,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "已保存账号 · 一键快捷登录",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            accounts.forEach { account ->
                val expired = account.isExpired || account.token.isBlank()
                val displayName = account.user.global_name?.takeIf { it.isNotBlank() }
                    ?: account.user.username
                    ?: "Discord 用户"
                val handle = account.user.username?.takeIf { it.isNotBlank() }?.let { "@$it" } ?: account.user.id

                Surface(
                    onClick = { if (enabled) onSelectAccount(account) },
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AvatarWithDecoration(
                            avatarUrl = CdnUrls.getUserAvatarUrl(account.user.id, account.user.avatar, 96),
                            decorationData = if (Settings.shared.showAvatarDecorations) account.user.avatar_decoration_data else null,
                            size = 36.dp
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayName,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (expired) "$handle · 已失效，点击重登" else handle,
                                fontSize = 11.sp,
                                color = if (expired) errorRed else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!expired) {
                            Text(
                                text = "登录",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = brandBlue,
                                modifier = Modifier.padding(horizontal = 6.dp)
                            )
                        }
                        IconButton(
                            onClick = { onRequestRemove(account) },
                            enabled = enabled,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close(),
                                contentDescription = "移除记录",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
