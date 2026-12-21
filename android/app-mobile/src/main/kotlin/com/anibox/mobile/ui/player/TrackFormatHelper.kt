package com.anibox.mobile.ui.player

import com.anibox.core.model.MpvTrack

/**
 * 音轨与字幕轨道中文友好格式化工具（声道、编码、语言标签规范化）。
 */
object TrackFormatHelper {

    fun formatLanguage(raw: String): String {
        val code = raw.trim().lowercase()
        if (code.isEmpty() || code == "und" || code == "unknown") return ""
        return when {
            code in setOf("zh", "zho", "chi", "chs", "zh-cn", "zh-hans", "sc") -> "简体中文"
            code in setOf("cht", "zh-tw", "zh-hk", "zh-hant", "tc") -> "繁体中文"
            code in setOf("ja", "jpn", "jp") -> "日语"
            code in setOf("en", "eng") -> "英语"
            code in setOf("ko", "kor", "kr") -> "韩语"
            code in setOf("yue", "cantonese") -> "粤语"
            code in setOf("fr", "fra", "fre") -> "法语"
            code in setOf("de", "deu", "ger") -> "德语"
            code in setOf("es", "spa") -> "西班牙语"
            code in setOf("ru", "rus") -> "俄语"
            code in setOf("it", "ita") -> "意大利语"
            code in setOf("pt", "por") -> "葡萄牙语"
            else -> raw.trim().uppercase()
        }
    }

    fun formatCodec(raw: String): String {
        val c = raw.trim().lowercase()
        if (c.isEmpty()) return ""
        return when {
            c.contains("truehd") -> "TrueHD"
            c.contains("eac3") || c.contains("ec-3") -> "EAC3"
            c == "ac3" || c == "ac-3" -> "AC3"
            c.contains("dts") -> "DTS"
            c.contains("flac") -> "FLAC"
            c.contains("aac") -> "AAC"
            c.contains("opus") -> "Opus"
            c.contains("mp3") -> "MP3"
            c.contains("pcm") -> "PCM"
            c.contains("ass") || c.contains("ssa") -> "ASS"
            c.contains("subrip") || c.contains("srt") -> "SRT"
            c.contains("webvtt") || c.contains("vtt") -> "VTT"
            c.contains("pgs") || c.contains("hdmv") -> "PGS"
            c.contains("dvd") || c.contains("vobsub") -> "VobSub"
            else -> raw.trim().uppercase()
        }
    }

    fun formatChannels(channels: Int): String = when (channels) {
        1 -> "1.0 单声道"
        2 -> "2.0 立体声"
        6 -> "5.1 环绕声"
        8 -> "7.1 环绕声"
        in 3..16 -> "${channels}声道"
        else -> ""
    }

    fun formatAudioPrimary(track: MpvTrack): String {
        val cleanTitle = track.title.trim()
        val langLabel = formatLanguage(track.lang)
        return when {
            cleanTitle.isNotBlank() -> cleanTitle
            langLabel.isNotBlank() -> "$langLabel 音轨 #${track.id}"
            else -> "音轨 #${track.id}"
        }
    }

    fun formatAudioSubtitle(track: MpvTrack): String {
        val langLabel = formatLanguage(track.lang)
        val chLabel = formatChannels(track.channels)
        val codecLabel = formatCodec(track.codec)
        return buildList {
            if (langLabel.isNotBlank() && !track.title.contains(langLabel, ignoreCase = true)) {
                add(langLabel)
            }
            if (chLabel.isNotBlank()) add(chLabel)
            if (codecLabel.isNotBlank()) add(codecLabel)
        }.joinToString("  ")
    }

    fun formatSubtitlePrimary(track: MpvTrack): String {
        val cleanTitle = track.title.trim()
        val langLabel = formatLanguage(track.lang)
        return when {
            cleanTitle.isNotBlank() -> cleanTitle
            langLabel.isNotBlank() -> "$langLabel 字幕 #${track.id}"
            track.external -> "外挂字幕 #${track.id}"
            else -> "字幕 #${track.id}"
        }
    }

    fun formatSubtitleMeta(track: MpvTrack): String {
        val langLabel = formatLanguage(track.lang)
        val codecLabel = formatCodec(track.codec)
        return buildList {
            if (langLabel.isNotBlank() && !track.title.contains(langLabel, ignoreCase = true)) {
                add(langLabel)
            }
            if (codecLabel.isNotBlank()) add(codecLabel)
            if (track.external) add("外挂")
        }.joinToString("  ")
    }
}
