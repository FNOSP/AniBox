package com.anibox.core.network

import kotlinx.serialization.Serializable

/**
 * TVBox 在线点播源协议类型（对齐桌面端 src-tauri/src/tvbox.rs）：
 * - MACCMS：苹果CMS V10 JSON 采集接口（type:1，api.php/provide/vod）
 * - XML：苹果CMS XML 采集接口（type:0，/at/xml）
 * - T4：远程爬虫网关（type:4，hipy / drpy-node）
 */
@Serializable
enum class TvboxSourceKind(val badge: String) {
    MACCMS("JSON"),
    XML("XML"),
    T4("T4"),
    CSP("CSP"),
    ANI_SELECTOR("ANI"),
    ANI_JSON_API("API"),
}

@Serializable
data class TvboxVodSource(
    val id: String,
    val name: String,
    val kind: TvboxSourceKind,
    val api: String,
    val ext: String = "",
    val referer: String = "",
    val jar: String = "",
    val enabled: Boolean = true,
)

@Serializable
data class TvboxLiveSource(
    val name: String,
    val url: String,
    val ua: String = "",
)

data class TvboxImportPreview(
    val url: String,
    val rawBytes: Int,
    val stego: Boolean,
    val vodSources: List<TvboxVodSource>,
    val liveSources: List<TvboxLiveSource>,
    val skippedCspCount: Int = 0,
    val skippedJarCount: Int = 0,
    val skippedJsCount: Int = 0,
    val skippedOtherCount: Int = 0,
) {
    val skippedSummary: List<String>
        get() = buildList {
            if (skippedCspCount > 0) add("$skippedCspCount 个 Android csp 插件源（需原生 jar/so 运行时）")
            if (skippedJarCount > 0) add("$skippedJarCount 个 jar 插件源")
            if (skippedJsCount > 0) add("$skippedJsCount 个 drpy/JS 脚本源")
            if (skippedOtherCount > 0) add("$skippedOtherCount 个其他不支持的源")
        }
}

data class TvboxSearchItem(
    val sourceId: String,
    val sourceName: String,
    val kind: TvboxSourceKind,
    val vodId: String,
    val title: String,
    val remarks: String = "",
    val pic: String = "",
)

data class TvboxSourceSearchGroup(
    val source: TvboxVodSource,
    val items: List<TvboxSearchItem> = emptyList(),
    val error: String = "",
)

data class TvboxEpisode(
    val name: String,
    val url: String,
)

data class TvboxRoad(
    val name: String,
    val episodes: List<TvboxEpisode>,
)

data class TvboxResolvedPlay(
    val url: String,
    val referer: String = "",
    val userAgent: String = "",
)
