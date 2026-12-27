package com.anibox.tv.data

import android.os.Build
import com.anibox.core.model.FnSession
import com.anibox.core.network.TvPairApiResponse
import com.anibox.core.network.TvPairCommitBody
import com.anibox.core.network.TvPairHandshakeBody
import com.anibox.core.network.TvPairPurpose
import com.anibox.core.network.TvPairQrPayload
import com.anibox.core.network.TvPairingProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

enum class TvPairStage {
    WAITING,
    SCANNED,
    CONFIRMED,
    EXPIRED,
}

data class TvPairSessionState(
    val pairId: String,
    val purpose: TvPairPurpose,
    val qrContent: String,
    val hosts: List<String>,
    val port: Int,
    val expiresAtMs: Long,
    val stage: TvPairStage = TvPairStage.WAITING,
    val scannedDevice: String = "",
    val scannedUser: String = "",
) {
    fun remainingSec(nowMs: Long = System.currentTimeMillis()): Int =
        ((expiresAtMs - nowMs).coerceAtLeast(0L) / 1000L).toInt()
}

data class TvConfigSyncBundle(
    val nasBaseUrl: String = "",
    val nasAuthCode: String = "",
    val customM3uUrl: String = "",
    val customDanmuUrl: String = "",
) {
    val hasAny: Boolean
        get() = nasBaseUrl.isNotBlank() || nasAuthCode.isNotBlank() ||
            customM3uUrl.isNotBlank() || customDanmuUrl.isNotBlank()
}

sealed interface TvLanPushEvent {
    data class FnSessionTransfer(
        val session: FnSession,
        val configSync: TvConfigSyncBundle? = null,
        val fromDevice: String = "",
    ) : TvLanPushEvent

    data class FnLogin(
        val server: String,
        val username: String,
        val password: String,
        val configSync: TvConfigSyncBundle? = null,
        val fromDevice: String = "",
    ) : TvLanPushEvent

    data class ConfigPush(
        val nasBaseUrl: String,
        val nasAuthCode: String,
        val customM3uUrl: String,
        val customDanmuUrl: String,
        val fromDevice: String = "",
    ) : TvLanPushEvent

    data class SearchPush(
        val keyword: String,
        val fromDevice: String = "",
    ) : TvLanPushEvent
}

private data class ActivePairSecret(
    val pairId: String,
    val secretKey: String,
    val purpose: TvPairPurpose,
    val expiresAtMs: Long,
    var consumed: Boolean = false,
)

/**
 * AniBox 专属 TV 局域网安全配对服务：
 * - 不再提供任何面向外部浏览器的 HTML 网页；未携带 AniBox 手机端签名头部的请求一律拒绝（403）；
 * - 每次创建/刷新会话均动态生成随机 pairId、一次性 secretKey 与有限有效期（默认 180 秒），绝不固定；
 * - 支持手机扫码握手状态通知（电视实时切出「已扫码，请在手机端确认授权」）与 HMAC-SHA256 验签提交。
 */
class TvLanPushServer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    private var activeSecret: ActivePairSecret? = null

    private val _events = MutableSharedFlow<TvLanPushEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TvLanPushEvent> = _events.asSharedFlow()

    private val _sessionState = MutableStateFlow<TvPairSessionState?>(null)
    val sessionState: StateFlow<TvPairSessionState?> = _sessionState.asStateFlow()

    @Volatile
    var port: Int = 0
        private set

    fun ensureStarted(): Int {
        synchronized(lock) {
            val existing = serverSocket
            if (existing != null && !existing.isClosed && port > 0) {
                return port
            }
            // 使用系统动态分配的随机可用端口，避免固定端口暴露
            val socket = ServerSocket(0)
            serverSocket = socket
            port = socket.localPort
            acceptJob?.cancel()
            acceptJob = scope.launch {
                while (isActive && !socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    launch { handleClient(client) }
                }
            }
            return port
        }
    }

    /**
     * 创建全新的动态一次性配对会话并立即作废旧二维码。
     */
    fun createSession(
        purpose: TvPairPurpose,
        ttlMs: Long = TvPairingProtocol.DEFAULT_TTL_MS,
    ): TvPairSessionState {
        val listenPort = ensureStarted()
        val hosts = detectLanIps()
        val pairId = TvPairingProtocol.generatePairId()
        val secret = TvPairingProtocol.generateSecretKey()
        val exp = System.currentTimeMillis() + ttlMs
        val deviceName = buildTvDeviceName()

        val payload = TvPairQrPayload(
            pairId = pairId,
            purpose = purpose.wire,
            hosts = hosts.ifEmpty { listOf("127.0.0.1") },
            port = listenPort,
            secretKey = secret,
            expiresAtMs = exp,
            tvDevice = deviceName,
        )
        val qrContent = TvPairingProtocol.encodeQrContent(payload)

        synchronized(lock) {
            activeSecret = ActivePairSecret(
                pairId = pairId,
                secretKey = secret,
                purpose = purpose,
                expiresAtMs = exp,
                consumed = false,
            )
        }

        val snapshot = TvPairSessionState(
            pairId = pairId,
            purpose = purpose,
            qrContent = qrContent,
            hosts = payload.hosts,
            port = listenPort,
            expiresAtMs = exp,
            stage = TvPairStage.WAITING,
        )
        _sessionState.value = snapshot
        return snapshot
    }

    fun markExpiredIfNeeded(pairId: String) {
        val cur = _sessionState.value ?: return
        if (cur.pairId == pairId && cur.stage == TvPairStage.WAITING && System.currentTimeMillis() >= cur.expiresAtMs) {
            _sessionState.value = cur.copy(stage = TvPairStage.EXPIRED)
        }
    }

    fun clearSession(pairId: String? = null) {
        synchronized(lock) {
            if (pairId == null || activeSecret?.pairId == pairId) {
                activeSecret = null
            }
        }
        val cur = _sessionState.value
        if (pairId == null || cur?.pairId == pairId) {
            _sessionState.value = null
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        synchronized(lock) {
            activeSecret = null
            runCatching { serverSocket?.close() }
            serverSocket = null
            port = 0
        }
        _sessionState.value = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 6_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readUntilHeadersEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty().split(' ')
            val method = reqLine.getOrNull(0).orEmpty().uppercase()
            val rawPath = reqLine.getOrNull(1).orEmpty()
            val path = rawPath.substringBefore('?')

            val headers = HashMap<String, String>()
            lines.drop(1).forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }

            val contentLength = headers["content-length"]
                ?.toIntOrNull()
                ?.coerceIn(0, 128 * 1024) ?: 0

            val bodyBytes = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                buf.copyOf(read)
            } else {
                ByteArray(0)
            }

            if (method != "POST" || (path != TvPairingProtocol.PATH_HANDSHAKE && path != TvPairingProtocol.PATH_COMMIT)) {
                writeJson(
                    s,
                    403,
                    TvPairApiResponse(
                        ok = false,
                        code = "FORBIDDEN",
                        msg = "仅支持使用 AniBox 手机端扫码联动",
                    ),
                )
                return
            }

            val currentSecret = synchronized(lock) { activeSecret }
            if (currentSecret == null) {
                writeJson(
                    s,
                    410,
                    TvPairApiResponse(ok = false, code = "EXPIRED", msg = "电视端当前未处于扫码授权页面"),
                )
                return
            }

            val now = System.currentTimeMillis()
            if (now >= currentSecret.expiresAtMs) {
                markExpiredIfNeeded(currentSecret.pairId)
                writeJson(
                    s,
                    410,
                    TvPairApiResponse(ok = false, code = "EXPIRED", msg = "二维码已过期，请在电视端点击刷新"),
                )
                return
            }

            if (currentSecret.consumed) {
                writeJson(
                    s,
                    410,
                    TvPairApiResponse(ok = false, code = "CONSUMED", msg = "该二维码已被使用，请刷新后重试"),
                )
                return
            }

            val validSig = TvPairingProtocol.verifyRequest(
                secretKey = currentSecret.secretKey,
                expectedPairId = currentSecret.pairId,
                headerClient = headers[TvPairingProtocol.CLIENT_HEADER.lowercase()].orEmpty(),
                headerPairId = headers[TvPairingProtocol.PAIR_ID_HEADER.lowercase()].orEmpty(),
                headerTs = headers[TvPairingProtocol.TIMESTAMP_HEADER.lowercase()].orEmpty(),
                headerSig = headers[TvPairingProtocol.SIGNATURE_HEADER.lowercase()].orEmpty(),
                method = method,
                path = path,
                bodyBytes = bodyBytes,
                nowMs = now,
            )
            if (!validSig) {
                writeJson(
                    s,
                    403,
                    TvPairApiResponse(ok = false, code = "INVALID_SIG", msg = "安全校验失败，请重新扫描电视端最新二维码"),
                )
                return
            }

            val bodyStr = bodyBytes.toString(Charsets.UTF_8)
            val deviceName = buildTvDeviceName()

            when (path) {
                TvPairingProtocol.PATH_HANDSHAKE -> {
                    val req = runCatching {
                        TvPairingProtocol.json.decodeFromString<TvPairHandshakeBody>(bodyStr)
                    }.getOrDefault(TvPairHandshakeBody())

                    val curUi = _sessionState.value
                    if (curUi != null && curUi.pairId == currentSecret.pairId) {
                        _sessionState.value = curUi.copy(
                            stage = TvPairStage.SCANNED,
                            scannedDevice = req.mobileDevice.ifBlank { "AniBox 手机端" },
                            scannedUser = req.mobileUser,
                        )
                    }
                    writeJson(
                        s,
                        200,
                        TvPairApiResponse(
                            ok = true,
                            code = "OK",
                            msg = "已连接电视端，请确认授权",
                            tvDevice = deviceName,
                            purpose = currentSecret.purpose.wire,
                        ),
                    )
                }

                TvPairingProtocol.PATH_COMMIT -> {
                    val req = runCatching {
                        TvPairingProtocol.json.decodeFromString<TvPairCommitBody>(bodyStr)
                    }.getOrNull()
                    if (req == null) {
                        writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "授权载荷解析失败"))
                        return
                    }

                    val cfgBundle = TvConfigSyncBundle(
                        nasBaseUrl = req.nasBaseUrl.trim(),
                        nasAuthCode = req.nasAuthCode.trim(),
                        customM3uUrl = req.customM3uUrl.trim(),
                        customDanmuUrl = req.customDanmuUrl.trim(),
                    ).takeIf { it.hasAny }

                    when (req.mode.lowercase()) {
                        "session" -> {
                            val transferred = req.session
                            if (transferred == null || transferred.server.isBlank() || transferred.token.isBlank()) {
                                writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "缺少有效的飞牛登录会话"))
                                return
                            }
                            consumeCurrent(currentSecret.pairId, req.mobileDevice)
                            _events.tryEmit(
                                TvLanPushEvent.FnSessionTransfer(
                                    session = transferred,
                                    configSync = cfgBundle,
                                    fromDevice = req.mobileDevice,
                                ),
                            )
                            writeJson(
                                s,
                                200,
                                TvPairApiResponse(ok = true, code = "OK", msg = "授权成功，电视端正在进入首页", tvDevice = deviceName),
                            )
                        }

                        "credentials" -> {
                            val srv = req.server.trim()
                            val usr = req.username.trim()
                            if (srv.isBlank() || usr.isBlank()) {
                                writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "请填写服务器地址与用户名"))
                                return
                            }
                            consumeCurrent(currentSecret.pairId, req.mobileDevice)
                            _events.tryEmit(
                                TvLanPushEvent.FnLogin(
                                    server = srv,
                                    username = usr,
                                    password = req.password,
                                    configSync = cfgBundle,
                                    fromDevice = req.mobileDevice,
                                ),
                            )
                            writeJson(
                                s,
                                200,
                                TvPairApiResponse(ok = true, code = "OK", msg = "已发送至电视端，正在验证登录", tvDevice = deviceName),
                            )
                        }

                        "config" -> {
                            if (cfgBundle == null) {
                                writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "未勾选任何可同步的配置项"))
                                return
                            }
                            consumeCurrent(currentSecret.pairId, req.mobileDevice)
                            _events.tryEmit(
                                TvLanPushEvent.ConfigPush(
                                    nasBaseUrl = cfgBundle.nasBaseUrl,
                                    nasAuthCode = cfgBundle.nasAuthCode,
                                    customM3uUrl = cfgBundle.customM3uUrl,
                                    customDanmuUrl = cfgBundle.customDanmuUrl,
                                    fromDevice = req.mobileDevice,
                                ),
                            )
                            writeJson(
                                s,
                                200,
                                TvPairApiResponse(ok = true, code = "OK", msg = "配置已同步至电视端并生效", tvDevice = deviceName),
                            )
                        }

                        "search" -> {
                            val kw = req.keyword.trim()
                            if (kw.isBlank()) {
                                writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "请输入搜索关键词"))
                                return
                            }
                            // 搜索推词支持在有效期内连续发送多条，不立即作废会话
                            _events.tryEmit(TvLanPushEvent.SearchPush(keyword = kw, fromDevice = req.mobileDevice))
                            writeJson(
                                s,
                                200,
                                TvPairApiResponse(ok = true, code = "OK", msg = "已推送至电视搜索：$kw", tvDevice = deviceName),
                            )
                        }

                        else -> {
                            writeJson(s, 400, TvPairApiResponse(ok = false, code = "BAD_REQUEST", msg = "不支持的授权类型"))
                        }
                    }
                }
            }
        }
    }

    private fun consumeCurrent(pairId: String, mobileDevice: String) {
        synchronized(lock) {
            if (activeSecret?.pairId == pairId) {
                activeSecret?.consumed = true
            }
        }
        val cur = _sessionState.value
        if (cur != null && cur.pairId == pairId) {
            _sessionState.value = cur.copy(
                stage = TvPairStage.CONFIRMED,
                scannedDevice = mobileDevice.ifBlank { cur.scannedDevice },
            )
        }
    }

    private fun readUntilHeadersEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var state = 0
        while (out.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return if (out.size() > 0) out.toByteArray() else null
            out.write(b)
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> return out.toByteArray()
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return out.toByteArray()
    }

    private fun writeJson(socket: Socket, code: Int, payload: TvPairApiResponse) {
        val body = TvPairingProtocol.json.encodeToString(payload)
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            410 -> "Gone"
            else -> "Error"
        }
        val header = "HTTP/1.1 $code $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            val out = socket.getOutputStream()
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    private fun detectLanIps(): List<String> {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptyList()
            val found = mutableListOf<Pair<Int, String>>()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ifaceName = iface.name.orEmpty().lowercase()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        val priority = when {
                            ip.startsWith("192.168.") -> if (ifaceName.startsWith("wlan") || ifaceName.startsWith("eth")) 1 else 2
                            ip.startsWith("172.") -> 3
                            ip.startsWith("10.0.2.") -> 9 // 模拟器默认 NAT 网卡放最后兜底
                            ip.startsWith("10.") -> 4
                            else -> continue
                        }
                        found += priority to ip
                    }
                }
            }
            found.sortedBy { it.first }
                .map { it.second }
                .distinct()
                .take(4)
        }.getOrDefault(emptyList())
    }

    private fun buildTvDeviceName(): String {
        val model = Build.MODEL.orEmpty().trim()
        val brand = Build.BRAND.orEmpty().trim()
        return when {
            model.isNotBlank() && brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) ->
                "$brand $model"
            model.isNotBlank() -> model
            else -> "AniBox TV"
        }.take(28)
    }
}
