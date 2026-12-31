package com.anibox.core.player

import android.app.ActivityManager
import android.content.Context

data class PlaybackBufferBudget(
    val maxBytes: Long,
    val maxBackBytes: Long,
    val readaheadSecs: Int,
    val totalRamGb: Float,
    val isLowRamDevice: Boolean,
) {
    val maxMiB: Int get() = (maxBytes / (1024L * 1024L)).toInt()
}

/**
 * 按设备物理内存与解码模式动态计算 MPV 缓冲与软解预算：
 * - 低内存（<= 4GB）设备收紧 demuxer 缓存上限，防止 4K 高码率或软解时触发系统 LMK 杀进程；
 * - 旗舰大内存（> 10GB）设备提供更大预读缓存，提升弱网与拖动流畅度。
 */
object PlaybackBudget {
    private const val MIB = 1024L * 1024L

    fun resolve(context: Context, isSoftwareDecode: Boolean = false): PlaybackBufferBudget {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        val totalBytes = runCatching {
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem
        }.getOrDefault(6L * 1024L * 1024L * 1024L)
        val isLowRam = runCatching { am?.isLowRamDevice == true }.getOrDefault(false)
        val totalGb = totalBytes / (1024f * 1024f * 1024f)

        val (baseMaxMb, baseBackMb, baseSecs) = when {
            totalGb <= 1.5f -> Triple(16, 6, 12)
            isLowRam || totalGb <= 2.5f -> Triple(28, 10, 18)
            totalGb <= 4.5f -> Triple(48, 16, 25)
            totalGb <= 6.5f -> Triple(80, 24, 40)
            totalGb <= 10.5f -> Triple(128, 40, 60)
            else -> Triple(192, 64, 90)
        }

        // 软解（含 4K 杜比视界/HDR10 软解）帧缓冲本身内存占用更高，中低内存机型适度压低 demuxer 缓存防 OOM
        val effMaxMb = if (isSoftwareDecode && totalGb <= 6.5f) {
            baseMaxMb.coerceAtMost(56)
        } else {
            baseMaxMb
        }
        val effBackMb = if (isSoftwareDecode && totalGb <= 6.5f) {
            baseBackMb.coerceAtMost(16)
        } else {
            baseBackMb
        }
        val effSecs = if (isSoftwareDecode && totalGb <= 6.5f) {
            baseSecs.coerceAtMost(30)
        } else {
            baseSecs
        }

        return PlaybackBufferBudget(
            maxBytes = effMaxMb * MIB,
            maxBackBytes = effBackMb * MIB,
            readaheadSecs = effSecs,
            totalRamGb = totalGb,
            isLowRamDevice = isLowRam,
        )
    }
}
