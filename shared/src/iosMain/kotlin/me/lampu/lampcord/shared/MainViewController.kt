package me.lampu.lampcord.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import me.lampu.lampcord.shared.state.ChannelNavigator
import me.lampu.lampcord.shared.state.DiscordLinkHandler
import me.lampu.lampcord.shared.state.SessionManager
import me.lampu.lampcord.shared.state.UserStore
import me.lampu.lampcord.shared.ui.App
import org.koin.compose.koinInject
import platform.UIKit.UIViewController
import kotlin.experimental.ExperimentalObjCName
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.ObjCName

@OptIn(ExperimentalObjCRefinement::class, ExperimentalObjCName::class)
@ObjCName("MainViewController")
fun MainViewController(): UIViewController {
    LampcordPlatform.initialize()
    return ComposeUIViewController {
        App()
        InboundLinks()
    }
}

@OptIn(ExperimentalObjCRefinement::class, ExperimentalObjCName::class)
@ObjCName("handleOpenUrl")
fun handleOpenUrl(url: String) {
    pendingLinks.trySend(url)
}

@OptIn(ExperimentalObjCRefinement::class, ExperimentalObjCName::class)
@ObjCName("handleNotificationTap")
fun handleNotificationTap(channelId: String, guildId: String?, accountId: String?) {
    if (channelId.isBlank()) return
    pendingNotificationTaps.trySend(Triple(channelId, guildId?.takeIf { it.isNotBlank() }, accountId?.takeIf { it.isNotBlank() }))
}

@Composable
private fun InboundLinks() {
    val discordLinks: DiscordLinkHandler = koinInject()
    val channelNavigator: ChannelNavigator = koinInject()
    val sessionManager: SessionManager = koinInject()
    val userStore: UserStore = koinInject()
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(discordLinks, uriHandler) {
        openUrlFlow().collect { url ->
            if (url.isEmpty() || discordLinks.open(url)) return@collect
            runCatching { uriHandler.openUri(url) }
        }
    }
    LaunchedEffect(channelNavigator, sessionManager, userStore) {
        notificationTapFlow().collect { (channelId, guildId, expectedAccountId) ->
            val activeAccountId = userStore.currentUser.value?.id
            if (expectedAccountId.isNullOrBlank()) {
                // Fail-closed: never route unattributed notifications across accounts
                return@collect
            }
            if (activeAccountId.isNullOrBlank()) {
                sessionManager.queuePendingNotification(channelId, guildId, expectedAccountId)
            } else if (expectedAccountId == activeAccountId) {
                channelNavigator.navigateToChannel(channelId, guildId)
            }
        }
    }
}

private val pendingLinks = Channel<String>(Channel.BUFFERED)
private val pendingNotificationTaps = Channel<Triple<String, String?, String?>>(Channel.BUFFERED)

fun openUrlFlow(): Flow<String> = pendingLinks.receiveAsFlow()
fun notificationTapFlow(): Flow<Triple<String, String?, String?>> = pendingNotificationTaps.receiveAsFlow()
