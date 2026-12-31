package com.anibox.tv.data

import android.os.Build
import com.anibox.core.model.FnSession
import com.anibox.core.network.MirrorSigner
import com.anibox.core.network.SharedHttpClient
import com.anibox.core.network.TvLogReportPayload
import com.anibox.core.network.TvPairCommitBody
import com.anibox.core.network.TvPairPurpose
import com.anibox.core.network.TvPairQrPayload
import com.anibox.core.network.TvPairingProtocol
import com.anibox.core.network.TvRelayCreateRequest
import com.anibox.core.network.TvRelayCreateResponse
import com.anibox.core.network.TvRelayPollResponse
import com.anibox.core.network.TvboxLiveSource
import com.anibox.core.network.TvboxVodSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

enum class TvPairStage {
    LOADING,
    WAITING,
    SCANNED,
    CONFIRMED,
    EXPIRED,
    ERROR,
}

data class TvPairSessionState(
    val pairId: String = "",
    val purpose: TvPairPurpose = TvPairPurpose.LOGIN,
    val qrContent: String = "",
    val expiresAtMs: Long = 0L,
    val stage: TvPairStage = TvPairStage.LOADING,
    val scannedDevice: String = "",
    val scannedUser: String = "",
    val errorMsg: String = "",
    val ackTicketId: String = "",
    val ackSummary: String = "",
) {
    fun remainingSec(nowMs: Long = System.currentTimeMillis()): Int =
        if (expiresAtMs <= 0L) 0 else ((expiresAtMs - nowMs).coerceAtLeast(0L) / 1000L).toInt()
}

data class TvConfigSyncBundle(
    val nasBaseUrl: String = "",
    val nasAuthCode: String = "",
    val customM3uUrl: String = "",
    val customDanmuUrl: String = "",
    val tvboxSyncProvided: Boolean = false,
    val tvboxPanelEnabled: Boolean = false,
    val tvboxLastConfigUrl: String = "",
    val tvboxVodSources: List<TvboxVodSource> = emptyList(),
    val tvboxLiveSources: List<TvboxLiveSource> = emptyList(),
) {
    val hasNasOrIptv: Boolean
        get() = nasBaseUrl.isNotBlank() || nasAuthCode.isNotBlank() || customM3uUrl.isNotBlank()

    val hasAny: Boolean
        get() = hasNasOrIptv || customDanmuUrl.isNotBlank() || tvboxSyncProvided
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
        val bundle: TvConfigSyncBundle,
        val fromDevice: String = "",
    ) : TvLanPushEvent

    data class SearchPush(
        val keyword: String,
        val fromDevice: String = "",
    ) : TvLanPushEvent

    data class LogReportAck(
        val ticketId: String,
        val ticketSummary: String = "",
        val fromDevice: String = "",
    ) : TvLanPushEvent
}

/**
 * AniBox TV 跨网端到端加密（E2EE）扫码配对服务：
 * - 通过官网中继（https://690075.xyz/api/rc/tv-pair/）实现跨网互通，手机使用 5G / 不同 Wi-Fi 均可扫码授权；
 * - AES-256 对称密钥仅由 TV 本地随机生成并编码于屏幕动态二维码中，中继服务器全程仅存密文且阅后即焚；
 * - 离开扫码页自动停止轮询，不占用任何后台网络资源。
 */
class TvLanPushServer(
    private val bgmSecret: String = "",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val http = SharedHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private var sessionJob: Job? = null

    @Volatile
    private var activeOwner: Any? = null

    @Volatile
    private var lastCreateRequestMs: Long = 0L

    private val _events = MutableSharedFlow<TvLanPushEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<TvLanPushEvent> = _events.asSharedFlow()

    private val _sessionState = MutableStateFlow<TvPairSessionState?>(null)
    val sessionState: StateFlow<TvPairSessionState?> = _sessionState.asStateFlow()

    /**
     * 向云端中继申请全新的 10 分钟动态一次性配对会话，并在后台温和轮询手机端扫码与授权密文。
     * @param manual 是否由用户手动点击刷新触发；手动刷新受 10 秒冷却限制，防止频繁刷码。
     * @return 若处于冷却中则返回剩余冷却秒数（> 0），否则返回 0 表示已发起创建。
     */
    fun createSession(purpose: TvPairPurpose, manual: Boolean = false, owner: Any? = null): Int {
        if (owner != null) {
            activeOwner = owner
        }
        val now = System.currentTimeMillis()
        if (manual && lastCreateRequestMs > 0L) {
            val elapsed = now - lastCreateRequestMs
            if (elapsed < TvPairingProtocol.MANUAL_REFRESH_COOLDOWN_MS) {
                return ((TvPairingProtocol.MANUAL_REFRESH_COOLDOWN_MS - elapsed + 999L) / 1000L).toInt().coerceAtLeast(1)
            }
        }
        // 页面刚切入时若当前已有同用途且尚未过期的有效码，直接复用，不重复刷云端
        val existing = _sessionState.value
        if (!manual && existing != null &&
            existing.purpose == purpose &&
            (existing.stage == TvPairStage.WAITING || existing.stage == TvPairStage.SCANNED) &&
            existing.remainingSec(now) > 30
        ) {
            return 0
        }

        lastCreateRequestMs = now
        sessionJob?.cancel()
        _sessionState.value = TvPairSessionState(
            purpose = purpose,
            stage = TvPairStage.LOADING,
        )
        sessionJob = scope.launch {
            runSessionWithAutoRenew(purpose, maxAutoRenewRounds = MAX_AUTO_RENEW_ROUNDS)
        }
        return 0
    }

    /**
     * 发起「TV 端报错日志扫码联动发布工单」专用会话：
     * - 本地先生成会话专属 AES-256 密钥，对脱敏诊断日志包 GZIP 压缩 + GCM 加密后再上传中继；
     * - 二维码仅在 TV 屏幕与手机摄像头间传递密钥，手机一键提交官方工单后加密回传工单号，TV 即刻呈现完成状态。
     */
    fun createLogReportSession(
        payload: TvLogReportPayload,
        manual: Boolean = false,
        owner: Any? = null,
    ): Int {
        if (owner != null) {
            activeOwner = owner
        }
        val now = System.currentTimeMillis()
        if (manual && lastCreateRequestMs > 0L) {
            val elapsed = now - lastCreateRequestMs
            if (elapsed < TvPairingProtocol.MANUAL_REFRESH_COOLDOWN_MS) {
                return ((TvPairingProtocol.MANUAL_REFRESH_COOLDOWN_MS - elapsed + 999L) / 1000L).toInt().coerceAtLeast(1)
            }
        }
        lastCreateRequestMs = now
        sessionJob?.cancel()
        _sessionState.value = TvPairSessionState(
            purpose = TvPairPurpose.LOG_REPORT,
            stage = TvPairStage.LOADING,
        )
        sessionJob = scope.launch {
            runLogReportSession(payload)
        }
        return 0
    }

    private suspend fun runLogReportSession(payload: TvLogReportPayload) {
        val deviceName = buildTvDeviceName()
        val localAesKey = TvPairingProtocol.generateSecretKey()
        val encryptedBlob = runCatching {
            var candidate = payload
            var blob = TvPairingProtocol.encryptTvLogPayload(localAesKey, candidate)
            // 若压缩后密文仍逼近中继 128KB 上限，逐级温和收紧日志尾部，确保 100% 上传成功
            var maxLogChars = 120_000
            while (blob.cipher.length > MAX_TV_CIPHER_CHARS && maxLogChars >= 16_000) {
                candidate = candidate.copy(
                    logText = candidate.logText.take(maxLogChars) + "\n...(日志过长，已自动裁剪尾部)",
                )
                blob = TvPairingProtocol.encryptTvLogPayload(localAesKey, candidate)
                maxLogChars /= 2
            }
            require(blob.cipher.length <= MAX_TV_CIPHER_CHARS) { "脱敏日志体积超出中继传输上限" }
            blob
        }.getOrElse { err ->
            _sessionState.value = TvPairSessionState(
                purpose = TvPairPurpose.LOG_REPORT,
                stage = TvPairStage.ERROR,
                errorMsg = err.message.orEmpty().ifBlank { "日志加密打包失败" },
            )
            return
        }

        val created = requestCreate(
            purpose = TvPairPurpose.LOG_REPORT,
            tvDevice = deviceName,
            tvCipher = encryptedBlob.cipher,
            tvIv = encryptedBlob.iv,
        )
        if (created.isFailure) {
            val msg = created.exceptionOrNull()?.message.orEmpty().ifBlank { "上传加密日志失败" }
            _sessionState.value = TvPairSessionState(
                purpose = TvPairPurpose.LOG_REPORT,
                stage = TvPairStage.ERROR,
                errorMsg = msg,
            )
            return
        }
        val meta = created.getOrThrow()
        val qrPayload = TvPairQrPayload(
            pairId = meta.pairId,
            purpose = TvPairPurpose.LOG_REPORT.wire,
            secretKey = localAesKey,
            expiresAtMs = meta.expiresAtMs,
            tvDevice = meta.tvDevice.ifBlank { deviceName },
        )
        val qrContent = TvPairingProtocol.encodeQrContent(qrPayload)
        _sessionState.value = TvPairSessionState(
            pairId = meta.pairId,
            purpose = TvPairPurpose.LOG_REPORT,
            qrContent = qrContent,
            expiresAtMs = meta.expiresAtMs,
            stage = TvPairStage.WAITING,
        )

        val expiredNaturally = pollLoop(
            pairId = meta.pairId,
            tvToken = meta.tvToken,
            purpose = TvPairPurpose.LOG_REPORT,
            localAesKey = localAesKey,
            expiresAtMs = meta.expiresAtMs,
        )
        if (expiredNaturally) {
            updateIfSamePair(meta.pairId) { it.copy(stage = TvPairStage.EXPIRED) }
        }
    }

    private suspend fun runSessionWithAutoRenew(purpose: TvPairPurpose, maxAutoRenewRounds: Int) {
        var round = 0
        val deviceName = buildTvDeviceName()
        while (scope.isActive) {
            val created = requestCreate(purpose, deviceName)
            if (created.isFailure) {
                val msg = created.exceptionOrNull()?.message.orEmpty().ifBlank { "联网生成配对码失败" }
                _sessionState.value = TvPairSessionState(
                    purpose = purpose,
                    stage = TvPairStage.ERROR,
                    errorMsg = msg,
                )
                return
            }
            val meta = created.getOrThrow()
            // 仅本地生成 AES-256 端到端加密密钥，绝不上传至云端中继
            val localAesKey = TvPairingProtocol.generateSecretKey()
            val qrPayload = TvPairQrPayload(
                pairId = meta.pairId,
                purpose = purpose.wire,
                secretKey = localAesKey,
                expiresAtMs = meta.expiresAtMs,
                tvDevice = meta.tvDevice.ifBlank { deviceName },
            )
            val qrContent = TvPairingProtocol.encodeQrContent(qrPayload)
            _sessionState.value = TvPairSessionState(
                pairId = meta.pairId,
                purpose = purpose,
                qrContent = qrContent,
                expiresAtMs = meta.expiresAtMs,
                stage = TvPairStage.WAITING,
            )

            val expiredNaturally = pollLoop(
                pairId = meta.pairId,
                tvToken = meta.tvToken,
                purpose = purpose,
                localAesKey = localAesKey,
                expiresAtMs = meta.expiresAtMs,
            )
            if (!expiredNaturally) return
            round++
            if (round > maxAutoRenewRounds) {
                updateIfSamePair(meta.pairId) { it.copy(stage = TvPairStage.EXPIRED) }
                return
            }
            // 每 10 分钟自然到期后温和续刷一轮新码（最多自动续 2 轮，共 30 分钟后暂停省电）
            lastCreateRequestMs = System.currentTimeMillis()
        }
    }

    fun markExpiredIfNeeded(pairId: String) {
        val cur = _sessionState.value ?: return
        if (cur.pairId == pairId &&
            (cur.stage == TvPairStage.WAITING || cur.stage == TvPairStage.SCANNED) &&
            System.currentTimeMillis() >= cur.expiresAtMs
        ) {
            sessionJob?.cancel()
            _sessionState.value = cur.copy(stage = TvPairStage.EXPIRED)
        }
    }

    fun clearSession(owner: Any? = null) {
        if (owner != null && activeOwner != null && activeOwner !== owner) {
            return
        }
        activeOwner = null
        sessionJob?.cancel()
        sessionJob = null
        _sessionState.value = null
    }

    fun stop() {
        clearSession()
    }

    /** 返回 true 表示该 10 分钟会话自然到期（可触发下一轮自动续刷），false 表示已消费或异常终止。 */
    private suspend fun pollLoop(
        pairId: String,
        tvToken: String,
        purpose: TvPairPurpose,
        localAesKey: String,
        expiresAtMs: Long,
    ): Boolean {
        var lastSeq = 0
        var consecutiveErrors = 0

        while (scope.isActive) {
            delay(POLL_INTERVAL_MS)
            if (System.currentTimeMillis() >= expiresAtMs) {
                return true
            }

            val pollRes = requestPoll(pairId, tvToken, lastSeq)
            if (pollRes.isFailure) {
                val err = pollRes.exceptionOrNull()
                if (err is CancellationException) throw err
                consecutiveErrors++
                if (consecutiveErrors >= 8) {
                    updateIfSamePair(pairId) {
                        it.copy(stage = TvPairStage.ERROR, errorMsg = "网络连接不稳定，请刷新二维码")
                    }
                    return false
                }
                continue
            }
            consecutiveErrors = 0

            val resp = pollRes.getOrThrow()
            if (!resp.ok || resp.status == "expired" || resp.code == "EXPIRED") {
                return true
            }

            when (resp.status) {
                "scanned" -> {
                    updateIfSamePair(pairId) {
                        it.copy(
                            stage = TvPairStage.SCANNED,
                            scannedDevice = resp.mobileDevice.ifBlank { "AniBox 手机端" },
                            scannedUser = resp.mobileUser,
                        )
                    }
                }

                "committed" -> {
                    if (resp.seq > lastSeq && resp.cipher.isNotBlank() && resp.iv.isNotBlank()) {
                        lastSeq = resp.seq
                        val decrypted = TvPairingProtocol.decryptCommitBody(
                            secretKeyB64 = localAesKey,
                            pairId = pairId,
                            purpose = purpose.wire,
                            cipherB64 = resp.cipher,
                            ivB64 = resp.iv,
                        )
                        decrypted.onSuccess { body ->
                            dispatchCommit(body, resp.mobileDevice)
                            if (purpose != TvPairPurpose.SEARCH) {
                                updateIfSamePair(pairId) {
                                    it.copy(
                                        stage = TvPairStage.CONFIRMED,
                                        scannedDevice = resp.mobileDevice.ifBlank { it.scannedDevice },
                                        ackTicketId = body.ticketId.trim().ifBlank { it.ackTicketId },
                                        ackSummary = body.ticketSummary.trim().ifBlank { it.ackSummary },
                                    )
                                }
                                return false
                            }
                        }.onFailure {
                            updateIfSamePair(pairId) {
                                it.copy(stage = TvPairStage.ERROR, errorMsg = "加密载荷校验失败，请刷新二维码重试")
                            }
                            if (purpose != TvPairPurpose.SEARCH) return false
                        }
                    }
                }
            }
        }
        return false
    }

    private fun dispatchCommit(req: TvPairCommitBody, fallbackDevice: String) {
        val device = req.mobileDevice.ifBlank { fallbackDevice }
        val cfgBundle = TvConfigSyncBundle(
            nasBaseUrl = req.nasBaseUrl.trim(),
            nasAuthCode = req.nasAuthCode.trim(),
            customM3uUrl = req.customM3uUrl.trim(),
            customDanmuUrl = req.customDanmuUrl.trim(),
            tvboxSyncProvided = req.tvboxSyncProvided,
            tvboxPanelEnabled = req.tvboxPanelEnabled,
            tvboxLastConfigUrl = req.tvboxLastConfigUrl.trim(),
            tvboxVodSources = req.tvboxVodSources,
            tvboxLiveSources = req.tvboxLiveSources,
        ).takeIf { it.hasAny }

        when (req.mode.lowercase()) {
            "session" -> {
                val session = req.session ?: return
                if (session.server.isNotBlank() && session.token.isNotBlank()) {
                    _events.tryEmit(
                        TvLanPushEvent.FnSessionTransfer(
                            session = session,
                            configSync = cfgBundle,
                            fromDevice = device,
                        ),
                    )
                }
            }

            "credentials" -> {
                if (req.server.isNotBlank() && req.username.isNotBlank()) {
                    _events.tryEmit(
                        TvLanPushEvent.FnLogin(
                            server = req.server.trim(),
                            username = req.username.trim(),
                            password = req.password,
                            configSync = cfgBundle,
                            fromDevice = device,
                        ),
                    )
                }
            }

            "config" -> {
                if (cfgBundle != null) {
                    _events.tryEmit(
                        TvLanPushEvent.ConfigPush(
                            bundle = cfgBundle,
                            fromDevice = device,
                        ),
                    )
                }
            }

            "search" -> {
                val kw = req.keyword.trim()
                if (kw.isNotBlank()) {
                    _events.tryEmit(TvLanPushEvent.SearchPush(keyword = kw, fromDevice = device))
                }
            }

            "log_report_ack" -> {
                val tid = req.ticketId.trim()
                if (tid.isNotBlank()) {
                    _events.tryEmit(
                        TvLanPushEvent.LogReportAck(
                            ticketId = tid,
                            ticketSummary = req.ticketSummary.trim(),
                            fromDevice = device,
                        ),
                    )
                }
            }
        }
    }

    private fun requestCreate(
        purpose: TvPairPurpose,
        tvDevice: String,
        tvCipher: String = "",
        tvIv: String = "",
    ): Result<TvRelayCreateResponse> = runCatching {
        val fullUrl = "${TvPairingProtocol.DEFAULT_RELAY_BASE_URL}${TvPairingProtocol.PATH_CREATE}"
        if (MirrorSigner.isOwnServiceUrl(fullUrl) && bgmSecret.isBlank()) {
            error("当前为非官方构建，未启用官方跨网扫码中继服务")
        }
        val bodyStr = TvPairingProtocol.json.encodeToString(
            TvRelayCreateRequest(
                purpose = purpose.wire,
                tvDevice = tvDevice,
                tvCipher = tvCipher,
                tvIv = tvIv,
            ),
        )
        val rb = Request.Builder()
            .url(fullUrl)
            .post(bodyStr.toRequestBody(jsonMediaType))
            .header("User-Agent", TV_USER_AGENT)
            .header(TvPairingProtocol.CLIENT_HEADER, TvPairingProtocol.TV_CLIENT_VALUE)
        if (MirrorSigner.isOwnServiceUrl(fullUrl) && bgmSecret.isNotBlank()) {
            MirrorSigner.applyOwnPathAuth(
                builder = rb,
                secret = bgmSecret,
                method = "POST",
                pathWithQuery = TvPairingProtocol.PATH_CREATE,
            )
        }
        val req = rb.build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val parsed = runCatching {
                TvPairingProtocol.json.decodeFromString<TvRelayCreateResponse>(raw)
            }.getOrNull()
            if (!resp.isSuccessful || parsed == null || !parsed.ok || parsed.pairId.isBlank() || parsed.tvToken.isBlank()) {
                error(parsed?.msg?.ifBlank { null } ?: "联网申请二维码失败（HTTP ${resp.code}）")
            }
            parsed
        }
    }

    private fun requestPoll(pairId: String, tvToken: String, since: Int): Result<TvRelayPollResponse> = runCatching {
        val pathWithQuery = "${TvPairingProtocol.PATH_POLL}?id=$pairId&since=$since"
        val url = "${TvPairingProtocol.DEFAULT_RELAY_BASE_URL}$pathWithQuery"
        if (MirrorSigner.isOwnServiceUrl(url) && bgmSecret.isBlank()) {
            error("当前为非官方构建，未启用官方跨网扫码中继服务")
        }
        val rb = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", TV_USER_AGENT)
            .header(TvPairingProtocol.CLIENT_HEADER, TvPairingProtocol.TV_CLIENT_VALUE)
            .header(TvPairingProtocol.TV_TOKEN_HEADER, tvToken)
        if (MirrorSigner.isOwnServiceUrl(url) && bgmSecret.isNotBlank()) {
            MirrorSigner.applyOwnPathAuth(
                builder = rb,
                secret = bgmSecret,
                method = "GET",
                pathWithQuery = pathWithQuery,
            )
        }
        val req = rb.build()

        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 410) {
                return@use TvRelayPollResponse(ok = false, code = "EXPIRED", status = "expired")
            }
            val parsed = runCatching {
                TvPairingProtocol.json.decodeFromString<TvRelayPollResponse>(raw)
            }.getOrNull()
            if (!resp.isSuccessful || parsed == null) {
                error("轮询失败（HTTP ${resp.code}）")
            }
            parsed
        }
    }

    private fun updateIfSamePair(pairId: String, transform: (TvPairSessionState) -> TvPairSessionState) {
        val cur = _sessionState.value ?: return
        if (cur.pairId == pairId) {
            _sessionState.value = transform(cur)
        }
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

    companion object {
        private const val POLL_INTERVAL_MS = 2500L
        private const val MAX_AUTO_RENEW_ROUNDS = 2
        private const val MAX_TV_CIPHER_CHARS = 128_000
        private const val TV_USER_AGENT = "AniBox-TV/1.0.0"
    }
}
