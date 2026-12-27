package me.lampu.lampcord.shared.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.lampu.lampcord.shared.state.SettingsStore
import me.lampu.lampcord.shared.ui.components.settings.*
import me.lampu.lampcord.shared.model.UserSettings
import me.lampu.lampcord.shared.generated.resources.Res
import me.lampu.lampcord.shared.generated.resources.developer_mode
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_advanced
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_clear_cache
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_clear_cache_desc
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_data_management
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_developer_mode_desc
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_developer_settings
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_reset_app_state
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_reset_app_state_desc
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_show_hidden_channels
import me.lampu.lampcord.shared.generated.resources.lampcord_settings_show_hidden_channels_desc
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
fun AdvancedSettings(
    onBack: () -> Unit,
    settingsStore: SettingsStore = koinInject()
) {
    var showClashScreen by remember { mutableStateOf(false) }
    if (showClashScreen) {
        me.lampu.lampcord.shared.ui.qq.ClashAcceleratorScreen(
            onBack = { showClashScreen = false }
        )
        return
    }
    SettingsSubScreen(
        title = stringResource(Res.string.lampcord_settings_advanced),
        onNavigateBack = onBack
    ) {
        AdvancedSettingsContent(
            settingsStore = settingsStore,
            onOpenClashAccelerator = { showClashScreen = true }
        )
    }
}

@Composable
fun AdvancedSettingsContent(
    settingsStore: SettingsStore = koinInject(),
    onOpenClashAccelerator: (() -> Unit)? = null
) {
    val clashStore: me.lampu.lampcord.shared.clash.ClashProxyStore = koinInject()
    var showInlineClash by remember { mutableStateOf(false) }
    if (showInlineClash) {
        me.lampu.lampcord.shared.ui.qq.ClashAcceleratorScreen(
            onBack = { showInlineClash = false }
        )
        return
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        val devMode = settingsStore.userSettings?.developer_mode ?: false
        val context = LocalPlatformContext.current
        val scope = rememberCoroutineScope()
        Material3SettingsGroup(
            title = stringResource(Res.string.lampcord_settings_developer_settings),
            items = listOf(
                switchSettingsItem(
                    title = stringResource(Res.string.developer_mode),
                    description = stringResource(Res.string.lampcord_settings_developer_mode_desc),
                    checked = devMode,
                    onCheckedChange = {
                        settingsStore.updateUserSettings(UserSettings.Partial(developer_mode = it))
                    }
                ),
                switchSettingsItem(
                    title = stringResource(Res.string.lampcord_settings_show_hidden_channels),
                    description = stringResource(Res.string.lampcord_settings_show_hidden_channels_desc),
                    checked = settingsStore.showHiddenChannels,
                    onCheckedChange = {
                        settingsStore.showHiddenChannels = it
                    }
                )
            )
        )

        if (clashStore.isSupported) {
            Material3SettingsGroup(
                title = "内置 Clash 节点加速",
                items = listOf(
                    switchSettingsItem(
                        title = "开启内置节点加速",
                        description = if (clashStore.selectedNode.isNotBlank()) {
                            "当前节点：${clashStore.selectedNode}"
                        } else {
                            "导入 Clash 订阅链接后可直接加速 Discord 连接，无需系统 VPN"
                        },
                        checked = clashStore.isEnabled,
                        onCheckedChange = { clashStore.setAcceleratorEnabled(it) }
                    ),
                    navigationSettingsItem(
                        icon = { me.lampu.lampcord.shared.ui.icons.Icons.Rounded.Public() },
                        title = "导入订阅与切换节点",
                        description = if (clashStore.nodes.isNotEmpty()) "已导入 ${clashStore.nodes.size} 个节点" else "点击填写订阅链接",
                        onClick = {
                            if (onOpenClashAccelerator != null) onOpenClashAccelerator()
                            else showInlineClash = true
                        }
                    )
                )
            )
        }

        var proxyUrlText by remember { mutableStateOf(settingsStore.httpProxyUrl) }

        Material3SettingsGroup(
            title = "Network & Proxy",
            content = {
                OutlinedTextField(
                    value = proxyUrlText,
                    onValueChange = {
                        proxyUrlText = it
                        settingsStore.httpProxyUrl = it.trim()
                    },
                    label = { Text("HTTP Proxy URL") },
                    placeholder = { Text("e.g. http://127.0.0.1:8080") },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    singleLine = true
                )
            },
            footer = {
                Text("Routing traffic through a proxy may put your account at risk. Leave blank to use environment variables or direct connection.")
            }
        )

        Material3SettingsGroup(
            title = stringResource(Res.string.lampcord_settings_data_management),
            items = listOf(
                Material3SettingsItem(
                    title = { Text(stringResource(Res.string.lampcord_settings_clear_cache)) },
                    description = { Text(stringResource(Res.string.lampcord_settings_clear_cache_desc)) },
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val loader = SingletonImageLoader.get(context)
                                loader.diskCache?.clear()
                                loader.memoryCache?.clear()
                            }
                        }
                    }
                ),
                Material3SettingsItem(
                    title = { Text(stringResource(Res.string.lampcord_settings_reset_app_state)) },
                    description = { Text(stringResource(Res.string.lampcord_settings_reset_app_state_desc)) },
                    onClick = { /* TODO */ }
                )
            )
        )
    }
}
