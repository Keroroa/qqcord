package me.lampu.lampcord.shared.ui.qq

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.lampu.lampcord.shared.clash.ClashNode
import me.lampu.lampcord.shared.clash.ClashProxyStore
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.ui.components.PlatformBackHandler
import me.lampu.lampcord.shared.ui.icons.Icon
import me.lampu.lampcord.shared.ui.icons.Icons
import org.koin.compose.koinInject

/**
 * Built-in Clash (mihomo) Accelerator Screen:
 * Import subscription URLs (Clash YAML / V2Ray / SS / VMess / VLESS / Trojan / Hysteria2),
 * switch nodes with 1 tap, test real Discord latency, and accelerate QQCord without system VPN permission.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClashAcceleratorScreen(
    onBack: () -> Unit,
    clashStore: ClashProxyStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
) {
    PlatformBackHandler(onBack = onBack)

    var subUrlInput by remember { mutableStateOf(settingsStore.clashSubscriptionUrl) }
    var searchQuery by remember { mutableStateOf("") }
    var showRawImportDialog by remember { mutableStateOf(false) }
    var rawPasteInput by remember { mutableStateOf("") }
    var showLogs by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (clashStore.nodes.isEmpty() && clashStore.isCoreRunning) {
            clashStore.refreshNodes()
        }
    }

    val filteredNodes = remember(clashStore.nodes.toList(), searchQuery) {
        val list = clashStore.nodes.toList()
        if (searchQuery.isBlank()) list
        else list.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
                it.type.contains(searchQuery, ignoreCase = true)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("内置 Clash 节点加速", fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack(), contentDescription = "返回")
                    }
                },
                actions = {
                    if (clashStore.isCoreRunning) {
                        IconButton(onClick = { clashStore.refreshNodes() }) {
                            Icon(Icons.Rounded.Refresh(), contentDescription = "刷新节点")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Master Accelerator Status Card
            item(key = "status_card") {
                val activeGreen = Color(0xFF23C559)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (clashStore.isEnabled) activeGreen.copy(alpha = 0.16f)
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Public(),
                                    contentDescription = null,
                                    tint = if (clashStore.isEnabled) activeGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (clashStore.isEnabled) "内置加速已开启" else "内置加速未开启",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                val subLine = when {
                                    clashStore.isEnabled && clashStore.selectedNode.isNotBlank() -> {
                                        val delayStr = clashStore.activeNodeDelayMs?.takeIf { it > 0 }?.let { " · ${it}ms" } ?: ""
                                        "当前节点：${clashStore.selectedNode}$delayStr"
                                    }
                                    clashStore.isSupported -> "仅加速本应用流量，无需系统 VPN 权限"
                                    else -> "当前平台不支持内置 Clash 内核"
                                }
                                Text(
                                    text = subLine,
                                    fontSize = 12.sp,
                                    color = if (clashStore.isEnabled) activeGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = clashStore.isEnabled,
                                enabled = clashStore.isSupported && !clashStore.isBusy,
                                onCheckedChange = { clashStore.setAcceleratorEnabled(it) }
                            )
                        }

                        if (clashStore.isCoreRunning) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = "mihomo 服务保活中 · 127.0.0.1:${settingsStore.clashMixedPort}",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                                OutlinedButton(
                                    onClick = { clashStore.reconnectDiscordGateway() },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("重连 Discord", fontSize = 11.sp)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "忽略节点自签 TLS 证书",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "已自动注入系统根证书；仅当机场使用自签证书导致超时时开启",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settingsStore.clashSkipCertVerify,
                                enabled = clashStore.isSupported && !clashStore.isBusy,
                                onCheckedChange = { clashStore.setSkipCertVerify(it) }
                            )
                        }

                        clashStore.statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        clashStore.errorMessage?.let { err ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = err,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 2. Subscription URL Import Card
            item(key = "sub_card") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "导入订阅链接",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "支持标准 Clash / Mihomo 订阅链接，也兼容 Base64 / VLESS / VMess / Trojan / Shadowsocks / Hysteria2 订阅。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedTextField(
                            value = subUrlInput,
                            onValueChange = { subUrlInput = it },
                            label = { Text("订阅链接 (URL)") },
                            placeholder = { Text("https://example.com/api/v1/client/subscribe?token=...") },
                            singleLine = true,
                            trailingIcon = if (subUrlInput.isNotEmpty()) {
                                {
                                    IconButton(onClick = { subUrlInput = "" }) {
                                        Icon(Icons.Rounded.Close(), contentDescription = "清空", modifier = Modifier.size(18.dp))
                                    }
                                }
                            } else null,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (settingsStore.clashSubscriptionInfo.isNotBlank()) {
                            Text(
                                text = "套餐信息：${settingsStore.clashSubscriptionInfo}",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = { clashStore.importSubscription(subUrlInput) },
                                enabled = clashStore.isSupported && !clashStore.isBusy && subUrlInput.isNotBlank(),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (clashStore.isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("导入中...")
                                } else {
                                    Text("导入并更新节点")
                                }
                            }

                            OutlinedButton(
                                onClick = { showRawImportDialog = true },
                                enabled = clashStore.isSupported && !clashStore.isBusy,
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text("粘贴节点")
                            }
                        }
                    }
                }
            }

            // 3. Node List Controls & Search
            item(key = "nodes_header") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "节点列表 (${clashStore.nodes.size})",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { clashStore.testAllNodes(selectFastest = false) },
                                enabled = clashStore.isCoreRunning && !clashStore.isTestingAll && clashStore.nodes.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(if (clashStore.isTestingAll) "测速中..." else "全部测速", fontSize = 12.sp)
                            }
                            FilledTonalButton(
                                onClick = { clashStore.testAllNodes(selectFastest = true) },
                                enabled = clashStore.isCoreRunning && !clashStore.isTestingAll && clashStore.nodes.isNotEmpty(),
                                shape = RoundedCornerShape(50),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier.height(32.dp)
                            ) {
                                Text("自动选最快", fontSize = 12.sp)
                            }
                        }

                        if (clashStore.nodes.size > 6) {
                            OutlinedTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                placeholder = { Text("搜索节点名（如 香港 / 日本 / 新加坡）", fontSize = 13.sp) },
                                leadingIcon = { Icon(Icons.Rounded.Search(), null, modifier = Modifier.size(18.dp)) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            // 4. Node Items
            if (filteredNodes.isEmpty()) {
                item(key = "nodes_empty") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (clashStore.nodes.isEmpty()) "尚未导入节点，请在上方填写订阅链接并导入" else "没有匹配的节点",
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                itemsIndexed(filteredNodes, key = { idx, node -> "${idx}_${node.name}" }) { _, node ->
                    ClashNodeRow(
                        node = node,
                        isSelected = node.name == clashStore.selectedNode,
                        onSelect = { clashStore.selectNode(node.name) },
                        onTestDelay = { clashStore.testNodeDelay(node.name) }
                    )
                }
            }

            // 5. Collapsible Mihomo Logs
            item(key = "logs_card") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showLogs = !showLogs },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "内核运行日志",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showLogs) Icons.Rounded.ExpandMore() else Icons.Rounded.ChevronRight(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        AnimatedVisibility(visible = showLogs) {
                            val logs = remember(showLogs, clashStore.statusMessage, clashStore.errorMessage, clashStore.isCoreRunning) {
                                clashStore.recentLogs().takeLast(25)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                if (logs.isEmpty()) {
                                    Text("暂无日志", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    logs.forEach { line ->
                                        Text(
                                            text = line,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            lineHeight = 14.sp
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

    if (showRawImportDialog) {
        AlertDialog(
            onDismissRequest = { showRawImportDialog = false },
            title = { Text("粘贴节点链接或 Clash YAML") },
            text = {
                OutlinedTextField(
                    value = rawPasteInput,
                    onValueChange = { rawPasteInput = it },
                    placeholder = { Text("粘贴 vless:// / trojan:// / ss:// / vmess:// / hysteria2:// 或 Clash YAML 配置") },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val content = rawPasteInput
                    showRawImportDialog = false
                    rawPasteInput = ""
                    clashStore.importRawConfigOrLinks(content)
                }) { Text("导入") }
            },
            dismissButton = {
                TextButton(onClick = { showRawImportDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ClashNodeRow(
    node: ClashNode,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onTestDelay: () -> Unit,
) {
    val activeBlue = MaterialTheme.colorScheme.primary
    val green = Color(0xFF23C559)
    val amber = Color(0xFFFFA000)
    val red = Color(0xFFF23F43)

    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(13.dp),
        color = if (isSelected) activeBlue.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) activeBlue else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check(),
                        contentDescription = "已选中",
                        tint = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) activeBlue else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = node.type,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.width(8.dp))

            val delayText = when {
                node.testing -> "测速..."
                node.delayMs == null -> "测速"
                node.delayMs < 0 -> "超时"
                else -> "${node.delayMs} ms"
            }
            val delayColor = when {
                node.testing -> MaterialTheme.colorScheme.onSurfaceVariant
                node.delayMs == null -> MaterialTheme.colorScheme.primary
                node.delayMs < 0 -> red
                node.delayMs < 200 -> green
                node.delayMs < 500 -> amber
                else -> red
            }

            Surface(
                onClick = onTestDelay,
                shape = RoundedCornerShape(50),
                color = delayColor.copy(alpha = 0.12f)
            ) {
                Text(
                    text = delayText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = delayColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}
