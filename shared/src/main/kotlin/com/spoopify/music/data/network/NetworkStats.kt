package com.spoopify.music.data.network

data class NetworkStatus(
    val isConnected: Boolean = true,
    val isMetered: Boolean = false,
    val isWifiOrUnmetered: Boolean = true
) {
    val label: String
        get() = when {
            !isConnected -> "Offline"
            isWifiOrUnmetered -> "Wi-Fi (Unmetered)"
            isMetered -> "Mobile Data (Metered)"
            else -> "Connected"
        }
}

data class NetworkUsageSnapshot(
    val httpBytesReceived: Long = 0L,
    val mediaBytesDownloaded: Long = 0L,
    val cacheHitsCount: Long = 0L,
    val estimatedBytesSaved: Long = 0L
) {
    val totalNetworkBytes: Long
        get() = httpBytesReceived + mediaBytesDownloaded

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format("%.1f KB", kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return String.format("%.1f MB", mb)
            return String.format("%.2f GB", mb / 1024.0)
        }
    }
}
