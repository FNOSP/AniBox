package com.anibox.mobile.music.playback

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings

/**
 * 零卡顿音频输出设备管理层（直接通过系统 `AudioManager` 高速读取与切换，彻底替代模拟器卡死 4 秒的系统 `MediaOutputDialog`）：
 * - 实时枚举扬声器、蓝牙耳机/音箱、有线耳机、USB 声卡、HDMI 输出设备；
 * - 支持一键路由至指定输出设备（含 Android 12+ `setCommunicationDevice` 及兼容路由）；
 * - 实时读写媒体音量，并提供直达系统蓝牙配对页的快捷跳转。
 */
data class MusicAudioOutputDevice(
    val id: Int,
    val name: String,
    val shortName: String,
    val type: Int,
    val kind: Kind,
    val isActive: Boolean,
) {
    enum class Kind {
        SPEAKER,
        BLUETOOTH,
        WIRED_HEADSET,
        USB_AUDIO,
        HDMI_OR_CAST,
        EARPIECE,
        OTHER,
    }
}

object MusicAudioOutputManager {

    fun listOutputDevices(context: Context): List<MusicAudioOutputDevice> {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return listOf(defaultSpeakerFallback())

        val rawDevices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrDefault(emptyList())

        val commDeviceId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { am.communicationDevice?.id }.getOrNull()
        } else {
            null
        }

        val candidates = rawDevices.filter { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_HDMI,
                AudioDeviceInfo.TYPE_LINE_ANALOG,
                AudioDeviceInfo.TYPE_LINE_DIGITAL,
                -> true
                else -> false
            }
        }

        // 优先判定当前实际活跃的媒体输出设备：外接（蓝牙/有线/USB）连接时 Android 默认路由至外接设备
        val hasExternal = candidates.any { it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        val preferredExternalId = candidates.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }?.id

        val seenKeys = LinkedHashSet<String>()
        val result = mutableListOf<MusicAudioOutputDevice>()

        for (info in candidates) {
            val kind = classifyKind(info.type)
            val label = resolveLabel(info, kind)
            val dedupeKey = "${kind.name}|$label"
            if (!seenKeys.add(dedupeKey)) continue

            val isActive = when {
                commDeviceId != null -> info.id == commDeviceId
                hasExternal -> info.id == preferredExternalId
                else -> info.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            }
            result += MusicAudioOutputDevice(
                id = info.id,
                name = label,
                shortName = resolveShortLabel(info, kind),
                type = info.type,
                kind = kind,
                isActive = isActive,
            )
        }

        if (result.isEmpty()) {
            return listOf(defaultSpeakerFallback())
        }
        if (result.none { it.isActive }) {
            result[0] = result[0].copy(isActive = true)
        }
        return result.sortedByDescending { it.isActive }
    }

    fun activeShortDeviceName(context: Context): String {
        return listOutputDevices(context).firstOrNull { it.isActive }?.shortName ?: "扬声器"
    }

    fun selectOutputDevice(context: Context, device: MusicAudioOutputDevice): Boolean {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val target = am.availableCommunicationDevices.firstOrNull { it.id == device.id }
                    ?: am.availableCommunicationDevices.firstOrNull { classifyKind(it.type) == device.kind }
                if (target != null) {
                    am.setCommunicationDevice(target)
                } else if (device.kind == MusicAudioOutputDevice.Kind.SPEAKER) {
                    am.clearCommunicationDevice()
                    true
                } else {
                    false
                }
            } else {
                @Suppress("DEPRECATION")
                when (device.kind) {
                    MusicAudioOutputDevice.Kind.SPEAKER -> {
                        am.isSpeakerphoneOn = true
                        true
                    }
                    MusicAudioOutputDevice.Kind.BLUETOOTH -> {
                        am.isSpeakerphoneOn = false
                        true
                    }
                    else -> {
                        am.isSpeakerphoneOn = false
                        true
                    }
                }
            }
        }.getOrDefault(false)
    }

    fun getMediaVolumeFraction(context: Context): Float {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return 0.7f
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        return cur.toFloat() / max.toFloat()
    }

    fun setMediaVolumeFraction(context: Context, fraction: Float) {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (fraction.coerceIn(0f, 1f) * max).toInt().coerceIn(0, max)
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
    }

    fun openBluetoothSettings(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    private fun classifyKind(type: Int): MusicAudioOutputDevice.Kind = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> MusicAudioOutputDevice.Kind.SPEAKER
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        -> MusicAudioOutputDevice.Kind.BLUETOOTH
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_LINE_ANALOG,
        AudioDeviceInfo.TYPE_LINE_DIGITAL,
        -> MusicAudioOutputDevice.Kind.WIRED_HEADSET
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        -> MusicAudioOutputDevice.Kind.USB_AUDIO
        AudioDeviceInfo.TYPE_HDMI -> MusicAudioOutputDevice.Kind.HDMI_OR_CAST
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> MusicAudioOutputDevice.Kind.EARPIECE
        else -> MusicAudioOutputDevice.Kind.OTHER
    }

    private fun resolveLabel(info: AudioDeviceInfo, kind: MusicAudioOutputDevice.Kind): String {
        val rawName = info.productName?.toString()?.trim().orEmpty()
        return when (kind) {
            MusicAudioOutputDevice.Kind.SPEAKER -> "本机扬声器"
            MusicAudioOutputDevice.Kind.BLUETOOTH -> rawName.ifBlank { "蓝牙音频设备" }
            MusicAudioOutputDevice.Kind.WIRED_HEADSET -> "有线耳机"
            MusicAudioOutputDevice.Kind.USB_AUDIO -> rawName.ifBlank { "USB 音频设备" }
            MusicAudioOutputDevice.Kind.HDMI_OR_CAST -> "HDMI 外部输出"
            MusicAudioOutputDevice.Kind.EARPIECE -> "听筒"
            MusicAudioOutputDevice.Kind.OTHER -> rawName.ifBlank { "音频输出设备" }
        }
    }

    private fun resolveShortLabel(info: AudioDeviceInfo, kind: MusicAudioOutputDevice.Kind): String {
        val rawName = info.productName?.toString()?.trim().orEmpty()
        return when (kind) {
            MusicAudioOutputDevice.Kind.SPEAKER -> "扬声器"
            MusicAudioOutputDevice.Kind.BLUETOOTH -> rawName.take(6).ifBlank { "蓝牙" }
            MusicAudioOutputDevice.Kind.WIRED_HEADSET -> "有线耳机"
            MusicAudioOutputDevice.Kind.USB_AUDIO -> "USB 音频"
            MusicAudioOutputDevice.Kind.HDMI_OR_CAST -> "HDMI"
            MusicAudioOutputDevice.Kind.EARPIECE -> "听筒"
            MusicAudioOutputDevice.Kind.OTHER -> "本机"
        }
    }

    private fun defaultSpeakerFallback() = MusicAudioOutputDevice(
        id = -1,
        name = "本机扬声器",
        shortName = "扬声器",
        type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        kind = MusicAudioOutputDevice.Kind.SPEAKER,
        isActive = true,
    )
}
