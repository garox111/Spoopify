package com.spoopify.music.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Android Compose adapter over [ThemeColorMathCore], mapping derived ARGB tokens
 * into Android's [SpoopifyPalette] while keeping enums/configs/math in `:shared`.
 */
object ThemeColorMath {
    fun red(argb: Long): Int = ThemeColorMathCore.red(argb)
    fun green(argb: Long): Int = ThemeColorMathCore.green(argb)
    fun blue(argb: Long): Int = ThemeColorMathCore.blue(argb)
    fun packArgb(r: Int, g: Int, b: Int, a: Int = 255): Long = ThemeColorMathCore.packArgb(r, g, b, a)
    fun withOpaqueAlpha(argb: Long): Long = ThemeColorMathCore.withOpaqueAlpha(argb)
    fun formatHex(argb: Long): String = ThemeColorMathCore.formatHex(argb)
    fun relativeLuminance(argb: Long): Double = ThemeColorMathCore.relativeLuminance(argb)
    fun contrastRatio(fgArgb: Long, bgArgb: Long): Double = ThemeColorMathCore.contrastRatio(fgArgb, bgArgb)
    fun blendArgb(a: Long, b: Long, ratioOfB: Float): Long = ThemeColorMathCore.blendArgb(a, b, ratioOfB)
    fun pickReadableForeground(
        backgroundArgb: Long,
        preferredDark: Long = ThemeColorMathCore.DARK_INK,
        preferredLight: Long = ThemeColorMathCore.PURE_WHITE
    ): Long = ThemeColorMathCore.pickReadableForeground(backgroundArgb, preferredDark, preferredLight)

    fun ensureContrast(
        fgArgb: Long,
        bgArgb: Long,
        minRatio: Double = 4.5
    ): Long = ThemeColorMathCore.ensureContrast(fgArgb, bgArgb, minRatio)

    fun argbToHsl(argb: Long): FloatArray = ThemeColorMathCore.argbToHsl(argb)
    fun hslToArgb(hue: Float, saturation: Float, lightness: Float): Long =
        ThemeColorMathCore.hslToArgb(hue, saturation, lightness)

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
