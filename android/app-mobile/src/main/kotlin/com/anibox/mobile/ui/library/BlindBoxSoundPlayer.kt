package com.anibox.mobile.ui.library

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * 1:1 复刻桌面端 src/lib/blindBoxSound.ts（零外部音频文件的程序化实时 PCM 合成器）：
 * - 五声音阶频率表 pentatonicFreq()
 * - 铝箔裂纹声 grab / ripPulse / shake / burst / relief / boing
 * - 小怪物反应音 ouch / packArrive / click
 * - 螺旋出包 swirl / 落位 cardLand / 悬念提示 cardHover & cardTease
 * - 6 档稀有度翻卡风铃与和弦爆发 cardFlip(rarity)
 */
class BlindBoxSoundPlayer(context: Context) {
    private val prefs = context.getSharedPreferences("anibox_blindbox_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sampleRate = 44100
    @Volatile
    private var lastRipMs = 0L

    var isMuted: Boolean = prefs.getBoolean("muted", false)
        private set

    fun toggleMute(): Boolean {
        isMuted = !isMuted
        prefs.edit().putBoolean("muted", isMuted).apply()
        return isMuted
    }

    fun click() {
        if (isMuted) return
        playTone(freqStart = 760.0, freqEnd = 920.0, durSec = 0.055, gain = 0.14)
    }

    fun packArrive() {
        if (isMuted) return
        scope.launch {
            val n = (sampleRate * 0.22).toInt()
            val mix = FloatArray(n)
            addFoilNoise(mix, 0.0, 0.12, 0.14, 0.65)
            addTone(mix, 0.03, 280.0, 560.0, 0.16, 0.16)
            playPcmSync(floatToPcm16(mix))
        }
    }

    fun grab() {
        if (isMuted) return
        playFoilNoise(durSec = 0.09, gain = 0.22, brightness = 0.65)
    }

    fun ouch() {
        if (isMuted) return
        playTone(freqStart = 1020.0, freqEnd = 1520.0, durSec = 0.13, gain = 0.15)
    }

    fun relief() {
        if (isMuted) return
        playTone(freqStart = 920.0, freqEnd = 520.0, durSec = 0.16, gain = 0.12)
    }

    fun boing() {
        if (isMuted) return
        playTone(freqStart = 320.0, freqEnd = 640.0, durSec = 0.14, gain = 0.14)
    }

    fun ripPulse(intensity: Float) {
        if (isMuted) return
        val now = System.currentTimeMillis()
        if (now - lastRipMs < 55L) return
        lastRipMs = now
        val gain = (0.08 + intensity.coerceIn(0f, 1f) * 0.16)
        playFoilNoise(durSec = 0.055, gain = gain, brightness = 0.85)
    }

    fun swirl(durSec: Double = 0.85) {
        if (isMuted) return
        scope.launch {
            val n = (sampleRate * durSec).toInt().coerceAtLeast(1)
            val mix = FloatArray(n)
            addFoilNoise(mix, 0.0, durSec * 0.85, 0.11, 0.55)
            addTone(mix, 0.05, 340.0, 740.0, durSec * 0.72, 0.09)
            playPcmSync(floatToPcm16(mix))
        }
    }

    fun cardHover(slot: Int) {
        if (isMuted) return
        playTone(freqStart = pentatonicFreq(slot + 3), freqEnd = pentatonicFreq(slot + 4), durSec = 0.05, gain = 0.07)
    }

    fun cardTease(rarity: BlindBoxRarity, slot: Int) {
        if (isMuted) return
        scope.launch {
            val freq = pentatonicFreq(slot + rarity.rank + 3)
            playPcmSync(renderBell(freq, durSec = 0.24, gain = 0.09))
        }
    }

    fun shake(maxRank: Int) {
        if (isMuted) return
        scope.launch {
            playPcmSync(renderFoilNoise(durSec = 0.10, gain = 0.20, brightness = 0.7))
            Thread.sleep(65)
            playPcmSync(renderFoilNoise(durSec = 0.09, gain = 0.17, brightness = 0.55))
            if (maxRank >= 4) {
                val freq = pentatonicFreq(if (maxRank >= 5) 12 else 9)
                playPcmSync(renderBell(freq, durSec = 0.42, gain = 0.14))
            }
        }
    }

    fun burst(isGodPack: Boolean) {
        if (isMuted) return
        scope.launch {
            val totalSec = 0.72
            val n = (sampleRate * totalSec).toInt()
            val mix = FloatArray(n)
            addTone(mix, 0.0, 260.0, 980.0, 0.12, 0.34)
            addFoilNoise(mix, 0.0, 0.16, 0.24, 0.8)
            val bellCount = if (isGodPack) 9 else 4
            for (i in 0 until bellCount) {
                val step = (if (isGodPack) 9 else 7) + Random.nextInt(6)
                addBell(mix, 0.06 + i * 0.055, pentatonicFreq(step), 0.38, 0.11)
            }
            playPcmSync(floatToPcm16(mix))
        }
    }

    fun cardLand(slot: Int = 0) {
        if (isMuted) return
        scope.launch {
            val n = (sampleRate * 0.06).toInt()
            val mix = FloatArray(n)
            addFoilNoise(mix, 0.0, 0.045, 0.10, 0.45)
            addTone(mix, 0.0, 260.0 + slot * 35.0, 180.0 + slot * 20.0, 0.045, 0.08)
            playPcmSync(floatToPcm16(mix))
        }
    }

    fun cardFlip(rarity: BlindBoxRarity) {
        if (isMuted) return
        scope.launch {
            val totalSec = when (rarity) {
                BlindBoxRarity.HIDDEN, BlindBoxRarity.UR -> 0.82
                BlindBoxRarity.SSR, BlindBoxRarity.SR -> 0.65
                else -> 0.48
            }
            val n = (sampleRate * totalSec).toInt()
            val mix = FloatArray(n)
            addFoilNoise(mix, 0.0, 0.12, 0.14, 0.6)
            when (rarity) {
                BlindBoxRarity.N -> addTone(mix, 0.02, 480.0, 560.0, 0.10, 0.10)
                BlindBoxRarity.R -> {
                    addBell(mix, 0.03, pentatonicFreq(5), 0.36, 0.13)
                    addBell(mix, 0.09, pentatonicFreq(7), 0.40, 0.12)
                }
                BlindBoxRarity.SR -> {
                    listOf(5, 7, 9).forEachIndexed { idx, st ->
                        addBell(mix, 0.03 + idx * 0.055, pentatonicFreq(st), 0.48, 0.13)
                    }
                }
                BlindBoxRarity.SSR -> {
                    listOf(5, 7, 9, 11).forEachIndexed { idx, st ->
                        addBell(mix, 0.02 + idx * 0.05, pentatonicFreq(st), 0.52, 0.14)
                    }
                }
                BlindBoxRarity.UR -> {
                    addTone(mix, 0.0, 196.0, 392.0, 0.22, 0.18)
                    listOf(5, 7, 9, 12).forEachIndexed { idx, st ->
                        addBell(mix, 0.02 + idx * 0.055, pentatonicFreq(st), 0.62, 0.15)
                    }
                }
                BlindBoxRarity.HIDDEN -> {
                    addTone(mix, 0.0, 164.8, 412.0, 0.32, 0.22)
                    addFoilNoise(mix, 0.02, 0.30, 0.12, 0.9)
                    listOf(7, 9, 12, 14).forEachIndexed { idx, st ->
                        addBell(mix, 0.04 + idx * 0.06, pentatonicFreq(st), 0.68, 0.16)
                    }
                }
            }
            playPcmSync(floatToPcm16(mix))
        }
    }

    fun destroy() {
        scope.cancel()
    }

    private fun pentatonicFreq(step: Int): Double {
        val scale = intArrayOf(0, 2, 4, 7, 9)
        val octave = Math.floorDiv(step, 5)
        val idx = ((step % 5) + 5) % 5
        val midi = 72 + octave * 12 + scale[idx]
        return 440.0 * 2.0.pow((midi - 69) / 12.0)
    }

    private fun playTone(freqStart: Double, freqEnd: Double, durSec: Double, gain: Double) {
        scope.launch {
            val n = (sampleRate * durSec).toInt().coerceAtLeast(1)
            val mix = FloatArray(n)
            addTone(mix, 0.0, freqStart, freqEnd, durSec, gain)
            playPcmSync(floatToPcm16(mix))
        }
    }

    private fun playFoilNoise(durSec: Double, gain: Double, brightness: Double) {
        scope.launch {
            playPcmSync(renderFoilNoise(durSec, gain, brightness))
        }
    }

    private fun renderFoilNoise(durSec: Double, gain: Double, brightness: Double): ShortArray {
        val n = (sampleRate * durSec).toInt().coerceAtLeast(1)
        val mix = FloatArray(n)
        addFoilNoise(mix, 0.0, durSec, gain, brightness)
        return floatToPcm16(mix)
    }

    private fun renderBell(freq: Double, durSec: Double, gain: Double): ShortArray {
        val n = (sampleRate * durSec).toInt().coerceAtLeast(1)
        val mix = FloatArray(n)
        addBell(mix, 0.0, freq, durSec, gain)
        return floatToPcm16(mix)
    }

    private fun addTone(
        mix: FloatArray,
        delaySec: Double,
        freqStart: Double,
        freqEnd: Double,
        durSec: Double,
        gain: Double,
    ) {
        val startIdx = (delaySec * sampleRate).toInt()
        val count = (durSec * sampleRate).toInt().coerceAtLeast(1)
        var phase = 0.0
        for (i in 0 until count) {
            val idx = startIdx + i
            if (idx >= mix.size) break
            val u = i.toDouble() / count
            val freq = freqStart * (freqEnd / freqStart).pow(u)
            phase += 2.0 * PI * freq / sampleRate
            val env = sin(PI * u).pow(0.7) * exp(-2.8 * u)
            mix[idx] += (sin(phase) * gain * env).toFloat()
        }
    }

    private fun addBell(
        mix: FloatArray,
        delaySec: Double,
        freq: Double,
        durSec: Double,
        gain: Double,
    ) {
        val startIdx = (delaySec * sampleRate).toInt()
        val count = (durSec * sampleRate).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val idx = startIdx + i
            if (idx >= mix.size) break
            val t = i.toDouble() / sampleRate
            val u = i.toDouble() / count
            val attack = (i / (0.003 * sampleRate)).coerceAtMost(1.0)
            val h1 = sin(2.0 * PI * freq * t) * exp(-5.0 * u)
            val h2 = sin(2.0 * PI * freq * 3.95 * t) * 0.17 * exp(-18.0 * u)
            val h3 = sin(2.0 * PI * freq * 9.1 * t) * 0.05 * exp(-36.0 * u)
            mix[idx] += ((h1 + h2 + h3) * attack * gain).toFloat()
        }
    }

    private fun addFoilNoise(
        mix: FloatArray,
        delaySec: Double,
        durSec: Double,
        gain: Double,
        brightness: Double,
    ) {
        val startIdx = (delaySec * sampleRate).toInt()
        val count = (durSec * sampleRate).toInt().coerceAtLeast(1)
        var last = 0.0
        for (i in 0 until count) {
            val idx = startIdx + i
            if (idx >= mix.size) break
            val u = i.toDouble() / count
            val white = Random.nextDouble() * 2.0 - 1.0
            val hp = white - last * (1.0 - brightness * 0.45)
            last = white
            val env = sin(PI * u).pow(0.6) * exp(-2.2 * u)
            mix[idx] += (hp * gain * env).toFloat()
        }
    }

    private fun floatToPcm16(mix: FloatArray): ShortArray {
        val out = ShortArray(mix.size)
        for (i in mix.indices) {
            val clamped = mix[i].coerceIn(-0.98f, 0.98f)
            out[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun playPcmSync(pcm: ShortArray) {
        if (pcm.isEmpty()) return
        runCatching {
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            val bufBytes = maxOf(minBuf, pcm.size * 2)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(bufBytes)
                .build()
            track.write(pcm, 0, pcm.size)
            track.play()
            val playMs = ((pcm.size.toDouble() / sampleRate) * 1000.0).toLong() + 40L
            Thread.sleep(playMs)
            track.stop()
            track.release()
        }
    }
}
