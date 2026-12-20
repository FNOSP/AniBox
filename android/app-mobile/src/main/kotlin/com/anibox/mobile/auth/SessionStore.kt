package com.anibox.mobile.auth

import android.content.Context
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnServerUrl
import java.net.URI

/**
 * 轻量会话持久化（仅保存于应用私有 SharedPreferences）。
 * 自动兼容旧版单地址会话：读取时按私有 IP / 域名智能归类为内网或外网地址，
 * 并在新登录时尽可能保留此前已绑定的另一侧线路地址。
 */
class SessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FnSession? {
        val server = FnServerUrl.normalize(prefs.getString(KEY_SERVER, null).orEmpty())
        val token = prefs.getString(KEY_TOKEN, null).orEmpty()
        if (server.isBlank() || token.isBlank()) return null
        val savedLan = FnServerUrl.normalize(prefs.getString(KEY_LAN_SERVER, null).orEmpty())
        val savedWan = FnServerUrl.normalize(prefs.getString(KEY_WAN_SERVER, null).orEmpty())
        val isPrivate = isPrivateUrl(server)
        val lan = savedLan.ifBlank { if (isPrivate) server else "" }
        val wan = savedWan.ifBlank { if (!isPrivate) server else "" }
        val mode = FnRouteMode.fromWire(prefs.getString(KEY_ROUTE_MODE, null)).wire
        return FnSession(
            server = server,
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            token = token,
            loginMode = prefs.getString(KEY_MODE, "direct").orEmpty(),
            accessCode = prefs.getString(KEY_ACCESS_CODE, "").orEmpty(),
            lanServer = lan,
            wanServer = wan,
            routeMode = mode,
        )
    }

    /**
     * 保存会话。若新登录为同一账号且未显式传入另一侧线路地址，自动继承已保存的内网/外网地址。
     */
    fun save(session: FnSession): FnSession {
        val prev = load()
        val sameUser = prev != null &&
            prev.username.isNotBlank() &&
            prev.username.equals(session.username, ignoreCase = true)
        val normalizedServer = FnServerUrl.normalize(session.server)
        val isPrivate = isPrivateUrl(normalizedServer)
        val explicitLan = FnServerUrl.normalize(session.lanServer)
        val explicitWan = FnServerUrl.normalize(session.wanServer)

        val finalLan = when {
            explicitLan.isNotBlank() -> explicitLan
            isPrivate -> normalizedServer
            sameUser -> prev?.lanServer.orEmpty()
            else -> ""
        }
        val finalWan = when {
            explicitWan.isNotBlank() -> explicitWan
            !isPrivate -> normalizedServer
            sameUser -> prev?.wanServer.orEmpty()
            else -> ""
        }
        val finalMode = FnRouteMode.fromWire(session.routeMode).wire
        val merged = session.copy(
            server = normalizedServer,
            lanServer = finalLan,
            wanServer = finalWan,
            routeMode = finalMode,
        )

        prefs.edit()
            .putString(KEY_SERVER, merged.server)
            .putString(KEY_USERNAME, merged.username)
            .putString(KEY_TOKEN, merged.token)
            .putString(KEY_MODE, merged.loginMode)
            .putString(KEY_ACCESS_CODE, merged.accessCode)
            .putString(KEY_LAN_SERVER, merged.lanServer)
            .putString(KEY_WAN_SERVER, merged.wanServer)
            .putString(KEY_ROUTE_MODE, merged.routeMode)
            .apply()
        return merged
    }

    /** 更新双地址与线路策略（允许清空单侧备用地址）。 */
    fun saveRoutes(session: FnSession, lanServer: String, wanServer: String, routeMode: FnRouteMode): FnSession {
        val lan = FnServerUrl.normalize(lanServer)
        val wan = FnServerUrl.normalize(wanServer)
        val cur = FnServerUrl.normalize(session.server)
        val nextActive = when (routeMode) {
            FnRouteMode.LAN -> lan.ifBlank { cur.ifBlank { wan } }
            FnRouteMode.WAN -> wan.ifBlank { cur.ifBlank { lan } }
            FnRouteMode.AUTO -> when {
                cur.isNotBlank() && (cur.equals(lan, true) || cur.equals(wan, true)) -> cur
                lan.isNotBlank() -> lan
                wan.isNotBlank() -> wan
                else -> cur
            }
        }
        val updated = session.copy(
            server = nextActive,
            lanServer = lan,
            wanServer = wan,
            routeMode = routeMode.wire,
        )
        prefs.edit()
            .putString(KEY_SERVER, updated.server)
            .putString(KEY_LAN_SERVER, updated.lanServer)
            .putString(KEY_WAN_SERVER, updated.wanServer)
            .putString(KEY_ROUTE_MODE, updated.routeMode)
            .apply()
        return updated
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "anibox_fn_session"
        private const val KEY_SERVER = "server"
        private const val KEY_USERNAME = "username"
        private const val KEY_TOKEN = "token"
        private const val KEY_MODE = "login_mode"
        private const val KEY_ACCESS_CODE = "access_code"
        private const val KEY_LAN_SERVER = "lan_server"
        private const val KEY_WAN_SERVER = "wan_server"
        private const val KEY_ROUTE_MODE = "route_mode"

        fun isPrivateUrl(rawUrl: String): Boolean {
            val host = runCatching { URI(FnServerUrl.normalize(rawUrl)).host }.getOrNull().orEmpty()
            return host.isNotBlank() && FnServerUrl.isPrivateHost(host)
        }
    }
}
