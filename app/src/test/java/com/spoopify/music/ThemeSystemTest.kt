package com.spoopify.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.spoopify.music.data.prefs.UserSettings
import com.spoopify.music.domain.model.RepeatMode
import com.spoopify.music.ui.theme.CustomThemeConfig
import com.spoopify.music.ui.theme.DefaultSpoopifyPalette
import com.spoopify.music.ui.theme.SpoopifyThemePreset
import com.spoopify.music.ui.theme.ThemeColorMath
import com.spoopify.music.ui.theme.resolveSpoopifyPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeSystemTest {

    private fun Color.toUnsignedArgb(): Long = toArgb().toLong() and 0xFFFFFFFFL

    @Test
    fun `default UserSettings uses original Spoopify Default charcoal and emerald theme`() {
        val defaults = UserSettings()
        assertEquals(SpoopifyThemePreset.DEFAULT, defaults.themePreset)
        assertTrue(defaults.darkMode)

        val palette = resolveSpoopifyPalette(defaults.themePreset, defaults.customTheme)
        assertEquals(DefaultSpoopifyPalette, palette)
        assertTrue(palette.isDark)
        assertEquals(0xFF121212L, palette.bgMain.toUnsignedArgb())
        assertEquals(0xFF181818L, palette.bgSecondary.toUnsignedArgb())
        assertEquals(0xFF242424L, palette.bgElevated.toUnsignedArgb())
        assertEquals(0xFF1DB954L, palette.accent.toUnsignedArgb())
        assertEquals(0xFF000000L, palette.onAccent.toUnsignedArgb())
        assertEquals(0xFF242424L, palette.miniPlayerBg.toUnsignedArgb())
        assertEquals(0xFF3E2BA8L, palette.likedTileStart.toUnsignedArgb())
        assertEquals(0xFF1DB954L, palette.likedTileEnd.toUnsignedArgb())
        assertEquals(0xFFFFFFFFL, palette.playButtonBg.toUnsignedArgb())
        assertEquals(0xFF000000L, palette.onPlayButton.toUnsignedArgb())
    }

    @Test
    fun `switching back to Default restores original tokens without disturbing unrelated settings`() {
        val custom = CustomThemeConfig(
            accentArgb = 0xFF38A3F1L,
            backgroundArgb = 0xFF07111CL,
            surfaceArgb = 0xFF14263BL,
            textArgb = 0xFFF1F7FCL
        )
        val initial = UserSettings(
            darkMode = false,
            themePreset = SpoopifyThemePreset.LIGHT_CLEAN,
            customTheme = custom,
            shuffleEnabled = true,
            repeatMode = RepeatMode.ALL,
            crossfadeSeconds = 6,
            volumeNormalization = true
        )

        val sunsetPalette = resolveSpoopifyPalette(SpoopifyThemePreset.SUNSET_ORANGE, custom)
        assertNotEquals(DefaultSpoopifyPalette.bgMain, sunsetPalette.bgMain)
        assertNotEquals(DefaultSpoopifyPalette.accent, sunsetPalette.accent)

        val restoredSettings = initial.copy(darkMode = true, themePreset = SpoopifyThemePreset.DEFAULT)
        val restoredPalette = resolveSpoopifyPalette(restoredSettings.themePreset, restoredSettings.customTheme)

        assertEquals(DefaultSpoopifyPalette, restoredPalette)
        assertTrue(restoredSettings.shuffleEnabled)
        assertEquals(RepeatMode.ALL, restoredSettings.repeatMode)
        assertEquals(6, restoredSettings.crossfadeSeconds)
        assertTrue(restoredSettings.volumeNormalization)
        assertEquals(custom, restoredSettings.customTheme)
    }

    @Test
    fun `all storage keys parse and fallback safely`() {
        SpoopifyThemePreset.entries.forEach { preset ->
            assertEquals(preset, SpoopifyThemePreset.fromStorageKey(preset.storageKey))
            assertEquals(preset, SpoopifyThemePreset.fromStorageKey(preset.name))
        }
        assertEquals(SpoopifyThemePreset.DEFAULT, SpoopifyThemePreset.fromStorageKey(null))
        assertEquals(SpoopifyThemePreset.DEFAULT, SpoopifyThemePreset.fromStorageKey(""))
        assertEquals(SpoopifyThemePreset.DEFAULT, SpoopifyThemePreset.fromStorageKey("non_existent_theme"))
        assertEquals(SpoopifyThemePreset.SUNSET_ORANGE, SpoopifyThemePreset.fromStorageKey("sunset_orange"))
    }

    @Test
    fun `every predefined palette meets readability contrast across text, accent, play button, and mini-player`() {
        val predefined = SpoopifyThemePreset.entries.filter { it != SpoopifyThemePreset.CUSTOM }
        val distinctAccents = mutableSetOf<Long>()

        predefined.forEach { preset ->
            val p = resolveSpoopifyPalette(preset)
            distinctAccents.add(p.accent.toUnsignedArgb())

            assertEquals(!preset.isLight, p.isDark)

            val textOnBg = ThemeColorMath.contrastRatio(p.textPrimary.toUnsignedArgb(), p.bgMain.toUnsignedArgb())
            val textOnCard = ThemeColorMath.contrastRatio(p.textPrimary.toUnsignedArgb(), p.cardBg.toUnsignedArgb())
            val onAccentRatio = ThemeColorMath.contrastRatio(p.onAccent.toUnsignedArgb(), p.accent.toUnsignedArgb())
            val onMiniRatio = ThemeColorMath.contrastRatio(p.onMiniPlayer.toUnsignedArgb(), p.miniPlayerBg.toUnsignedArgb())
            val onPlayRatio = ThemeColorMath.contrastRatio(p.onPlayButton.toUnsignedArgb(), p.playButtonBg.toUnsignedArgb())

            assertTrue("${preset.name} textPrimary vs bgMain contrast was $textOnBg", textOnBg >= 4.5)
            assertTrue("${preset.name} textPrimary vs cardBg contrast was $textOnCard", textOnCard >= 4.5)
            assertTrue("${preset.name} onAccent vs accent contrast was $onAccentRatio", onAccentRatio >= 4.5)
            assertTrue("${preset.name} onMiniPlayer vs miniPlayerBg contrast was $onMiniRatio", onMiniRatio >= 4.5)
            assertTrue("${preset.name} onPlayButton vs playButtonBg contrast was $onPlayRatio", onPlayRatio >= 4.5)
        }

        // Default and Emerald Green intentionally share Spotify-inspired greens while maintaining unique dark palettes
        assertTrue(distinctAccents.size >= predefined.size - 2)
    }

    @Test
    fun `custom theme derivation guarantees surface separation and safe contrast`() {
        // Adversarial low-contrast config: near-black text on near-black bg, identical surface
        val poorDarkConfig = CustomThemeConfig(
            accentArgb = 0xFF38A3F1L,
            backgroundArgb = 0xFF101014L,
            surfaceArgb = 0xFF101014L,
            textArgb = 0xFF1A1A20L
        )
        val darkDerived = ThemeColorMath.deriveCustomPalette(poorDarkConfig)
        assertTrue(darkDerived.isDark)
        assertNotEquals(darkDerived.bgMain, darkDerived.cardBg)
        assertTrue(
            ThemeColorMath.contrastRatio(
                darkDerived.textPrimary.toUnsignedArgb(),
                darkDerived.bgMain.toUnsignedArgb()
            ) >= 4.5
        )
        assertTrue(
            ThemeColorMath.contrastRatio(
                darkDerived.onAccent.toUnsignedArgb(),
                darkDerived.accent.toUnsignedArgb()
            ) >= 4.5
        )

        // Adversarial light config: white text on bright canvas + bright yellow accent
        val poorLightConfig = CustomThemeConfig(
            accentArgb = 0xFFF5D042L,
            backgroundArgb = 0xFFF8F6F2L,
            surfaceArgb = 0xFFFFFFFFL,
            textArgb = 0xFFFFFFFFL
        )
        val lightDerived = ThemeColorMath.deriveCustomPalette(poorLightConfig)
        assertFalse(lightDerived.isDark)
        assertTrue(
            ThemeColorMath.contrastRatio(
                lightDerived.textPrimary.toUnsignedArgb(),
                lightDerived.bgMain.toUnsignedArgb()
            ) >= 4.5
        )
        assertTrue(
            ThemeColorMath.contrastRatio(
                lightDerived.onAccent.toUnsignedArgb(),
                lightDerived.accent.toUnsignedArgb()
            ) >= 4.5
        )
    }

    @Test
    fun `HSL and Hex utilities round-trip cleanly`() {
        val original = 0xFFED7534L
        assertEquals("#ED7534", ThemeColorMath.formatHex(original))

        val hsl = ThemeColorMath.argbToHsl(original)
        val roundTripped = ThemeColorMath.hslToArgb(hsl[0], hsl[1], hsl[2])

        assertTrue(kotlin.math.abs(ThemeColorMath.red(original) - ThemeColorMath.red(roundTripped)) <= 1)
        assertTrue(kotlin.math.abs(ThemeColorMath.green(original) - ThemeColorMath.green(roundTripped)) <= 1)
        assertTrue(kotlin.math.abs(ThemeColorMath.blue(original) - ThemeColorMath.blue(roundTripped)) <= 1)
    }
}
