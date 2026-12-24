package com.anibox.mobile.ui.profile

import com.anibox.core.network.TvboxSourceKind
import com.anibox.core.network.TvboxVodSource

/**
 * 内置预置在线源清单（仅在用户手动阅读风险提示并主动开启「在线源」总开关后生效）：
 * - 第一组：实测可用的公开苹果CMS v10 JSON 直链采集源（优先极速且含 m3u8 直链的站点）
 * - 第二组：饭太硬（fantaiying）免登录直链 CSP 站点（已剔除全部网盘盘搜、磁力/P2P 与需登录站点）
 */
object BuiltinTvboxSources {
    const val PACK_VERSION: Int = 3

    const val LEGACY_FANTAIYING_JAR_PREFIX =
        "https://xiuxiu-pro-new.meitudata.com/posters/dd67600ce22f3791f5147870f097396f.jpg"

    const val FANTAIYING_SPIDER_JAR =
        "https://xiuxiu-pro-new.meitudata.com/posters/29274aabc93ee5a8d371441eeecc9245.jpg"

    val MACCMS_SOURCES: List<TvboxVodSource> = listOf(
        TvboxVodSource(
            id = "builtin_modu",
            name = "魔都动漫",
            kind = TvboxSourceKind.MACCMS,
            api = "https://www.mdzyapi.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_ffzy",
            name = "非凡影视",
            kind = TvboxSourceKind.MACCMS,
            api = "https://api.ffzyapi.com/api.php/provide/vod",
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
            id = "builtin_dytt",
            name = "电影天堂",
            kind = TvboxSourceKind.MACCMS,
            api = "https://api.dyttcj.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_uku",
            name = "优酷资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://api.ukuapi88.com/api.php/provide/vod",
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
            id = "builtin_hhzy",
            name = "豪华资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://hhzyapi.com/api.php/provide/vod",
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
            id = "builtin_huya",
            name = "虎牙资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://www.huyaapi.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_iqiyi",
            name = "爱奇艺资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://iqiyizyapi.com/api.php/provide/vod",
            enabled = true,
        ),
        TvboxVodSource(
            id = "builtin_lzi",
            name = "量子资源",
            kind = TvboxSourceKind.MACCMS,
            api = "https://lzzyapi.com/api.php/provide/vod",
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
            ext = "rfOIzPkSUkANv6AT2prC8aD6+WjK3tPozSUvL572CklJZV9L6ysy+LVxZfJR1dM5o3ePLoIPjnos/W4yTqlgUtqU/aeuWHa5fKzelf2sVzGilRkvdFcCpBwt4dB24J1GEdZi4DsMHkz6Ge+zjX/4lHrfVcSOjIFNIHP1TGLmwiCpZd34DfAtn2npr5u6BiYW36CCIID+khfgtA1QQQjazWJBV3hjZT57WbmPs4WoqoDf3MGfd+4AaVzVjPnSLAOD2edXSp3gLgdURjXO5rPlrsRhysXbhlAyQA15/MbFhVwQeGBiKp/Om1PLYiw01LYiplgqx1mxcnCu3SSrfadD2cKgPdJhQi6Ns55eNIeZoiEWrnfgxcAnnhd5nWDZ67WBbRK1YBs1pV05B3ICXao4njVgOB+AbpZJjzs+4PgYLocnQhq0w5RxRFDq1REMpMgSdgE8wYzUtzPO0HcKhCUb01/DQiU9Iy/kZor8+cABH603aMYHOqNXQFJ4R4LFZ8IbYaWLmqhvUm8iQV0ZLHj4NqF+uQnjy89nsQQT2q8FzQG9bod3dmQXCuRaHYCS9ghnVTWCd8TE2CIhY02jyXbE3APr+YN9l/ey1FgdYR7G4c9ZlkHOpEtorwSksB/tkX1+AA==",
        ),
        csp(
            id = "builtin_fty_nailao",
            name = "奶酪秒播",
            api = "csp_T4Guard",
            ext = "rfOIzPkSUkANv6AT2prC8en3+Trbx4jq3i8iepe3AAlFJlcJ8nEyo7U0Zv5Ly99uvDeRbsAQwngm4DhwCew4GZ2NpO2FWja5GbiLw/2+VyOxmwVkfRMWv4r7F0yFFcgHZdBu8XhZS17qCOz4hFXmThTNJJ6r6izqIDiy35MRVt1r5SFVFYMtnUTQrp+ZBiYW36CCI5fykR7RtA1QQQjazGJoVUFvZT57WbmPsbmEq4PL3sG/d+4AaXHujcfaLgOj2edXRYrRLyZgRDXu5rPlrch5yOPchlAyQA15/MbFhVwQeGBiKp/Ol0PSYQ0L1LYiplgqx0aqcFWB3SSrfadD1ta+PdJhQi6Ns55eNKyCrQIerEX3CWe/XK76nWvQ56ODrocvbicwZNeFBEManAuunz1sNQ2DrzHETbmz4uIhIKURTSi2DzPpheVx1xMUpM0KdwYvDStMdYpN338GiDAa0ljQjoKl4a1pZL7G+94WHpgTaMYHOYBZQWdjR4LFZ8IbYaWLmbViXGQ0Q1467upx9DPMuiXhyvxJcKCd25sXD7kQb7RxdFMuy0DUzXHYRuD9",
        ),
        csp("builtin_fty_jumi", "橘猫多线", "csp_JumiTvGuard"),
        csp("builtin_fty_rebo", "热播多线", "csp_AppTTGuard", ext = "uqGL1bNENExT7/hGxpSE5qU="),
        csp("builtin_fty_fy", "风云多线", "csp_FyGuard", ext = """{"type":"video","name":"Fy"}"""),
        csp("builtin_fty_pidan", "皮蛋多线", "csp_PianDiGuard"),
        csp("builtin_fty_hanquan", "韩迷外剧", "csp_HanquanGuard"),
        csp("builtin_fty_maiduidui", "粤迷港剧", "csp_MaiDuiDuiGuard"),
        csp("builtin_fty_aidj", "AI剧弹幕", "csp_AiDjGuard"),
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
