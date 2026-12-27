package me.lampu.lampcord.shared.ui.qq

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import me.lampu.lampcord.shared.settings.FontOption
import me.lampu.lampcord.shared.settings.Settings
import me.lampu.lampcord.shared.state.ThemeStore
import me.lampu.lampcord.shared.ui.theme.LampcordShapes
import me.lampu.lampcord.shared.ui.theme.LampcordTypography
import me.lampu.lampcord.shared.ui.theme.rememberAppFontFamily
import org.koin.compose.koinInject

/**
 * NTQQ (QQ 9.x) color palette tokens for both light and dark modes.
 */
@Immutable
data class QQPalette(
    val isDark: Boolean,
    val brandBlue: Color,
    val brandBlueSoft: Color,
    val pageBackground: Color,
    val cardBackground: Color,
    val topBarBackground: Color,
    val bottomBarBackground: Color,
    val searchBarBackground: Color,
    val pinnedRowBackground: Color,
    val chatBackground: Color,
    val bubbleSelfBackground: Color,
    val bubbleSelfContent: Color,
    val bubbleOtherBackground: Color,
    val bubbleOtherContent: Color,
    val quoteBackgroundSelf: Color,
    val quoteBackgroundOther: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val divider: Color,
    val unreadBadgeRed: Color,
    val mutedBadgeGray: Color,
    val onlineGreen: Color,
    val idleAmber: Color,
    val dndRed: Color,
    val offlineGray: Color,
    val serverTagBackground: Color,
    val serverTagText: Color,
    val mentionHighlight: Color,
    val drawerBackground: Color,
)

val QQLightPalette = QQPalette(
    isDark = false,
    brandBlue = Color(0xFF0099FF),
    brandBlueSoft = Color(0xFFE6F4FF),
    pageBackground = Color(0xFFF5F6FA),
    cardBackground = Color(0xFFFFFFFF),
    topBarBackground = Color(0xFFFFFFFF),
    bottomBarBackground = Color(0xFFFBFBFD),
    searchBarBackground = Color(0xFFF0F2F5),
    pinnedRowBackground = Color(0xFFF4F6FA),
    chatBackground = Color(0xFFF2F3F7),
    bubbleSelfBackground = Color(0xFF0099FF),
    bubbleSelfContent = Color(0xFFFFFFFF),
    bubbleOtherBackground = Color(0xFFFFFFFF),
    bubbleOtherContent = Color(0xFF1A1C1E),
    quoteBackgroundSelf = Color(0x2E000000),
    quoteBackgroundOther = Color(0xFFF2F4F8),
    textPrimary = Color(0xFF191B1F),
    textSecondary = Color(0xFF6B7280),
    textTertiary = Color(0xFF9CA3AF),
    divider = Color(0xFFECEEF2),
    unreadBadgeRed = Color(0xFFF74C30),
    mutedBadgeGray = Color(0xFFC2C7D0),
    onlineGreen = Color(0xFF23C559),
    idleAmber = Color(0xFFFFB020),
    dndRed = Color(0xFFF23F43),
    offlineGray = Color(0xFFA0A6B1),
    serverTagBackground = Color(0xFFE8F3FF),
    serverTagText = Color(0xFF0077CC),
    mentionHighlight = Color(0xFFF74C30),
    drawerBackground = Color(0xFFF7F8FB),
)

val QQDarkPalette = QQPalette(
    isDark = true,
    brandBlue = Color(0xFF0099FF),
    brandBlueSoft = Color(0xFF123047),
    pageBackground = Color(0xFF111113),
    cardBackground = Color(0xFF1A1B1E),
    topBarBackground = Color(0xFF16171A),
    bottomBarBackground = Color(0xFF16171A),
    searchBarBackground = Color(0xFF25262B),
    pinnedRowBackground = Color(0xFF212328),
    chatBackground = Color(0xFF111113),
    bubbleSelfBackground = Color(0xFF0088E6),
    bubbleSelfContent = Color(0xFFFFFFFF),
    bubbleOtherBackground = Color(0xFF24262B),
    bubbleOtherContent = Color(0xFFECEEF2),
    quoteBackgroundSelf = Color(0x33000000),
    quoteBackgroundOther = Color(0xFF1B1D21),
    textPrimary = Color(0xFFF2F3F5),
    textSecondary = Color(0xFF9DA3AE),
    textTertiary = Color(0xFF6D737F),
    divider = Color(0xFF27292E),
    unreadBadgeRed = Color(0xFFF74C30),
    mutedBadgeGray = Color(0xFF5A5F6B),
    onlineGreen = Color(0xFF23C559),
    idleAmber = Color(0xFFFFB020),
    dndRed = Color(0xFFF23F43),
    offlineGray = Color(0xFF6E7380),
    serverTagBackground = Color(0xFF16324A),
    serverTagText = Color(0xFF5BC0FF),
    mentionHighlight = Color(0xFFFF6347),
    drawerBackground = Color(0xFF16171A),
)

val LocalQQPalette = staticCompositionLocalOf { QQLightPalette }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun QQTheme(
    useDarkTheme: Boolean = isSystemInDarkTheme(),
    pureBlack: Boolean = false,
    appFont: FontOption = Settings.shared.appFont,
    fontScale: Float = Settings.shared.fontScale,
    customFontPath: String = Settings.shared.customFontPath,
    themeStore: ThemeStore = koinInject(),
    content: @Composable () -> Unit
) {
    val palette = remember(useDarkTheme, pureBlack) {
        if (!useDarkTheme) {
            QQLightPalette
        } else if (pureBlack) {
            QQDarkPalette.copy(
                pageBackground = Color.Black,
                chatBackground = Color.Black,
                topBarBackground = Color.Black,
                bottomBarBackground = Color.Black,
                drawerBackground = Color(0xFF0A0A0C),
                cardBackground = Color(0xFF121214),
            )
        } else {
            QQDarkPalette
        }
    }

    val colorScheme = remember(palette) {
        if (!palette.isDark) {
            lightColorScheme(
                primary = palette.brandBlue,
                onPrimary = Color.White,
                primaryContainer = palette.brandBlueSoft,
                onPrimaryContainer = Color(0xFF004F8A),
                secondary = Color(0xFF4A90E2),
                onSecondary = Color.White,
                secondaryContainer = Color(0xFFEAF3FF),
                onSecondaryContainer = Color(0xFF0A3D6E),
                tertiary = Color(0xFFFF8A00),
                onTertiary = Color.White,
                tertiaryContainer = Color(0xFFFFF1DB),
                onTertiaryContainer = Color(0xFF6B3A00),
                error = palette.unreadBadgeRed,
                onError = Color.White,
                errorContainer = Color(0xFFFFE5E0),
                onErrorContainer = Color(0xFF8C1D18),
                background = palette.chatBackground,
                onBackground = palette.textPrimary,
                surface = palette.cardBackground,
                onSurface = palette.textPrimary,
                surfaceVariant = palette.searchBarBackground,
                onSurfaceVariant = palette.textSecondary,
                outline = palette.divider,
                outlineVariant = palette.divider,
                surfaceContainerLowest = palette.cardBackground,
                surfaceContainerLow = palette.pageBackground,
                surfaceContainer = palette.topBarBackground,
                surfaceContainerHigh = palette.searchBarBackground,
                surfaceContainerHighest = Color(0xFFE5E8EF),
            )
        } else {
            darkColorScheme(
                primary = palette.brandBlue,
                onPrimary = Color.White,
                primaryContainer = palette.brandBlueSoft,
                onPrimaryContainer = Color(0xFFB7E1FF),
                secondary = Color(0xFF58B4FF),
                onSecondary = Color(0xFF002D4F),
                secondaryContainer = Color(0xFF1D3347),
                onSecondaryContainer = Color(0xFFCDE9FF),
                tertiary = Color(0xFFFFB020),
                onTertiary = Color(0xFF3E2400),
                tertiaryContainer = Color(0xFF4A3210),
                onTertiaryContainer = Color(0xFFFFDFA6),
                error = palette.unreadBadgeRed,
                onError = Color.White,
                errorContainer = Color(0xFF5A1A14),
                onErrorContainer = Color(0xFFFFDAD4),
                background = palette.chatBackground,
                onBackground = palette.textPrimary,
                surface = palette.cardBackground,
                onSurface = palette.textPrimary,
                surfaceVariant = palette.searchBarBackground,
                onSurfaceVariant = palette.textSecondary,
                outline = palette.divider,
                outlineVariant = palette.divider,
                surfaceContainerLowest = palette.pageBackground,
                surfaceContainerLow = palette.cardBackground,
                surfaceContainer = palette.topBarBackground,
                surfaceContainerHigh = palette.searchBarBackground,
                surfaceContainerHighest = Color(0xFF2E3036),
            )
        }
    }

    val themeFontPath = themeStore.themeFontPath
    val finalFontOption = if (!themeFontPath.isNullOrEmpty()) FontOption.CUSTOM else appFont
    val finalFontPath = if (!themeFontPath.isNullOrEmpty()) themeFontPath else customFontPath
    val font = rememberAppFontFamily(finalFontOption, finalFontPath)
    val typography = remember(font, fontScale) { LampcordTypography(font, scale = fontScale) }

    CompositionLocalProvider(LocalQQPalette provides palette) {
        MaterialExpressiveTheme(
            colorScheme = colorScheme,
            typography = typography,
            shapes = LampcordShapes,
            content = content
        )
    }
}
