package com.spoopify.music.desktop.importer

import com.spoopify.music.desktop.data.DesktopPaths
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.Image
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

class DesktopArtworkManager(
    paths: DesktopPaths,
    private val httpClient: OkHttpClient
) {
    private val artDir: File = paths.artworkDir.apply { mkdirs() }

    fun saveArtwork(bytes: ByteArray?, key: String): String? {
        if (bytes == null || bytes.isEmpty()) return null
        val destFile = File(artDir, "$key.jpg")
        return runCatching {
            val img = ImageIO.read(ByteArrayInputStream(bytes)) ?: return null
            val targetSize = 512
            val w = img.width.coerceAtLeast(1)
            val h = img.height.coerceAtLeast(1)
            val scale = minOf(targetSize.toFloat() / w, targetSize.toFloat() / h, 1.0f)
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            val out = BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB)
            val g = out.createGraphics()
            val scaled = if (nw != w || nh != h) {
                img.getScaledInstance(nw, nh, Image.SCALE_SMOOTH)
            } else img
            g.drawImage(scaled, 0, 0, nw, nh, null)
            g.dispose()
            writeJpeg(out, destFile, 0.88f)
            destFile.absolutePath
        }.getOrNull()
    }

    fun fetchAndSaveRemoteArtwork(url: String?, key: String): String? {
        if (url.isNullOrBlank()) return null
        val bytes = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Spoopify-Desktop)")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                resp.body?.bytes()
            }
        }.getOrNull() ?: return null
        return saveArtwork(bytes, key)
    }

    fun compressChatImageBytes(file: File): ByteArray? {
        return runCatching {
            val src = ImageIO.read(file) ?: return null
            val maxSide = 1280
            val w = src.width.coerceAtLeast(1)
            val h = src.height.coerceAtLeast(1)
            val scale = minOf(maxSide.toFloat() / w, maxSide.toFloat() / h, 1.0f)
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            val rgb = BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB)
            val g = rgb.createGraphics()
            g.color = java.awt.Color.BLACK
            g.fillRect(0, 0, nw, nh)
            val scaled = if (nw != w || nh != h) {
                src.getScaledInstance(nw, nh, Image.SCALE_SMOOTH)
            } else src
            g.drawImage(scaled, 0, 0, nw, nh, null)
            g.dispose()

            var quality = 0.82f
            var best = encodeJpegBytes(rgb, quality)
            while (best.size > 900_000 && quality > 0.35f) {
                quality -= 0.12f
                best = encodeJpegBytes(rgb, quality)
            }
            best
        }.getOrNull()
    }

    fun getCacheSizeBytes(): Long = artDir.listFiles()?.sumOf { it.length() } ?: 0L

    fun clearCache() {
        artDir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    private fun writeJpeg(image: BufferedImage, dest: File, quality: Float) {
        dest.parentFile?.mkdirs()
        dest.writeBytes(encodeJpegBytes(image, quality))
    }

    private fun encodeJpegBytes(image: BufferedImage, quality: Float): ByteArray {
        val baos = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            val ios = ImageIO.createImageOutputStream(baos)
            writer.output = ios
            val param = writer.defaultWriteParam
            if (param.canWriteCompressed()) {
                param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                param.compressionQuality = quality.coerceIn(0.1f, 1.0f)
            }
            writer.write(null, IIOImage(image, null, null), param)
            ios.close()
        } finally {
            writer.dispose()
        }
        return baos.toByteArray()
    }
}
