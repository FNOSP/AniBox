package com.anibox.core.model

import kotlinx.serialization.Serializable

/**
 * 飞牛服务器连接线路模式：
 * - AUTO：局域网优先，不可达时自动切换至外网线路
 * - LAN：强制走内网地址
 * - WAN：强制走外网地址
 */
enum class FnRouteMode(val wire: String, val label: String) {
    AUTO("auto", "自动"),
    LAN("lan", "内网"),
    WAN("wan", "外网"),
    ;

    companion object {
        fun fromWire(raw: String?): FnRouteMode =
            entries.firstOrNull { it.wire.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * 飞牛影视登录会话（直连与 FN ID 远程登录共用同一个 Trim-MC-token）。
 * 同时记录可选的内网地址（lanServer）与外网地址（wanServer），支持网络切换时自动故障转移。
 */
@Serializable
data class FnSession(
    val server: String,
    val username: String,
    val token: String,
    val loginMode: String = "direct",
    val accessCode: String = "",
    val lanServer: String = "",
    val wanServer: String = "",
    val routeMode: String = FnRouteMode.AUTO.wire,
) {
    val parsedRouteMode: FnRouteMode
        get() = FnRouteMode.fromWire(routeMode)

    val hasDualRoutes: Boolean
        get() = lanServer.isNotBlank() && wanServer.isNotBlank() &&
            !lanServer.trimEnd('/').equals(wanServer.trimEnd('/'), ignoreCase = true)

    val activeRouteKind: String
        get() {
            val cur = server.trimEnd('/')
            return when {
                lanServer.isNotBlank() && cur.equals(lanServer.trimEnd('/'), ignoreCase = true) -> "lan"
                wanServer.isNotBlank() && cur.equals(wanServer.trimEnd('/'), ignoreCase = true) -> "wan"
                else -> ""
            }
        }

    val activeRouteLabel: String
        get() = when (activeRouteKind) {
            "lan" -> "内网"
            "wan" -> "外网"
            else -> ""
        }

    /**
     * 账号级稳定缓存标识：同一账号在内网/外网地址之间切换时保持一致，
     * 避免海报、首页与媒体库索引重复下载或闪白。
     */
    val accountCacheKey: String
        get() {
            val userPart = username.trim().lowercase().ifBlank { "default" }
            val anchor = (wanServer.ifBlank { lanServer }.ifBlank { server })
                .trim()
                .lowercase()
                .trimEnd('/')
            return "$userPart@$anchor"
        }

    /** 按当前线路策略返回有序候选服务器地址（去重、非空）。 */
    fun orderedCandidates(): List<String> {
        val lan = lanServer.trim().trimEnd('/')
        val wan = wanServer.trim().trimEnd('/')
        val cur = server.trim().trimEnd('/')
        val raw = when (parsedRouteMode) {
            FnRouteMode.AUTO -> listOf(lan, wan, cur)
            FnRouteMode.LAN -> listOf(lan.ifBlank { cur })
            FnRouteMode.WAN -> listOf(wan.ifBlank { cur })
        }
        return raw.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
    }

    /** 返回当前地址之外的备用地址列表（供请求失败时快速故障转移）。 */
    fun alternateServers(current: String = server): List<String> {
        val curNorm = current.trim().trimEnd('/').lowercase()
        return orderedCandidates().filter { it.lowercase() != curNorm }
    }
}
