package com.anibox.mobile.music.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.anibox.core.model.MusicLyricsDocument
import com.anibox.core.model.MusicPlayMode
import com.anibox.core.model.MusicTrack
import com.anibox.mobile.music.data.MusicCoverPalette
import com.anibox.mobile.music.data.MusicRepository
import com.anibox.mobile.player.BackgroundAudioService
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
    private var noisyReceiverRegistered = false
    private var audioFocusRequest: AudioFocusRequest? = null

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
                _state.update { st ->
                    st.copy(
                        isBuffering = buffering,
                        durationMs = dur ?: st.currentTrack?.durationMs ?: st.durationMs,
                    )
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
        return created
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

    private fun startTrack(track: MusicTrack) {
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
        BackgroundAudioService.stop(appContext)
        _positionMs.value = 0L
        _state.value = MusicPlaybackState()
    }

    fun seekTo(ms: Long) {
        val exo = player ?: return
        val maxDur = _state.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clamped = ms.coerceIn(0L, maxDur)
        exo.seekTo(clamped)
        _positionMs.value = clamped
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
        return next
    }

    fun toggleShuffle() {
        val next = if (_state.value.playMode == MusicPlayMode.SHUFFLE) {
            MusicPlayMode.LIST_LOOP
        } else {
            MusicPlayMode.SHUFFLE
        }
        _state.update { it.copy(playMode = next) }
    }

    fun toggleRepeat() {
        val next = when (_state.value.playMode) {
            MusicPlayMode.SINGLE_LOOP -> MusicPlayMode.LIST_LOOP
            else -> MusicPlayMode.SINGLE_LOOP
        }
        _state.update { it.copy(playMode = next) }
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
    }

    private fun onTrackCompleted() {
        val st = _state.value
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
        val key = track.coverId.ifBlank { track.coverUrl }
        if (key.isBlank()) {
            _state.update { it.copy(palette = MusicCoverPalette()) }
            return
        }
        paletteJob = scope.launch {
            val (_, palette) = repository.loadCoverBitmap(key, sizePx = 240)
            if (_state.value.currentTrack?.guid == track.guid) {
                _state.update { it.copy(palette = palette) }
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
                }
                delay(200L)
            }
        }
    }

    private fun stopProgressTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun syncForegroundService(playing: Boolean) {
        val cur = _state.value.currentTrack ?: return
        BackgroundAudioService.currentTitleProvider = { "${cur.title} - ${cur.displayArtist}" }
        BackgroundAudioService.isPlayingProvider = { _state.value.isPlaying }
        BackgroundAudioService.onTogglePauseCallback = { togglePlayPause() }
        BackgroundAudioService.onStopCallback = { stop() }
        BackgroundAudioService.start(appContext, "${cur.title} - ${cur.displayArtist}", playing)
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
        lyricJob?.cancel()
        paletteJob?.cancel()
        abandonAudioFocus()
        if (noisyReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
            noisyReceiverRegistered = false
        }
        player?.release()
        player = null
        scope.cancel()
    }
}
