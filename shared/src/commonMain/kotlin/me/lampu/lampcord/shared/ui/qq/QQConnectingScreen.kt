package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.clash.ClashProxyStore
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.settings.ThemeMode
import me.lampu.lampcord.shared.state.SessionManager
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.state.TokenStore
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import me.lampu.lampcord.shared.update.APP_VERSION
import org.koin.compose.koinInject

/**
 * NTQQ 9.x Styled Startup Connecting Screen:
 * - Replaces upstream Lampcord's Material morphing blob + random meme text ("Evil") with a clean QQ-style screen.
 * - Includes an embedded Clash node selector, fast node switcher sheet, full Clash config entry,
 *   and manual reconnect so a dead proxy node can never trap the user on startup.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QQConnectingScreen(
    clashStore: ClashProxyStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
    sessionManager: SessionManager = koinInject(),
    tokenStore: TokenStore = koinInject(),
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (settingsStore.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> systemDark
    }

    QQTheme(
        useDarkTheme = useDark,
        pureBlack = settingsStore.pureBlack
    ) {
        QQConnectingScreenContent(
            clashStore = clashStore,
            settingsStore = settingsStore,
            sessionManager = sessionManager,
            tokenStore = tokenStore
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QQConnectingScreenContent(
    clashStore: ClashProxyStore,
    settingsStore: SettingsStore,
    sessionManager: SessionManager,
    tokenStore: TokenStore,
) {
    val palette = LocalQQPalette.current
    val savedAccounts by tokenStore.accountsFlow.collectAsState()
    val connectingAccount by sessionManager.connectingAccount.collectAsState()
    val activeAccount = remember(connectingAccount, savedAccounts) {
        connectingAccount ?: tokenStore.findByToken(Settings.shared.discordToken)
    }
    var elapsedSec by remember(activeAccount?.user?.id) { mutableIntStateOf(0) }
    var showNodePickerSheet by remember { mutableStateOf(false) }
    var showAccountSwitcherSheet by remember { mutableStateOf(false) }
    var showFullClashConfig by remember { mutableStateOf(false) }
    var clashStateBeforeConfig by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    LaunchedEffect(activeAccount?.user?.id) {
        while (true) {
            delay(1000)
            elapsedSec++
        }
    }

    LaunchedEffect(showNodePickerSheet, clashStore.isCoreRunning) {
        if (showNodePickerSheet && clashStore.isCoreRunning && clashStore.nodes.isEmpty()) {
            clashStore.refreshNodes()
        }
    }

    if (showFullClashConfig) {
        ClashAcceleratorScreen(
            onBack = {
                val prev = clashStateBeforeConfig
                val cur = clashStore.isEnabled to clashStore.selectedNode
                showFullClashConfig = false
                // Only force reconnect if user returned without an already-triggered state change
                if (prev != null && prev == cur && !clashStore.isBusy) {
                    clashStore.reconnectDiscordGateway()
                }
            }
        )
        return
    }

    Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.pageBackground)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Clean flat tactile QQCord penguin emblem
                QQCordFlatEmblem(modifier = Modifier.size(84.dp))

                Spacer(Modifier.height(16.dp))

                Text(
                    text = "QQCord",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary
                )

                activeAccount?.let { acc ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = palette.cardBackground,
                        shadowElevation = if (palette.isDark) 0.dp else 1.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AvatarWithDecoration(
                                avatarUrl = CdnUrls.getUserAvatarUrl(acc.user.id, acc.user.avatar, 96),
                                decorationData = if (Settings.shared.showAvatarDecorations) acc.user.avatar_decoration_data else null,
                                size = 24.dp
                            )
                            Text(
                                text = acc.user.global_name?.takeIf { it.isNotBlank() }
                                    ?: acc.user.username
                                    ?: "当前账号",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.2.dp,
                        color = palette.brandBlue
                    )
                    val statusHint = when {
                        clashStore.isBusy -> clashStore.statusMessage ?: "正在启动内置加速内核..."
                        elapsedSec >= 5 -> "连接耗时较长，可切换节点或关闭代理重试"
                        clashStore.isEnabled && clashStore.selectedNode.isNotBlank() ->
                            "正在通过「${clashStore.selectedNode}」连接 Discord..."
                        else -> "正在连接消息服务..."
                    }
                    Text(
                        text = statusHint,
                        fontSize = 14.sp,
                        color = if (elapsedSec >= 5) palette.brandBlue else palette.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(Modifier.height(28.dp))

                // Built-in Clash Accelerator Quick Control Card (prevents startup deadlocks)
                if (clashStore.isSupported) {
                    val activeGreen = Color(0xFF23C559)
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = palette.cardBackground,
                        shadowElevation = if (palette.isDark) 0.dp else 1.5.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (clashStore.isEnabled) activeGreen.copy(alpha = 0.16f)
                                            else palette.searchBarBackground
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Public(),
                                        contentDescription = null,
                                        tint = if (clashStore.isEnabled) activeGreen else palette.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (clashStore.isEnabled) "内置节点加速已开启" else "内置节点加速未开启",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.textPrimary
                                    )
                                    val nodeLine = when {
                                        clashStore.selectedNode.isNotBlank() -> {
                                            val delayStr = clashStore.activeNodeDelayMs?.takeIf { it > 0 }?.let { " · ${it}ms" } ?: ""
                                            "当前节点：${clashStore.selectedNode}$delayStr"
                                        }
                                        clashStore.nodes.isNotEmpty() -> "已导入 ${clashStore.nodes.size} 个节点"
                                        else -> "可导入订阅或切换节点加速登录"
                                    }
                                    Text(
                                        text = nodeLine,
                                        fontSize = 12.sp,
                                        color = if (clashStore.isEnabled) activeGreen else palette.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = clashStore.isEnabled,
                                    enabled = !clashStore.isBusy,
                                    onCheckedChange = { clashStore.setAcceleratorEnabled(it) }
                                )
                            }

                            clashStore.errorMessage?.let { err ->
                                Text(
                                    text = err,
                                    fontSize = 11.sp,
                                    color = palette.unreadBadgeRed,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        if (clashStore.nodes.isNotEmpty() || clashStore.isCoreRunning) {
                                            showNodePickerSheet = true
                                        } else {
                                            clashStateBeforeConfig = clashStore.isEnabled to clashStore.selectedNode
                                            showFullClashConfig = true
                                        }
                                    },
                                    enabled = !clashStore.isBusy,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.brandBlue,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = if (clashStore.nodes.isNotEmpty()) "切换节点" else "导入节点",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        clashStateBeforeConfig = clashStore.isEnabled to clashStore.selectedNode
                                        showFullClashConfig = true
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("代理设置", fontSize = 13.sp, color = palette.textPrimary)
                                }

                                OutlinedButton(
                                    onClick = {
                                        elapsedSec = 0
                                        clashStore.reconnectDiscordGateway()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    Text("重连", fontSize = 13.sp, color = palette.brandBlue)
                                }
                            }
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = {
                            elapsedSec = 0
                            clashStore.reconnectDiscordGateway()
                        },
                        shape = RoundedCornerShape(50)
                    ) {
                        Text("重新连接", fontSize = 13.sp, color = palette.brandBlue)
                    }
                }

                // 0-second escape hatch for multi-account users: switch immediately if this account is stuck
                if (savedAccounts.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { showAccountSwitcherSheet = true },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwitchAccount(),
                            contentDescription = null,
                            tint = palette.brandBlue,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "切换其他账号（共 ${savedAccounts.size} 个）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = palette.brandBlue
                        )
                    }
                }
            }

            // Subtle bottom version + escape hatch to login if token is stale
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "QQCord v$APP_VERSION",
                    fontSize = 12.sp,
                    color = palette.textTertiary
                )
                if (elapsedSec >= 6) {
                    Text(
                        text = "·",
                        fontSize = 12.sp,
                        color = palette.textTertiary
                    )
                    Text(
                        text = "返回登录页",
                        fontSize = 12.sp,
                        color = palette.brandBlue,
                        modifier = Modifier.clickable {
                            sessionManager.disconnect()
                        }
                    )
                }
            }
        }

        if (showAccountSwitcherSheet) {
            QQAccountSwitcherSheet(
                onDismiss = { showAccountSwitcherSheet = false },
                onAddAccount = {
                    showAccountSwitcherSheet = false
                    sessionManager.disconnect()
                },
                onReauthAccount = {
                    showAccountSwitcherSheet = false
                    sessionManager.disconnect()
                },
                showSignOutAction = false,
                allowInterruptSwitch = true
            )
        }

        // Fast Node Switcher BottomSheet right inside the connecting screen
        if (showNodePickerSheet) {
            ModalBottomSheet(
                onDismissRequest = { showNodePickerSheet = false },
                containerColor = palette.cardBackground,
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "快速切换加速节点 (${clashStore.nodes.size})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { clashStore.testAllNodes(selectFastest = true) },
                            enabled = clashStore.isCoreRunning && !clashStore.isTestingAll
                        ) {
                            Text(
                                text = if (clashStore.isTestingAll) "测速中..." else "自动选最快",
                                fontSize = 12.sp,
                                color = palette.brandBlue
                            )
                        }
                    }
                    HorizontalDivider(color = palette.divider, thickness = 0.5.dp)

                    if (clashStore.nodes.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            TextButton(onClick = {
                                showNodePickerSheet = false
                                showFullClashConfig = true
                            }) {
                                Text("暂无节点，去导入订阅链接 →", color = palette.brandBlue)
                            }
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                        ) {
                            items(clashStore.nodes.toList(), key = { it.name }) { node ->
                                val isSelected = node.name == clashStore.selectedNode
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(if (isSelected) palette.brandBlueSoft.copy(alpha = 0.55f) else Color.Transparent)
                                        .clickable {
                                            clashStore.selectNode(node.name)
                                            if (!clashStore.isEnabled) {
                                                clashStore.setAcceleratorEnabled(true)
                                            }
                                            elapsedSec = 0
                                            showNodePickerSheet = false
                                        }
                                        .padding(horizontal = 18.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) palette.brandBlue else palette.searchBarBackground),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check(),
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = node.name,
                                            fontSize = 14.sp,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (isSelected) palette.brandBlue else palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = node.type,
                                            fontSize = 11.sp,
                                            color = palette.textTertiary
                                        )
                                    }
                                    val delayLabel = when {
                                        node.testing -> "测速..."
                                        node.delayMs == null -> "测速"
                                        node.delayMs < 0 -> "超时"
                                        else -> "${node.delayMs}ms"
                                    }
                                    val delayColor = when {
                                        node.testing -> palette.textTertiary
                                        node.delayMs == null -> palette.brandBlue
                                        node.delayMs < 0 -> palette.unreadBadgeRed
                                        node.delayMs < 200 -> Color(0xFF23C559)
                                        node.delayMs < 500 -> Color(0xFFFFA000)
                                        else -> palette.unreadBadgeRed
                                    }
                                    Text(
                                        text = delayLabel,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = delayColor,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable { clashStore.testNodeDelay(node.name) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
}

/**
 * Crisp pure-Compose vector emblem matching the flat tactile QQCord launcher icon.
 */
@Composable
private fun QQCordFlatEmblem(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val s = minOf(w, h) / 1024f

        // Rounded squircle satin gradient backdrop
        drawRoundRect(
            brush = Brush.linearGradient(
                colors = listOf(Color(0xFF5865F2), Color(0xFF4575F7), Color(0xFF1E96FA)),
                start = Offset(0f, 0f),
                end = Offset(w, h)
            ),
            cornerRadius = CornerRadius(240f * s, 240f * s),
            size = Size(w, h)
        )

        // Headset arc
        val band = Path().apply {
            moveTo(270f * s, 520f * s)
            cubicTo(270f * s, 356f * s, 372f * s, 254f * s, 512f * s, 254f * s)
            cubicTo(652f * s, 254f * s, 754f * s, 356f * s, 754f * s, 520f * s)
        }
        drawPath(
            path = band,
            color = Color(0xFF2C334A),
            style = Stroke(width = 48f * s, cap = StrokeCap.Round)
        )

        // Left & right flat earcups
        drawRoundRect(
            color = Color(0xFF272D42),
            topLeft = Offset(214f * s, 434f * s),
            size = Size(78f * s, 160f * s),
            cornerRadius = CornerRadius(38f * s, 38f * s)
        )
        drawRoundRect(
            color = Color(0xFF829BFF),
            topLeft = Offset(238f * s, 474f * s),
            size = Size(16f * s, 80f * s),
            cornerRadius = CornerRadius(8f * s, 8f * s)
        )
        drawRoundRect(
            color = Color(0xFF272D42),
            topLeft = Offset(732f * s, 434f * s),
            size = Size(78f * s, 160f * s),
            cornerRadius = CornerRadius(38f * s, 38f * s)
        )
        drawRoundRect(
            color = Color(0xFF829BFF),
            topLeft = Offset(770f * s, 474f * s),
            size = Size(16f * s, 80f * s),
            cornerRadius = CornerRadius(8f * s, 8f * s)
        )

        // Penguin head silhouette
        val head = Path().apply {
            moveTo(512f * s, 268f * s)
            cubicTo(656f * s, 268f * s, 742f * s, 368f * s, 742f * s, 522f * s)
            cubicTo(742f * s, 666f * s, 654f * s, 752f * s, 512f * s, 752f * s)
            cubicTo(370f * s, 752f * s, 282f * s, 666f * s, 282f * s, 522f * s)
            cubicTo(282f * s, 368f * s, 368f * s, 268f * s, 512f * s, 268f * s)
            close()
        }
        drawPath(head, color = Color(0xFF1D2233))

        // White face mask
        val face = Path().apply {
            moveTo(512f * s, 394f * s)
            cubicTo(482f * s, 354f * s, 410f * s, 352f * s, 366f * s, 400f * s)
            cubicTo(324f * s, 446f * s, 320f * s, 536f * s, 350f * s, 604f * s)
            cubicTo(380f * s, 672f * s, 444f * s, 704f * s, 512f * s, 704f * s)
            cubicTo(580f * s, 704f * s, 644f * s, 672f * s, 674f * s, 604f * s)
            cubicTo(704f * s, 536f * s, 700f * s, 446f * s, 658f * s, 400f * s)
            cubicTo(614f * s, 352f * s, 542f * s, 354f * s, 512f * s, 394f * s)
            close()
        }
        drawPath(face, color = Color.White)

        // Eyes
        drawRoundRect(
            color = Color(0xFF181C2A),
            topLeft = Offset(404f * s, 454f * s),
            size = Size(48f * s, 70f * s),
            cornerRadius = CornerRadius(24f * s, 24f * s)
        )
        drawCircle(color = Color.White, radius = 9f * s, center = Offset(421f * s, 475f * s))
        drawRoundRect(
            color = Color(0xFF181C2A),
            topLeft = Offset(572f * s, 454f * s),
            size = Size(48f * s, 70f * s),
            cornerRadius = CornerRadius(24f * s, 24f * s)
        )
        drawCircle(color = Color.White, radius = 9f * s, center = Offset(589f * s, 475f * s))

        // Two-tone flat golden beak
        val beakLower = Path().apply {
            moveTo(454f * s, 556f * s)
            cubicTo(454f * s, 542f * s, 478f * s, 532f * s, 512f * s, 532f * s)
            cubicTo(546f * s, 532f * s, 570f * s, 542f * s, 570f * s, 556f * s)
            cubicTo(570f * s, 582f * s, 544f * s, 608f * s, 512f * s, 608f * s)
            cubicTo(480f * s, 608f * s, 454f * s, 582f * s, 454f * s, 556f * s)
            close()
        }
        drawPath(beakLower, color = Color(0xFFF59E0B))
        val beakUpper = Path().apply {
            moveTo(454f * s, 556f * s)
            cubicTo(454f * s, 540f * s, 478f * s, 528f * s, 512f * s, 528f * s)
            cubicTo(546f * s, 528f * s, 570f * s, 540f * s, 570f * s, 556f * s)
            cubicTo(554f * s, 568f * s, 534f * s, 574f * s, 512f * s, 574f * s)
            cubicTo(490f * s, 574f * s, 470f * s, 568f * s, 454f * s, 556f * s)
            close()
        }
        drawPath(beakUpper, color = Color(0xFFFFC824))

        // QQ Coral-red scarf
        val scarfTail = Path().apply {
            moveTo(556f * s, 712f * s)
            lineTo(622f * s, 698f * s)
            lineTo(638f * s, 770f * s)
            cubicTo(641f * s, 782f * s, 633f * s, 794f * s, 620f * s, 796f * s)
            lineTo(580f * s, 802f * s)
            cubicTo(567f * s, 804f * s, 556f * s, 795f * s, 554f * s, 782f * s)
            close()
        }
        drawPath(scarfTail, color = Color(0xFFD62B34))

        val scarf = Path().apply {
            moveTo(318f * s, 626f * s)
            cubicTo(366f * s, 674f * s, 434f * s, 698f * s, 512f * s, 698f * s)
            cubicTo(590f * s, 698f * s, 658f * s, 674f * s, 706f * s, 626f * s)
            cubicTo(716f * s, 616f * s, 732f * s, 622f * s, 734f * s, 636f * s)
            cubicTo(736f * s, 656f * s, 726f * s, 676f * s, 708f * s, 692f * s)
            cubicTo(654f * s, 738f * s, 586f * s, 760f * s, 512f * s, 760f * s)
            cubicTo(438f * s, 760f * s, 370f * s, 738f * s, 316f * s, 692f * s)
            cubicTo(298f * s, 676f * s, 288f * s, 656f * s, 290f * s, 636f * s)
            cubicTo(292f * s, 622f * s, 308f * s, 616f * s, 318f * s, 626f * s)
            close()
        }
        drawPath(scarf, color = Color(0xFFFF5257))
    }
}
