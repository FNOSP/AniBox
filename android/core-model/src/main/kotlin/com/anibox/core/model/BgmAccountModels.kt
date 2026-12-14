package com.anibox.core.model

import kotlinx.serialization.Serializable

@Serializable
data class BgmAccountState(
    val bound: Boolean = false,
    val verified: Boolean = true,
    val username: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val remember: Boolean = true,
    val error: String = "",
)

/**
 * Bangumi 单条动画收藏记录（type: 1=想看, 2=看过, 3=在看, 4=搁置, 5=放弃）。
 */
@Serializable
data class BgmCollectionEntry(
    val subjectId: Int,
    val type: Int,
    val name: String = "",
    val nameCn: String = "",
    val epStatus: Int = 0,
) {
    val displayTitle: String get() = nameCn.ifBlank { name }
}

@Serializable
data class BgmCollectStats(
    val total: Int = 0,
    val wish: Int = 0,     // type = 1 想看
    val collect: Int = 0,  // type = 2 看过
    val doing: Int = 0,    // type = 3 在看
    val onHold: Int = 0,   // type = 4 搁置
    val dropped: Int = 0,  // type = 5 放弃
    val entries: List<BgmCollectionEntry> = emptyList(),
)

@Serializable
data class BgmSyncResult(
    val remoteTotal: Int = 0,
    val downloaded: Int = 0,
    val uploaded: Int = 0,
    val message: String = "",
)

@Serializable
data class TraktSyncProgress(
    val stage: String, // "scanning" | "uploading" | "done" | "error"
    val message: String,
    val percent: Int = 0,
    val addedMovies: Int = 0,
    val addedEpisodes: Int = 0,
    val notFound: Int = 0,
)
