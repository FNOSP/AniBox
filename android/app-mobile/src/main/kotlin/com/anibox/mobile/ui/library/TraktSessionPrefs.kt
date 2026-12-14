package com.anibox.mobile.ui.library

import android.content.Context
import com.anibox.core.network.TraktSessionRecord
import com.anibox.core.network.TraktSessionStore

/**
 * 基于 SharedPreferences 的 Trakt 会话本地持久化（token 仅存应用私有目录）。
 */
class TraktSessionPrefs(context: Context) : TraktSessionStore {
    private val prefs = context.getSharedPreferences("anibox_trakt_session", Context.MODE_PRIVATE)

    override fun load(): TraktSessionRecord = TraktSessionRecord(
        accessToken = prefs.getString("access_token", "").orEmpty(),
        refreshToken = prefs.getString("refresh_token", "").orEmpty(),
        expiresAtMs = prefs.getLong("expires_at_ms", 0L),
        username = prefs.getString("username", "").orEmpty(),
        userSlug = prefs.getString("user_slug", "").orEmpty(),
        customClientId = prefs.getString("custom_client_id", "").orEmpty(),
        customClientSecret = prefs.getString("custom_client_secret", "").orEmpty(),
    )

    override fun save(record: TraktSessionRecord) {
        prefs.edit()
            .putString("access_token", record.accessToken)
            .putString("refresh_token", record.refreshToken)
            .putLong("expires_at_ms", record.expiresAtMs)
            .putString("username", record.username)
            .putString("user_slug", record.userSlug)
            .putString("custom_client_id", record.customClientId)
            .putString("custom_client_secret", record.customClientSecret)
            .apply()
    }
}
