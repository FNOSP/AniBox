package com.anibox.tv.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.anibox.core.network.UsageStatsClient
import com.anibox.core.network.UsageStatsStore
import org.json.JSONArray

/**
 * TV 端匿名使用统计持久化与设备信息适配层（复用 core-network 统一调度与协议）。
 */
class TvUsageStatsStore(context: Context) : UsageStatsStore {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    override fun saveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    override fun loadAnonId(): String = prefs.getString(KEY_ANON_ID, "").orEmpty().trim()

    override fun saveAnonId(aid: String) {
        prefs.edit().putString(KEY_ANON_ID, aid.trim()).apply()
    }

    override fun loadLastPingDay(): String = prefs.getString(KEY_LAST_PING_DAY, "").orEmpty().trim()

    override fun loadLastPingOk(): Boolean = prefs.getBoolean(KEY_LAST_PING_OK, false)

    override fun loadPendingDays(): List<String> {
        val raw = prefs.getString(KEY_PENDING_DAYS, null).orEmpty().trim()
        if (raw.isEmpty()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val d = arr.optString(i).trim()
                    if (UsageStatsClient.isValidDay(d)) add(d)
                }
            }
        }.getOrDefault(emptyList())
    }

    override fun savePingOutcome(day: String, ok: Boolean, pendingDays: List<String>) {
        val arr = JSONArray()
        pendingDays.forEach { arr.put(it) }
        prefs.edit()
            .putString(KEY_LAST_PING_DAY, day.trim())
            .putBoolean(KEY_LAST_PING_OK, ok)
            .putString(KEY_PENDING_DAYS, arr.toString())
            .apply()
    }

    @SuppressLint("HardwareIds")
    override fun readMachineRawId(): String = runCatching {
        Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
    }.getOrDefault("")

    override fun readPrimaryAbi(): String =
        Build.SUPPORTED_ABIS.firstOrNull().orEmpty()

    companion object {
        private const val PREFS_NAME = "anibox_tv_usage_stats_v1"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_ANON_ID = "anon_id"
        private const val KEY_LAST_PING_DAY = "last_ping_day"
        private const val KEY_LAST_PING_OK = "last_ping_ok"
        private const val KEY_PENDING_DAYS = "pending_days_json"
    }
}
