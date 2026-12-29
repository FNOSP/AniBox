package com.anibox.core.model

import kotlinx.serialization.Serializable

/**
 * 音乐曲目来源：飞牛 NAS 原生音乐库或 AniBox 服务端托管的在线音乐源。
 */
@Serializable
enum class MusicTrackSource {
    FN_NAS,
    ONLINE_SERVER,
}

@Serializable
enum class MusicPlayMode {
    LIST_LOOP,
    SHUFFLE,
    SINGLE_LOOP,
}

@Serializable
data class MusicAudioSpec(
    val format: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val channels: Int = 0,
    val sizeBytes: Long = 0L,
    val path: String = "",
) {
    fun qualityBadge(): String {
        val fmt = format.ifBlank { codec }.uppercase()
        val parts = buildList {
            if (fmt.isNotBlank()) add(fmt)
            if (bitDepth > 0 && sampleRate > 0) {
                val khz = if (sampleRate % 1000 == 0) "${sampleRate / 1000}kHz" else String.format("%.1fkHz", sampleRate / 1000f)
                add("${bitDepth}bit/$khz")
            } else if (bitrate > 0) {
                val kbps = if (bitrate > 10_000) bitrate / 1000 else bitrate
                add("${kbps}kbps")
            }
        }
        return parts.joinToString(" ")
    }
}

@Serializable
data class MusicArtistRef(
    val guid: String = "",
    val name: String = "",
    val coverId: String = "",
)

@Serializable
data class MusicTrack(
    val guid: String,
    val title: String,
    val artist: String = "",
    val artists: List<MusicArtistRef> = emptyList(),
    val album: String = "",
    val albumGuid: String = "",
    val coverId: String = "",
    val coverUrl: String = "",
    val durationMs: Long = 0L,
    val trackNo: Int = 0,
    val discNo: Int = 0,
    val year: String = "",
    val isFavorite: Boolean = false,
    val isCue: Boolean = false,
    val cueStartMs: Long = 0L,
    val cueEndMs: Long = 0L,
    val audioSpec: MusicAudioSpec = MusicAudioSpec(),
    val source: MusicTrackSource = MusicTrackSource.FN_NAS,
    val onlineSourcePlatform: String = "",
    val onlineUrlId: String = "",
    val onlinePicId: String = "",
    val onlineLyricId: String = "",
    val roamId: String = "",
) {
    val hasResolvedTitle: Boolean
        get() = title.isNotBlank() &&
            !title.equals("未知歌曲", ignoreCase = true) &&
            !title.startsWith("online:", ignoreCase = true)

    val displayTitle: String
        get() = title.trim().ifBlank {
            if (guid.startsWith("online:", ignoreCase = true)) "在线历史曲目" else "未命名曲目"
        }

    val displayArtist: String
        get() = artist.ifBlank {
            artists.mapNotNull { it.name.takeIf(String::isNotBlank) }.joinToString(" / ")
        }.ifBlank {
            album.takeIf { it.isNotBlank() && !it.equals("音乐", ignoreCase = true) && !it.equals("未知专辑", ignoreCase = true) }
                ?: if (source == MusicTrackSource.ONLINE_SERVER || guid.startsWith("online:", ignoreCase = true)) {
                    onlineSourcePlatform.takeIf { it.isNotBlank() }?.uppercase() ?: "在线音乐"
                } else {
                    "本地曲库"
                }
        }

    val displayAlbum: String
        get() = album.ifBlank { "单曲" }

    val isLossless: Boolean
        get() {
            val f = (audioSpec.format.ifBlank { audioSpec.codec }).lowercase()
            return f in setOf("flac", "alac", "wav", "ape", "dsf", "dff", "aiff")
        }
}

@Serializable
data class MusicAlbum(
    val guid: String,
    val name: String,
    val artist: String = "",
    val artists: List<MusicArtistRef> = emptyList(),
    val coverId: String = "",
    val coverUrl: String = "",
    val trackCount: Int = 0,
    val year: String = "",
)

@Serializable
data class MusicArtist(
    val guid: String,
    val name: String,
    val coverId: String = "",
    val coverUrl: String = "",
    val albumCount: Int = 0,
    val trackCount: Int = 0,
)

@Serializable
data class MusicPlaylist(
    val guid: String,
    val name: String,
    val coverId: String = "",
    val coverUrl: String = "",
    val trackCount: Int = 0,
    val description: String = "",
    val isOnlineImported: Boolean = false,
    val platform: String = "",
    val preloadedTracks: List<MusicTrack> = emptyList(),
)

@Serializable
data class MusicFolderEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val trackCount: Int = 0,
    val track: MusicTrack? = null,
)

@Serializable
data class MusicLyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String = "",
)

@Serializable
data class MusicLyricsDocument(
    val synced: Boolean = false,
    val lines: List<MusicLyricLine> = emptyList(),
    val plainText: String = "",
    val offsetMs: Long = 0L,
    val source: String = "",
)

@Serializable
data class MusicSysConfig(
    val initialized: Boolean = true,
    val serverName: String = "",
    val serverGuid: String = "",
    val serverVersion: String = "",
    val oauthClientId: String = "",
    val folderViewSupported: Boolean = true,
)

@Serializable
data class MusicSession(
    val server: String,
    val username: String,
    val musicToken: String,
    val serverName: String = "",
    val deviceId: String = "",
    val userGuid: String = "",
    val isAdmin: Boolean = false,
) {
    val normalizedServer: String
        get() = server.trim().trimEnd('/')

    val isValid: Boolean
        get() = normalizedServer.isNotEmpty() && musicToken.isNotBlank()
}

data class MusicHomeSnapshot(
    val roamTrack: MusicTrack? = null,
    val recentTracks: List<MusicTrack> = emptyList(),
    val favoriteTracks: List<MusicTrack> = emptyList(),
    val recentAlbums: List<MusicAlbum> = emptyList(),
    val playlists: List<MusicPlaylist> = emptyList(),
    val onlinePlaylists: List<MusicPlaylist> = emptyList(),
    val artists: List<MusicArtist> = emptyList(),
    val allTracksPreview: List<MusicTrack> = emptyList(),
    val totalTracks: Int = 0,
    val totalAlbums: Int = 0,
    val totalArtists: Int = 0,
    val totalFavorites: Int = 0,
    val onlineHotTracks: List<MusicTrack> = emptyList(),
    val onlineSourceReady: Boolean = false,
    val onlineSourceLabel: String = "",
    val onlinePluginCount: Int = 0,
    val onlineNeteaseNickname: String = "",
    val onlineEndpointUrl: String = "",
)

data class MusicSearchResult(
    val fnTracks: List<MusicTrack> = emptyList(),
    val fnAlbums: List<MusicAlbum> = emptyList(),
    val fnArtists: List<MusicArtist> = emptyList(),
    val fnPlaylists: List<MusicPlaylist> = emptyList(),
    val onlineTracks: List<MusicTrack> = emptyList(),
    val onlineError: String? = null,
)
