package com.anibox.mobile.ui.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build

/**
 * 播放器系统级媒体联动钩子：
 * 1. AudioFocus：来电 / 微信语音 / 其他音频 App 抢占焦点时自动暂停，短暂中断恢复后自动续播；
 * 2. ACTION_AUDIO_BECOMING_NOISY：有线耳机拔出或蓝牙耳机断开瞬间自动暂停，防止公放；
 * 3. MediaSession：接管蓝牙耳机线控（单击暂停/播放、双击下一集、进度拖动）并同步锁屏/通知栏状态。
 */
class PlayerSystemHooks(
    context: Context,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
    private val onSeekToSec: (Double) -> Unit,
    private val onSkipNext: () -> Unit,
    private val isCurrentlyPlaying: () -> Boolean,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var mediaSession: MediaSession? = null
    private var focusRequest: AudioFocusRequest? = null
    private var noisyRegistered = false
    private var hasFocus = false
    private var resumeOnFocusGain = false
    private var backgroundSuspended = false
    private var lastTitle = ""
    private var lastDurationMs = 0L

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                resumeOnFocusGain = false
                if (isCurrentlyPlaying()) onPause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasFocus = false
                if (isCurrentlyPlaying()) {
                    resumeOnFocusGain = true
                    onPause()
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (resumeOnFocusGain) {
                    resumeOnFocusGain = false
                    onPlay()
                }
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnFocusGain = false
                if (isCurrentlyPlaying()) {
                    onPause()
                }
            }
        }
    }

    fun install() {
        if (mediaSession == null) {
            mediaSession = runCatching {
                MediaSession(appContext, "AniBoxMobilePlayer").apply {
                    setCallback(object : MediaSession.Callback() {
                        override fun onPlay() {
                            requestFocus()
                            this@PlayerSystemHooks.onPlay()
                        }

                        override fun onPause() {
                            resumeOnFocusGain = false
                            this@PlayerSystemHooks.onPause()
                        }

                        override fun onSeekTo(pos: Long) {
                            onSeekToSec((pos.coerceAtLeast(0L)) / 1000.0)
                        }

                        override fun onSkipToNext() {
                            this@PlayerSystemHooks.onSkipNext()
                        }
                    })
                    isActive = true
                }
            }.getOrNull()
        }
        if (!noisyRegistered) {
            registerNoisyReceiver()
        }
    }

    private fun registerNoisyReceiver() {
        if (noisyRegistered) return
        runCatching {
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(noisyReceiver, filter)
            }
            noisyRegistered = true
        }
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyRegistered) return
        runCatching { appContext.unregisterReceiver(noisyReceiver) }
        noisyRegistered = false
    }

    /**
     * 退到后台且非 PiP / 非后台音频播放时挂起 MediaSession、AudioFocus 与广播接收器，
     * 防止进程进入 cached 态后继续收发系统媒体 Binder 流量。
     */
    fun setBackgroundSuspended(suspended: Boolean) {
        if (backgroundSuspended == suspended) return
        backgroundSuspended = suspended
        if (suspended) {
            abandonFocus()
            unregisterNoisyReceiver()
            runCatching { mediaSession?.isActive = false }
        } else {
            registerNoisyReceiver()
            runCatching { mediaSession?.isActive = true }
        }
    }

    fun requestFocus(): Boolean {
        if (hasFocus) return true
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                focusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN,
            )
        }
        hasFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        return hasFocus
    }

    fun abandonFocus() {
        hasFocus = false
        resumeOnFocusGain = false
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(focusChangeListener)
            }
        }
    }

    fun updateMetadata(title: String, durationSec: Double) {
        if (backgroundSuspended) return
        val clean = title.trim()
        val durMs = (durationSec.coerceAtLeast(0.0) * 1000.0).toLong()
        if (clean == lastTitle && kotlin.math.abs(durMs - lastDurationMs) < 1500L) return
        lastTitle = clean
        lastDurationMs = durMs
        runCatching {
            mediaSession?.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, clean.ifBlank { "AniBox 正在播放" })
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durMs)
                    .build()
            )
        }
    }

    fun updatePlaybackState(
        isPlaying: Boolean,
        positionSec: Double,
        speed: Double,
        hasNext: Boolean,
    ) {
        if (backgroundSuspended) return
        if (isPlaying) {
            requestFocus()
        }
        val stateCode = if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        var actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SEEK_TO
        if (hasNext) {
            actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        }
        val posMs = (positionSec.coerceAtLeast(0.0) * 1000.0).toLong()
        runCatching {
            mediaSession?.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(actions)
                    .setState(stateCode, posMs, if (isPlaying) speed.toFloat() else 0f)
                    .build()
            )
        }
    }

    fun release() {
        backgroundSuspended = false
        abandonFocus()
        unregisterNoisyReceiver()
        runCatching {
            mediaSession?.isActive = false
            mediaSession?.release()
        }
        mediaSession = null
    }
}
