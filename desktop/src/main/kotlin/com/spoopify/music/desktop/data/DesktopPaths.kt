package com.spoopify.music.desktop.data

import java.io.File

/**
 * Standard per-OS storage locations for Spoopify Desktop:
 * - Linux: `$XDG_DATA_HOME/Spoopify` or `~/.local/share/Spoopify`
 * - macOS: `~/Library/Application Support/Spoopify`
 * - Windows: `%APPDATA%/Spoopify`
 */
class DesktopPaths(customRoot: File? = null) {
    val dataRoot: File = (customRoot ?: resolveDefaultDataRoot()).apply { mkdirs() }
    val tracksDir: File = File(dataRoot, "spoopify_tracks").apply { mkdirs() }
    val artworkDir: File = File(dataRoot, "spoopify_artwork").apply { mkdirs() }
    val lyricsCacheDir: File = File(dataRoot, "lyrics_cache").apply { mkdirs() }
    val httpCacheDir: File = File(dataRoot, "spoopify_http_cache").apply { mkdirs() }
    val binDir: File = File(dataRoot, "bin").apply { mkdirs() }

    val dbFile: File = File(dataRoot, "spoopify.db")
    val settingsFile: File = File(dataRoot, "settings.json")
    val shareBindingsFile: File = File(dataRoot, "share_bindings.json")
    val cacheImagesDir: File = File(dataRoot, "image_cache").apply { mkdirs() }

    fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        private fun resolveDefaultDataRoot(): File {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val home = System.getProperty("user.home").orEmpty()
            return when {
                os.contains("win") -> {
                    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: home
                    File(appData, "Spoopify")
                }
                os.contains("mac") -> File(home, "Library/Application Support/Spoopify")
                else -> {
                    val xdg = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                    if (xdg != null) File(xdg, "Spoopify") else File(home, ".local/share/Spoopify")
                }
            }
        }
    }
}
