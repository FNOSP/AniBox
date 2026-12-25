package com.anibox.mobile.auth

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.runtime.compositionLocalOf
import com.anibox.core.model.FnRouteMode
import com.anibox.core.model.FnSession
import com.anibox.core.network.FnApiClient
import com.anibox.core.network.FnProbeResult
import com.anibox.core.network.FnServerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

data class FnProbeSummary(
    val ok: Boolean,
    val routeLabel: String,
    val latencyMs: Long,
    val detail: String,
    val checkedAtMs: Long = System.currentTimeMillis(),
)

sealed interface FnConnectionState {
    data object Idle : FnConnectionState
    data class Checking(val label: String = "") : FnConnectionState
    data class Connected(val server: String, val routeLabel: String) : FnConnectionState
    data class Unreachable(
        val failedServer: String,
        val routeLabel: String,
        val reason: String,
    ) : FnConnectionState
    data class AuthExpired(val server: String) : FnConnectionState
}

val LocalFnConnectionManager = compositionLocalOf<FnConnectionManager?> { null }

/**
 * 全局飞牛连接状态与内外网双地址自动故障转移管理器：
 * - 监听 Android ConnectivityManager（Wi-Fi ↔ 蜂窝网络切换）与前后台恢复；
 * - AUTO 模式优先短超时探测内网地址，不可达立即切换至外网地址；
 * - 请求失败时由 FnApiClient 触发备用线路故障转移并实时更新会话状态。
 */
class FnConnectionManager(
    context: Context,
    private val apiClient: FnApiClient,
    private val sessionStore: SessionStore,
    private val onSessionUpdated: (FnSession) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val probeMutex = Mutex()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var debounceJob: Job? = null
    private var lastNetworkKey: String? = null

    @Volatile
    private var currentSession: FnSession? = sessionStore.load()

    private val _state = MutableStateFlow<FnConnectionState>(FnConnectionState.Idle)
    val state: StateFlow<FnConnectionState> = _state.asStateFlow()

    private val _isChecking = MutableStateFlow(false)
    val isChecking: StateFlow<Boolean> = _isChecking.asStateFlow()

    private val _lastProbeSummary = MutableStateFlow<FnProbeSummary?>(null)
    val lastProbeSummary: StateFlow<FnProbeSummary?> = _lastProbeSummary.asStateFlow()

    /** 当活跃服务器切换成功后自增，驱动首页等页面静默重拉最新数据。 */
    private val _routeSwitchTick = MutableStateFlow(0)
    val routeSwitchTick: StateFlow<Int> = _routeSwitchTick.asStateFlow()

    init {
        apiClient.alternateBaseProvider = { failedBase ->
            currentSession?.alternateServers(failedBase).orEmpty()
        }
        apiClient.onEndpointFailover = cb@{ _, newBase ->
            val session = currentSession ?: return@cb
            val normNew = FnServerUrl.normalize(newBase)
            if (normNew.isNotBlank() && !normNew.equals(session.server, ignoreCase = true)) {
                val updated = sessionStore.save(session.copy(server = normNew))
                currentSession = updated
                _state.value = FnConnectionState.Connected(updated.server, updated.activeRouteLabel)
                _routeSwitchTick.update { it + 1 }
                scope.launch { onSessionUpdated(updated) }
            }
        }
        apiClient.onNetworkUnreachable = cb@{ base, err ->
            val session = currentSession ?: return@cb
            val routeLabel = routeLabelFor(session, base)
            _state.value = FnConnectionState.Unreachable(
                failedServer = base,
                routeLabel = routeLabel,
                reason = FnApiClient.friendlyNetworkMessage(err),
            )
        }
        apiClient.onRequestSucceeded = cb@{ base ->
            val session = currentSession ?: return@cb
            val label = routeLabelFor(session, base)
            val prev = _state.value
            if (prev !is FnConnectionState.Connected || prev.server != base || prev.routeLabel != label) {
                _state.value = FnConnectionState.Connected(base, label)
            }
        }
    }

    fun bindSession(session: FnSession?) {
        val prev = currentSession
        currentSession = session
        if (session == null) {
            _state.value = FnConnectionState.Idle
            return
        }
        val changed = prev == null ||
            prev.server != session.server ||
            prev.token != session.token ||
            prev.lanServer != session.lanServer ||
            prev.wanServer != session.wanServer ||
            prev.routeMode != session.routeMode
        if (changed) {
            checkNow(force = true)
        }
    }

    fun startNetworkObserver() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return
        lastNetworkKey = currentTransportKey(cm)
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scheduleNetworkRecheck(cm)
            }

            override fun onLost(network: Network) {
                scheduleNetworkRecheck(cm)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val key = transportKeyFrom(capabilities)
                if (key != lastNetworkKey) {
                    lastNetworkKey = key
                    scheduleNetworkRecheck(cm)
                }
            }
        }
        networkCallback = callback
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, callback)
        }
    }

    fun stopNetworkObserver() {
        debounceJob?.cancel()
        debounceJob = null
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = appContext.getSystemService(ConnectivityManager::class.java)
        runCatching { cm?.unregisterNetworkCallback(cb) }
    }

    private fun scheduleNetworkRecheck(cm: ConnectivityManager) {
        lastNetworkKey = currentTransportKey(cm)
        if (currentSession == null) return
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(650)
            checkNow(force = true)
        }
    }

    fun checkNow(force: Boolean = false, userTriggered: Boolean = false) {
        val session = currentSession ?: run {
            _state.value = FnConnectionState.Idle
            return
        }
        if (!force && _isChecking.value) return
        scope.launch {
            probeAndSwitch(session, userTriggered = userTriggered)
        }
    }

    fun reportFailure(session: FnSession, error: Throwable?) {
        val msg = error?.message.orEmpty()
        if (msg.contains("登录已过期") || msg.contains("auth expired", ignoreCase = true)) {
            _state.value = FnConnectionState.AuthExpired(session.server)
            return
        }
        if (FnApiClient.isNetworkError(error)) {
            _state.value = FnConnectionState.Unreachable(
                failedServer = session.server,
                routeLabel = session.activeRouteLabel,
                reason = FnApiClient.friendlyNetworkMessage(error),
            )
            // 仅在尚未切到可用线路时后台主动再探一次双地址
            if (session.hasDualRoutes) {
                checkNow(force = false)
            }
        }
    }

    fun reportSuccess(session: FnSession) {
        val cur = _state.value
        if (cur !is FnConnectionState.Connected || cur.server != session.server) {
            _state.value = FnConnectionState.Connected(session.server, session.activeRouteLabel)
        }
    }

    /** 保存内外网双地址与线路模式后立即重新探测激活。 */
    fun updateRoutes(lanServer: String, wanServer: String, routeMode: FnRouteMode) {
        val session = currentSession ?: return
        val updated = sessionStore.saveRoutes(session, lanServer, wanServer, routeMode)
        currentSession = updated
        onSessionUpdated(updated)
        _routeSwitchTick.update { it + 1 }
        checkNow(force = true)
    }

    /**
     * 若存在另一侧线路，直接切换至备用线路并返回新会话（供播放器「切换线路」按钮一键调用）。
     */
    fun switchToAlternate(): FnSession? {
        val session = currentSession ?: return null
        val alts = session.alternateServers()
        val next = alts.firstOrNull() ?: return null
        val nextMode = when {
            session.lanServer.isNotBlank() && next.equals(session.lanServer, true) -> FnRouteMode.LAN
            session.wanServer.isNotBlank() && next.equals(session.wanServer, true) -> FnRouteMode.WAN
            else -> session.parsedRouteMode
        }
        val updated = sessionStore.saveRoutes(
            session = session.copy(server = next),
            lanServer = session.lanServer,
            wanServer = session.wanServer,
            routeMode = nextMode,
        )
        currentSession = updated
        onSessionUpdated(updated)
        _routeSwitchTick.update { it + 1 }
        checkNow(force = true)
        return updated
    }

    private suspend fun probeAndSwitch(session: FnSession, userTriggered: Boolean = false) {
        if (!probeMutex.tryLock()) return
        _isChecking.value = true
        val startMs = SystemClock.elapsedRealtime()
        try {
            val candidates = session.orderedCandidates()
            if (candidates.isEmpty()) {
                _state.value = FnConnectionState.Unreachable(session.server, "", "未配置服务器地址")
                _lastProbeSummary.value = FnProbeSummary(false, "", 0L, "未配置地址")
                return
            }
            val firstLabel = routeLabelFor(session, candidates.first())
            if (userTriggered || _state.value !is FnConnectionState.Connected) {
                _state.value = FnConnectionState.Checking(firstLabel)
            }

            var authExpired = false
            var lastReason = "无法连接服务器"
            val routeNotes = mutableListOf<String>()
            var hitBase: String? = null
            var hitLabel = ""
            var hitLatency = 0L

            for (cand in candidates) {
                // 内网探活超时 2.5s，兼顾局域网快速切换与 Tailscale/弱 Wi-Fi 稳定性
                val timeoutMs = if (SessionStore.isPrivateUrl(cand)) 2500 else 3500
                val candLabel = routeLabelFor(session, cand)
                val t0 = SystemClock.elapsedRealtime()
                when (val res = apiClient.probeServer(cand, session.token, timeoutMs = timeoutMs)) {
                    is FnProbeResult.Ok -> {
                        val rtt = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                        routeNotes += "$candLabel ${rtt}ms"
                        if (hitBase == null) {
                            hitBase = FnServerUrl.normalize(res.resolvedBase.ifBlank { cand })
                            hitLabel = candLabel
                            hitLatency = rtt
                            // 非手动检测命中第一条即刻返回，保持极速切换
                            if (!userTriggered) break
                        }
                    }
                    is FnProbeResult.AuthExpired -> {
                        authExpired = true
                        routeNotes += "$candLabel 登录过期"
                    }
                    is FnProbeResult.Unreachable -> {
                        lastReason = res.reason
                        routeNotes += "$candLabel 不可达"
                    }
                }
            }

            // 手动点击时保证至少 350ms 的可见反馈，避免极快局域网一闪而过像是没反应
            if (userTriggered) {
                val elapsed = SystemClock.elapsedRealtime() - startMs
                if (elapsed < 350L) delay(350L - elapsed)
            }

            if (hitBase != null) {
                val switched = !hitBase.equals(session.server, ignoreCase = true)
                val active = if (switched) {
                    val updated = sessionStore.save(session.copy(server = hitBase))
                    currentSession = updated
                    onSessionUpdated(updated)
                    _routeSwitchTick.update { it + 1 }
                    updated
                } else {
                    session
                }
                _state.value = FnConnectionState.Connected(active.server, active.activeRouteLabel.ifBlank { hitLabel })
                _lastProbeSummary.value = FnProbeSummary(
                    ok = true,
                    routeLabel = active.activeRouteLabel.ifBlank { hitLabel },
                    latencyMs = hitLatency,
                    detail = if (routeNotes.size > 1) routeNotes.joinToString(" / ") else "可达 ${hitLatency}ms",
                )
                return
            }

            if (authExpired) {
                _state.value = FnConnectionState.AuthExpired(session.server)
                _lastProbeSummary.value = FnProbeSummary(false, session.activeRouteLabel, 0L, "登录已过期")
            } else {
                _state.value = FnConnectionState.Unreachable(
                    failedServer = session.server,
                    routeLabel = session.activeRouteLabel,
                    reason = lastReason,
                )
                _lastProbeSummary.value = FnProbeSummary(
                    ok = false,
                    routeLabel = session.activeRouteLabel,
                    latencyMs = 0L,
                    detail = if (routeNotes.size > 1) routeNotes.joinToString(" / ") else "无法连接",
                )
            }
        } finally {
            _isChecking.value = false
            probeMutex.unlock()
        }
    }

    private fun routeLabelFor(session: FnSession, base: String): String {
        val norm = base.trim().trimEnd('/')
        return when {
            session.lanServer.isNotBlank() && norm.equals(session.lanServer.trimEnd('/'), true) -> "内网"
            session.wanServer.isNotBlank() && norm.equals(session.wanServer.trimEnd('/'), true) -> "外网"
            SessionStore.isPrivateUrl(norm) -> "内网"
            else -> "外网"
        }
    }

    private fun currentTransportKey(cm: ConnectivityManager): String {
        val active = cm.activeNetwork ?: return "none"
        val caps = cm.getNetworkCapabilities(active) ?: return "none"
        return transportKeyFrom(caps)
    }

    private fun transportKeyFrom(caps: NetworkCapabilities): String = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
        else -> "other"
    }

    fun release() {
        apiClient.alternateBaseProvider = null
        apiClient.onEndpointFailover = null
        apiClient.onNetworkUnreachable = null
        apiClient.onRequestSucceeded = null
        stopNetworkObserver()
        debounceJob?.cancel()
        scope.cancel()
    }
}
