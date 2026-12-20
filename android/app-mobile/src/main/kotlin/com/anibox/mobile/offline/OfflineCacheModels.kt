package com.anibox.mobile.offline

import java.util.Locale

enum class OfflineDownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
}

data class OfflineCacheSettings(
    val wifiOnly: Boolean = true,
    val maxConcurrent: Int = 2,
)

data class OfflineCacheTask(
    val guid: String,
    val seriesTitle: String,
    val episodeTitle: String,
    val seasonNumber: Int = 1,
    val episodeNumber: Int = 1,
    val posterPath: String? = null,
    val localVideoPath: String = "",
    val localDanmakuPath: String = "",
    val danmakuCount: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val status: OfflineDownloadStatus = OfflineDownloadStatus.QUEUED,
    val error: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    val progressFraction: Float
        get() = when {
            status == OfflineDownloadStatus.COMPLETED -> 1f
            totalBytes > 0L -> (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }

    val displayName: String
        get() {
            val epTag = if (episodeNumber > 0) "第${episodeNumber}集" else ""
            return listOf(seriesTitle, epTag, episodeTitle)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
                .ifBlank { guid }
        }
}

fun formatCacheBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
        bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
        bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}
