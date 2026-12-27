package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.state.TranslationStyle
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons

@Composable
internal fun QQChatTopBar(
    title: String,
    subtitle: String?,
    isTyping: Boolean,
    presenceColor: Color?,
    canSwitchChannel: Boolean,
    unreadCount: Int,
    onBack: () -> Unit,
    onTitleClick: () -> Unit,
    onOpenSearch: () -> Unit,
    menu: @Composable (searchInMenu: Boolean, dismiss: () -> Unit) -> Unit
) {
    val palette = LocalQQPalette.current
    var expanded by remember { mutableStateOf(false) }
    Surface(color = palette.topBarBackground, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .heightIn(min = 56.dp)
                .padding(start = 4.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .clickable(role = Role.Button, onClick = onBack)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft(), "返回", Modifier.size(28.dp), palette.textPrimary)
                if (unreadCount > 0) {
                    Text(
                        text = if (unreadCount > 99) "99+" else unreadCount.toString(),
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .background(palette.searchBarBackground, CircleShape)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Measure after the back button, including its actual unread badge and safe-area insets.
            BoxWithConstraints(Modifier.weight(1f)) {
                val titleBudget = with(LocalDensity.current) { 144.sp.toDp() } +
                    if (canSwitchChannel) 30.dp else 12.dp
                val inlineSearch = maxWidth >= titleBudget + 96.dp
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (canSwitchChannel) "切换频道" else "聊天详情",
                                onClick = onTitleClick
                            )
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = title,
                                modifier = Modifier.weight(1f, fill = false),
                                fontSize = 17.sp,
                                lineHeight = 22.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (canSwitchChannel) {
                                Spacer(Modifier.width(2.dp))
                                Icon(Icons.Rounded.ExpandMore(), null, Modifier.size(16.dp), palette.textSecondary)
                            }
                        }
                        if (!subtitle.isNullOrBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (presenceColor != null) {
                                    Box(Modifier.size(7.dp).background(presenceColor, CircleShape))
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(
                                    text = subtitle,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = if (isTyping) palette.serverTagText else palette.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (inlineSearch) {
                        IconButton(onClick = onOpenSearch, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Search(), "搜索消息", Modifier.size(22.dp), palette.textPrimary)
                        }
                    }
                    Box {
                        IconButton(onClick = { expanded = true }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.MoreHoriz(), "更多聊天操作", Modifier.size(24.dp), palette.textPrimary)
                        }
                        DropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false },
                            containerColor = palette.cardBackground,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.widthIn(min = 224.dp, max = 280.dp)
                        ) {
                            menu(!inlineSearch) { expanded = false }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QQChatActions(
    onSearch: (() -> Unit)?,
    onDetails: (() -> Unit)?,
    isFavorite: Boolean,
    onFavorite: () -> Unit,
    onSummary: () -> Unit,
    onGlossary: () -> Unit,
    autoTranslate: Boolean,
    onToggleTranslation: () -> Unit,
    effectiveStyle: TranslationStyle,
    styleOverride: String?,
    onSelectStyle: (String) -> Unit,
    dismiss: () -> Unit
) {
    val palette = LocalQQPalette.current
    var choosingStyle by remember { mutableStateOf(false) }
    fun runAction(action: () -> Unit) {
        dismiss()
        action()
    }
    if (choosingStyle) {
        ChatAction("翻译风格", Icons.AutoMirrored.Rounded.ArrowBack(), { choosingStyle = false })
        HorizontalDivider(color = palette.divider)
        val options = listOf(null, TranslationStyle.CASUAL, TranslationStyle.TECH, TranslationStyle.GAMING, TranslationStyle.FORMAL)
        options.forEach { style ->
            val selected = if (style == null) styleOverride.isNullOrBlank() else style.code == styleOverride
            DropdownMenuItem(
                text = {
                    Text(
                        style?.label ?: "跟随全局设置",
                        fontSize = 15.sp,
                        color = if (selected) palette.serverTagText else palette.textPrimary
                    )
                },
                trailingIcon = {
                    if (selected) Icon(Icons.Rounded.Check(), "已选中", Modifier.size(20.dp), palette.serverTagText)
                },
                onClick = { runAction { onSelectStyle(style?.code ?: "AUTO") } }
            )
        }
    } else {
        if (onSearch != null) ChatAction("搜索消息", Icons.Rounded.Search(), { runAction(onSearch) })
        if (onDetails != null) ChatAction("聊天详情", Icons.Rounded.Group(), { runAction(onDetails) })
        ChatAction(
            if (isFavorite) "取消收藏" else "收藏聊天",
            if (isFavorite) Icons.Filled.Star() else Icons.Rounded.Star(),
            { runAction(onFavorite) },
            highlighted = isFavorite
        )
        HorizontalDivider(color = palette.divider, modifier = Modifier.padding(vertical = 4.dp))
        ChatAction("AI 爬楼速览", Icons.Rounded.AutoAwesome(), { runAction(onSummary) })
        ChatAction("提取聊天术语", Icons.Rounded.MenuBook(), { runAction(onGlossary) })
        ChatAction("自动翻译", Icons.Rounded.Language(), onToggleTranslation, highlighted = autoTranslate) {
            Switch(checked = autoTranslate, onCheckedChange = null)
        }
        ChatAction("翻译风格", Icons.Rounded.Tune(), { choosingStyle = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(effectiveStyle.shortLabel, fontSize = 13.sp, color = palette.textSecondary)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight(), null, Modifier.size(18.dp), palette.textSecondary)
            }
        }
    }
}

@Composable
private fun ChatAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    val palette = LocalQQPalette.current
    DropdownMenuItem(
        text = { Text(label, fontSize = 15.sp, color = palette.textPrimary) },
        leadingIcon = {
            Icon(icon, null, Modifier.size(20.dp), if (highlighted) palette.serverTagText else palette.textSecondary)
        },
        trailingIcon = trailing,
        onClick = onClick
    )
}
