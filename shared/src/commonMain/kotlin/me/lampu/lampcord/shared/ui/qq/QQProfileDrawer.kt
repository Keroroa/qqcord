package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.api.CdnUrls
import me.lampu.lampcord.shared.model.User
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.settings.ThemeMode
import me.lampu.lampcord.shared.state.PresenceStore
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.ui.components.AvatarWithDecoration
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons

/**
 * Classic NTQQ left slide-out personal drawer.
 */
@Composable
fun QQProfileDrawerContent(
    currentUser: User?,
    presenceStore: PresenceStore,
    settingsStore: SettingsStore,
    onCloseDrawer: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenAccountSwitcher: () -> Unit,
    onOpenStatusPicker: () -> Unit,
    onOpenCustomStatus: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAppearanceSettings: () -> Unit,
    onOpenAiTranslateSettings: () -> Unit,
    onOpenClashAccelerator: () -> Unit,
    onOpenQrScan: () -> Unit,
    onToggleDarkMode: () -> Unit,
    onSwitchToDiscordUi: () -> Unit,
    clashStore: me.lampu.lampcord.shared.clash.ClashProxyStore = org.koin.compose.koinInject(),
    tokenStore: me.lampu.lampcord.shared.state.TokenStore = org.koin.compose.koinInject(),
) {
    val palette = LocalQQPalette.current
    val savedAccounts by tokenStore.accountsFlow.collectAsState()
    val rawStatus = presenceStore.getUserStatus(
        currentUser?.id ?: "",
        currentUser?.id,
        settingsStore.userSettings?.status
    )
    val customStatus = settingsStore.userSettings?.custom_status?.text?.takeIf { it.isNotBlank() }
    val statusColor = qqStatusColor(rawStatus, palette)
    val statusLabel = qqStatusText(rawStatus)

    ModalDrawerSheet(
        modifier = Modifier.width(304.dp),
        drawerContainerColor = palette.drawerBackground,
        drawerContentColor = palette.textPrimary,
        windowInsets = WindowInsets(0, 0, 0, 0)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top NTQQ profile header with subtle blue glow
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                palette.brandBlue.copy(alpha = if (palette.isDark) 0.22f else 0.14f),
                                palette.drawerBackground
                            )
                        )
                    )
                    .padding(horizontal = 20.dp, vertical = 22.dp)
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                onCloseDrawer()
                                onOpenProfile()
                            }
                            .padding(vertical = 4.dp)
                    ) {
                        AvatarWithDecoration(
                            avatarUrl = currentUser?.let { CdnUrls.getUserAvatarUrl(it.id, it.avatar, 128) },
                            decorationData = if (Settings.shared.showAvatarDecorations) currentUser?.avatar_decoration_data else null,
                            size = 58.dp
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentUser?.global_name ?: currentUser?.username ?: "未登录",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = currentUser?.username?.let { "@$it" } ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            onClick = {
                                onCloseDrawer()
                                onOpenAccountSwitcher()
                            },
                            shape = RoundedCornerShape(50),
                            color = palette.cardBackground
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
                                    text = if (savedAccounts.size > 1) "切号(${savedAccounts.size})" else "切号",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.brandBlue
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // Online status pill + custom signature
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                onCloseDrawer()
                                onOpenStatusPicker()
                            },
                            shape = RoundedCornerShape(50),
                            color = palette.cardBackground,
                            shadowElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(statusColor)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = statusLabel,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = palette.textPrimary
                                )
                            }
                        }

                        Surface(
                            onClick = {
                                onCloseDrawer()
                                onOpenCustomStatus()
                            },
                            shape = RoundedCornerShape(50),
                            color = palette.cardBackground.copy(alpha = 0.75f),
                            modifier = Modifier.weight(1f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = customStatus ?: "编辑个性签名...",
                                    fontSize = 12.sp,
                                    color = if (customStatus != null) palette.textPrimary else palette.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Rounded.Edit(),
                                    contentDescription = null,
                                    tint = palette.textTertiary,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Drawer menu list
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardBackground,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.AccountCircle(),
                            title = "个人名片",
                            subtitle = "资料与徽章",
                            onClick = {
                                onCloseDrawer()
                                onOpenProfile()
                            }
                        )
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.SwitchAccount(),
                            title = "切换账号 / 账号管理",
                            subtitle = if (savedAccounts.size > 1) {
                                "已保存 ${savedAccounts.size} 个账号 · 一键秒切"
                            } else {
                                "已登录 1 个账号 · 点击添加备用号"
                            },
                            onClick = {
                                onCloseDrawer()
                                onOpenAccountSwitcher()
                            }
                        )
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.Group(),
                            title = "在线状态",
                            subtitle = statusLabel,
                            onClick = {
                                onCloseDrawer()
                                onOpenStatusPicker()
                            }
                        )
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.Palette(),
                            title = "外观与主题",
                            subtitle = "字体、图标与显示",
                            onClick = {
                                onCloseDrawer()
                                onOpenAppearanceSettings()
                            }
                        )
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.Language(),
                            title = "AI 自动翻译",
                            subtitle = when {
                                !settingsStore.aiTranslateEnabled -> "未开启 · 支持免费谷歌 / AI API"
                                settingsStore.aiTranslateEngine == "FREE_GOOGLE" -> "已开启 · 免费谷歌翻译（免 Key）"
                                settingsStore.aiTranslateApiKey.isNotBlank() -> "已开启 · ${settingsStore.aiTranslateModel}"
                                else -> "已开启 · 请填写 API Key"
                            },
                            onClick = {
                                onCloseDrawer()
                                onOpenAiTranslateSettings()
                            }
                        )
                        if (clashStore.isSupported) {
                            HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                            QQDrawerMenuItem(
                                icon = Icons.Rounded.Public(),
                                title = "内置 Clash 节点加速",
                                subtitle = when {
                                    clashStore.isEnabled && clashStore.selectedNode.isNotBlank() -> {
                                        val ms = clashStore.activeNodeDelayMs?.takeIf { it > 0 }?.let { " · ${it}ms" } ?: ""
                                        "已加速 · ${clashStore.selectedNode}$ms"
                                    }
                                    clashStore.nodes.isNotEmpty() -> "未开启 · 已导入 ${clashStore.nodes.size} 个节点"
                                    else -> "未开启 · 点击导入订阅链接"
                                },
                                onClick = {
                                    onCloseDrawer()
                                    onOpenClashAccelerator()
                                }
                            )
                        }
                        HorizontalDivider(color = palette.divider, thickness = 0.5.dp, modifier = Modifier.padding(start = 52.dp))
                        QQDrawerMenuItem(
                            icon = Icons.Rounded.AutoAwesome(),
                            title = "扫一扫登录桌面端",
                            subtitle = "Discord QR 登录",
                            onClick = {
                                onCloseDrawer()
                                onOpenQrScan()
                            }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = palette.cardBackground,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    QQDrawerMenuItem(
                        icon = Icons.Rounded.Chat(),
                        title = "切换回原版 Discord 界面",
                        subtitle = "随时可在「外观」设置重新开启 QQ 模式",
                        onClick = {
                            onCloseDrawer()
                            onSwitchToDiscordUi()
                        }
                    )
                }
            }

            // Classic QQ bottom quick action bar (Settings + Dark/Light Mode)
            HorizontalDivider(color = palette.divider, thickness = 0.5.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                QQDrawerFooterButton(
                    icon = Icons.Rounded.Settings(),
                    label = "设置",
                    onClick = {
                        onCloseDrawer()
                        onOpenSettings()
                    }
                )
                val isDark = settingsStore.themeMode == ThemeMode.DARK ||
                    (settingsStore.themeMode == ThemeMode.AUTO && palette.isDark)
                QQDrawerFooterButton(
                    icon = if (isDark) Icons.Rounded.LightMode() else Icons.Rounded.DarkMode(),
                    label = if (isDark) "日间" else "夜间",
                    onClick = onToggleDarkMode
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = "QQCord v${me.lampu.lampcord.shared.update.APP_VERSION}",
                    fontSize = 11.sp,
                    color = palette.textSecondary
                )
            }
        }
    }
}

@Composable
private fun QQDrawerMenuItem(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.brandBlue,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = palette.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = palette.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight(),
            contentDescription = null,
            tint = palette.textTertiary,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun QQDrawerFooterButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val palette = LocalQQPalette.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = palette.textPrimary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = palette.textSecondary
        )
    }
}

fun qqStatusColor(status: String?, palette: QQPalette): Color = when (status) {
    "online", "mobile" -> palette.onlineGreen
    "idle" -> palette.idleAmber
    "dnd" -> palette.dndRed
    "streaming" -> Color(0xFF9147FF)
    else -> palette.offlineGray
}

fun qqStatusText(status: String?): String = when (status) {
    "mobile" -> "手机在线"
    "online" -> "在线"
    "idle" -> "离开"
    "dnd" -> "忙碌"
    "streaming" -> "直播中"
    else -> "离线"
}
