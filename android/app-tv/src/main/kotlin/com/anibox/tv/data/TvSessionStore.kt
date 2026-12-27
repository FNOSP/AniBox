package com.anibox.tv.data

import android.content.Context
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnServerUrl
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class TvLoginRecord(
    val server: String,
    val username: String,
    val lastUsedAt: Long = System.currentTimeMillis(),
)

/**
 * TV 端飞牛会话与登录历史持久化（支持内网 / 外网双线路自动记忆）。
 */
class TvSessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): FnSession? {
        val server = FnServerUrl.normalize(prefs.getString(KEY_SERVER, null).orEmpty())
        val token = prefs.getString(KEY_TOKEN, null).orEmpty()
        if (server.isBlank() || token.isBlank()) return null
        val savedLan = FnServerUrl.normalize(prefs.getString(KEY_LAN_SERVER, null).orEmpty())
        val savedWan = FnServerUrl.normalize(prefs.getString(KEY_WAN_SERVER, null).orEmpty())
        val isPrivate = isPrivateUrl(server)
        return FnSession(
            server = server,
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            token = token,
            loginMode = prefs.getString(KEY_MODE, "direct").orEmpty(),
            accessCode = prefs.getString(KEY_ACCESS_CODE, "").orEmpty(),
            lanServer = savedLan.ifBlank { if (isPrivate) server else "" },
            wanServer = savedWan.ifBlank { if (!isPrivate) server else "" },
            routeMode = FnRouteMode.fromWire(prefs.getString(KEY_ROUTE_MODE, null)).wire,
        )
    }

    fun save(session: FnSession): FnSession {
        val prev = load()
        val sameUser = prev != null &&
            prev.username.isNotBlank() &&
            prev.username.equals(session.username, ignoreCase = true)
        val normServer = FnServerUrl.normalize(session.server)
        val isPrivate = isPrivateUrl(normServer)
        val explicitLan = FnServerUrl.normalize(session.lanServer)
        val explicitWan = FnServerUrl.normalize(session.wanServer)

        val merged = session.copy(
            server = normServer,
            lanServer = explicitLan.ifBlank {
                if (isPrivate) normServer else if (sameUser) prev?.lanServer.orEmpty() else ""
            },
            wanServer = explicitWan.ifBlank {
                if (!isPrivate) normServer else if (sameUser) prev?.wanServer.orEmpty() else ""
            },
            routeMode = FnRouteMode.fromWire(session.routeMode).wire,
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
        recordHistory(merged.server, merged.username)
        return merged
    }

    fun saveRoutes(session: FnSession, lan: String, wan: String, mode: FnRouteMode): FnSession {
        val cleanLan = FnServerUrl.normalize(lan)
        val cleanWan = FnServerUrl.normalize(wan)
        val cur = FnServerUrl.normalize(session.server)
        val active = when (mode) {
            FnRouteMode.LAN -> cleanLan.ifBlank { cur.ifBlank { cleanWan } }
            FnRouteMode.WAN -> cleanWan.ifBlank { cur.ifBlank { cleanLan } }
            FnRouteMode.AUTO -> cleanLan.ifBlank { cleanWan.ifBlank { cur } }
        }
        val next = session.copy(
            server = active,
            lanServer = cleanLan,
            wanServer = cleanWan,
            routeMode = mode.wire,
        )
        return save(next)
    }

    fun clear() {
        val historyRaw = prefs.getString(KEY_HISTORY, null)
        prefs.edit().clear().apply()
        if (!historyRaw.isNullOrBlank()) {
            prefs.edit().putString(KEY_HISTORY, historyRaw).apply()
        }
    }

    fun loadHistory(): List<TvLoginRecord> {
        val raw = prefs.getString(KEY_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val srv = o.optString("server").trim()
                    val user = o.optString("username").trim()
                    if (srv.isNotEmpty()) {
                        add(TvLoginRecord(srv, user, o.optLong("ts", 0L)))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun recordHistory(server: String, username: String) {
        if (server.isBlank()) return
        val existing = loadHistory()
            .filterNot { it.server.equals(server, true) && it.username.equals(username, true) }
        val next = (listOf(TvLoginRecord(server, username)) + existing).take(6)
        val arr = JSONArray()
        next.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("server", r.server)
                    put("username", r.username)
                    put("ts", r.lastUsedAt)
                },
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "anibox_tv_session_v1"
        private const val KEY_SERVER = "server"
        private const val KEY_USERNAME = "username"
        private const val KEY_TOKEN = "token"
        private const val KEY_MODE = "login_mode"
        private const val KEY_ACCESS_CODE = "access_code"
        private const val KEY_LAN_SERVER = "lan_server"
        private const val KEY_WAN_SERVER = "wan_server"
        private const val KEY_ROUTE_MODE = "route_mode"
        private const val KEY_HISTORY = "login_history"

        fun isPrivateUrl(rawUrl: String): Boolean {
            val host = runCatching { URI(FnServerUrl.normalize(rawUrl)).host }.getOrNull().orEmpty()
            return host.isNotBlank() && FnServerUrl.isPrivateHost(host)
        }
    }
}
