package com.spoopify.music.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.spoopify.music.domain.model.EmbeddedPlayerState
import com.spoopify.music.domain.model.PlaybackMethod
import com.spoopify.music.domain.model.Track
import com.spoopify.music.ui.theme.LocalSpoopifyPalette
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EmbeddedPlayerSheet(
    state: EmbeddedPlayerState,
    onDismiss: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val result = state.result

    var isPlaying by remember(result.id) { mutableStateOf(true) }
    var currentPosMs by remember(result.id) { mutableLongStateOf(0L) }
    var totalDurMs by remember(result.id) { mutableLongStateOf(result.durationMs) }
    var embedError by remember(result.id) { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableFloatStateOf(0f) }

    DisposableEffect(result.id) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                loadUrl("about:blank")
                destroy()
            }
            webViewRef = null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = palette.bgSecondary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = palette.accent.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = result.matchedSourceLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close player", tint = palette.textSecondary)
                }
            }

            // Track Info
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ArtworkImage(
                    artworkPath = result.artworkUrl,
                    contentDescription = result.title,
                    modifier = Modifier.size(56.dp),
                    shape = RoundedCornerShape(10.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = result.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = result.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Official Visible Player Container (YouTube HTML5 IFrame / SoundCloud Widget)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    if (url.startsWith("http") && !url.contains("youtube.com/embed") && !url.contains("w.soundcloud.com")) {
                                        runCatching {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                        }
                                        return true
                                    }
                                    return false
                                }
                            }
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onStateChanged(playing: Boolean, posSec: Double, durSec: Double) {
                                        post {
                                            isPlaying = playing
                                            if (!isScrubbing && posSec >= 0) {
                                                currentPosMs = (posSec * 1000.0).toLong()
                                            }
                                            if (durSec > 0) {
                                                totalDurMs = (durSec * 1000.0).toLong()
                                            }
                                        }
                                    }

                                    @JavascriptInterface
                                    fun onPlayerError(code: Int) {
                                        post {
                                            embedError = when (code) {
                                                101, 150 -> "The copyright holder disabled embedded playback for this video. Tap \"Open External\" below to play on YouTube."
                                                100 -> "Video is unavailable or removed."
                                                else -> "Official player returned error code $code."
                                            }
                                        }
                                    }
                                },
                                "SpoopifyBridge"
                            )

                            when (result.playbackMethod) {
                                PlaybackMethod.YOUTUBE_IFRAME -> {
                                    val videoId = (result.externalTrackId ?: "").replace(Regex("[^A-Za-z0-9_-]"), "")
                                    loadDataWithBaseURL(
                                        "https://www.youtube.com",
                                        buildYouTubeIframeHtml(videoId),
                                        "text/html",
                                        "utf-8",
                                        null
                                    )
                                }
                                PlaybackMethod.SOUNDCLOUD_WIDGET -> {
                                    val targetUrl = result.sourcePageUrl ?: result.streamUrl
                                    if (targetUrl.startsWith("https://", ignoreCase = true) ||
                                        targetUrl.startsWith("http://", ignoreCase = true)
                                    ) {
                                        val encoded = URLEncoder.encode(targetUrl, StandardCharsets.UTF_8.name())
                                        val widgetUrl = "https://w.soundcloud.com/player/?url=$encoded" +
                                            "&color=%231db954&auto_play=true&hide_related=true&show_comments=false&show_user=true&show_reposts=false&visual=true"
                                        loadUrl(widgetUrl)
                                    } else {
                                        embedError = "Invalid SoundCloud player URL."
                                    }
                                }
                                else -> Unit
                            }
                            webViewRef = this
                        }
                    },
                    modifier = Modifier.matchParentSize()
                )
            }

            if (!embedError.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = palette.danger.copy(alpha = 0.14f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = palette.danger)
                        Text(embedError!!, style = MaterialTheme.typography.bodySmall, color = palette.textPrimary)
                    }
                }
            }

            // Native Seek & Transport Controls for YouTube IFrame API
            if (result.playbackMethod == PlaybackMethod.YOUTUBE_IFRAME && embedError == null) {
                val safeDur = maxOf(totalDurMs, 1L)
                val shownPos = if (isScrubbing) scrubPosMs.toLong() else currentPosMs.coerceIn(0L, safeDur)
                Column {
                    Slider(
                        value = shownPos.toFloat().coerceIn(0f, safeDur.toFloat()),
                        onValueChange = {
                            isScrubbing = true
                            scrubPosMs = it
                        },
                        onValueChangeFinished = {
                            val targetSec = (scrubPosMs / 1000f).toDouble()
                            isScrubbing = false
                            webViewRef?.evaluateJavascript("window.spoopifySeekTo && window.spoopifySeekTo($targetSec);", null)
                        },
                        valueRange = 0f..safeDur.toFloat(),
                        colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent)
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(Track.formatTimeMs(shownPos), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                        Text(Track.formatTimeMs(safeDur), style = MaterialTheme.typography.labelSmall, color = palette.textSecondary)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            webViewRef?.evaluateJavascript(
                                if (isPlaying) "window.spoopifyPause && window.spoopifyPause();" else "window.spoopifyPlay && window.spoopifyPlay();",
                                null
                            )
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent)
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play"
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (isPlaying) "Pause" else "Play", fontWeight = FontWeight.Bold)
                    }
                }
            }

            result.sourcePageUrl?.takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            }?.let { pageUrl ->
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl)))
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (result.playbackMethod == PlaybackMethod.SOUNDCLOUD_WIDGET) {
                            "Listen & Attribution on SoundCloud"
                        } else {
                            "Open on YouTube"
                        },
                        color = palette.textPrimary
                    )
                }
            }
        }
    }
}

private fun buildYouTubeIframeHtml(videoId: String): String {
    return """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
          <style>
            html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #000; overflow: hidden; }
            #player { width: 100%; height: 100%; }
          </style>
        </head>
        <body>
          <div id="player"></div>
          <script src="https://www.youtube.com/iframe_api"></script>
          <script>
            var ytPlayer = null;
            function onYouTubeIframeAPIReady() {
              ytPlayer = new YT.Player('player', {
                videoId: '$videoId',
                playerVars: {
                  playsinline: 1,
                  autoplay: 1,
                  controls: 1,
                  rel: 0,
                  origin: 'https://www.youtube.com'
                },
                events: {
                  onReady: function(e) {
                    e.target.playVideo();
                  },
                  onStateChange: function(e) {
                    reportProgress();
                  },
                  onError: function(e) {
                    if (window.SpoopifyBridge) {
                      window.SpoopifyBridge.onPlayerError(e.data);
                    }
                  }
                }
              });
            }
            function reportProgress() {
              if (!ytPlayer || !window.SpoopifyBridge) return;
              var st = ytPlayer.getPlayerState ? ytPlayer.getPlayerState() : -1;
              var cur = ytPlayer.getCurrentTime ? ytPlayer.getCurrentTime() : 0;
              var dur = ytPlayer.getDuration ? ytPlayer.getDuration() : 0;
              window.SpoopifyBridge.onStateChanged(st === 1 || st === 3, cur || 0, dur || 0);
            }
            window.spoopifyPlay = function() { if (ytPlayer) ytPlayer.playVideo(); };
            window.spoopifyPause = function() { if (ytPlayer) ytPlayer.pauseVideo(); };
            window.spoopifySeekTo = function(sec) { if (ytPlayer) ytPlayer.seekTo(sec, true); };
            setInterval(reportProgress, 500);
          </script>
        </body>
        </html>
    """.trimIndent()
}
