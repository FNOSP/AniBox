package com.anibox.mobile.music.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicPlayMode
import com.anibox.core.model.MusicTrack
import com.anibox.core.model.MusicTrackSource
import com.anibox.mobile.music.data.MusicCoverPalette
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.ui.components.AniBoxToast
import com.anibox.mobile.ui.music.theme.MusicNotificationStyle
import com.anibox.mobile.ui.music.theme.MusicUiPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

data class MusicEqPreset(
    val name: String,
    val bandsDb: List<Float>,
)

val DefaultMusicEqFrequencies = listOf("31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz")

val DefaultMusicEqPresets = listOf(
    MusicEqPreset("原声", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    MusicEqPreset("重低音", listOf(5.5f, 4.5f, 3.5f, 2f, 0.5f, 0f, 0f, 0.5f, 1f, 1.5f)),
    MusicEqPreset("清晰高音", listOf(0f, 0f, 0f, 0.5f, 1f, 2f, 3.5f, 4.5f, 5.5f, 6f)),
    MusicEqPreset("摇滚", listOf(4f, 3f, 1.5f, -1f, -1.5f, 0.5f, 2.5f, 3.5f, 4f, 4.5f)),
    MusicEqPreset("流行", listOf(-1f, 1.5f, 3.5f, 4f, 2.5f, 0f, -1f, 1f, 2.5f, 3f)),
    MusicEqPreset("人声增强", listOf(-2f, -1.5f, 0f, 2f, 4f, 4.5f, 3.5f, 1.5f, 0f, -1f)),
    MusicEqPreset("爵士", listOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1.5f, 2.5f, 3.5f)),
)

data class MusicPlaybackState(
    val currentTrack: MusicTrack? = null,
    val queue: List<MusicTrack> = emptyList(),
    val currentIndex: Int = -1,
    val queueSourceTitle: String = "正在播放",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0L,
    val playMode: MusicPlayMode = MusicPlayMode.LIST_LOOP,
    val isRoamMode: Boolean = false,
    val lyrics: MusicLyricsDocument = MusicLyricsDocument(),
    val lyricsLoading: Boolean = false,
    val palette: MusicCoverPalette = MusicCoverPalette(),
    val errorMessage: String? = null,
    val playbackSpeed: Float = 1.0f,
    val playbackPitch: Float = 1.0f,
    val trackVolume: Float = 1.0f,
    val loudnessEnabled: Boolean = false,
    val loudnessGainDb: Float = 0f,
    val eqEnabled: Boolean = false,
    val eqPresetName: String = "原声",
    val eqBandsDb: List<Float> = List(10) { 0f },
    val sleepTimerRemainingSeconds: Int? = null,
    val sleepAfterCurrentTrack: Boolean = false,
) {
    val hasActiveTrack: Boolean
        get() = currentTrack != null
}

/**
 * 独立音乐播放控制引擎（基于 Media3 ExoPlayer）：
 * - 与视频播放器 `MpvPlayerController` 完全解耦，支持音频焦点、拔耳机自动暂停与后台保活通知；
 * - 支持飞牛 NAS 直链 Range 流（含 CUE 分轨裁剪）与 AniBox 服务端在线源流；
 * - 暴露高频独立 `positionMs` 流（200ms 刷新）供底部圆形进度弧、Yuma 星尘进度条与同步歌词零卡顿消费。
 */
@OptIn(UnstableApi::class)
class MusicPlaybackEngine(
    context: Context,
    private val repository: MusicRepository,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var activeHeaders: Map<String, String> = emptyMap()

    private val _state = MutableStateFlow(MusicPlaybackState())
    val state: StateFlow<MusicPlaybackState> = _state.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private var player: ExoPlayer? = null
    private var tickerJob: Job? = null
    private var lyricJob: Job? = null
    private var paletteJob: Job? = null
    private var trialUnblockJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var audioEqualizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var attachedAudioSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var noisyReceiverRegistered = false
    private var audioFocusRequest: AudioFocusRequest? = null
    private val trialUnblockAttemptedGuids = mutableSetOf<String>()
    private var currentArtworkBitmap: Bitmap? = null
    private var currentArtworkGuid: String = ""
    private var lastNotifProgressPushMs: Long = 0L

    private val mediaCallbacks = object : MusicMediaSessionBridge.Callbacks {
        override fun onPlay() {
            val exo = player
            if (exo == null) {
                _state.value.currentTrack?.let { startTrack(it) }
            } else if (!exo.isPlaying) {
                requestAudioFocus()
                if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0L)
                exo.play()
            }
        }

        override fun onPause() {
            pause()
        }

        override fun onTogglePlayPause() {
            togglePlayPause()
        }

        override fun onSkipNext() {
            skipNext()
        }

        override fun onSkipPrevious() {
            skipPrevious()
        }

        override fun onSeekTo(positionMs: Long) {
            seekTo(positionMs)
        }

        override fun onToggleFavorite() {
            toggleFavoriteCurrent()
        }

        override fun onCyclePlayMode() {
            cyclePlayMode()
        }

        override fun onStop() {
            stop()
        }
    }

    private val mediaSessionBridge = MusicMediaSessionBridge(appContext, mediaCallbacks)

    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> pause()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                player?.volume = 0.25f
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                player?.volume = 1f
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                pause()
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val dataSourceFactory = InsecureOkHttpDataSourceFactory { activeHeaders }
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val audioAttrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val created = ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttrs, false)
            .build()
        created.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                syncForegroundService(isPlaying)
                if (isPlaying) startProgressTicker() else stopProgressTicker()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                val dur = created.duration.takeIf { it > 0L && it != C.TIME_UNSET }
                val activeTrack = _state.value.currentTrack
                _state.update { st ->
                    st.copy(
                        isBuffering = buffering,
                        durationMs = dur ?: st.currentTrack?.durationMs ?: st.durationMs,
                    )
                }
                if (activeTrack != null) {
                    syncForegroundService(created.isPlaying)
                }
                // 端侧 30 秒试听流自动解灰：在线歌曲元数据 >= 75s 但实际流仅 12~50s 时，自动跨平台换流完整版
                if (playbackState == Player.STATE_READY && dur != null && activeTrack != null) {
                    maybeUnblockTrialTrack(activeTrack, dur)
                }
                if (playbackState == Player.STATE_ENDED) {
                    onTrackCompleted()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isBuffering = false,
                        errorMessage = error.localizedMessage ?: "音频播放失败，请检查网络或曲库连接",
                    )
                }
            }
        })
        registerNoisyReceiver()
        player = created
        val st = _state.value
        created.playbackParameters = PlaybackParameters(st.playbackSpeed, st.playbackPitch)
        created.volume = st.trackVolume
        ensureAudioFxAttached(created)
        return created
    }

    private fun ensureAudioFxAttached(exo: ExoPlayer) {
        val sid = exo.audioSessionId
        if (sid == C.AUDIO_SESSION_ID_UNSET || sid <= 0) return
        if (attachedAudioSessionId == sid && (audioEqualizer != null || loudnessEnhancer != null)) return
        releaseAudioFx()
        attachedAudioSessionId = sid
        runCatching {
            audioEqualizer = Equalizer(0, sid)
        }
        runCatching {
            loudnessEnhancer = LoudnessEnhancer(sid)
        }
        applyAudioFxState()
    }

    private fun applyAudioFxState() {
        val st = _state.value
        runCatching {
            audioEqualizer?.let { eq ->
                eq.enabled = st.eqEnabled
                val hwBands = eq.numberOfBands.toInt().coerceAtLeast(1)
                val range = eq.bandLevelRange
                val minMb = range[0].toInt()
                val maxMb = range[1].toInt()
                for (b in 0 until hwBands) {
                    val mappedIdx = ((b.toFloat() / (hwBands - 1).coerceAtLeast(1)) * (st.eqBandsDb.size - 1)).toInt()
                        .coerceIn(0, st.eqBandsDb.lastIndex)
                    val mb = (st.eqBandsDb[mappedIdx] * 100f).toInt().coerceIn(minMb, maxMb)
                    eq.setBandLevel(b.toShort(), mb.toShort())
                }
            }
        }
        runCatching {
            loudnessEnhancer?.let { le ->
                le.enabled = st.loudnessEnabled && st.loudnessGainDb > 0.05f
                le.setTargetGain((st.loudnessGainDb * 100f).toInt().coerceIn(0, 1500))
            }
        }
    }

    private fun releaseAudioFx() {
        runCatching { audioEqualizer?.release() }
        runCatching { loudnessEnhancer?.release() }
        audioEqualizer = null
        loudnessEnhancer = null
        attachedAudioSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    fun playQueue(
        tracks: List<MusicTrack>,
        startIndex: Int = 0,
        sourceTitle: String = "正在播放",
        roamMode: Boolean = false,
    ) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val target = tracks[safeIdx]
        _state.update {
            it.copy(
                queue = tracks,
                currentIndex = safeIdx,
                queueSourceTitle = sourceTitle,
                isRoamMode = roamMode,
                errorMessage = null,
            )
        }
        startTrack(target)
    }

    fun playSingle(track: MusicTrack, sourceTitle: String = "单曲播放") {
        val cur = _state.value
        val existingIdx = cur.queue.indexOfFirst { it.guid == track.guid }
        if (existingIdx >= 0) {
            _state.update { it.copy(currentIndex = existingIdx, isRoamMode = false, errorMessage = null) }
            startTrack(cur.queue[existingIdx])
        } else {
            playQueue(listOf(track), 0, sourceTitle = sourceTitle, roamMode = false)
        }
    }

    fun playNextInQueue(track: MusicTrack) {
        val cur = _state.value
        if (cur.queue.isEmpty() || cur.currentIndex < 0) {
            playSingle(track)
            return
        }
        val mutable = cur.queue.toMutableList()
        val insertAt = (cur.currentIndex + 1).coerceAtMost(mutable.size)
        mutable.add(insertAt, track)
        _state.update { it.copy(queue = mutable) }
    }

    fun playLastInQueue(track: MusicTrack) {
        val cur = _state.value
        if (cur.queue.isEmpty() || cur.currentIndex < 0) {
            playSingle(track)
            return
        }
        val mutable = cur.queue.toMutableList()
        mutable.add(track)
        _state.update { it.copy(queue = mutable) }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val cur = _state.value
        if (fromIndex !in cur.queue.indices || toIndex !in cur.queue.indices || fromIndex == toIndex) return
        val mutable = cur.queue.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        val newCurIdx = when {
            cur.currentIndex == fromIndex -> toIndex
            fromIndex < cur.currentIndex && toIndex >= cur.currentIndex -> cur.currentIndex - 1
            fromIndex > cur.currentIndex && toIndex <= cur.currentIndex -> cur.currentIndex + 1
            else -> cur.currentIndex
        }
        _state.update { it.copy(queue = mutable, currentIndex = newCurIdx) }
    }

    fun clearUpNext() {
        val cur = _state.value
        val active = cur.currentTrack ?: return
        _state.update { it.copy(queue = listOf(active), currentIndex = 0) }
    }

    fun shuffleRemainingQueue() {
        val cur = _state.value
        if (cur.queue.size <= 2 || cur.currentIndex !in cur.queue.indices) return
        val active = cur.queue[cur.currentIndex]
        val rest = cur.queue.filterIndexed { idx, _ -> idx != cur.currentIndex }.shuffled()
        _state.update { it.copy(queue = listOf(active) + rest, currentIndex = 0) }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_positionMs.value + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackSpeed = clamped) }
        player?.playbackParameters = PlaybackParameters(clamped, _state.value.playbackPitch)
        syncForegroundService(_state.value.isPlaying)
    }

    fun setPlaybackPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.5f, 2.0f)
        _state.update { it.copy(playbackPitch = clamped) }
        player?.playbackParameters = PlaybackParameters(_state.value.playbackSpeed, clamped)
    }

    fun resetSpeedAndPitch() {
        _state.update { it.copy(playbackSpeed = 1.0f, playbackPitch = 1.0f) }
        player?.playbackParameters = PlaybackParameters(1.0f, 1.0f)
        syncForegroundService(_state.value.isPlaying)
    }

    fun setTrackVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        _state.update { it.copy(trackVolume = clamped) }
        player?.volume = clamped
    }

    fun setLoudnessEnabled(enabled: Boolean) {
        _state.update { it.copy(loudnessEnabled = enabled) }
        player?.let { ensureAudioFxAttached(it) }
        applyAudioFxState()
    }

    fun setLoudnessGainDb(db: Float) {
        val clamped = db.coerceIn(0f, 12f)
        _state.update { it.copy(loudnessGainDb = clamped, loudnessEnabled = if (clamped > 0.05f) true else it.loudnessEnabled) }
        player?.let { ensureAudioFxAttached(it) }
        applyAudioFxState()
    }

    fun setEqEnabled(enabled: Boolean) {
        _state.update { it.copy(eqEnabled = enabled) }
        player?.let { ensureAudioFxAttached(it) }
        applyAudioFxState()
    }

    fun setEqBandDb(index: Int, db: Float) {
        val clamped = db.coerceIn(-12f, 12f)
        _state.update { st ->
            if (index !in st.eqBandsDb.indices) st
            else {
                val updated = st.eqBandsDb.toMutableList()
                updated[index] = clamped
                st.copy(eqBandsDb = updated, eqPresetName = "Custom", eqEnabled = true)
            }
        }
        player?.let { ensureAudioFxAttached(it) }
        applyAudioFxState()
    }

    fun applyEqPreset(preset: MusicEqPreset) {
        _state.update { it.copy(eqPresetName = preset.name, eqBandsDb = preset.bandsDb, eqEnabled = preset.name != "Flat" || it.eqEnabled) }
        player?.let { ensureAudioFxAttached(it) }
        applyAudioFxState()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _state.update { it.copy(sleepTimerRemainingSeconds = null, sleepAfterCurrentTrack = false) }
            return
        }
        val totalSecs = minutes * 60
        _state.update { it.copy(sleepTimerRemainingSeconds = totalSecs, sleepAfterCurrentTrack = false) }
        sleepTimerJob = scope.launch {
            var remaining = totalSecs
            while (remaining > 0 && isActive) {
                delay(1000L)
                remaining--
                _state.update { it.copy(sleepTimerRemainingSeconds = remaining) }
            }
            if (remaining <= 0) {
                pause()
                _state.update { it.copy(sleepTimerRemainingSeconds = null) }
            }
        }
    }

    fun setSleepAfterCurrentTrack(enabled: Boolean) {
        sleepTimerJob?.cancel()
        _state.update {
            it.copy(
                sleepAfterCurrentTrack = enabled,
                sleepTimerRemainingSeconds = null,
            )
        }
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        _state.update { it.copy(sleepTimerRemainingSeconds = null, sleepAfterCurrentTrack = false) }
    }

    fun jumpToQueueIndex(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        _state.update { it.copy(currentIndex = index, errorMessage = null) }
        startTrack(cur.queue[index])
    }

    fun removeQueueItem(index: Int) {
        val cur = _state.value
        if (index !in cur.queue.indices) return
        val mutable = cur.queue.toMutableList()
        mutable.removeAt(index)
        if (mutable.isEmpty()) {
            stop()
            return
        }
        val nextIdx = when {
            index < cur.currentIndex -> cur.currentIndex - 1
            index == cur.currentIndex -> index.coerceAtMost(mutable.lastIndex)
            else -> cur.currentIndex
        }
        _state.update { it.copy(queue = mutable, currentIndex = nextIdx) }
        if (index == cur.currentIndex) {
            startTrack(mutable[nextIdx])
        }
    }

    fun startRoam(seedTrack: MusicTrack? = null) {
        scope.launch {
            val first = seedTrack ?: repository.nextRoamTrack("") ?: return@launch
            playQueue(listOf(first), 0, sourceTitle = "私人漫游", roamMode = true)
        }
    }

    private fun maybeUnblockTrialTrack(track: MusicTrack, actualDurMs: Long) {
        if (track.source != MusicTrackSource.ONLINE_SERVER) return
        val expectedDurMs = track.durationMs
        val isLikelyTrial = if (expectedDurMs >= 75_000L) {
            actualDurMs in 12_000L..50_000L && (expectedDurMs - actualDurMs) >= 35_000L
        } else {
            actualDurMs in 27_500L..32_500L || actualDurMs in 44_000L..46_500L
        }
        if (!isLikelyTrial) return
        if (!trialUnblockAttemptedGuids.add(track.guid)) return

        trialUnblockJob?.cancel()
        trialUnblockJob = scope.launch {
            val replacement = repository.findFullVersionForTrial(track) ?: return@launch
            val curState = _state.value
            if (curState.currentTrack?.guid != track.guid) return@launch
            trialUnblockAttemptedGuids.add(replacement.guid)
            val patched = replacement.copy(
                guid = track.guid,
                title = track.title.ifBlank { replacement.title },
                artist = track.artist.ifBlank { replacement.artist },
                album = track.album.ifBlank { replacement.album },
                coverId = track.coverId.ifBlank { replacement.coverId },
                coverUrl = track.coverUrl.ifBlank { replacement.coverUrl },
                durationMs = track.durationMs.takeIf { it > 0L } ?: replacement.durationMs,
                isFavorite = repository.isTrackFavorite(track),
            )
            val updatedQueue = curState.queue.mapIndexed { idx, q ->
                if (idx == curState.currentIndex || q.guid == track.guid) patched else q
            }
            val platLabel = when (patched.onlineSourcePlatform.trim().lowercase()) {
                "kuwo", "kw" -> "酷我"
                "tencent", "qq", "tx" -> "QQ音乐"
                "kugou", "kg" -> "酷狗"
                "migu", "mg" -> "咪咕"
                else -> "完整音源"
            }
            _state.update { it.copy(queue = updatedQueue, currentTrack = patched) }
            AniBoxToast.show("检测到 30 秒试听，已自动切换至${platLabel}完整版")
            startTrack(patched)
        }
    }

    private fun startTrack(rawTrack: MusicTrack) {
        trialUnblockJob?.cancel()
        val track = if (!rawTrack.isFavorite && repository.localPlaylists.isFavorite(rawTrack.guid)) {
            rawTrack.copy(isFavorite = true)
        } else {
            rawTrack
        }
        val (url, headers) = repository.resolvePlayableUrl(track)
        if (url.isBlank()) {
            _state.update {
                it.copy(
                    currentTrack = track,
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = "未获取到有效播放地址，请先登录飞牛音乐或配对 NAS 服务端",
                )
            }
            return
        }
        activeHeaders = headers
        requestAudioFocus()

        val exo = ensurePlayer()
        val itemBuilder = MediaItem.Builder()
            .setUri(Uri.parse(url))
            .setMediaId(track.guid)
        if (track.isCue && track.cueEndMs > track.cueStartMs) {
            itemBuilder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(track.cueStartMs)
                    .setEndPositionMs(track.cueEndMs)
                    .build(),
            )
        }

        if (currentArtworkGuid != track.guid) {
            currentArtworkGuid = track.guid
            currentArtworkBitmap = null
        }

        _positionMs.value = 0L
        _state.update {
            it.copy(
                currentTrack = track,
                durationMs = track.durationMs,
                isBuffering = true,
                lyrics = MusicLyricsDocument(),
                lyricsLoading = true,
                errorMessage = null,
            )
        }

        exo.stop()
        exo.setMediaItem(itemBuilder.build())
        exo.prepare()
        exo.playbackParameters = PlaybackParameters(_state.value.playbackSpeed, _state.value.playbackPitch)
        exo.volume = _state.value.trackVolume
        ensureAudioFxAttached(exo)
        exo.playWhenReady = true
        syncForegroundService(true)

        loadLyricsAsync(track)
        loadPaletteAsync(track)
        scope.launch { repository.reportTrackPlay(track) }
    }

    fun togglePlayPause() {
        val exo = player ?: run {
            _state.value.currentTrack?.let { startTrack(it) }
            return
        }
        if (exo.isPlaying) {
            exo.pause()
        } else {
            requestAudioFocus()
            if (exo.playbackState == Player.STATE_ENDED) {
                exo.seekTo(0L)
            }
            exo.play()
        }
    }

    fun pause() {
        player?.pause()
    }

    fun stop() {
        stopProgressTicker()
        player?.stop()
        player?.clearMediaItems()
        abandonAudioFocus()
        currentArtworkBitmap = null
        currentArtworkGuid = ""
        mediaSessionBridge.deactivate()
        MusicPlaybackNotificationService.stop(appContext)
        _positionMs.value = 0L
        _state.value = MusicPlaybackState()
    }

    fun seekTo(ms: Long) {
        val exo = player ?: return
        val maxDur = _state.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clamped = ms.coerceIn(0L, maxDur)
        exo.seekTo(clamped)
        _positionMs.value = clamped
        syncForegroundService(_state.value.isPlaying)
    }

    fun skipNext() {
        val st = _state.value
        if (st.queue.isEmpty()) return
        if (st.isRoamMode && st.currentIndex >= st.queue.lastIndex) {
            val roamId = st.currentTrack?.roamId.orEmpty()
            scope.launch {
                val nextTrack = repository.nextRoamTrack(roamId)
                if (nextTrack != null) {
                    val updatedQueue = st.queue + nextTrack
                    _state.update { it.copy(queue = updatedQueue, currentIndex = updatedQueue.lastIndex) }
                    startTrack(nextTrack)
                }
            }
            return
        }
        val nextIdx = when (st.playMode) {
            MusicPlayMode.SHUFFLE -> {
                if (st.queue.size <= 1) 0
                else {
                    var cand = Random.nextInt(st.queue.size)
                    if (cand == st.currentIndex) cand = (cand + 1) % st.queue.size
                    cand
                }
            }
            MusicPlayMode.LIST_LOOP, MusicPlayMode.SINGLE_LOOP -> (st.currentIndex + 1) % st.queue.size
        }
        jumpToQueueIndex(nextIdx)
    }

    fun skipPrevious() {
        val st = _state.value
        if (st.queue.isEmpty()) return
        if (_positionMs.value > 3500L) {
            seekTo(0L)
            return
        }
        val prevIdx = if (st.currentIndex > 0) st.currentIndex - 1 else st.queue.lastIndex
        jumpToQueueIndex(prevIdx)
    }

    fun cyclePlayMode(): MusicPlayMode {
        val next = when (_state.value.playMode) {
            MusicPlayMode.LIST_LOOP -> MusicPlayMode.SHUFFLE
            MusicPlayMode.SHUFFLE -> MusicPlayMode.SINGLE_LOOP
            MusicPlayMode.SINGLE_LOOP -> MusicPlayMode.LIST_LOOP
        }
        _state.update { it.copy(playMode = next) }
        syncForegroundService(_state.value.isPlaying)
        return next
    }

    fun toggleShuffle() {
        val next = if (_state.value.playMode == MusicPlayMode.SHUFFLE) {
            MusicPlayMode.LIST_LOOP
        } else {
            MusicPlayMode.SHUFFLE
        }
        _state.update { it.copy(playMode = next) }
        syncForegroundService(_state.value.isPlaying)
    }

    fun toggleRepeat() {
        val next = when (_state.value.playMode) {
            MusicPlayMode.SINGLE_LOOP -> MusicPlayMode.LIST_LOOP
            else -> MusicPlayMode.SINGLE_LOOP
        }
        _state.update { it.copy(playMode = next) }
        syncForegroundService(_state.value.isPlaying)
    }

    fun toggleFavoriteCurrent(onResult: (Result<Boolean>) -> Unit = {}) {
        val track = _state.value.currentTrack ?: return
        scope.launch {
            val res = repository.toggleFavorite(track)
            res.onSuccess { isFav ->
                _state.update { st ->
                    val updatedCur = if (st.currentTrack?.guid == track.guid) {
                        st.currentTrack.copy(isFavorite = isFav)
                    } else {
                        st.currentTrack
                    }
                    val updatedQueue = st.queue.map {
                        if (it.guid == track.guid) it.copy(isFavorite = isFav) else it
                    }
                    st.copy(currentTrack = updatedCur, queue = updatedQueue)
                }
                syncForegroundService(_state.value.isPlaying)
            }
            onResult(res)
        }
    }

    fun updateTrackFavoriteLocally(guid: String, isFav: Boolean) {
        _state.update { st ->
            val updatedCur = if (st.currentTrack?.guid == guid) st.currentTrack.copy(isFavorite = isFav) else st.currentTrack
            val updatedQueue = st.queue.map { if (it.guid == guid) it.copy(isFavorite = isFav) else it }
            st.copy(currentTrack = updatedCur, queue = updatedQueue)
        }
        if (_state.value.currentTrack?.guid == guid) {
            syncForegroundService(_state.value.isPlaying)
        }
    }

    private fun onTrackCompleted() {
        val st = _state.value
        if (st.sleepAfterCurrentTrack) {
            _state.update { it.copy(sleepAfterCurrentTrack = false) }
            pause()
            return
        }
        if (st.playMode == MusicPlayMode.SINGLE_LOOP && st.currentTrack != null) {
            seekTo(0L)
            player?.play()
        } else {
            skipNext()
        }
    }

    private fun loadLyricsAsync(track: MusicTrack) {
        lyricJob?.cancel()
        lyricJob = scope.launch {
            val doc = repository.loadLyrics(track)
            if (_state.value.currentTrack?.guid == track.guid) {
                _state.update { it.copy(lyrics = doc, lyricsLoading = false) }
            }
        }
    }

    private fun loadPaletteAsync(track: MusicTrack) {
        paletteJob?.cancel()
        val key = if (track.source == com.anibox.core.model.MusicTrackSource.ONLINE_SERVER) {
            track.coverUrl.ifBlank { track.coverId }
        } else {
            track.coverId.ifBlank { track.coverUrl }
        }
        if (key.isBlank()) {
            _state.update { it.copy(palette = MusicCoverPalette()) }
            currentArtworkGuid = track.guid
            currentArtworkBitmap = null
            syncForegroundService(_state.value.isPlaying)
            return
        }
        paletteJob = scope.launch {
            val (bmp, palette) = repository.loadCoverBitmap(key, sizePx = 256)
            if (_state.value.currentTrack?.guid == track.guid) {
                _state.update { it.copy(palette = palette) }
                currentArtworkGuid = track.guid
                currentArtworkBitmap = bmp?.let { MusicNotificationArtwork.prepareSquareArtwork(it, 256) }
                syncForegroundService(_state.value.isPlaying, force = true)
            }
        }
    }

    private fun startProgressTicker() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive) {
                val exo = player ?: break
                val pos = exo.currentPosition.coerceAtLeast(0L)
                _positionMs.value = pos
                val dur = exo.duration
                if (dur > 0L && dur != C.TIME_UNSET && _state.value.durationMs != dur) {
                    _state.update { it.copy(durationMs = dur) }
                    syncForegroundService(_state.value.isPlaying, force = true)
                } else {
                    // 自定义通知栏播放期间每 3 秒轻量微刷进度条（远低于系统 5次/秒 限流且复用缓存底图，零卡顿）
                    val now = android.os.SystemClock.elapsedRealtime()
                    val notifStyle = MusicUiPreferences.settings.value.notificationStyle
                    if (notifStyle != MusicNotificationStyle.SYSTEM_NATIVE && now - lastNotifProgressPushMs >= 3000L) {
                        lastNotifProgressPushMs = now
                        syncForegroundService(playing = true, force = false)
                    }
                }
                delay(200L)
            }
        }
    }

    private fun stopProgressTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    fun refreshMediaNotification(force: Boolean = false) {
        if (_state.value.hasActiveTrack) {
            syncForegroundService(_state.value.isPlaying, force = force)
        }
    }

    private fun syncForegroundService(playing: Boolean, force: Boolean = false) {
        val st = _state.value
        val cur = st.currentTrack ?: return
        MusicUiPreferences.ensureLoaded(appContext)
        val notifStyle = MusicUiPreferences.settings.value.notificationStyle
        val accentArgb = st.palette.vibrantColor.toArgb()
        val artwork = currentArtworkBitmap
            ?.takeIf { !it.isRecycled && currentArtworkGuid == cur.guid }
            ?: MusicNotificationArtwork.defaultVinylArtwork(accentColor = accentArgb, sizePx = 256)
        val isFav = repository.isTrackFavorite(cur)
        val safeDur = st.durationMs.takeIf { it > 0L } ?: cur.durationMs
        val badge = MusicNotificationArtwork.formatFriendlyBadge(cur)
        val deviceShortName = MusicAudioOutputManager.activeShortDeviceName(appContext)

        mediaSessionBridge.updateState(
            track = cur,
            artwork = artwork,
            isPlaying = playing,
            isBuffering = st.isBuffering,
            positionMs = _positionMs.value,
            durationMs = safeDur,
            playbackSpeed = st.playbackSpeed,
            isFavorite = isFav,
            playMode = st.playMode,
            forceStatePush = force,
        )

        lastNotifProgressPushMs = android.os.SystemClock.elapsedRealtime()
        MusicPlaybackNotificationService.actionHandler = mediaCallbacks
        MusicPlaybackNotificationService.update(
            context = appContext,
            snapshot = MusicPlaybackNotificationService.RenderSnapshot(
                title = cur.displayTitle,
                artist = cur.displayArtist,
                album = cur.displayAlbum,
                badge = badge,
                outputDeviceName = deviceShortName,
                positionMs = _positionMs.value,
                durationMs = safeDur,
                isPlaying = playing,
                isFavorite = isFav,
                playMode = st.playMode,
                accentColorArgb = accentArgb,
                artwork = artwork,
                style = notifStyle,
                sessionToken = mediaSessionBridge.tokenOrNull(),
            ),
            force = force,
        )
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { audioFocusRequest = it }
            runCatching { am.requestAudioFocus(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        } else {
            @Suppress("DEPRECATION")
            runCatching { am.abandonAudioFocus(audioFocusListener) }
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        runCatching {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(noisyReceiver, filter)
            }
            noisyReceiverRegistered = true
        }
    }

    fun release() {
        stopProgressTicker()
        sleepTimerJob?.cancel()
        lyricJob?.cancel()
        paletteJob?.cancel()
        trialUnblockJob?.cancel()
        releaseAudioFx()
        abandonAudioFocus()
        mediaSessionBridge.release()
        MusicPlaybackNotificationService.actionHandler = null
        MusicPlaybackNotificationService.stop(appContext)
        if (noisyReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        player?.release()
        player = null
        scope.cancel()
    }
}
