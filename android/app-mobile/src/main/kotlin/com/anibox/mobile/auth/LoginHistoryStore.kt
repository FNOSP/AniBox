package com.anibox.mobile.auth

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class LoginHistoryEntry(
    val id: String,
    val mode: String, // "direct" | "fn_id"
    val server: String = "",
    val username: String = "",
    val fnId: String = "",
    val accessCode: String = "",
    val lastUsedMs: Long = 0L,
) {
    val displayLabel: String
        get() = if (mode == "fn_id") {
            "FN ID: $fnId"
        } else {
            val host = server
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore("/")
            if (username.isNotBlank()) "$username@$host" else host
        }
}

/**
 * 飞牛影视登录历史本地持久化（最多保存最近 8 条，不保存明文密码）。
 */
class LoginHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("anibox_fn_login_history", Context.MODE_PRIVATE)

    fun load(): List<LoginHistoryEntry> {
        val raw = prefs.getString(KEY_HISTORY, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val mode = o.optString("mode", "direct")
                    val server = o.optString("server", "")
                    val username = o.optString("username", "")
                    val fnId = o.optString("fnId", "")
                    val accessCode = o.optString("accessCode", "")
                    val id = o.optString("id", "").ifBlank { makeId(mode, server, username, fnId) }
                    if (mode == "fn_id" && fnId.isBlank()) continue
                    if (mode == "direct" && server.isBlank()) continue
                    add(
                        LoginHistoryEntry(
                            id = id,
                            mode = mode,
                            server = server,
                            username = username,
                            fnId = fnId,
                            accessCode = accessCode,
                            lastUsedMs = o.optLong("lastUsedMs", 0L),
                        )
                    )
                }
            }.sortedByDescending { it.lastUsedMs }
        }.getOrDefault(emptyList())
    }

    fun recordDirect(server: String, username: String): List<LoginHistoryEntry> {
        val s = server.trim()
        val u = username.trim()
        if (s.isEmpty()) return load()
        val entry = LoginHistoryEntry(
            id = makeId("direct", s, u, ""),
            mode = "direct",
            server = s,
            username = u,
            lastUsedMs = System.currentTimeMillis(),
        )
        return upsert(entry)
    }

    fun recordFnId(fnId: String, accessCode: String): List<LoginHistoryEntry> {
        val f = fnId.trim()
        if (f.isEmpty()) return load()
        val entry = LoginHistoryEntry(
            id = makeId("fn_id", "", "", f),
            mode = "fn_id",
            fnId = f,
            accessCode = accessCode.trim(),
            lastUsedMs = System.currentTimeMillis(),
        )
        return upsert(entry)
    }

    fun remove(id: String): List<LoginHistoryEntry> {
        val next = load().filterNot { it.id == id }
        saveAll(next)
        return next
    }

    private fun upsert(entry: LoginHistoryEntry): List<LoginHistoryEntry> {
        val next = (listOf(entry) + load().filterNot { it.id == entry.id }).take(MAX_ITEMS)
        saveAll(next)
        return next
    }

    private fun saveAll(list: List<LoginHistoryEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("mode", e.mode)
                    put("server", e.server)
                    put("username", e.username)
                    put("fnId", e.fnId)
                    put("accessCode", e.accessCode)
                    put("lastUsedMs", e.lastUsedMs)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    private fun makeId(mode: String, server: String, username: String, fnId: String): String =
        if (mode == "fn_id") "fn:${fnId.lowercase()}" else "dir:${server.lowercase()}|${username.lowercase()}"

    companion object {
        private const val KEY_HISTORY = "history_json_v1"
        private const val MAX_ITEMS = 8
    }
}
