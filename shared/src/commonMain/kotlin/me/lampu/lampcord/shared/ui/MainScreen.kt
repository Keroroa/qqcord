package me.lampu.lampcord.shared.ui

import me.lampu.lampcord.shared.generated.resources.Res
import me.lampu.lampcord.shared.generated.resources.dismiss
import org.jetbrains.compose.resources.stringResource

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.ui.baseplates.*
import me.lampu.lampcord.shared.ui.components.*
import me.lampu.lampcord.shared.utils.getPlatformName
import org.koin.compose.koinInject

private sealed interface MainScreenStage {
    data class Connected(val epoch: Long) : MainScreenStage
    data class Connecting(val epoch: Long) : MainScreenStage
    data object LoggedOut : MainScreenStage
}

@Composable
fun MainScreen(
    navigationStore: NavigationStore = koinInject(),
    messageStore: MessageStore = koinInject(),
    errorStore: AppErrorStore = koinInject(),
    profileStore: ProfileStore = koinInject(),
    voiceStore: VoiceStore = koinInject(),
    userStore: UserStore = koinInject(),
    guildStore: GuildStore = koinInject(),
    tokenStore: TokenStore = koinInject(),
    settingsStore: SettingsStore = koinInject(),
    sessionManager: SessionManager = koinInject(),
    onExitApp: () -> Unit = {}
) {
    val currentUser by userStore.currentUser.collectAsState()
    val guilds by guildStore.guilds.collectAsState()
    val sessionEpoch by sessionManager.sessionEpoch.collectAsState()
    val accountNotice by sessionManager.accountNotice.collectAsState()

    LaunchedEffect(accountNotice) {
        if (accountNotice != null) {
            delay(4000)
            sessionManager.clearAccountNotice()
        }
    }

    var showOnboarding by remember {
        mutableStateOf(
            if (Settings.shared.onboardingCompleted) {
                false
            } else if (Settings.shared.discordToken.isNotBlank() || tokenStore.getAccounts().isNotEmpty()) {
                // Existing user/install migration: don't show onboarding
                Settings.shared.onboardingCompleted = true
                false
            } else {
                true
            }
        )
    }

    if (showOnboarding) {
        OnboardingScreen(
            onCompleted = { showOnboarding = false }
        )
        return
    }

    CompositionLocalProvider(
        LocalCurrentUser provides currentUser,
        LocalGuilds provides guilds
    ) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val reduceMotion = Settings.shared.reduceMotion

        val loadingMessage = remember(navigationStore.isConnecting, messageStore.loadingMessages.size, settingsStore.qqUiEnabled) {
            if (navigationStore.isConnecting) {
                if (settingsStore.qqUiEnabled) {
                    "正在连接消息服务..."
                } else if (messageStore.loadingMessages.isNotEmpty()) {
                    messageStore.loadingMessages.random()
                } else "Connecting to Discord..."
            } else ""
        }

        // Desktop layouts show the call in the sidebar instead
        val hasVoiceBar = voiceStore.activeChannel != null &&
            !me.lampu.lampcord.shared.ui.baseplates.usesDesktopBaseplate(maxWidth)
        Column(Modifier.fillMaxSize().then(if (hasVoiceBar) Modifier.statusBarsPadding() else Modifier)) {
            if (hasVoiceBar) VoiceConnectionPanel(voiceStore)
            if (navigationStore.isConnected && navigationStore.isConnecting) {
                Column(Modifier.fillMaxWidth()) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = loadingMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }
            val stage = when {
                navigationStore.isConnected -> MainScreenStage.Connected(sessionEpoch)
                navigationStore.isConnecting || (!RustCoreMode.enabled && Settings.shared.discordToken.isNotBlank()) ->
                    MainScreenStage.Connecting(sessionEpoch)
                else -> MainScreenStage.LoggedOut
            }
            AnimatedContent(
                modifier = Modifier.weight(1f),
                targetState = stage,
                transitionSpec = {
                    if (reduceMotion) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(tween(300)).togetherWith(fadeOut(tween(300)))
                    }
                },
                label = "MainScreenContentTransition"
            ) { currentStage ->
                when (currentStage) {
                    is MainScreenStage.Connected -> {
                        MainAdaptiveScaffold(
                            navigationStore = navigationStore,
                            profileStore = profileStore,
                            userStore = userStore,
                            voiceStore = voiceStore,
                            onExitApp = onExitApp
                        )
                    }
                    is MainScreenStage.Connecting -> {
                        if (settingsStore.qqUiEnabled) {
                            me.lampu.lampcord.shared.ui.qq.QQConnectingScreen()
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    ContainedLoadingIndicator(modifier = Modifier.size(48.dp))
                                    Spacer(Modifier.height(16.dp))
                                    Text(
                                        text = loadingMessage,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        LoginScreen(
                            onLoginSuccess = {  }
                        )
                    }
                }
            }
        }
        if (navigationStore.isConnected) VoiceCallDialogs()

        if (navigationStore.isConnected) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                InAppNotificationHost()
            }
        }

        accountNotice?.let { notice ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                Surface(
                    color = if (settingsStore.qqUiEnabled) Color(0xFF1E293B) else MaterialTheme.colorScheme.inverseSurface,
                    contentColor = if (settingsStore.qqUiEnabled) Color.White else MaterialTheme.colorScheme.inverseOnSurface,
                    shape = RoundedCornerShape(14.dp),
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = notice,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            onClick = { sessionManager.clearAccountNotice() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("知道了", fontSize = 12.sp, color = Color(0xFF38BDF8))
                        }
                    }
                }
            }
        }

        val errors = errorStore.errors
        if (errors.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(8.dp),
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(errors.first().message, modifier = Modifier.weight(1f))
                        TextButton(onClick = { errorStore.clear() }) {
                            Text(stringResource(Res.string.dismiss))
                        }
                    }
                }
            }
        }

        if (navigationStore.isQuickSwitcherVisible) {
            QuickSwitcher(
                onDismiss = { navigationStore.isQuickSwitcherVisible = false }
            )
        }

        navigationStore.forwardingMessage?.let { message ->
            ForwardDialog(
                message = message,
                onDismiss = { navigationStore.forwardingMessage = null }
            )
        }
    }
    }
}
