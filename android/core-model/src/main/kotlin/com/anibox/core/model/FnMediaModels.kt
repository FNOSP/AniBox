package com.anibox.core.model

import kotlinx.serialization.Serializable

@Serializable
data class FnLibrary(
    val guid: String,
    val name: String,
    val category: String = "",
    val itemCount: Int = 0,
)

@Serializable
data class FnMediaItem(
    val guid: String,
    val title: String,
    val episodeTitle: String = "",
    val type: String = "",
    val parentGuid: String = "",
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val logoPath: String? = null,
    val overview: String = "",
    val voteAverage: Double = 0.0,
    val releaseYear: String = "",
    val resolution: String = "",
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val watchedSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val tmdbId: Int = 0,
    val localEpisodeCount: Int = 0,
    val totalEpisodeCount: Int = 0,
    val status: String = "",
    val isFavorite: Boolean = false,
    val watched: Boolean = false,
    val genres: List<String> = emptyList(),
    val folderPath: String = "",
    val isAnimeHint: Boolean = false,
) {
    val progress: Float
        get() = if (durationSec > 1.0) (watchedSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f

    val badgeLabel: String
        get() = resolution.ifBlank {
            when {
                episodeNumber > 0 -> "第 $episodeNumber 集"
                releaseYear.isNotBlank() -> releaseYear
                else -> type
            }
        }
}

@Serializable
data class FnSeason(
    val guid: String,
    val title: String,
    val seasonNumber: Int = 1,
    val episodeCount: Int = 0,
    val posterPath: String? = null,
)

@Serializable
data class FnEpisode(
    val guid: String,
    val title: String,
    val seasonNumber: Int = 1,
    val episodeNumber: Int = 1,
    val overview: String = "",
    val stillPath: String? = null,
    val watchedSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val watched: Boolean = false,
    val isFavorite: Boolean = false,
    val trimId: String = "",
    val airDate: String = "",
) {
    val progress: Float
        get() = if (durationSec > 1.0) (watchedSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f
}

@Serializable
data class FnMediaFileItem(
    val mediaGuid: String,
    val filename: String,
    val filePath: String,
    val durationSec: Double = 0.0,
    val createTimeMs: Long = 0L,
    val badges: List<String> = emptyList(),
)

@Serializable
data class FnScrapHit(
    val title: String,
    val sourceId: String,
    val source: String,
    val type: String = "TV",
    val releaseDate: String = "",
    val overview: String = "",
    val numberOfSeasons: Int = 0,
)

@Serializable
data class FnEpisodeEditFields(
    val title: String = "",
    val airDate: String = "",
    val overview: String = "",
)

@Serializable
data class FnPlayInfo(
    val itemGuid: String,
    val mediaGuid: String,
    val videoGuid: String = "",
    val audioGuid: String = "",
    val subtitleGuid: String = "",
    val title: String = "",
    val streamUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val resumeSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val isLive: Boolean = false,
    val isDirectExternal: Boolean = false,
    val fallbackStreamUrl: String = "",
    val fallbackHeaders: Map<String, String> = emptyMap(),
    val transcodePlayLink: String = "",
    val fileGuid: String = "",
    val fallbackTranscodeResolution: String = "",
    val fallbackTranscodeBitrateBps: Long = 0L,
    val videoCodec: String = "",
    val fallbackNotice: String = "",
    val mimeType: String? = null,
    val transportTag: String = "nas",
    val cloudStorageType: Int = 0,
    val directQualityIndex: Int = 0,
    val wpHeaderJson: String = "",
    val diagnosticDetail: String = "",
)

@Serializable
data class FnPagedItems(
    val items: List<FnMediaItem>,
    val total: Int,
    val page: Int,
    val hasMore: Boolean,
)

@Serializable
data class FnTrackItem(
    val guid: String = "",
    val title: String = "",
    val language: String = "",
    val codec: String = "",
    val detail: String = "",
    val mediaGuid: String = "",
    val isExternal: Boolean = false,
)

@Serializable
data class FnMediaVersion(
    val mediaGuid: String,
    val label: String,
    val fileName: String = "",
    val filePath: String = "",
    val resolution: String = "",
    val codec: String = "",
    val hdr: String = "",
    val sizeBytes: Long = 0L,
    val isStrm: Boolean = false,
    val containerFormat: String = "",
    val bitrateBps: Long = 0L,
    val resolutionPx: String = "",
    val fpsLabel: String = "",
    val bitDepth: String = "",
    val aspectRatio: String = "",
    val durationSec: Double = 0.0,
)

@Serializable
data class FnQualityOption(
    val id: String,
    val label: String,
    val shortLabel: String,
    val resolution: String = "",
    val bitrateBps: Long = 0L,
    val isOriginal: Boolean = false,
    val directUrl: String = "",
)

@Serializable
data class FnQualityBundle(
    val mediaGuid: String = "",
    val fileGuid: String = "",
    val videoGuid: String = "",
    val audioGuid: String = "",
    val options: List<FnQualityOption> = emptyList(),
)

data class FnTranscodeStream(
    val url: String,
    val playLinkPath: String,
    val headers: Map<String, String> = emptyMap(),
)

@Serializable
data class FnStreamInfo(
    val fileName: String = "",
    val filePath: String = "",
    val fileSizeBytes: Long = 0L,
    val containerFormat: String = "",
    val bitrateBps: Long = 0L,
    val resolutionPx: String = "",
    val fpsLabel: String = "",
    val bitDepth: String = "",
    val aspectRatio: String = "",
    val durationSec: Double = 0.0,
    val videoTracks: List<FnTrackItem> = emptyList(),
    val audioTracks: List<FnTrackItem> = emptyList(),
    val subtitleTracks: List<FnTrackItem> = emptyList(),
    val mediaVersions: List<FnMediaVersion> = emptyList(),
)

@Serializable
data class TmdbCastMember(
    val id: Int = 0,
    val name: String,
    val character: String = "",
    val profileUrl: String? = null,
)

@Serializable
data class TmdbPersonWork(
    val tmdbId: Int,
    val mediaType: String, // "movie" | "tv"
    val title: String,
    val originalTitle: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String = "",
    val voteAverage: Double = 0.0,
    val voteCount: Int = 0,
    val character: String = "",
    val job: String = "",
    val episodeCount: Int = 0,
)

@Serializable
data class TmdbPersonDetail(
    val tmdbId: Int,
    val name: String,
    val originalName: String = "",
    val profileUrl: String? = null,
    val biography: String = "",
    val birthday: String = "",
    val deathday: String = "",
    val placeOfBirth: String = "",
    val knownFor: String = "",
    val gender: Int = 0,
    val alsoKnownAs: List<String> = emptyList(),
    val works: List<TmdbPersonWork> = emptyList(),
)

@Serializable
data class TmdbReviewItem(
    val author: String,
    val rating: Double? = null,
    val content: String,
    val createdAt: String = "",
)

@Serializable
data class TmdbRecommendation(
    val id: Int,
    val title: String,
    val posterUrl: String? = null,
    val year: String = "",
    val voteAverage: Double = 0.0,
)

@Serializable
data class TmdbEpisodeMeta(
    val episodeNumber: Int,
    val name: String = "",
    val overview: String = "",
    val stillUrl: String? = null,
)

@Serializable
data class TmdbDetailExtras(
    val tmdbId: Int = 0,
    val logoUrl: String? = null,
    val voteAverage: Double = 0.0,
    val voteCount: Int = 0,
    val status: String = "",
    val genres: List<String> = emptyList(),
    val cast: List<TmdbCastMember> = emptyList(),
    val reviews: List<TmdbReviewItem> = emptyList(),
    val recommendations: List<TmdbRecommendation> = emptyList(),
    val backdrops: List<String> = emptyList(),
    val posters: List<String> = emptyList(),
    val logos: List<String> = emptyList(),
)

@Serializable
data class FnHomeData(
    val libraries: List<FnLibrary> = emptyList(),
    val continueWatching: List<FnMediaItem> = emptyList(),
    val heroItems: List<FnMediaItem> = emptyList(),
    val itemsByLibrary: Map<String, List<FnMediaItem>> = emptyMap(),
)

data class MpvTrack(
    val id: Int,
    val type: String, // "audio" | "sub" | "video"
    val title: String,
    val lang: String,
    val codec: String,
    val selected: Boolean,
    val external: Boolean = false,
    val channels: Int = 0,
) {
    val displayLabel: String
        get() {
            val parts = buildList {
                if (title.isNotBlank()) add(title)
                if (lang.isNotBlank() && !title.contains(lang, ignoreCase = true)) add(lang.uppercase())
                if (codec.isNotBlank()) add(codec.uppercase())
            }
            return if (parts.isEmpty()) "轨道 #$id" else parts.joinToString(" / ")
        }
}

enum class VideoAspectMode(val label: String) {
    FIT("适应"),
    FILL("铺满"),
    RATIO_16_9("16:9"),
    STRETCH("拉伸"),
    RATIO_4_3("4:3"),
}

data class MpvMediaStats(
    val width: Int = 0,
    val height: Int = 0,
    val videoCodec: String = "",
    val fps: Double = 0.0,
    val videoBitrateBps: Double = 0.0,
    val audioBitrateBps: Double = 0.0,
    val hwdec: String = "",
    val pixelFormat: String = "",
    val colorPrimaries: String = "",
    val colorGamma: String = "",
    val colorMatrix: String = "",
    val isDolbyVision: Boolean = false,
    val bitsPerComponent: Int = 0,
    val droppedFrames: Long = 0L,
    val decoderDroppedFrames: Long = 0L,
    val audioCodec: String = "",
    val audioChannels: Int = 0,
    val audioSampleRate: Int = 0,
    val cacheSpeedBytesPerSec: Double = 0.0,
    val cacheDurationSec: Double = 0.0,
    val avSyncSec: Double = 0.0,
) {
    val hdrLabel: String
        get() = when {
            isDolbyVision || colorMatrix.contains("dolby", ignoreCase = true) ||
                colorGamma.contains("dolby", ignoreCase = true) -> "Dolby Vision"
            colorGamma.contains("pq", ignoreCase = true) -> "HDR10 (PQ)"
            colorGamma.contains("hlg", ignoreCase = true) -> "HLG HDR"
            colorPrimaries.contains("bt.2020", ignoreCase = true) -> "BT.2020"
            colorPrimaries.isNotBlank() -> "SDR (${colorPrimaries.uppercase()})"
            else -> "SDR"
        }
}
