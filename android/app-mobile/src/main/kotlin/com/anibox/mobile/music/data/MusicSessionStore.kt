package com.anibox.mobile.music.data

import android.content.Context
import com.anibox.core.model.MusicSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.SecureRandom

/**
 * 飞牛音乐独立会话持久化存储：
 * - 独立维护 `music-token` 与设备 ID（32 位十六进制），与飞牛影视 `Trim-MC-token` 隔离互不干扰；
 * - 未单独配置飞牛音乐地址时可复用影视端已登录的 NAS 地址，实现零重复填写。
 */
class MusicSessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _session = MutableStateFlow(loadInternal())
    val session: StateFlow<MusicSession?> = _session.asStateFlow()

    fun deviceId(): String {
        val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        if (existing.length == 32) return existing
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    fun load(): MusicSession? = _session.value

    private fun loadInternal(): MusicSession? {
        val server = prefs.getString(KEY_SERVER, "").orEmpty().trim()
        val token = prefs.getString(KEY_TOKEN, "").orEmpty().trim()
        if (server.isEmpty() || token.isEmpty()) return null
        return MusicSession(
            server = server,
            username = prefs.getString(KEY_USERNAME, "").orEmpty(),
            musicToken = token,
            serverName = prefs.getString(KEY_SERVER_NAME, "").orEmpty(),
            deviceId = deviceId(),
            userGuid = prefs.getString(KEY_USER_GUID, "").orEmpty(),
            isAdmin = prefs.getBoolean(KEY_IS_ADMIN, false),
        )
    }

    fun save(session: MusicSession): MusicSession {
        val normalized = session.copy(
            server = session.normalizedServer,
            deviceId = session.deviceId.ifBlank { deviceId() },
        )
        prefs.edit()
            .putString(KEY_SERVER, normalized.server)
            .putString(KEY_USERNAME, normalized.username)
            .putString(KEY_TOKEN, normalized.musicToken)
            .putString(KEY_SERVER_NAME, normalized.serverName)
            .putString(KEY_USER_GUID, normalized.userGuid)
            .putBoolean(KEY_IS_ADMIN, normalized.isAdmin)
            .apply()
        _session.value = normalized
        return normalized
    }

    fun clear() {
        prefs.edit()
            .remove(KEY_SERVER)
            .remove(KEY_USERNAME)
            .remove(KEY_TOKEN)
            .remove(KEY_SERVER_NAME)
            .remove(KEY_USER_GUID)
            .remove(KEY_IS_ADMIN)
            .apply()
        _session.value = null
    }

    companion object {
        private const val PREFS_NAME = "anibox_fn_music_session"
        private const val KEY_SERVER = "server"
        private const val KEY_USERNAME = "username"
        private const val KEY_TOKEN = "music_token"
        private const val KEY_SERVER_NAME = "server_name"
        private const val KEY_USER_GUID = "user_guid"
        private const val KEY_IS_ADMIN = "is_admin"
        private const val KEY_DEVICE_ID = "device_id"
    }
}
