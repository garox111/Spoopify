package com.spoopify.music.desktop.social

import com.spoopify.music.domain.model.FriendSummary
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.FilenameFilter
import java.net.URI
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Native desktop OS integrations:
 * - Unfocused DM notifications (`SystemTray` / PowerShell toast on Windows, `notify-send` on Linux, `osascript` on macOS)
 * - OS clipboard copy
 * - External browser open
 * - Native file/folder/image pickers
 */
class DesktopNotificationManager {

    @Volatile
    var isAppWindowFocused: Boolean = true

    @Volatile
    var activeDirectChatUserId: String? = null

    @Volatile
    private var appTrayIcon: java.awt.TrayIcon? = null

    fun registerSystemTrayIcon(onOpenWindow: () -> Unit) {
        if (appTrayIcon != null) return
        if (!java.awt.SystemTray.isSupported()) return
        runCatching {
            val iconUrl = DesktopNotificationManager::class.java.classLoader.getResource("icon.png") ?: return
            val image = javax.imageio.ImageIO.read(iconUrl) ?: return
            val tray = java.awt.SystemTray.getSystemTray()
            val popup = java.awt.PopupMenu().apply {
                val openItem = java.awt.MenuItem("Open Spoopify").apply {
                    addActionListener { onOpenWindow() }
                }
                add(openItem)
            }
            val icon = java.awt.TrayIcon(image, "Spoopify", popup).apply {
                isImageAutoSize = true
                addActionListener { onOpenWindow() }
            }
            tray.add(icon)
            appTrayIcon = icon
        }
    }

    fun unregisterSystemTrayIcon() {
        val icon = appTrayIcon ?: return
        appTrayIcon = null
        runCatching {
            if (java.awt.SystemTray.isSupported()) {
                java.awt.SystemTray.getSystemTray().remove(icon)
            }
        }
    }

    fun notifyIncomingDirectMessage(
        sender: FriendSummary?,
        senderId: String,
        body: String,
        imageUrl: String?
    ) {
        if (isAppWindowFocused && activeDirectChatUserId == senderId) return
        val senderName = sender?.username?.takeIf { it.isNotBlank() }?.let { "@$it" }
            ?: "Friend"
        val preview = when {
            !imageUrl.isNullOrBlank() && body.isBlank() -> "Sent a photo"
            body.contains("spoopify.pages.dev/jam/", ignoreCase = true) -> "Invited you to a Spoopify Jam"
            body.contains("spoopify.pages.dev/track/", ignoreCase = true) -> "Shared a song with you"
            body.contains("spoopify.pages.dev/playlist/", ignoreCase = true) -> "Shared a playlist with you"
            !imageUrl.isNullOrBlank() -> "Photo: $body"
            else -> body.ifBlank { "New message" }
        }
        sendOsNotification("Spoopify • $senderName", preview.take(180))
    }

    fun sendOsNotification(title: String, body: String) {
        Thread {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val delivered = when {
                os.contains("linux") || os.contains("nix") -> runCatching {
                    val proc = ProcessBuilder("notify-send", "-a", "Spoopify", "-u", "normal", title, body)
                        .redirectErrorStream(true)
                        .start()
                    proc.waitFor() == 0
                }.getOrDefault(false)
                os.contains("mac") -> runCatching {
                    val escTitle = title.replace("\"", "\\\"")
                    val escBody = body.replace("\"", "\\\"")
                    val proc = ProcessBuilder("osascript", "-e", "display notification \"$escBody\" with title \"$escTitle\"")
                        .start()
                    proc.waitFor() == 0
                }.getOrDefault(false)
                os.contains("win") -> {
                    val trayDelivered = appTrayIcon?.let { tray ->
                        runCatching {
                            tray.displayMessage(title, body, java.awt.TrayIcon.MessageType.INFO)
                            true
                        }.getOrDefault(false)
                    } ?: false
                    trayDelivered || sendWindowsToastFallback(title, body)
                }
                else -> false
            }
            if (!delivered && java.awt.SystemTray.isSupported()) {
                runCatching {
                    val tray = java.awt.SystemTray.getSystemTray()
                    tray.trayIcons.firstOrNull()?.displayMessage(title, body, java.awt.TrayIcon.MessageType.INFO)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun sendWindowsToastFallback(title: String, body: String): Boolean {
        return runCatching {
            val xmlEscape = { raw: String ->
                raw.replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("'", "&#39;")
                    .replace("\"", "&quot;")
            }
            val script = """
                [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
                [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
                ${'$'}xml = New-Object Windows.Data.Xml.Dom.XmlDocument
                ${'$'}xml.LoadXml("<toast><visual><binding template='ToastGeneric'><text>${xmlEscape(title)}</text><text>${xmlEscape(body)}</text></binding></visual></toast>")
                ${'$'}toast = [Windows.UI.Notifications.ToastNotification]::new(${'$'}xml)
                [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier("Spoopify").Show(${'$'}toast)
            """.trimIndent()
            val encoded = java.util.Base64.getEncoder()
                .encodeToString(script.toByteArray(Charsets.UTF_16LE))
            val proc = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
                "-EncodedCommand", encoded
            ).redirectErrorStream(true).start()
            proc.waitFor() == 0
        }.getOrDefault(false)
    }

    companion object {
        fun copyToClipboard(text: String) {
            runCatching {
                val selection = StringSelection(text)
                Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, selection)
            }
        }

        fun openInBrowser(url: String): Boolean {
            return runCatching {
                if (Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().browse(URI(url))
                    true
                } else false
            }.getOrDefault(false)
        }

        fun pickAudioFiles(parentFrame: Frame? = null): List<File> {
            var result: List<File> = emptyList()
            val runner = Runnable {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Import Audio Files into Spoopify"
                    isMultiSelectionEnabled = true
                    fileSelectionMode = JFileChooser.FILES_ONLY
                    fileFilter = FileNameExtensionFilter(
                        "Audio files (MP3, FLAC, WAV, M4A, AAC, OGG, OPUS)",
                        "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "3gp"
                    )
                }
                if (chooser.showOpenDialog(parentFrame) == JFileChooser.APPROVE_OPTION) {
                    result = chooser.selectedFiles.toList()
                }
            }
            if (SwingUtilities.isEventDispatchThread()) runner.run() else runCatching { SwingUtilities.invokeAndWait(runner) }
            return result
        }

        fun pickAudioFolder(parentFrame: Frame? = null): File? {
            var selected: File? = null
            val runner = Runnable {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Scan Folder for Music"
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isMultiSelectionEnabled = false
                }
                if (chooser.showOpenDialog(parentFrame) == JFileChooser.APPROVE_OPTION) {
                    selected = chooser.selectedFile
                }
            }
            if (SwingUtilities.isEventDispatchThread()) runner.run() else runCatching { SwingUtilities.invokeAndWait(runner) }
            return selected
        }

        fun pickImageFile(parentFrame: Frame? = null): File? {
            var selected: File? = null
            val runner = Runnable {
                val dialog = FileDialog(parentFrame, "Send Image", FileDialog.LOAD)
                dialog.filenameFilter = FilenameFilter { _, name ->
                    val ext = name.substringAfterLast('.', "").lowercase()
                    ext in setOf("jpg", "jpeg", "png", "webp", "gif")
                }
                dialog.isVisible = true
                val file = dialog.file
                val dir = dialog.directory
                if (file != null && dir != null) {
                    selected = File(dir, file)
                }
            }
            if (SwingUtilities.isEventDispatchThread()) runner.run() else runCatching { SwingUtilities.invokeAndWait(runner) }
            return selected
        }
    }
}
