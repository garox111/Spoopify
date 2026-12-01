package com.spoopify.music.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import java.io.File

/** Controls whether remote artwork URLs may hit the network (always uses disk/memory cache). */
val LocalAllowRemoteArtwork = staticCompositionLocalOf { true }

@Composable
fun ArtworkImage(
    artworkPath: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(6.dp),
    iconSize: Dp = 24.dp,
    fallbackTint: Color? = null
) {
    val palette = LocalSpoopifyPalette.current
    val allowRemoteArtwork = LocalAllowRemoteArtwork.current
    val context = LocalContext.current
    val trimmed = artworkPath?.trim().orEmpty()
    val isRemote = trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)
    val modelData: Any? = remember(trimmed) {
        when {
            isRemote -> trimmed
            trimmed.isNotBlank() -> File(trimmed).takeIf { it.exists() }
            else -> null
        }
    }
    val placeholderBrush = remember(palette.bgElevated, palette.bgSecondary) {
        Brush.linearGradient(colors = listOf(palette.bgElevated, palette.bgSecondary))
    }
    val imageRequest = remember(modelData, allowRemoteArtwork, isRemote) {
        modelData?.let { data ->
            ImageRequest.Builder(context)
                .data(data)
                .diskCachePolicy(CachePolicy.ENABLED)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(
                    if (!isRemote || allowRemoteArtwork) CachePolicy.ENABLED else CachePolicy.DISABLED
                )
                .crossfade(true)
                .build()
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(placeholderBrush),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.MusicNote,
            contentDescription = null,
            tint = fallbackTint ?: palette.textMuted,
            modifier = Modifier.size(iconSize)
        )
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun NowPlayingEqualizerBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    val heights = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "spoopify_eq_bars")
        val bar1 by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse),
            label = "b1"
        )
        val bar2 by transition.animateFloat(
            initialValue = 0.9f,
            targetValue = 0.2f,
            animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse),
            label = "b2"
        )
        val bar3 by transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(tween(360), RepeatMode.Reverse),
            label = "b3"
        )
        listOf(bar1, bar2, bar3)
    } else {
        listOf(0.45f, 0.75f, 0.35f)
    }
    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        heights.forEach { frac ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(14.dp * frac)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(color)
            )
        }
    }
}
