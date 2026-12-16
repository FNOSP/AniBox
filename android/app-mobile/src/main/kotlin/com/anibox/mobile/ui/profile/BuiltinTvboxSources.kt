package com.anibox.mobile.ui.profile

import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource

/**
 * 内置预置在线源清单（仅在用户手动阅读风险提示并主动开启「在线源」总开关后生效）：
 * - 第一组：实测可用的公开苹果CMS v10 JSON 直链采集源（优先极速且含 m3u8 直链的站点）
 * - 第二组：饭太硬（fantaiying）免登录直链 CSP 站点（已剔除全部网盘盘搜、磁力/P2P 与需登录站点）
 */
object BuiltinTvboxSources {
    const val PACK_VERSION: Int = 2

    private const val FANTAIYING_SPIDER_JAR =
        "https://xiuxiu-pro-new.meitudata.com/posters/dd67600ce22f3791f5147870f097396f.jpg;md5;260ed9feb9da3e76147be7ee9e017005"

    val MACCMS_SOURCES: List<TvboxVodSource> = listOf(
        TvboxVodSource(
            id = "builtin_modu",
            name = "魔都动漫",
            kind = TvboxSourceKind.MACCMS,
            api = "https://www.mdzyapi.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_gszy",
            name = "光速资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://api.guangsuapi.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_jinying",
            name = "金鹰资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://jinyingzy.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_hnzy",
            name = "红牛资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://www.hongniuzy2.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_360zy",
            name = "360资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://360zy.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_bdzy",
            name = "大白猪资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://api.apibdzy.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_ffzy",
            name = "非凡资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://ffzy5.tv/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_lzi",
            name = "量子资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://cj.lziapi.com/api.php/provide/vod",
            enabled = true,
        ),
    )

    val FANTAIYING_SOURCES: List<TvboxVodSource> = listOf(
        csp("builtin_fty_dm84", "巴士动漫", "csp_Dm84Guard"),
        csp("builtin_fty_nmys", "糯米秒播", "csp_NmyswvGuard"),
        csp("builtin_fty_jpys", "文采秒播", "csp_JpysGuard"),
        csp("builtin_fty_guazi", "瓜子不卡", "csp_AppgzGuard"),
        csp("builtin_fty_cz", "厂长不卡", "csp_NewCzGuard"),
        csp("builtin_fty_bttwoo", "比特不卡", "csp_BttwooGuard"),
        csp("builtin_fty_huashu", "花生不卡", "csp_HuashuGuard"),
        csp(
            id = "builtin_fty_guangying",
            name = "光影不卡",
            api = "csp_T4Guard",
            ext = "rfOIzPkSUkANv6AT2prC8aD6+WjK3tPozSUvL572CklJZV9L6ysy+LVxZfJR1dM5o3ePLoIPjnos/W4y",
        ),
        csp(
            id = "builtin_fty_nailao",
            name = "奶酪秒播",
            api = "csp_T4Guard",
            ext = "rfOIzPkSUkANv6AT2prC8en3+Trbx4jq3i8iepe3AAlFJlcJ8nEyo7U0Zv5Ly99uvDeRbsAQwngm4Dhw",
        ),
        csp("builtin_fty_jumi", "橘猫多线", "csp_JumiTvGuard"),
        csp("builtin_fty_rebo", "热播多线", "csp_AppTTGuard", ext = "uqGL1bNENExT7/hGxpSE5qU="),
        csp("builtin_fty_fy", "风云多线", "csp_FyGuard", ext = """{"type":"video","name":"Fy"}"""),
        csp("builtin_fty_pidan", "皮蛋多线", "csp_PianDiGuard"),
        csp("builtin_fty_hanquan", "韩迷外剧", "csp_HanquanGuard"),
        csp("builtin_fty_maiduidui", "粤迷港剧", "csp_MaiDuiDuiGuard"),
        csp("builtin_fty_aidj", "AI剧弹幕", "csp_AiDjGuard", ext = """{"type":"video","name":"短剧","danMu":false}"""),
    )

    val ALL_BUILTIN_SOURCES: List<TvboxVodSource> = MACCMS_SOURCES + FANTAIYING_SOURCES

    private fun csp(
        id: String,
        name: String,
        api: String,
        ext: String = "",
    ): TvboxVodSource = TvboxVodSource(
        id = id,
        name = name,
        kind = TvboxSourceKind.CSP,
        api = api,
        ext = ext,
        jar = FANTAIYING_SPIDER_JAR,
        enabled = true,
    )
}
