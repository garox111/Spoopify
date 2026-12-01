package com.spoopify.music.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.spoopify.music.desktop.social.DesktopNotificationManager
import com.spoopify.music.desktop.ui.theme.LocalSpoopifyPalette
import com.spoopify.music.domain.model.ImportJob
import com.spoopify.music.domain.model.ImportStatus
import java.io.File

@Composable
fun DesktopImportScreen(
    importJobs: List<ImportJob>,
    onImportFiles: (List<File>) -> Unit,
    onImportFolder: (File) -> Unit,
    onScanDefaultFolders: () -> Unit,
    onImportFromUrl: (String) -> Unit,
    onCancelJob: (String) -> Unit,
    onRetryJob: (ImportJob) -> Unit,
    onRemoveJob: (String) -> Unit,
    onClearFinishedJobs: () -> Unit
) {
    val palette = LocalSpoopifyPalette.current
    var urlInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(palette.bgMain),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text("Downloads & Import Manager", style = MaterialTheme.typography.headlineLarge, color = palette.textPrimary)
            Text("Import local audio files or download straight from URLs into your library.", style = MaterialTheme.typography.bodyMedium, color = palette.textSecondary)
        }

        item {
            Surface(shape = RoundedCornerShape(14.dp), color = palette.cardBg, border = BorderStroke(1.dp, palette.border)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Local Music Import", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = {
                            val picked = DesktopNotificationManager.pickAudioFiles()
                            if (picked.isNotEmpty()) onImportFiles(picked)
                        }) {
                            Icon(Icons.Default.AudioFile, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Choose Audio Files")
                        }
                        OutlinedButton(onClick = {
                            DesktopNotificationManager.pickAudioFolder()?.let(onImportFolder)
                        }) {
                            Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Scan Folder")
                        }
                        OutlinedButton(onClick = onScanDefaultFolders) {
                            Icon(Icons.Default.Search, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Scan ~/Music & ~/Downloads")
                        }
                    }
                }
            }
        }

        item {
            Surface(shape = RoundedCornerShape(14.dp), color = palette.cardBg, border = BorderStroke(1.dp, palette.border)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Download from Audio / Video / Spotify URL", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            placeholder = { Text("https://... (direct audio, YouTube, SoundCloud, or Spotify link)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            enabled = urlInput.isNotBlank(),
                            onClick = {
                                onImportFromUrl(urlInput.trim())
                                urlInput = ""
                            }
                        ) {
                            Icon(Icons.Default.Download, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                    }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Activity (${importJobs.size})", style = MaterialTheme.typography.titleLarge, color = palette.textPrimary, modifier = Modifier.weight(1f))
                if (importJobs.any { it.status in setOf(ImportStatus.COMPLETED, ImportStatus.FAILED, ImportStatus.CANCELLED) }) {
                    TextButton(onClick = onClearFinishedJobs) { Text("Clear Finished") }
                }
            }
        }

        if (importJobs.isEmpty()) {
            item {
                Text("No import or download jobs yet.", color = palette.textSecondary)
            }
        } else {
            items(importJobs, key = { it.id }) { job ->
                Surface(shape = RoundedCornerShape(10.dp), color = palette.bgSecondary, border = BorderStroke(1.dp, palette.border)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when (job.status) {
                                ImportStatus.COMPLETED -> Icon(Icons.Default.CheckCircle, null, tint = palette.success, modifier = Modifier.size(18.dp))
                                ImportStatus.FAILED -> Icon(Icons.Default.Error, null, tint = palette.danger, modifier = Modifier.size(18.dp))
                                ImportStatus.CANCELLED -> Icon(Icons.Default.Close, null, tint = palette.textMuted, modifier = Modifier.size(18.dp))
                                else -> Icon(Icons.Default.Download, null, tint = palette.accentBright, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(job.title, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(job.errorMessage ?: job.statusMessage, style = MaterialTheme.typography.bodyMedium, color = if (job.errorMessage != null) palette.danger else palette.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (job.status == ImportStatus.RUNNING || job.status == ImportStatus.PENDING) {
                                IconButton(onClick = { onCancelJob(job.id) }) { Icon(Icons.Default.Close, "Cancel", tint = palette.danger) }
                            } else {
                                if (job.status == ImportStatus.FAILED || job.status == ImportStatus.CANCELLED) {
                                    IconButton(onClick = { onRetryJob(job) }) { Icon(Icons.Default.Refresh, "Retry", tint = palette.accentBright) }
                                }
                                IconButton(onClick = { onRemoveJob(job.id) }) { Icon(Icons.Default.Delete, "Remove", tint = palette.textMuted) }
                            }
                        }
                        if (job.status == ImportStatus.RUNNING || job.status == ImportStatus.PENDING) {
                            LinearProgressIndicator(
                                progress = job.progress.coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth(),
                                color = palette.accentBright,
                                trackColor = palette.progressTrack
                            )
                        }
                    }
                }
            }
        }
    }
}
