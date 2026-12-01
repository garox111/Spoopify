package com.spoopify.music.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Extracts a dominant accent tone from album artwork and blends it smoothly with the active
 * theme's background so Now Playing and Home headers feel integrated across every theme.
 */
object ArtworkColorExtractor {

    // Stores packed raw weighted RGB sample so theme switches re-blend cleanly without stale tints.
    private val cache = LruCache<String, Int>(64)

    suspend fun extractAccentTint(
        context: Context,
        artworkPath: String?,
        fallback: Color,
        baseBackground: Color? = null,
        isDarkTheme: Boolean = true
    ): Color {
        val clean = artworkPath?.trim().orEmpty()
        if (clean.isEmpty()) return fallback

        val cachedRaw = cache.get(clean)
        val rawRgb: Int? = if (cachedRaw != null) {
            cachedRaw
        } else {
            val extracted = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp: Bitmap? = if (!clean.startsWith("http", ignoreCase = true)) {
                        val f = File(clean)
                        if (f.exists() && f.isFile) {
                            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                            BitmapFactory.decodeFile(f.absolutePath, opts)
                        } else null
                    } else {
                        val req = ImageRequest.Builder(context)
                            .data(clean)
                            .size(64, 64)
                            .allowHardware(false)
                            .build()
                        val result = context.imageLoader.execute(req)
                        (result as? SuccessResult)?.drawable?.let { drawable ->
                            val w = drawable.intrinsicWidth.coerceIn(16, 64)
                            val h = drawable.intrinsicHeight.coerceIn(16, 64)
                            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            val canvas = android.graphics.Canvas(out)
                            drawable.setBounds(0, 0, w, h)
                            drawable.draw(canvas)
                            out
                        }
                    }
                    bmp?.let { sampleDominantRawRgb(it) }
                }.getOrNull()
            }
            if (extracted != null) cache.put(clean, extracted)
            extracted
        }

        return if (rawRgb != null) {
            blendWithThemeBackground(
                rawRgb = rawRgb,
                baseBackground = baseBackground ?: Color(0xFF140B07),
                isDarkTheme = isDarkTheme
            )
        } else {
            fallback
        }
    }

    private fun blendWithThemeBackground(
        rawRgb: Int,
        baseBackground: Color,
        isDarkTheme: Boolean
    ): Color {
        val avgR = (rawRgb ushr 16) and 0xFF
        val avgG = (rawRgb ushr 8) and 0xFF
        val avgB = rawRgb and 0xFF
        val bgArgb = baseBackground.toArgb()
        val bgR = (bgArgb ushr 16) and 0xFF
        val bgG = (bgArgb ushr 8) and 0xFF
        val bgB = bgArgb and 0xFF

        return if (isDarkTheme) {
            val outR = (avgR * 0.40f + bgR * 0.60f).roundToInt().coerceIn(8, 136)
            val outG = (avgG * 0.40f + bgG * 0.60f).roundToInt().coerceIn(8, 136)
            val outB = (avgB * 0.40f + bgB * 0.60f).roundToInt().coerceIn(8, 136)
            Color(red = outR / 255f, green = outG / 255f, blue = outB / 255f, alpha = 1f)
        } else {
            val outR = (avgR * 0.22f + bgR * 0.78f).roundToInt().coerceIn(140, 250)
            val outG = (avgG * 0.22f + bgG * 0.78f).roundToInt().coerceIn(140, 250)
            val outB = (avgB * 0.22f + bgB * 0.78f).roundToInt().coerceIn(140, 250)
            Color(red = outR / 255f, green = outG / 255f, blue = outB / 255f, alpha = 1f)
        }
    }

    private fun sampleDominantRawRgb(bitmap: Bitmap): Int? {
        val scaled = if (bitmap.width > 24 || bitmap.height > 24) {
            Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        } else {
            bitmap
        }

        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var weightTotal = 0L

        for (y in 0 until scaled.height) {
            for (x in 0 until scaled.width) {
                val px = scaled.getPixel(x, y)
                val alpha = (px ushr 24) and 0xFF
                if (alpha < 128) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val maxC = maxOf(r, g, b)
                val minC = minOf(r, g, b)
                val satWeight = 1 + ((maxC - minC) / 16)
                val lum = (r + g + b) / 3
                val midToneBonus = if (lum in 35..215) 2 else 1
                val w = (satWeight * midToneBonus).toLong()
                sumR += r * w
                sumG += g * w
                sumB += b * w
                weightTotal += w
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        if (weightTotal == 0L) return null

        val avgR = (sumR / weightTotal).toInt().coerceIn(0, 255)
        val avgG = (sumG / weightTotal).toInt().coerceIn(0, 255)
        val avgB = (sumB / weightTotal).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
    }
}

@Composable
fun rememberDynamicArtworkColor(
    artworkPath: String?,
    fallback: Color = LocalSpoopifyPalette.current.headerGlow
): Color {
    val context = LocalContext.current
    val palette = LocalSpoopifyPalette.current
    var color by remember(artworkPath, palette.bgMain, palette.isDark, fallback) { mutableStateOf(fallback) }
    LaunchedEffect(artworkPath, fallback, palette.bgMain, palette.isDark) {
        color = ArtworkColorExtractor.extractAccentTint(
            context = context,
            artworkPath = artworkPath,
            fallback = fallback,
            baseBackground = palette.bgMain,
            isDarkTheme = palette.isDark
        )
    }
    return color
}
