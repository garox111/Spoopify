package com.spoopify.music.desktop.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jetbrains.skia.Image
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/**
 * Provides a shared HTTP client and disk image cache dir to all Compose Desktop image loaders.
 */
data class DesktopImageLoaderEnv(
    val httpClient: OkHttpClient,
    val cacheDir: File
)

val LocalDesktopImageEnv = staticCompositionLocalOf<DesktopImageLoaderEnv?> { null }

object DesktopImageCache {
    private val memoryCache = Collections.synchronizedMap(object : LinkedHashMap<String, ImageBitmap>(120, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > 180
    })

    private fun decodeBitmap(bytes: ByteArray): ImageBitmap? = runCatching {
        Image.makeFromEncoded(bytes).toComposeImageBitmap()
    }.getOrNull()

    suspend fun load(path: String?, env: DesktopImageLoaderEnv?): ImageBitmap? {
        val clean = path?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        memoryCache[clean]?.let { return it }

        return withContext(Dispatchers.IO) {
            memoryCache[clean]?.let { return@withContext it }
            val loaded: ImageBitmap? = if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
                val diskFile = env?.cacheDir?.let { dir ->
                    dir.mkdirs()
                    File(dir, sha1Hex(clean) + ".img")
                }
                val fromDisk = diskFile?.takeIf { it.exists() && it.length() > 64L }?.let { f ->
                    runCatching { f.readBytes() }.getOrNull()?.let(::decodeBitmap)
                }
                if (fromDisk != null) {
                    fromDisk
                } else {
                    val bytes = runCatching {
                        val client = env?.httpClient ?: OkHttpClient()
                        val req = Request.Builder()
                            .url(clean)
                            .header("User-Agent", "Spoopify-Desktop/1.0")
                            .build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.bytes() else null
                        }
                    }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        diskFile?.let { f -> runCatching { f.writeBytes(bytes) } }
                        decodeBitmap(bytes)
                    } else null
                }
            } else {
                val f = File(clean.removePrefix("file://"))
                if (f.exists() && f.canRead() && f.length() > 32L) {
                    runCatching { f.readBytes() }.getOrNull()?.let(::decodeBitmap)
                } else null
            }
            if (loaded != null) {
                memoryCache[clean] = loaded
            }
            loaded
        }
    }

    suspend fun extractPlayerAccent(path: String?, isDark: Boolean, env: DesktopImageLoaderEnv?): Color? {
        val clean = path?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        return withContext(Dispatchers.IO) {
            val bytes: ByteArray? = if (clean.startsWith("http", true)) {
                val diskFile = env?.cacheDir?.let { File(it, sha1Hex(clean) + ".img") }
                if (diskFile != null && diskFile.exists()) {
                    runCatching { diskFile.readBytes() }.getOrNull()
                } else {
                    runCatching {
                        val client = env?.httpClient ?: OkHttpClient()
                        client.newCall(Request.Builder().url(clean).build()).execute().use { r ->
                            if (r.isSuccessful) r.body?.bytes() else null
                        }
                    }.getOrNull()
                }
            } else {
                File(clean.removePrefix("file://")).takeIf { it.exists() }?.readBytes()
            }
            val img = bytes?.let { runCatching { ImageIO.read(it.inputStream()) }.getOrNull() } ?: return@withContext null
            val stepX = max(1, img.width / 24)
            val stepY = max(1, img.height / 24)
            var sumR = 0.0
            var sumG = 0.0
            var sumB = 0.0
            var sumW = 0.0
            var x = 0
            while (x < img.width) {
                var y = 0
                while (y < img.height) {
                    val rgb = img.getRGB(x, y)
                    val r = (rgb shr 16) and 0xFF
                    val g = (rgb shr 8) and 0xFF
                    val b = rgb and 0xFF
                    val cMax = max(r, max(g, b)) / 255.0
                    val cMin = min(r, min(g, b)) / 255.0
                    val sat = if (cMax == 0.0) 0.0 else (cMax - cMin) / cMax
                    val lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
                    val w = if (lum < 0.06 || lum > 0.94) 0.25 else (0.5 + sat * 2.0)
                    sumR += r * w
                    sumG += g * w
                    sumB += b * w
                    sumW += w
                    y += stepY
                }
                x += stepX
            }
            if (sumW <= 0.0) return@withContext null
            val avgR = (sumR / sumW).toInt().coerceIn(0, 255)
            val avgG = (sumG / sumW).toInt().coerceIn(0, 255)
            val avgB = (sumB / sumW).toInt().coerceIn(0, 255)
            if (isDark) {
                Color((avgR * 0.42f + 16 * 0.58f).toInt(), (avgG * 0.42f + 14 * 0.58f).toInt(), (avgB * 0.42f + 18 * 0.58f).toInt())
            } else {
                Color((avgR * 0.24f + 245 * 0.76f).toInt(), (avgG * 0.24f + 240 * 0.76f).toInt(), (avgB * 0.24f + 235 * 0.76f).toInt())
            }
        }
    }

    private fun sha1Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

@Composable
fun DesktopAsyncImage(
    urlOrPath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholder: @Composable () -> Unit = {}
) {
    val env = LocalDesktopImageEnv.current
    var bitmap by remember(urlOrPath) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(urlOrPath) {
        bitmap = DesktopImageCache.load(urlOrPath, env)
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = contentDescription,
            modifier = modifier,
            contentScale = contentScale
        )
    } else {
        placeholder()
    }
}

@Composable
fun ArtworkImage(
    artworkPath: String?,
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    cornerRadius: Dp = 6.dp
) {
    val palette = LocalSpoopifyPalette.current
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(
                Brush.linearGradient(
                    colors = listOf(palette.accentSubtle, palette.bgHover)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        DesktopAsyncImage(
            urlOrPath = artworkPath,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            placeholder = {
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = palette.accentBright,
                    modifier = Modifier.size(size * 0.48f)
                )
            }
        )
    }
}

@Composable
fun NowPlayingEqualizerBars(
    isPlaying: Boolean,
    color: Color = LocalSpoopifyPalette.current.accentBright,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition()
    val f1 by transition.animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420, easing = LinearEasing), RepeatMode.Reverse)
    )
    val f2 by transition.animateFloat(
        initialValue = 0.9f, targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(340, easing = LinearEasing), RepeatMode.Reverse)
    )
    val f3 by transition.animateFloat(
        initialValue = 0.35f, targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(490, easing = LinearEasing), RepeatMode.Reverse)
    )

    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(if (isPlaying) f1 else 0.4f, if (isPlaying) f2 else 0.65f, if (isPlaying) f3 else 0.35f).forEach { h ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((14f * h).dp)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DesktopTrackRow(
    track: Track,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    indexNumber: Int? = null,
    onPlayNext: (() -> Unit)? = null,
    onAddToQueue: (() -> Unit)? = null,
    onStartRadio: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    trailingExtra: (@Composable () -> Unit)? = null
) {
    val palette = LocalSpoopifyPalette.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    var contextMenuExpanded by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(
                    when {
                        isCurrentTrack -> palette.accentSubtle.copy(alpha = 0.55f)
                        hovered -> palette.bgHover.copy(alpha = 0.7f)
                        else -> Color.Transparent
                    }
                )
                .hoverable(interaction)
                .pointerHoverIcon(PointerIcon.Hand)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = { contextMenuExpanded = true }
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (indexNumber != null) {
                Box(
                    modifier = Modifier.width(30.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    when {
                        isCurrentTrack && isPlaying -> NowPlayingEqualizerBars(isPlaying = true, color = palette.accentBright)
                        hovered -> Icon(Icons.Default.PlayArrow, null, tint = palette.textPrimary, modifier = Modifier.size(18.dp))
                        else -> Text(
                            text = indexNumber.toString(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isCurrentTrack) palette.accentBright else palette.textMuted
                        )
                    }
                }
            }

            ArtworkImage(
                artworkPath = track.artworkPath,
                size = 44.dp,
                cornerRadius = 6.dp
            )
            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isCurrentTrack) palette.accentBright else palette.textPrimary,
                    fontWeight = if (isCurrentTrack) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${track.artist} • ${track.album}".trim(' ', '•'),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (trailingExtra != null) {
                trailingExtra()
                Spacer(Modifier.width(6.dp))
            }

            if (indexNumber == null && isCurrentTrack) {
                NowPlayingEqualizerBars(isPlaying = isPlaying, color = palette.accentBright)
                Spacer(Modifier.width(10.dp))
            }

            Text(
                text = formatTimeMs(track.durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = palette.textMuted
            )
            Spacer(Modifier.width(8.dp))

            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "Favorite",
                    tint = if (track.isFavorite) palette.accentBright else palette.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier.size(32.dp).pointerHoverIcon(PointerIcon.Hand)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Track options",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        DropdownMenu(
            expanded = contextMenuExpanded,
            onDismissRequest = { contextMenuExpanded = false }
        ) {
            onPlayNext?.let { fn ->
                DropdownMenuItem(
                    text = { Text("Play Next") },
                    leadingIcon = { Icon(Icons.Default.QueueMusic, null) },
                    onClick = { contextMenuExpanded = false; fn() }
                )
            }
            onAddToQueue?.let { fn ->
                DropdownMenuItem(
                    text = { Text("Add to Queue") },
                    leadingIcon = { Icon(Icons.Default.QueueMusic, null) },
                    onClick = { contextMenuExpanded = false; fn() }
                )
            }
            onStartRadio?.let { fn ->
                DropdownMenuItem(
                    text = { Text("Start Song Radio") },
                    leadingIcon = { Icon(Icons.Default.Radio, null) },
                    onClick = { contextMenuExpanded = false; fn() }
                )
            }
            onShare?.let { fn ->
                DropdownMenuItem(
                    text = { Text("Share Song") },
                    leadingIcon = { Icon(Icons.Default.Share, null) },
                    onClick = { contextMenuExpanded = false; fn() }
                )
            }
            DropdownMenuItem(
                text = { Text("All Song Options...") },
                leadingIcon = { Icon(Icons.Default.MoreVert, null) },
                onClick = { contextMenuExpanded = false; onMoreClick() }
            )
        }
    }
}

fun formatTimeMs(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}

fun formatBytesHuman(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.0f KB", kb)
    }
}
