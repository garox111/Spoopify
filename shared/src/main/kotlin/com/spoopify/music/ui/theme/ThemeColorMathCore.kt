package com.spoopify.music.ui.theme

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SpoopifyThemePreset(
    val storageKey: String,
    val displayName: String,
    val subtitle: String,
    val isLight: Boolean = false
) {
    DEFAULT(
        storageKey = "default",
        displayName = "Default",
        subtitle = "Original Spoopify charcoal & emerald"
    ),
    SUNSET_ORANGE(
        storageKey = "sunset_orange",
        displayName = "Sunset Orange",
        subtitle = "Warm espresso & burnt orange"
    ),
    MIDNIGHT_PURPLE(
        storageKey = "midnight_purple",
        displayName = "Midnight Purple",
        subtitle = "Deep obsidian violet & electric lavender"
    ),
    OCEAN_BLUE(
        storageKey = "ocean_blue",
        displayName = "Ocean Blue",
        subtitle = "Deep navy depths & vibrant azure"
    ),
    EMERALD_GREEN(
        storageKey = "emerald_green",
        displayName = "Emerald Green",
        subtitle = "Forest charcoal & signature emerald"
    ),
    CRIMSON_RED(
        storageKey = "crimson_red",
        displayName = "Crimson Red",
        subtitle = "Smoky charcoal & vivid ruby accent"
    ),
    ROSE_PINK(
        storageKey = "rose_pink",
        displayName = "Rose Pink",
        subtitle = "Velvet plum & luminous rose accent"
    ),
    MONOCHROME(
        storageKey = "monochrome",
        displayName = "Monochrome",
        subtitle = "Pure obsidian, ash gray & silver white"
    ),
    LIGHT_CLEAN(
        storageKey = "light_clean",
        displayName = "Clean Daylight",
        subtitle = "Warm alabaster light & burnt orange",
        isLight = true
    ),
    CUSTOM(
        storageKey = "custom",
        displayName = "Custom Theme",
        subtitle = "Your own colors with adaptive contrast"
    );

    companion object {
        fun fromStorageKey(key: String?): SpoopifyThemePreset {
            if (key.isNullOrBlank()) return DEFAULT
            return entries.firstOrNull {
                it.storageKey.equals(key.trim(), ignoreCase = true) ||
                    it.name.equals(key.trim(), ignoreCase = true)
            } ?: DEFAULT
        }
    }
}

data class CustomThemeConfig(
    val accentArgb: Long = DEFAULT_ACCENT_ARGB,
    val backgroundArgb: Long = DEFAULT_BACKGROUND_ARGB,
    val surfaceArgb: Long = DEFAULT_SURFACE_ARGB,
    val textArgb: Long = DEFAULT_TEXT_ARGB
) {
    companion object {
        const val DEFAULT_ACCENT_ARGB: Long = 0xFF1DB954L
        const val DEFAULT_BACKGROUND_ARGB: Long = 0xFF121212L
        const val DEFAULT_SURFACE_ARGB: Long = 0xFF242424L
        const val DEFAULT_TEXT_ARGB: Long = 0xFFFFFFFFL
    }
}

enum class CustomColorRole(val label: String, val hint: String) {
    ACCENT("Primary Accent", "Buttons, chips, active icons & sliders"),
    BACKGROUND("Background", "Main app canvas & behind sheets"),
    SURFACE("Card Surface", "Cards, dialogs, bottom sheets & inputs"),
    TEXT("Primary Text", "Headlines, song titles & primary labels")
}

data class PaletteTokensArgb(
    val isDark: Boolean,
    val bgMain: Long,
    val bgSecondary: Long,
    val bgElevated: Long,
    val bgHover: Long,
    val textPrimary: Long,
    val textSecondary: Long,
    val textMuted: Long,
    val divider: Long,
    val accent: Long,
    val accentBright: Long,
    val danger: Long,
    val cardBg: Long,
    val border: Long,
    val headerGlow: Long,
    val accentSubtle: Long,
    val onAccent: Long,
    val miniPlayerBg: Long,
    val miniPlayerBorder: Long,
    val onMiniPlayer: Long,
    val onMiniPlayerSecondary: Long,
    val miniPlayerAccent: Long,
    val navBg: Long,
    val navSelected: Long,
    val navUnselected: Long,
    val playButtonBg: Long,
    val onPlayButton: Long,
    val switchCheckedThumb: Long,
    val likedTileStart: Long,
    val likedTileEnd: Long,
    val onLikedTile: Long,
    val lyricsActiveLine: Long,
    val lyricsInactiveLine: Long,
    val lyricsActiveBg: Long,
    val progressTrack: Long,
    val progressBuffer: Long,
    val onDanger: Long,
    val warning: Long,
    val success: Long
)

object ThemeColorMathCore {
    const val PURE_WHITE: Long = 0xFFFFFFFFL
    const val DARK_INK: Long = 0xFF110C09L
    private const val DARK_SURFACE_FALLBACK: Long = 0xFF181818L
    private const val LIGHT_SURFACE_FALLBACK: Long = 0xFFFFFFFFL

    fun red(argb: Long): Int = ((argb ushr 16) and 0xFFL).toInt()
    fun green(argb: Long): Int = ((argb ushr 8) and 0xFFL).toInt()
    fun blue(argb: Long): Int = (argb and 0xFFL).toInt()

    fun packArgb(r: Int, g: Int, b: Int, a: Int = 255): Long {
        val aa = (a.coerceIn(0, 255).toLong() and 0xFFL) shl 24
        val rr = (r.coerceIn(0, 255).toLong() and 0xFFL) shl 16
        val gg = (g.coerceIn(0, 255).toLong() and 0xFFL) shl 8
        val bb = b.coerceIn(0, 255).toLong() and 0xFFL
        return aa or rr or gg or bb
    }

    fun withAlpha(argb: Long, alphaFloat: Float): Long {
        val alphaByte = (alphaFloat.coerceIn(0f, 1f) * 255f).roundToInt().toLong()
        return ((alphaByte and 0xFFL) shl 24) or (argb and 0x00FFFFFFL)
    }

    fun withOpaqueAlpha(argb: Long): Long = argb or 0xFF000000L

    fun formatHex(argb: Long): String {
        val r = red(argb)
        val g = green(argb)
        val b = blue(argb)
        return String.format("#%02X%02X%02X", r, g, b)
    }

    fun relativeLuminance(argb: Long): Double {
        fun channel(c: Int): Double {
            val s = c / 255.0
            return if (s <= 0.03928) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(red(argb)) +
            0.7152 * channel(green(argb)) +
            0.0722 * channel(blue(argb))
    }

    fun contrastRatio(fgArgb: Long, bgArgb: Long): Double {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun blendArgb(a: Long, b: Long, ratioOfB: Float): Long {
        val t = ratioOfB.coerceIn(0f, 1f)
        val r = (red(a) * (1f - t) + red(b) * t).roundToInt()
        val g = (green(a) * (1f - t) + green(b) * t).roundToInt()
        val bl = (blue(a) * (1f - t) + blue(b) * t).roundToInt()
        return packArgb(r, g, bl)
    }

    fun pickReadableForeground(
        backgroundArgb: Long,
        preferredDark: Long = DARK_INK,
        preferredLight: Long = PURE_WHITE
    ): Long {
        val darkRatio = contrastRatio(preferredDark, backgroundArgb)
        val lightRatio = contrastRatio(preferredLight, backgroundArgb)
        return if (darkRatio >= lightRatio) preferredDark else preferredLight
    }

    fun ensureContrast(
        fgArgb: Long,
        bgArgb: Long,
        minRatio: Double = 4.5
    ): Long {
        if (contrastRatio(fgArgb, bgArgb) >= minRatio) return withOpaqueAlpha(fgArgb)
        val target = if (relativeLuminance(bgArgb) < 0.25) PURE_WHITE else DARK_INK
        for (step in 1..20) {
            val candidate = blendArgb(fgArgb, target, step / 20f)
            if (contrastRatio(candidate, bgArgb) >= minRatio) return candidate
        }
        return target
    }

    fun argbToHsl(argb: Long): FloatArray {
        val r = red(argb) / 255f
        val g = green(argb) / 255f
        val b = blue(argb) / 255f
        val maxVal = maxOf(r, g, b)
        val minVal = minOf(r, g, b)
        val d = maxVal - minVal
        val l = (maxVal + minVal) / 2f
        val s = if (d == 0f) 0f else d / (1f - abs(2f * l - 1f))
        val h = when {
            d == 0f -> 0f
            maxVal == r -> 60f * (((g - b) / d) % 6f)
            maxVal == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        return floatArrayOf(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    fun hslToArgb(hue: Float, saturation: Float, lightness: Float): Long {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val l = lightness.coerceIn(0f, 1f)
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return packArgb(
            ((r1 + m) * 255f).roundToInt(),
            ((g1 + m) * 255f).roundToInt(),
            ((b1 + m) * 255f).roundToInt()
        )
    }

    fun deriveCustomPaletteTokens(config: CustomThemeConfig): PaletteTokensArgb {
        val bgMainArgb = withOpaqueAlpha(config.backgroundArgb)
        val isDark = relativeLuminance(bgMainArgb) < 0.25

        val rawSurfaceArgb = withOpaqueAlpha(config.surfaceArgb)
        val bgElevatedArgb = if (contrastRatio(rawSurfaceArgb, bgMainArgb) < 1.08) {
            blendArgb(bgMainArgb, if (isDark) PURE_WHITE else DARK_SURFACE_FALLBACK, if (isDark) 0.08f else 0.05f)
        } else {
            rawSurfaceArgb
        }
        val bgSecondaryArgb = blendArgb(bgMainArgb, bgElevatedArgb, 0.55f)
        val bgHoverArgb = blendArgb(bgElevatedArgb, if (isDark) PURE_WHITE else DARK_INK, if (isDark) 0.10f else 0.06f)
        val borderArgb = blendArgb(bgElevatedArgb, if (isDark) PURE_WHITE else DARK_INK, if (isDark) 0.18f else 0.15f)
        val dividerArgb = blendArgb(bgMainArgb, borderArgb, 0.65f)

        val accentArgb = ensureContrast(config.accentArgb, bgMainArgb, minRatio = 3.0)
        val accentBrightArgb = blendArgb(accentArgb, if (isDark) PURE_WHITE else DARK_INK, if (isDark) 0.22f else 0.14f)
        val accentSubtleArgb = blendArgb(bgMainArgb, accentArgb, if (isDark) 0.22f else 0.14f)
        val onAccentArgb = pickReadableForeground(accentArgb, DARK_INK, PURE_WHITE)

        val textPrimaryArgb = ensureContrast(config.textArgb, bgMainArgb, minRatio = 4.5)
            .let { ensureContrast(it, bgElevatedArgb, minRatio = 4.5) }
        val textSecondaryArgb = ensureContrast(blendArgb(textPrimaryArgb, bgMainArgb, 0.30f), bgElevatedArgb, minRatio = 4.0)
        val textMutedArgb = ensureContrast(blendArgb(textPrimaryArgb, bgMainArgb, 0.52f), bgMainArgb, minRatio = 3.1)

        val headerGlowArgb = blendArgb(bgMainArgb, accentArgb, if (isDark) 0.20f else 0.12f)
        val miniPlayerBgArgb = blendArgb(bgElevatedArgb, accentArgb, if (isDark) 0.52f else 0.85f)
        val onMiniPlayerArgb = pickReadableForeground(miniPlayerBgArgb, DARK_INK, PURE_WHITE)
        val onMiniPlayerSecArgb = blendArgb(onMiniPlayerArgb, miniPlayerBgArgb, 0.22f)
        val miniPlayerAccentArgb = pickReadableForeground(miniPlayerBgArgb, DARK_INK, PURE_WHITE)

        val navBgArgb = blendArgb(bgMainArgb, bgSecondaryArgb, 0.35f)
        val likedStartArgb = blendArgb(accentArgb, 0xFF000000L, 0.12f)
        val onLikedArgb = pickReadableForeground(blendArgb(likedStartArgb, accentBrightArgb, 0.5f), DARK_INK, PURE_WHITE)

        val playBgArgb = if (isDark) textPrimaryArgb else accentArgb
        val onPlayArgb = if (isDark) pickReadableForeground(playBgArgb, bgMainArgb, PURE_WHITE) else onAccentArgb

        val dangerArgb = if (isDark) 0xFFEF5350L else 0xFFC62828L
        val onDangerArgb = pickReadableForeground(dangerArgb, DARK_INK, PURE_WHITE)
        val warningArgb = if (isDark) 0xFFF5A623L else 0xFFB86B00L
        val successArgb = if (isDark) 0xFF34D399L else 0xFF15803DL

        return PaletteTokensArgb(
            isDark = isDark,
            bgMain = bgMainArgb,
            bgSecondary = bgSecondaryArgb,
            bgElevated = bgElevatedArgb,
            cardBg = bgElevatedArgb,
            bgHover = bgHoverArgb,
            border = borderArgb,
            divider = dividerArgb,
            headerGlow = headerGlowArgb,
            textPrimary = textPrimaryArgb,
            textSecondary = textSecondaryArgb,
            textMuted = textMutedArgb,
            accent = accentArgb,
            accentBright = accentBrightArgb,
            accentSubtle = accentSubtleArgb,
            onAccent = onAccentArgb,
            miniPlayerBg = miniPlayerBgArgb,
            miniPlayerBorder = blendArgb(miniPlayerBgArgb, if (isDark) PURE_WHITE else LIGHT_SURFACE_FALLBACK, 0.18f),
            onMiniPlayer = onMiniPlayerArgb,
            onMiniPlayerSecondary = onMiniPlayerSecArgb,
            miniPlayerAccent = miniPlayerAccentArgb,
            navBg = navBgArgb,
            navSelected = accentArgb,
            navUnselected = textSecondaryArgb,
            playButtonBg = playBgArgb,
            onPlayButton = onPlayArgb,
            switchCheckedThumb = onAccentArgb,
            likedTileStart = likedStartArgb,
            likedTileEnd = accentBrightArgb,
            onLikedTile = onLikedArgb,
            lyricsActiveLine = textPrimaryArgb,
            lyricsInactiveLine = withAlpha(textPrimaryArgb, 0.56f),
            lyricsActiveBg = withAlpha(accentArgb, if (isDark) 0.16f else 0.12f),
            progressTrack = withAlpha(textSecondaryArgb, 0.25f),
            progressBuffer = withAlpha(textPrimaryArgb, 0.30f),
            danger = dangerArgb,
            onDanger = onDangerArgb,
            warning = warningArgb,
            success = successArgb
        )
    }
}
