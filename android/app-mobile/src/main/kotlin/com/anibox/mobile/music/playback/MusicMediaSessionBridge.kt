package com.anibox.mobile.music.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import com.anibox.core.model.MusicPlayMode
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.MainActivity
import com.anibox.mobile.R

/**
 * 音乐系统媒体会话桥（基于原生 Android MediaSession）：
 * - 无论通知栏选用自定义皮肤还是系统原生样式，均保持后台 MediaSession 完整激活，
 *   支持锁屏控制、蓝牙耳机线控、物理媒体键与车载蓝牙 AVRCP 歌名/歌手/封面/进度同步；
 * - 严控 Binder 元数据载荷：仅写入单份 256px 高清封面（~256KB），彻底避免多份大图导致 Binder 阻塞卡顿。
 */
class MusicMediaSessionBridge(
    context: Context,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onPlay()
        fun onPause()
        fun onTogglePlayPause()
        fun onSkipNext()
        fun onSkipPrevious()
        fun onSeekTo(positionMs: Long)
        fun onToggleFavorite()
        fun onCyclePlayMode()
        fun onStop()
    }

    private val appContext = context.applicationContext
    private var mediaSession: MediaSession? = null
    private var lastMetadataSignature: String = ""
    private var lastPlaybackSignature: String = ""

    fun ensureSession(): MediaSession {
        mediaSession?.let { return it }
        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MusicPlaybackNotificationService.EXTRA_OPEN_MUSIC_PLAYER, true)
        }
        val sessionActivityPi = PendingIntent.getActivity(
            appContext,
            5100,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val sessionExtras = Bundle().apply {
            putBoolean(EXTRA_RESERVE_SLOT_SKIP_PREV, true)
            putBoolean(EXTRA_RESERVE_SLOT_SKIP_NEXT, true)
        }

        val created = MediaSession(appContext, "AniBoxMusicSession").apply {
            setSessionActivity(sessionActivityPi)
            setExtras(sessionExtras)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    callbacks.onPlay()
                }

                override fun onPause() {
                    callbacks.onPause()
                }

                override fun onSkipToNext() {
                    callbacks.onSkipNext()
                }

                override fun onSkipToPrevious() {
                    callbacks.onSkipPrevious()
                }

                override fun onSeekTo(pos: Long) {
                    callbacks.onSeekTo(pos)
                }

                override fun onStop() {
                    callbacks.onStop()
                }

                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        CUSTOM_ACTION_FAVORITE -> callbacks.onToggleFavorite()
                        CUSTOM_ACTION_PLAY_MODE -> callbacks.onCyclePlayMode()
                    }
                }
            })
            isActive = true
        }
        mediaSession = created
        return created
    }

    fun tokenOrNull(): MediaSession.Token? = mediaSession?.sessionToken

    fun updateState(
        track: MusicTrack,
        artwork: Bitmap,
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        isFavorite: Boolean,
        playMode: MusicPlayMode,
        forceStatePush: Boolean = false,
    ) {
        val session = ensureSession()
        if (!session.isActive) session.isActive = true

        val safeDur = durationMs.coerceAtLeast(track.durationMs).coerceAtLeast(0L)
        val badge = MusicNotificationArtwork.formatFriendlyBadge(track)
        val metaSig = "${track.guid}|${track.displayTitle}|${track.displayArtist}|${track.displayAlbum}|$badge|$safeDur|${artwork.generationId}"
        if (metaSig != lastMetadataSignature) {
            lastMetadataSignature = metaSig
            val meta = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, track.guid)
                .putString(MediaMetadata.METADATA_KEY_TITLE, track.displayTitle)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, track.displayTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, track.displayArtist)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, track.displayArtist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, track.displayAlbum)
                .putString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION, badge)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (safeDur > 0L) safeDur else -1L)
                // 仅传单份 256px 封面，避免重复塞 3 份大图造成 Binder 事务超限与掉帧
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork)
                .build()
            session.setMetadata(meta)
        }

        val pbState = when {
            isBuffering && !isPlaying -> PlaybackState.STATE_BUFFERING
            isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        val speed = if (isPlaying) playbackSpeed.coerceIn(0.5f, 2.5f) else 0f
        val pbSig = "$pbState|$speed|$isFavorite|${playMode.name}|${positionMs / 2500L}"
        if (!forceStatePush && pbSig == lastPlaybackSignature) {
            return
        }
        lastPlaybackSignature = pbSig

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP

        val modeIcon = when (playMode) {
            MusicPlayMode.LIST_LOOP -> R.drawable.ic_music_notif_repeat_all
            MusicPlayMode.SHUFFLE -> R.drawable.ic_music_notif_shuffle
            MusicPlayMode.SINGLE_LOOP -> R.drawable.ic_music_notif_repeat_one
        }
        val modeLabel = when (playMode) {
            MusicPlayMode.LIST_LOOP -> "列表循环"
            MusicPlayMode.SHUFFLE -> "随机播放"
            MusicPlayMode.SINGLE_LOOP -> "单曲循环"
        }
        val favIcon = if (isFavorite) {
            R.drawable.ic_music_notif_heart_filled
        } else {
            R.drawable.ic_music_notif_heart_outline
        }
        val favLabel = if (isFavorite) "取消收藏" else "收藏"

        val stateBuilder = PlaybackState.Builder()
            .setActions(actions)
            .setState(pbState, positionMs.coerceAtLeast(0L), speed, SystemClock.elapsedRealtime())
            .addCustomAction(
                PlaybackState.CustomAction.Builder(CUSTOM_ACTION_PLAY_MODE, modeLabel, modeIcon).build(),
            )
            .addCustomAction(
                PlaybackState.CustomAction.Builder(CUSTOM_ACTION_FAVORITE, favLabel, favIcon).build(),
            )
        session.setPlaybackState(stateBuilder.build())
    }

    fun deactivate() {
        lastMetadataSignature = ""
        lastPlaybackSignature = ""
        mediaSession?.let { s ->
            runCatching {
                s.setPlaybackState(
                    PlaybackState.Builder()
                        .setState(PlaybackState.STATE_STOPPED, 0L, 0f, SystemClock.elapsedRealtime())
                        .build(),
                )
                s.isActive = false
            }
        }
    }

    fun release() {
        deactivate()
        runCatching { mediaSession?.release() }
        mediaSession = null
    }

    companion object {
        const val CUSTOM_ACTION_FAVORITE = "com.anibox.mobile.music.CUSTOM_FAVORITE"
        const val CUSTOM_ACTION_PLAY_MODE = "com.anibox.mobile.music.CUSTOM_PLAY_MODE"
        private const val EXTRA_RESERVE_SLOT_SKIP_PREV =
            "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_PREVIOUS"
        private const val EXTRA_RESERVE_SLOT_SKIP_NEXT =
            "android.media.playback.ALWAYS_RESERVE_SPACE_FOR.ACTION_SKIP_TO_NEXT"
    }
}
