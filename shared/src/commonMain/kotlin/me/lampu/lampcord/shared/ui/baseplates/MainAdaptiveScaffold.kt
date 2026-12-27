package me.lampu.lampcord.shared.ui.baseplates

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import me.lampu.lampcord.shared.state.*
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.ui.components.*
import me.lampu.lampcord.shared.utils.getPlatformName
import org.koin.compose.koinInject

enum class WindowWidthBreakpoint {
    COMPACT, MEDIUM, EXPANDED, LARGE, EXTRA_LARGE
}

@Composable
fun calculateWidthBreakpoint(width: androidx.compose.ui.unit.Dp): WindowWidthBreakpoint {
    return when {
        width < 600.dp -> WindowWidthBreakpoint.COMPACT
        width < 840.dp -> WindowWidthBreakpoint.MEDIUM
        width < 1200.dp -> WindowWidthBreakpoint.EXPANDED
        width < 1600.dp -> WindowWidthBreakpoint.LARGE
        else -> WindowWidthBreakpoint.EXTRA_LARGE
    }
}

@Composable
fun MainAdaptiveScaffold(
    navigationStore: NavigationStore = koinInject(),
    profileStore: ProfileStore = koinInject(),
    userStore: UserStore = koinInject(),
    voiceStore: VoiceStore = koinInject(),
    onExitApp: () -> Unit = {}
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val widthBreakpoint = calculateWidthBreakpoint(maxWidth)

        val settingsStore: SettingsStore = koinInject()
        if (usesDesktopBaseplate(maxWidth)) {
            DesktopBaseplate(navigationStore, profileStore, voiceStore, widthBreakpoint)
        } else if (settingsStore.qqUiEnabled) {
            me.lampu.lampcord.shared.ui.qq.QQMobileBaseplate(
                navigationStore = navigationStore,
                profileStore = profileStore,
                userStore = userStore,
                voiceStore = voiceStore,
                onExitApp = onExitApp
            )
        } else {
            MobileBaseplate(
                navigationStore = navigationStore,
                profileStore = profileStore,
                userStore = userStore,
                voiceStore = voiceStore,
                onExitApp = onExitApp
            )
        }

        val channelApi: me.lampu.lampcord.shared.api.ChannelApi = koinInject()
        val selectedGuildId = navigationStore.selectedGuild?.id
        LaunchedEffect(selectedGuildId, settingsStore.qqUiEnabled) {
            // In QQ UI mode, never hijack the user's screen with automatic Discord Onboarding popups;
            // users can still open 频道与身份组 manually from the server menu whenever needed.
            if (settingsStore.qqUiEnabled) return@LaunchedEffect
            val guild = navigationStore.selectedGuild ?: return@LaunchedEffect
            if (navigationStore.isOnboardingDismissed(guild.id)) return@LaunchedEffect
            val onboarding = runCatching { channelApi.getGuildOnboarding(guild.id) }.getOrNull() ?: return@LaunchedEffect
            val hasInOnboarding = onboarding.prompts.any { it.in_onboarding }
            if (hasInOnboarding) {
                val completed = runCatching { channelApi.hasCompletedOnboarding(guild.id) }.getOrNull()
                if (completed == false && navigationStore.selectedGuild?.id == guild.id) {
                    navigationStore.isChannelsAndRolesVisible = true
                }
            }
        }
    }
}

/** Whether a window this wide uses the multi-column desktop layout. */
@Composable
fun usesDesktopBaseplate(width: androidx.compose.ui.unit.Dp): Boolean {
    val platform = getPlatformName()
    val isDesktop = platform == "desktop" || platform == "macos" || platform == "windows" || platform == "linux"
    return when (calculateWidthBreakpoint(width)) {
        WindowWidthBreakpoint.COMPACT -> false
        WindowWidthBreakpoint.MEDIUM -> isDesktop
        WindowWidthBreakpoint.EXPANDED, WindowWidthBreakpoint.LARGE, WindowWidthBreakpoint.EXTRA_LARGE -> true
    }
}
