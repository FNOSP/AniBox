package com.anibox.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 匿名使用统计持久化与平台环境抽象（解耦纯调度逻辑与 Android `SharedPreferences` / `Settings.Secure`）。
 */
interface UsageStatsStore {
    fun loadEnabled(): Boolean
    fun saveEnabled(enabled: Boolean)
    fun loadAnonId(): String
    fun saveAnonId(aid: String)
    fun loadLastPingDay(): String
    fun loadLastPingOk(): Boolean
    fun loadPendingDays(): List<String>
    fun savePingOutcome(day: String, ok: Boolean, pendingDays: List<String>)
    fun readMachineRawId(): String
    fun readPrimaryAbi(): String
}

/**
 * 供 UI 展示的匿名统计状态快照（仅暴露匿名 ID 前 8 位，不暴露完整 ID）。
 */
data class UsageStatsSnapshot(
    val enabled: Boolean,
    val configured: Boolean,
    val anonIdShort: String,
    val lastPingDay: String,
    val lastPingOk: Boolean,
    val pendingDaysCount: Int,
    val appVersion: String,
    val osLabel: String,
)

/**
 * 单次触发结果（供 UI 或诊断日志使用）。
 */
data class UsageStatsReportResult(
    val reported: Boolean,
    val reportedDays: Int = 0,
    val skippedReason: String = "",
    val error: String = "",
)

/**
 * 匿名使用统计调度器（手机端 `app-mobile` 与电视端 `app-tv` 共用唯一编排实现）：
 * - 启动延迟 20 秒首报，随后每 6 小时检查一次（跨天自动补报）；
 * - 每天至多成功上报一次；同日重复触发直接短路不走网络；
 * - 断网或端点异常静默忽略，最多缓存 7 天待补报日期，绝不阻塞启动或弹窗打扰用户；
 * - 用户关闭开关后立即停止后续上报；第三方未注密钥构建静默跳过。
 */
class UsageStatsReporter(
    private val store: UsageStatsStore,
    private val client: UsageStatsClient,
    private val appVersion: String,
    private val osLabel: String,
    private val todayProvider: () -> String = { UsageStatsClient.todayLocal() },
    private val bootDelayMs: Long = UsageStatsClient.BOOT_DELAY_MS,
    private val checkIntervalMs: Long = UsageStatsClient.CHECK_INTERVAL_MS,
) {
    private val pingMutex = Mutex()
    private val internalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var loopJob: Job? = null

    private val _snapshot = MutableStateFlow(buildSnapshot())
    val snapshot: StateFlow<UsageStatsSnapshot> = _snapshot.asStateFlow()

    val isEnabled: Boolean get() = store.loadEnabled()
    val isConfigured: Boolean get() = client.isConfigured

    fun setEnabled(enabled: Boolean) {
        store.saveEnabled(enabled)
        refreshSnapshot()
    }

    fun refreshSnapshot(): UsageStatsSnapshot {
        val next = buildSnapshot()
        _snapshot.value = next
        return next
    }

    /** 启动后台调度（幂等，重复调用不会起多条协程）。 */
    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = internalScope.launch {
            if (bootDelayMs > 0L) delay(bootDelayMs)
            while (isActive) {
                runCatching { ping(force = false) }
                delay(checkIntervalMs)
            }
        }
    }

    /** 回到前台时轻量检查是否跨天（今日已成功上报则零网络开销短路）。 */
    fun checkOnForeground() {
        if (!store.loadEnabled() || !client.isConfigured) return
        val today = todayProvider()
        if (store.loadLastPingDay() == today && store.loadLastPingOk()) return
        internalScope.launch {
            runCatching { ping(force = false) }
        }
    }

    /** 释放调度协程（Activity/Container 销毁时调用）。 */
    fun stop() {
        loopJob?.cancel()
        loopJob = null
        internalScope.cancel()
    }

    /**
     * 执行一次匿名设备心跳上报。
     * @param force `true` 时忽略「今日已报」限速（供诊断页手动验证链路）。
     */
    suspend fun ping(force: Boolean = false): UsageStatsReportResult = pingMutex.withLock {
        if (!store.loadEnabled()) {
            refreshSnapshot()
            return@withLock UsageStatsReportResult(reported = false, skippedReason = "匿名统计已关闭")
        }
        val cleanVer = appVersion.trim()
        if (!force && (cleanVer.isEmpty() || cleanVer.equals("dev", ignoreCase = true))) {
            refreshSnapshot()
            return@withLock UsageStatsReportResult(reported = false, skippedReason = "开发版号跳过自动上报")
        }
        if (!client.isConfigured) {
            refreshSnapshot()
            return@withLock UsageStatsReportResult(reported = false, skippedReason = "当前构建未启用官方统计通道")
        }

        val today = todayProvider()
        if (!force && store.loadLastPingDay() == today && store.loadLastPingOk()) {
            refreshSnapshot()
            return@withLock UsageStatsReportResult(reported = false, skippedReason = "今日已上报")
        }

        val aid = ensureAnonId()
        val pending = store.loadPendingDays()
        val days = UsageStatsClient.daysToReport(today, pending)
        val arch = UsageStatsClient.normalizeArch(store.readPrimaryAbi())

        val outcome = client.sendPing(
            aid = aid,
            appVersion = cleanVer.ifEmpty { "dev" },
            osLabel = osLabel,
            arch = arch,
            today = today,
            days = days,
        )

        if (outcome.ok) {
            store.savePingOutcome(day = today, ok = true, pendingDays = emptyList())
            refreshSnapshot()
            UsageStatsReportResult(reported = true, reportedDays = outcome.reportedDays)
        } else {
            val keptPending = UsageStatsClient.pendingAfterFailure(days)
            store.savePingOutcome(day = today, ok = false, pendingDays = keptPending)
            refreshSnapshot()
            UsageStatsReportResult(reported = false, error = outcome.error)
        }
    }

    internal fun ensureAnonId(): String {
        val current = store.loadAnonId().trim()
        if (UsageStatsClient.isMachineId(current)) {
            return current
        }
        val derived = UsageStatsClient.deriveAnonId(store.readMachineRawId())
        if (derived.isNotEmpty()) {
            if (derived != current) {
                store.saveAnonId(derived)
            }
            return derived
        }
        if (UsageStatsClient.isAcceptableAnonId(current)) {
            return current
        }
        val fresh = UsageStatsClient.randomAnonId()
        store.saveAnonId(fresh)
        return fresh
    }

    private fun buildSnapshot(): UsageStatsSnapshot {
        val existingId = store.loadAnonId().trim()
        val previewId = existingId.ifEmpty { UsageStatsClient.deriveAnonId(store.readMachineRawId()) }
        return UsageStatsSnapshot(
            enabled = store.loadEnabled(),
            configured = client.isConfigured,
            anonIdShort = previewId.take(8),
            lastPingDay = store.loadLastPingDay(),
            lastPingOk = store.loadLastPingOk(),
            pendingDaysCount = store.loadPendingDays().size,
            appVersion = appVersion,
            osLabel = osLabel,
        )
    }
}
