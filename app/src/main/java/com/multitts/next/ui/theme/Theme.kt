package com.multitts.next.ui.theme

import com.multitts.next.model.ThemeMode
import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

data class RoleHighlightColors(val background: Color, val foreground: Color, val border: Color)

data class FintechColors(
    val brandSolid: Color,
    val brandAccent: Color,
    val brandTint: Color,
    val onBrand: Color,
    val heroGradientStart: Color,
    val heroGradientEnd: Color,
    val dialogueGradientStart: Color,
    val dialogueGradientEnd: Color,
    val tuningGradientStart: Color,
    val tuningGradientEnd: Color,
    val onTuningAvatar: Color,
    val snackbarSurface: Color,
    val snackbarContent: Color,
    val switchOn: Color,
    val heroStatusOn: Color,
    val lightPressOverlay: Color,
    val scrim: Color,
    val shadowAmbient: Color,
    val shadowSpot: Color,
    val cardBorder: Color,
    val pressOverlay: Color,
    val narratorHighlight: RoleHighlightColors,
    val dialogueHighlight: RoleHighlightColors,
    val pinnedHighlight: RoleHighlightColors,
    val accentRed: Color,
    val canvasBg: Color,
    val surfaceWhite: Color,
    val surfaceSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textDisabled: Color,
    val hairline: Color,
    val onlineDot: Color,
    val offlineDot: Color,
    val onlineLabelBg: Color,
    val onlineLabelFg: Color,
    val offlineLabelBg: Color,
    val offlineLabelFg: Color,
    val readyBg: Color,
    val readyFg: Color,
    val warnBg: Color,
    val warnFg: Color,
    val floatingBorder: Color? = cardBorder
) {
    val navy: Color get() = brandSolid
}

val LightFintechColors = FintechColors(
    brandSolid = Color(0xFF252B63),
    brandAccent = Color(0xFF252B63),
    brandTint = Color(0x1A252B63),
    onBrand = Color.White,
    heroGradientStart = Color(0xFF252B63),
    heroGradientEnd = Color(0xFF0E1B3D),
    dialogueGradientStart = Color(0xFF2B3273),
    dialogueGradientEnd = Color(0xFF191E4D),
    tuningGradientStart = Color(0xFF23295E),
    tuningGradientEnd = Color(0xFF0E1736),
    onTuningAvatar = Color(0xFF252B63),
    snackbarSurface = Color(0xFF17243A),
    snackbarContent = Color.White,
    switchOn = Color(0xFF15803D),
    heroStatusOn = Color(0xFF137333),
    lightPressOverlay = Color(0x14FFFFFF),
    scrim = Color(0x7309182F),
    shadowAmbient = Color(0x200E1B3D),
    shadowSpot = Color(0x280E1B3D),
    cardBorder = Color(0x0809182F),
    pressOverlay = Color(0x12000000),
    narratorHighlight = RoleHighlightColors(Color(0x2C16A34A), Color(0xFF126431), Color(0x5216A34A)),
    dialogueHighlight = RoleHighlightColors(Color(0x2A252B63), Color(0xFF252B63), Color(0x4D252B63)),
    pinnedHighlight = RoleHighlightColors(Color(0x26D97706), Color(0xFF974605), Color(0x4DD97706)),
    accentRed = Color(0xFFEB001B),
    canvasBg = Color(0xFFF3F5F9),
    surfaceWhite = Color(0xFFFFFFFF),
    surfaceSubtle = Color(0xFFEDF0F5),
    textPrimary = Color(0xFF09182F),
    textSecondary = Color(0xFF6E7A88),
    textTertiary = Color(0xFF9AA3AC),
    textDisabled = Color(0xFF8C97A4),
    hairline = Color(0x1209182F),
    onlineDot = Color(0xFF0E7AFE),
    offlineDot = Color(0xFF16A34A),
    onlineLabelBg = Color(0xFFE4F1FF),
    onlineLabelFg = Color(0xFF0758A6),
    offlineLabelBg = Color(0xFFE2F4E8),
    offlineLabelFg = Color(0xFF166534),
    readyBg = Color(0xFFE8F8EE),
    readyFg = Color(0xFF137333),
    warnBg = Color(0xFFFFF0EC),
    warnFg = Color(0xFFC5221F),
    floatingBorder = null
)

val DarkFintechColors = FintechColors(
    brandSolid = Color(0xFF3B4496),
    brandAccent = Color(0xFF8ECAFF),
    brandTint = Color(0x2E8ECAFF),
    onBrand = Color.White,
    heroGradientStart = Color(0xFF252B63),
    heroGradientEnd = Color(0xFF0E1B3D),
    dialogueGradientStart = Color(0xFF29366D),
    dialogueGradientEnd = Color(0xFF172448),
    tuningGradientStart = Color(0xFF23295E),
    tuningGradientEnd = Color(0xFF0E1736),
    onTuningAvatar = Color(0xFF252B63),
    snackbarSurface = Color(0xFF273951),
    snackbarContent = Color(0xFFF1F5FA),
    switchOn = Color(0xFF168344),
    heroStatusOn = Color(0xFF137333),
    lightPressOverlay = Color(0x14FFFFFF),
    scrim = Color(0x99000000),
    shadowAmbient = Color(0x33000000),
    shadowSpot = Color(0x4D000000),
    cardBorder = Color(0x24FFFFFF),
    pressOverlay = Color(0x14FFFFFF),
    narratorHighlight = RoleHighlightColors(Color(0x3D10B981), Color(0xFF4ADE80), Color(0x6634D399)),
    dialogueHighlight = RoleHighlightColors(Color(0x3D60A5FA), Color(0xFF93C5FD), Color(0x668ECAFF)),
    pinnedHighlight = RoleHighlightColors(Color(0x36F59E0B), Color(0xFFFBBF24), Color(0x66F59E0B)),
    accentRed = Color(0xFFFF4557),
    canvasBg = Color(0xFF080E17),
    surfaceWhite = Color(0xFF101A28),
    surfaceSubtle = Color(0xFF182538),
    textPrimary = Color(0xFFF1F5FA),
    textSecondary = Color(0xFF98A6B8),
    textTertiary = Color(0xFF8999AE),
    textDisabled = Color(0xFF8696AA),
    hairline = Color(0x14FFFFFF),
    onlineDot = Color(0xFF4BA3FF),
    offlineDot = Color(0xFF4ADE80),
    onlineLabelBg = Color(0xFF173653),
    onlineLabelFg = Color(0xFF91CAFF),
    offlineLabelBg = Color(0xFF16402B),
    offlineLabelFg = Color(0xFF8BE7A8),
    readyBg = Color(0x2E16A34A),
    readyFg = Color(0xFF6EE7A0),
    warnBg = Color(0x2EEB001B),
    warnFg = Color(0xFFFF8A95)
)

val LocalFintechColors = staticCompositionLocalOf { LightFintechColors }

internal val MaleAvatarGradient = listOf(Color(0xFF252B63), Color(0xFF3F63A8))
internal val DefaultAvatarGradient = listOf(Color(0xFFC93B6B), Color(0xFFE66D49))

private val AppTypography = Typography(
    headlineSmall = FintechTypography.PageTitle,
    titleMedium = FintechTypography.CardTitle,
    bodyMedium = FintechTypography.Body,
    labelMedium = FintechTypography.CaptionSemiBold
)

private val DarkAppColorScheme = darkColorScheme(
    primary = DarkFintechColors.brandAccent,
    onPrimary = Color(0xFF002D52),
    secondary = Color(0xFF5CE0B8),
    background = DarkFintechColors.canvasBg,
    onBackground = DarkFintechColors.textPrimary,
    surface = DarkFintechColors.surfaceWhite,
    onSurface = DarkFintechColors.textPrimary,
    surfaceVariant = DarkFintechColors.surfaceSubtle,
    onSurfaceVariant = DarkFintechColors.textSecondary,
    outlineVariant = DarkFintechColors.hairline
)

private val LightAppColorScheme = lightColorScheme(
    primary = LightFintechColors.brandAccent,
    onPrimary = Color.White,
    secondary = LightFintechColors.offlineDot,
    background = LightFintechColors.canvasBg,
    onBackground = LightFintechColors.textPrimary,
    surface = LightFintechColors.surfaceWhite,
    onSurface = LightFintechColors.textPrimary,
    surfaceVariant = LightFintechColors.surfaceSubtle,
    onSurfaceVariant = LightFintechColors.textSecondary,
    outlineVariant = LightFintechColors.hairline
)

@Composable
fun MultiTtsTheme(
    themeMode: ThemeMode = ThemeMode.LIGHT,
    forceDarkStatusBars: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val fintech = if (darkTheme) DarkFintechColors else LightFintechColors
    val colorScheme = if (darkTheme) DarkAppColorScheme else LightAppColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !darkTheme && !forceDarkStatusBars
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(LocalFintechColors provides fintech) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            content = content
        )
    }
}
