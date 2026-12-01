package com.spoopify.music.importer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Downscales, caches, and cleans up album artwork files in app-private storage
 * so large embedded covers never exhaust memory.
 */
class ArtworkManager(context: Context) {
    private val artworkDir = File(context.filesDir, "spoopify_artwork").apply { mkdirs() }

    fun saveArtwork(bytes: ByteArray?, id: String = UUID.randomUUID().toString()): String? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val maxDim = 768
            var sampleSize = 1
            while ((bounds.outWidth / sampleSize) > maxDim * 2 || (bounds.outHeight / sampleSize) > maxDim * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null

            val finalBitmap = if (decoded.width > maxDim || decoded.height > maxDim) {
                val scale = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height)
                val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, w, h, true).also {
                    if (it != decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val outFile = File(artworkDir, "$id.jpg")
            FileOutputStream(outFile).use { out ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
            finalBitmap.recycle()
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    fun getCacheSizeBytes(): Long {
        return artworkDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun clearOrphanedArtwork(referencedPaths: Set<String>) {
        artworkDir.listFiles()?.forEach { file ->
            if (file.absolutePath !in referencedPaths) {
                runCatching { file.delete() }
            }
        }
    }
}
