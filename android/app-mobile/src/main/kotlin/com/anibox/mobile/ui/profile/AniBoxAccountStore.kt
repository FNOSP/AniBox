package com.anibox.mobile.ui.profile

import android.content.Context
import android.provider.Settings
import com.anibox.core.network.AniBoxAccountSession
import java.security.MessageDigest
import java.util.UUID

/**
 * AniBox 软件账号本地持久化存储 + 稳定 32 位 hex 设备码派生（与桌面端同盐口径）。
 */
class AniBoxAccountStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): AniBoxAccountSession? {
        val accountId = prefs.getString("account_id", "").orEmpty()
        val token = prefs.getString("token", "").orEmpty()
        if (accountId.isBlank() || token.isBlank()) return null
        return AniBoxAccountSession(
            accountId = accountId,
            email = prefs.getString("email", "").orEmpty(),
            nick = prefs.getString("nick", "").orEmpty(),
            nickSuffix = prefs.getString("nick_suffix", "").orEmpty(),
            role = prefs.getString("role", "user").orEmpty().ifBlank { "user" },
            badge = prefs.getString("badge", "").orEmpty(),
            avatarKey = prefs.getString("avatar_key", "").orEmpty(),
            token = token,
            deviceId = prefs.getString("device_id", "").orEmpty(),
        )
    }

    fun save(session: AniBoxAccountSession) {
        prefs.edit()
            .putString("account_id", session.accountId)
            .putString("email", session.email)
            .putString("nick", session.nick)
            .putString("nick_suffix", session.nickSuffix)
            .putString("role", session.role)
            .putString("badge", session.badge)
            .putString("avatar_key", session.avatarKey)
            .putString("token", session.token)
            .putString("device_id", session.deviceId)
            .apply()
    }

    fun clear() {
        val keepDeviceCode = prefs.getString("device_code", null)
        prefs.edit().clear().apply()
        if (!keepDeviceCode.isNullOrBlank()) {
            prefs.edit().putString("device_code", keepDeviceCode).apply()
        }
    }

    /** 稳定 32 位 hex 设备码，保证同一手机重登复用服务端设备行 */
    fun getOrCreateDeviceCode(): String {
        val cached = prefs.getString("device_code", "").orEmpty()
        if (cached.length == 32) return cached
        val raw = runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty().ifBlank { UUID.randomUUID().toString() }
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("anibox-community-v1:$raw".toByteArray(Charsets.UTF_8))
        val hex = buildString(32) {
            for (i in 0 until 16) {
                val v = digest[i].toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
        prefs.edit().putString("device_code", hex).apply()
        return hex
    }

    companion object {
        private const val PREFS_NAME = "anibox_software_account_v1"
    }
}
