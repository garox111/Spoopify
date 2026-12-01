package com.spoopify.music.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Legacy palette constants retained for reference and backwards compatibility.
 * Live UI styling reads from [LocalSpoopifyPalette] / [SpoopifyPalette].
 */
object SpoopifyColors {
    // Sunset / Warm Orange default highlights
    val SunsetOrange = Color(0xFFED7534)
    val SunsetOrangeBright = Color(0xFFF58C4E)
    val SunsetBgMain = Color(0xFF140B07)
    val SunsetBgSecondary = Color(0xFF1D110B)
    val SunsetBgElevated = Color(0xFF291912)
    val SunsetMiniPlayer = Color(0xFF8E411B)

    // Classic Emerald tokens
    val Green = Color(0xFF1DB954)
    val GreenBright = Color(0xFF1ED760)
    val GreenSubtle = Color(0xFF163824)

    // Neutral dark tokens
    val DarkBgMain = Color(0xFF121212)
    val DarkBgSecondary = Color(0xFF181818)
    val DarkBgElevated = Color(0xFF242424)
    val DarkBgHover = Color(0xFF2F2F2F)
    val DarkTextPrimary = Color(0xFFFFFFFF)
    val DarkTextSecondary = Color(0xFFB3B3B3)
    val DarkTextMuted = Color(0xFF7A7A7A)
    val DarkDivider = Color(0xFF2C2C2C)

    // Neutral light tokens
    val LightBgMain = Color(0xFFFAF7F4)
    val LightBgSecondary = Color(0xFFF2ECE7)
    val LightBgElevated = Color(0xFFFFFFFF)
    val LightBgHover = Color(0xFFEAE2DC)
    val LightTextPrimary = Color(0xFF1A1310)
    val LightTextSecondary = Color(0xFF5F5049)
    val LightTextMuted = Color(0xFF85756D)
    val LightDivider = Color(0xFFE4DAD2)

    // Semantic feedback colors
    val Danger = Color(0xFFE91429)
    val Warning = Color(0xFFF5A623)
    val Success = Color(0xFF2FB872)
}
