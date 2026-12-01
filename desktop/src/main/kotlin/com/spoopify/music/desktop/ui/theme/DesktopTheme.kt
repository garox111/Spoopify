package com.spoopify.music.desktop.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import com.spoopify.music.ui.theme.ThemeColorMathCore

@Immutable
data class SpoopifyPalette(
    val isDark: Boolean,
    val bgMain: Color,
    val bgSecondary: Color,
    val bgElevated: Color,
    val bgHover: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val divider: Color,
    val accent: Color = Color(0xFF1DB954),
    val accentBright: Color = Color(0xFF1ED760),
    val danger: Color = Color(0xFFE91429),
    val cardBg: Color = bgElevated,
    val border: Color = divider,
    val headerGlow: Color = bgElevated,
    val accentSubtle: Color = accent.copy(alpha = 0.18f),
    val onAccent: Color = if (isDark) Color.Black else Color.White,
    val miniPlayerBg: Color = bgElevated,
    val miniPlayerBorder: Color = border,
    val onMiniPlayer: Color = textPrimary,
    val onMiniPlayerSecondary: Color = textSecondary,
    val miniPlayerAccent: Color = accent,
    val miniPlayerTrack: Color = divider,
    val navBg: Color = bgMain,
    val navSelected: Color = accent,
    val navUnselected: Color = textSecondary,
    val playButtonBg: Color = if (isDark) textPrimary else accent,
    val onPlayButton: Color = if (isDark) bgMain else Color.White,
    val switchCheckedThumb: Color = onAccent,
    val likedTileStart: Color = accent,
    val likedTileEnd: Color = accentBright,
    val onLikedTile: Color = Color.White,
    val lyricsActiveLine: Color = textPrimary,
    val lyricsInactiveLine: Color = textPrimary.copy(alpha = 0.56f),
    val lyricsActiveBg: Color = accent.copy(alpha = 0.15f),
    val progressTrack: Color = divider,
    val progressBuffer: Color = textPrimary.copy(alpha = 0.30f),
    val onDanger: Color = Color.White,
    val warning: Color = Color(0xFFF5A623),
    val success: Color = Color(0xFF2FB872)
)

object DesktopThemeColorMath {
    fun red(argb: Long): Int = ThemeColorMathCore.red(argb)
    fun green(argb: Long): Int = ThemeColorMathCore.green(argb)
    fun blue(argb: Long): Int = ThemeColorMathCore.blue(argb)
    fun packArgb(r: Int, g: Int, b: Int, a: Int = 255): Long = ThemeColorMathCore.packArgb(r, g, b, a)
    fun formatHex(argb: Long): String = ThemeColorMathCore.formatHex(argb)
    fun argbToHsl(argb: Long): FloatArray = ThemeColorMathCore.argbToHsl(argb)
    fun hslToArgb(h: Float, s: Float, l: Float): Long = ThemeColorMathCore.hslToArgb(h, s, l)
    fun contrastRatio(fg: Long, bg: Long): Double = ThemeColorMathCore.contrastRatio(fg, bg)

    fun deriveCustomPalette(config: CustomThemeConfig): SpoopifyPalette {
        val t = ThemeColorMathCore.deriveCustomPaletteTokens(config)
        return SpoopifyPalette(
            isDark = t.isDark,
            bgMain = Color(t.bgMain),
            bgSecondary = Color(t.bgSecondary),
            bgElevated = Color(t.bgElevated),
            cardBg = Color(t.cardBg),
            bgHover = Color(t.bgHover),
            border = Color(t.border),
            divider = Color(t.divider),
            headerGlow = Color(t.headerGlow),
            textPrimary = Color(t.textPrimary),
            textSecondary = Color(t.textSecondary),
            textMuted = Color(t.textMuted),
            accent = Color(t.accent),
            accentBright = Color(t.accentBright),
            accentSubtle = Color(t.accentSubtle),
            onAccent = Color(t.onAccent),
            miniPlayerBg = Color(t.miniPlayerBg),
            miniPlayerBorder = Color(t.miniPlayerBorder),
            onMiniPlayer = Color(t.onMiniPlayer),
            onMiniPlayerSecondary = Color(t.onMiniPlayerSecondary),
            miniPlayerAccent = Color(t.miniPlayerAccent),
            navBg = Color(t.navBg),
            navSelected = Color(t.navSelected),
            navUnselected = Color(t.navUnselected),
            playButtonBg = Color(t.playButtonBg),
            onPlayButton = Color(t.onPlayButton),
            switchCheckedThumb = Color(t.switchCheckedThumb),
            likedTileStart = Color(t.likedTileStart),
            likedTileEnd = Color(t.likedTileEnd),
            onLikedTile = Color(t.onLikedTile),
            lyricsActiveLine = Color(t.lyricsActiveLine),
            lyricsInactiveLine = Color(t.lyricsInactiveLine),
            lyricsActiveBg = Color(t.lyricsActiveBg),
            progressTrack = Color(t.progressTrack),
            progressBuffer = Color(t.progressBuffer),
            danger = Color(t.danger),
            onDanger = Color(t.onDanger),
            warning = Color(t.warning),
            success = Color(t.success)
        )
    }
}

val DefaultSpoopifyPalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF121212),
    bgSecondary = Color(0xFF181818),
    bgElevated = Color(0xFF242424),
    cardBg = Color(0xFF242424),
    bgHover = Color(0xFF2F2F2F),
    border = Color(0xFF343434),
    divider = Color(0xFF2C2C2C),
    headerGlow = Color(0xFF242424),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFB3B3B3),
    textMuted = Color(0xFF7A7A7A),
    accent = Color(0xFF1DB954),
    accentBright = Color(0xFF1ED760),
    accentSubtle = Color(0xFF163824),
    onAccent = Color(0xFF000000),
    miniPlayerBg = Color(0xFF242424),
    miniPlayerBorder = Color(0xFF333333),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFB3B3B3),
    miniPlayerAccent = Color(0xFF1DB954),
    miniPlayerTrack = Color(0xFF2C2C2C),
    navBg = Color(0xFF181818),
    navSelected = Color(0xFF1DB954),
    navUnselected = Color(0xFFB3B3B3),
    playButtonBg = Color(0xFFFFFFFF),
    onPlayButton = Color(0xFF000000),
    switchCheckedThumb = Color(0xFFFFFFFF),
    likedTileStart = Color(0xFF3E2BA8),
    likedTileEnd = Color(0xFF1DB954),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFFFFFFF),
    lyricsInactiveLine = Color(0xFFB3B3B3),
    lyricsActiveBg = Color(0x14FFFFFF),
    progressTrack = Color(0xFF2C2C2C),
    progressBuffer = Color(0x4DFFFFFF),
    danger = Color(0xFFE91429),
    onDanger = Color(0xFFFFFFFF),
    warning = Color(0xFFF5A623),
    success = Color(0xFF1DB954)
)

val SunsetOrangePalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF140B07),
    bgSecondary = Color(0xFF1D110B),
    bgElevated = Color(0xFF291912),
    cardBg = Color(0xFF291912),
    bgHover = Color(0xFF382319),
    border = Color(0xFF4B2F22),
    divider = Color(0xFF332017),
    headerGlow = Color(0xFF3D1C0E),
    textPrimary = Color(0xFFFAF5F2),
    textSecondary = Color(0xFFC9B5AA),
    textMuted = Color(0xFF988378),
    accent = Color(0xFFED7534),
    accentBright = Color(0xFFF58C4E),
    accentSubtle = Color(0xFF3E1F10),
    onAccent = Color(0xFF140B07),
    miniPlayerBg = Color(0xFF8E411B),
    miniPlayerBorder = Color(0xFFB15A2C),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFF2D6C9),
    miniPlayerAccent = Color(0xFFFFF3EC),
    miniPlayerTrack = Color(0x40FFFFFF),
    navBg = Color(0xFF130A06),
    navSelected = Color(0xFFED7534),
    navUnselected = Color(0xFFC9B5AA),
    playButtonBg = Color(0xFFFAF5F2),
    onPlayButton = Color(0xFF140B07),
    switchCheckedThumb = Color(0xFF140B07),
    likedTileStart = Color(0xFFED5824),
    likedTileEnd = Color(0xFFF59B62),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFFAF5F2),
    lyricsInactiveLine = Color(0x94FAF5F2),
    lyricsActiveBg = Color(0x28ED7534),
    progressTrack = Color(0x40C9B5AA),
    progressBuffer = Color(0x4DFAF5F2),
    danger = Color(0xFFEF5350),
    onDanger = Color(0xFF180808),
    warning = Color(0xFFF5A623),
    success = Color(0xFF3DD68C)
)

val MidnightPurplePalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF0E0A17),
    bgSecondary = Color(0xFF161024),
    bgElevated = Color(0xFF211834),
    cardBg = Color(0xFF211834),
    bgHover = Color(0xFF2D2246),
    border = Color(0xFF3D2F5E),
    divider = Color(0xFF2A1F42),
    headerGlow = Color(0xFF281948),
    textPrimary = Color(0xFFF5F2FA),
    textSecondary = Color(0xFFB8AECE),
    textMuted = Color(0xFF887EA2),
    accent = Color(0xFFA875FF),
    accentBright = Color(0xFFC09BFF),
    accentSubtle = Color(0xFF2C1C4A),
    onAccent = Color(0xFF120B20),
    miniPlayerBg = Color(0xFF4B2B82),
    miniPlayerBorder = Color(0xFF6B47AA),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFDDD2F5),
    miniPlayerAccent = Color(0xFFF1E8FF),
    navBg = Color(0xFF0C0814),
    navSelected = Color(0xFFA875FF),
    navUnselected = Color(0xFFB8AECE),
    playButtonBg = Color(0xFFF5F2FA),
    onPlayButton = Color(0xFF0E0A17),
    switchCheckedThumb = Color(0xFF120B20),
    likedTileStart = Color(0xFF6F3CE8),
    likedTileEnd = Color(0xFFBA88FF),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFF5F2FA),
    lyricsInactiveLine = Color(0x94F5F2FA),
    lyricsActiveBg = Color(0x28A875FF),
    progressTrack = Color(0x40B8AECE),
    progressBuffer = Color(0x4DF5F2FA),
    danger = Color(0xFFF05A6E),
    onDanger = Color(0xFF18080B),
    warning = Color(0xFFF5B041),
    success = Color(0xFF34D399)
)

val OceanBluePalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF07111C),
    bgSecondary = Color(0xFF0C1A29),
    bgElevated = Color(0xFF14263B),
    cardBg = Color(0xFF14263B),
    bgHover = Color(0xFF1C344F),
    border = Color(0xFF264566),
    divider = Color(0xFF193048),
    headerGlow = Color(0xFF0E2D4B),
    textPrimary = Color(0xFFF1F7FC),
    textSecondary = Color(0xFFA8C2D8),
    textMuted = Color(0xFF7594AF),
    accent = Color(0xFF38A3F1),
    accentBright = Color(0xFF63BCFA),
    accentSubtle = Color(0xFF0E3250),
    onAccent = Color(0xFF061320),
    miniPlayerBg = Color(0xFF164D7A),
    miniPlayerBorder = Color(0xFF2772AD),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFCCE4F7),
    miniPlayerAccent = Color(0xFFE6F4FF),
    navBg = Color(0xFF060E18),
    navSelected = Color(0xFF38A3F1),
    navUnselected = Color(0xFFA8C2D8),
    playButtonBg = Color(0xFFF1F7FC),
    onPlayButton = Color(0xFF07111C),
    switchCheckedThumb = Color(0xFF061320),
    likedTileStart = Color(0xFF1677E8),
    likedTileEnd = Color(0xFF2CD4D9),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFF1F7FC),
    lyricsInactiveLine = Color(0x94F1F7FC),
    lyricsActiveBg = Color(0x2838A3F1),
    progressTrack = Color(0x40A8C2D8),
    progressBuffer = Color(0x4DF1F7FC),
    danger = Color(0xFFF05A6E),
    onDanger = Color(0xFF18080B),
    warning = Color(0xFFF5B041),
    success = Color(0xFF2DD4BF)
)

val EmeraldGreenPalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF08120D),
    bgSecondary = Color(0xFF0E1B14),
    bgElevated = Color(0xFF16291E),
    cardBg = Color(0xFF16291E),
    bgHover = Color(0xFF1F392A),
    border = Color(0xFF2A4B38),
    divider = Color(0xFF1C3225),
    headerGlow = Color(0xFF113221),
    textPrimary = Color(0xFFF2FAF5),
    textSecondary = Color(0xFFA9C5B3),
    textMuted = Color(0xFF789684),
    accent = Color(0xFF1ED760),
    accentBright = Color(0xFF43E57D),
    accentSubtle = Color(0xFF133822),
    onAccent = Color(0xFF06180C),
    miniPlayerBg = Color(0xFF165732),
    miniPlayerBorder = Color(0xFF24804B),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFCBEBD7),
    miniPlayerAccent = Color(0xFFE7FFF0),
    navBg = Color(0xFF07100B),
    navSelected = Color(0xFF1ED760),
    navUnselected = Color(0xFFA9C5B3),
    playButtonBg = Color(0xFFF2FAF5),
    onPlayButton = Color(0xFF08120D),
    switchCheckedThumb = Color(0xFF06180C),
    likedTileStart = Color(0xFF0F7B3B),
    likedTileEnd = Color(0xFF1DB954),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFF2FAF5),
    lyricsInactiveLine = Color(0x94F2FAF5),
    lyricsActiveBg = Color(0x281ED760),
    progressTrack = Color(0x40A9C5B3),
    progressBuffer = Color(0x4DF2FAF5),
    danger = Color(0xFFEF5350),
    onDanger = Color(0xFF180808),
    warning = Color(0xFFF5A623),
    success = Color(0xFF43E57D)
)

val CrimsonRedPalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF120A0B),
    bgSecondary = Color(0xFF1A0F11),
    bgElevated = Color(0xFF261619),
    cardBg = Color(0xFF261619),
    bgHover = Color(0xFF341E22),
    border = Color(0xFF47282D),
    divider = Color(0xFF301B1E),
    headerGlow = Color(0xFF361217),
    textPrimary = Color(0xFFFAF2F3),
    textSecondary = Color(0xFFCBAAB0),
    textMuted = Color(0xFF94747A),
    accent = Color(0xFFF25464),
    accentBright = Color(0xFFFF7A87),
    accentSubtle = Color(0xFF3D151B),
    onAccent = Color(0xFF160709),
    miniPlayerBg = Color(0xFF7A1F2B),
    miniPlayerBorder = Color(0xFFA83242),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFF5CDD3),
    miniPlayerAccent = Color(0xFFFFECEF),
    navBg = Color(0xFF100809),
    navSelected = Color(0xFFF25464),
    navUnselected = Color(0xFFCBAAB0),
    playButtonBg = Color(0xFFFAF2F3),
    onPlayButton = Color(0xFF120A0B),
    switchCheckedThumb = Color(0xFF160709),
    likedTileStart = Color(0xFFB81D31),
    likedTileEnd = Color(0xFFE34658),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFFAF2F3),
    lyricsInactiveLine = Color(0x94FAF2F3),
    lyricsActiveBg = Color(0x28F25464),
    progressTrack = Color(0x40CBAAB0),
    progressBuffer = Color(0x4DFAF2F3),
    danger = Color(0xFFFF6B6B),
    onDanger = Color(0xFF1A0707),
    warning = Color(0xFFF5A623),
    success = Color(0xFF34D399)
)

val RosePinkPalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF140B11),
    bgSecondary = Color(0xFF1D1018),
    bgElevated = Color(0xFF291722),
    cardBg = Color(0xFF291722),
    bgHover = Color(0xFF38202F),
    border = Color(0xFF4C2B3F),
    divider = Color(0xFF331D2B),
    headerGlow = Color(0xFF38172B),
    textPrimary = Color(0xFFFBF3F7),
    textSecondary = Color(0xFFCCAEC0),
    textMuted = Color(0xFF96778A),
    accent = Color(0xFFF06292),
    accentBright = Color(0xFFF785AB),
    accentSubtle = Color(0xFF3E1729),
    onAccent = Color(0xFF180811),
    miniPlayerBg = Color(0xFF7D264B),
    miniPlayerBorder = Color(0xFFA63B68),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFF4CEDD),
    miniPlayerAccent = Color(0xFFFFEBF3),
    navBg = Color(0xFF12090F),
    navSelected = Color(0xFFF06292),
    navUnselected = Color(0xFFCCAEC0),
    playButtonBg = Color(0xFFFBF3F7),
    onPlayButton = Color(0xFF140B11),
    switchCheckedThumb = Color(0xFF180811),
    likedTileStart = Color(0xFFC22B67),
    likedTileEnd = Color(0xFFF06292),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFFBF3F7),
    lyricsInactiveLine = Color(0x94FBF3F7),
    lyricsActiveBg = Color(0x28F06292),
    progressTrack = Color(0x40CCAEC0),
    progressBuffer = Color(0x4DFBF3F7),
    danger = Color(0xFFEF5350),
    onDanger = Color(0xFF180808),
    warning = Color(0xFFF5A623),
    success = Color(0xFF34D399)
)

val MonochromePalette = SpoopifyPalette(
    isDark = true,
    bgMain = Color(0xFF090909),
    bgSecondary = Color(0xFF121212),
    bgElevated = Color(0xFF1C1C1C),
    cardBg = Color(0xFF1C1C1C),
    bgHover = Color(0xFF282828),
    border = Color(0xFF363636),
    divider = Color(0xFF242424),
    headerGlow = Color(0xFF1F1F1F),
    textPrimary = Color(0xFFF5F5F5),
    textSecondary = Color(0xFFB3B3B3),
    textMuted = Color(0xFF858585),
    accent = Color(0xFFF2F2F2),
    accentBright = Color(0xFFFFFFFF),
    accentSubtle = Color(0xFF262626),
    onAccent = Color(0xFF090909),
    miniPlayerBg = Color(0xFF2A2A2A),
    miniPlayerBorder = Color(0xFF454545),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFC8C8C8),
    miniPlayerAccent = Color(0xFFFFFFFF),
    navBg = Color(0xFF070707),
    navSelected = Color(0xFFF2F2F2),
    navUnselected = Color(0xFF9E9E9E),
    playButtonBg = Color(0xFFF5F5F5),
    onPlayButton = Color(0xFF090909),
    switchCheckedThumb = Color(0xFF090909),
    likedTileStart = Color(0xFF2E2E2E),
    likedTileEnd = Color(0xFF5C5C5C),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFFFFFFFF),
    lyricsInactiveLine = Color(0x8CF5F5F5),
    lyricsActiveBg = Color(0x20FFFFFF),
    progressTrack = Color(0x3DB3B3B3),
    progressBuffer = Color(0x4DF5F5F5),
    danger = Color(0xFFEF5350),
    onDanger = Color(0xFF180808),
    warning = Color(0xFFE0B45C),
    success = Color(0xFFD6D6D6)
)

val LightCleanPalette = SpoopifyPalette(
    isDark = false,
    bgMain = Color(0xFFFAF7F4),
    bgSecondary = Color(0xFFF2ECE7),
    bgElevated = Color(0xFFFFFFFF),
    cardBg = Color(0xFFFFFFFF),
    bgHover = Color(0xFFEAE2DC),
    border = Color(0xFFDDD2CA),
    divider = Color(0xFFE4DAD2),
    headerGlow = Color(0xFFF5E6DC),
    textPrimary = Color(0xFF1A1310),
    textSecondary = Color(0xFF5F5049),
    textMuted = Color(0xFF85756D),
    accent = Color(0xFFBF4A10),
    accentBright = Color(0xFFED7534),
    accentSubtle = Color(0xFFFCE6D9),
    onAccent = Color(0xFFFFFFFF),
    miniPlayerBg = Color(0xFFB84914),
    miniPlayerBorder = Color(0xFFD86B34),
    onMiniPlayer = Color(0xFFFFFFFF),
    onMiniPlayerSecondary = Color(0xFFFCE3D5),
    miniPlayerAccent = Color(0xFFFFFFFF),
    navBg = Color(0xFFF6F1EC),
    navSelected = Color(0xFFBF4A10),
    navUnselected = Color(0xFF6B5B53),
    playButtonBg = Color(0xFFBF4A10),
    onPlayButton = Color(0xFFFFFFFF),
    switchCheckedThumb = Color(0xFFFFFFFF),
    likedTileStart = Color(0xFFD94E1F),
    likedTileEnd = Color(0xFFEE8148),
    onLikedTile = Color(0xFFFFFFFF),
    lyricsActiveLine = Color(0xFF1A1310),
    lyricsInactiveLine = Color(0x881A1310),
    lyricsActiveBg = Color(0x20BF4A10),
    progressTrack = Color(0x385F5049),
    progressBuffer = Color(0x451A1310),
    danger = Color(0xFFC62828),
    onDanger = Color(0xFFFFFFFF),
    warning = Color(0xFFB86B00),
    success = Color(0xFF15803D)
)

fun resolveSpoopifyPalette(
    preset: SpoopifyThemePreset,
    customTheme: CustomThemeConfig = CustomThemeConfig()
): SpoopifyPalette = when (preset) {
    SpoopifyThemePreset.DEFAULT -> DefaultSpoopifyPalette
    SpoopifyThemePreset.SUNSET_ORANGE -> SunsetOrangePalette
    SpoopifyThemePreset.MIDNIGHT_PURPLE -> MidnightPurplePalette
    SpoopifyThemePreset.OCEAN_BLUE -> OceanBluePalette
    SpoopifyThemePreset.EMERALD_GREEN -> EmeraldGreenPalette
    SpoopifyThemePreset.CRIMSON_RED -> CrimsonRedPalette
    SpoopifyThemePreset.ROSE_PINK -> RosePinkPalette
    SpoopifyThemePreset.MONOCHROME -> MonochromePalette
    SpoopifyThemePreset.LIGHT_CLEAN -> LightCleanPalette
    SpoopifyThemePreset.CUSTOM -> DesktopThemeColorMath.deriveCustomPalette(customTheme)
}

val LocalSpoopifyPalette = staticCompositionLocalOf { DefaultSpoopifyPalette }

private fun paletteToColorScheme(palette: SpoopifyPalette): ColorScheme {
    return if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.accentSubtle,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.accentBright,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.bgHover,
            onSecondaryContainer = palette.textPrimary,
            background = palette.bgMain,
            onBackground = palette.textPrimary,
            surface = palette.bgSecondary,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.bgElevated,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            outlineVariant = palette.divider,
            error = palette.danger,
            onError = palette.onDanger
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.accentSubtle,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.accentBright,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.bgHover,
            onSecondaryContainer = palette.textPrimary,
            background = palette.bgMain,
            onBackground = palette.textPrimary,
            surface = palette.bgSecondary,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.bgElevated,
            onSurfaceVariant = palette.textSecondary,
            outline = palette.border,
            outlineVariant = palette.divider,
            error = palette.danger,
            onError = palette.onDanger
        )
    }
}

private val SpoopifyTypography = Typography(
    headlineLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
    titleLarge = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
)

private val SpoopifyShapes = Shapes(
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(16.dp)
)

@Composable
fun SpoopifyDesktopTheme(
    themePreset: SpoopifyThemePreset = SpoopifyThemePreset.DEFAULT,
    customTheme: CustomThemeConfig = CustomThemeConfig(),
    darkTheme: Boolean = !themePreset.isLight,
    content: @Composable () -> Unit
) {
    val effectivePreset = if (!darkTheme && themePreset != SpoopifyThemePreset.CUSTOM) {
        SpoopifyThemePreset.LIGHT_CLEAN
    } else {
        themePreset
    }
    val palette = resolveSpoopifyPalette(effectivePreset, customTheme)
    CompositionLocalProvider(LocalSpoopifyPalette provides palette) {
        MaterialTheme(
            colorScheme = paletteToColorScheme(palette),
            typography = SpoopifyTypography,
            shapes = SpoopifyShapes,
            content = content
        )
    }
}
