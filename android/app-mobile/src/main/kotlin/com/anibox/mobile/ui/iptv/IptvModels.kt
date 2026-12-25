package com.anibox.mobile.ui.iptv

import androidx.compose.ui.graphics.Color

/**
 * 单个 IPTV 直播频道（与 FPK /api/v1/iptv/channels 输出逐字段对齐）。
 */
data class IptvChannel(
    val id: String,
    val name: String,
    val group: String,
    val logo: String,
    val url: String,
    val urls: List<String>,
) {
    val lineCount: Int get() = urls.size.coerceAtLeast(1)

    val isRadio: Boolean
        get() = group.contains("广播", ignoreCase = true) ||
            group.contains("电台", ignoreCase = true) ||
            group.contains("FM", ignoreCase = true) ||
            name.contains("FM", ignoreCase = true) ||
            name.contains("广播")

    fun urlAt(lineIndex: Int): String {
        if (urls.isEmpty()) return url
        return urls[lineIndex.coerceIn(0, urls.lastIndex)]
    }
}

/**
 * IPTV 频道分组。
 */
data class IptvGroup(
    val name: String,
    val channels: List<IptvChannel>,
)

/**
 * 发现页 IPTV 频道目录快照（含本地缓存恢复时间戳与多线路统计）。
 */
data class IptvCatalogSnapshot(
    val updatedAtMs: Long = 0L,
    val groups: List<IptvGroup> = emptyList(),
    val multiLineCount: Int = 0,
    val fromNas: Boolean = true,
    val serverUrl: String = "",
) {
    val totalChannels: Int
        get() = groups.sumOf { it.channels.size }

    val isEmpty: Boolean
        get() = groups.isEmpty() || totalChannels == 0
}

/**
 * 传入全屏播放器的 IPTV 直播上下文：
 * 支持播放器内直接切换同组频道、切下一台，以及多线路一键轮切与自动容错。
 */
data class IptvPlayContext(
    val groupName: String,
    val channels: List<IptvChannel>,
    val currentIndex: Int,
    val lineIndex: Int = 0,
) {
    val currentChannel: IptvChannel?
        get() = channels.getOrNull(currentIndex)
}

/**
 * 直播源页面视图状态。
 */
enum class IptvViewLayout {
    GRID,
    LIST,
}

/**
 * IPTV 仓库统一响应式状态。
 */
data class IptvCatalogState(
    val snapshot: IptvCatalogSnapshot = IptvCatalogSnapshot(),
    val loading: Boolean = false,
    val initializing: Boolean = false,
    val errorMessage: String? = null,
    val favorites: List<IptvChannel> = emptyList(),
    val recent: List<IptvChannel> = emptyList(),
)

/**
 * 按分组语义生成柔和且克制的舞台光晕主色（Radix 色阶，深浅主题统一通透不刺眼）。
 */
object IptvGroupAccent {
    fun colorFor(group: String, isRadio: Boolean = false): Color {
        if (isRadio) return Color(0xFFD98200)
        val g = group.lowercase()
        return when {
            "央视" in group || "cctv" in g -> Color(0xFFE5484D)
            "卫视" in group -> Color(0xFF3E63DD)
            "体育" in group || "nba" in g || "足球" in group || "咪咕" in group -> Color(0xFF2B8A4E)
            "影" in group || "剧" in group || "电影" in group -> Color(0xFF7C5CE6)
            "港澳" in group || "凤凰" in group || "国际" in group || "亚太" in group -> Color(0xFF0090FF)
            "地方" in group || "省" in group -> Color(0xFF00A2C7)
            "斗鱼" in group || "虎牙" in group || "抖音" in group || "b站" in g || "bili" in g -> Color(0xFFE93D82)
            "少儿" in group || "动漫" in group || "卡通" in group -> Color(0xFFFF7A1A)
            else -> Color(0xFF3E63DD)
        }
    }
}
