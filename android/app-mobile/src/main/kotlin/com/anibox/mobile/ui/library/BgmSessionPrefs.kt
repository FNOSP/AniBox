package com.anibox.mobile.ui.library

import android.content.Context
import com.anibox.core.network.BgmSessionRecord
import com.anibox.core.network.BgmSessionStore

/**
 * 基于 SharedPreferences 的 Bangumi 账号与同步策略本地持久化。
 */
class BgmSessionPrefs(context: Context) : BgmSessionStore {
    private val prefs = context.getSharedPreferences("anibox_bgm_session", Context.MODE_PRIVATE)

    override fun load(): BgmSessionRecord = BgmSessionRecord(
        token = prefs.getString("token", "").orEmpty(),
        username = prefs.getString("username", "").orEmpty(),
        nickname = prefs.getString("nickname", "").orEmpty(),
        avatarUrl = prefs.getString("avatar_url", "").orEmpty(),
        remember = prefs.getBoolean("remember", true),
        syncPriority = prefs.getString("sync_priority", "local").orEmpty().ifBlank { "local" },
    )

    override fun save(record: BgmSessionRecord) {
        prefs.edit()
            .putString("token", record.token)
            .putString("username", record.username)
            .putString("nickname", record.nickname)
            .putString("avatar_url", record.avatarUrl)
            .putBoolean("remember", record.remember)
            .putString("sync_priority", record.syncPriority)
            .apply()
    }
}
