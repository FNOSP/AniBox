package com.anibox.mobile.ui.tvlink

import android.os.Build
import com.anibox.core.network.SharedHttpClient
import com.anibox.core.network.TvPairApiResponse
import com.anibox.core.network.TvPairCommitBody
import com.anibox.core.network.TvPairHandshakeBody
import com.anibox.core.network.TvPairQrPayload
import com.anibox.core.network.TvPairingProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class TvHandshakeResult(
    val connectedHost: String,
    val tvDevice: String,
    val message: String,
)

/**
 * 手机端 <-> AniBox TV 专属签名配对网络客户端：
 * - 自动按优先级探测 TV 二维码中携带的局域网候选地址；
 * - 每次请求附带 AniBox 手机端身份头与 HMAC-SHA256 一次性动态密钥签名。
 */
internal object TvLinkClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val client = SharedHttpClient.newBuilder()
        .connectTimeout(1800, TimeUnit.MILLISECONDS)
        .readTimeout(5000, TimeUnit.MILLISECONDS)
        .writeTimeout(5000, TimeUnit.MILLISECONDS)
        .build()

    fun currentMobileDeviceName(): String {
        val brand = Build.BRAND.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isNotBlank() && brand.isNotBlank() && !model.startsWith(brand, ignoreCase = true) -> "$brand $model"
            model.isNotBlank() -> model
            else -> "AniBox 手机端"
        }.take(32)
    }

    suspend fun handshake(
        payload: TvPairQrPayload,
        mobileUser: String,
        mobileLoggedIn: Boolean,
    ): Result<TvHandshakeResult> = withContext(Dispatchers.IO) {
        if (payload.isExpired()) {
            return@withContext Result.failure(IllegalStateException("电视二维码已过期，请在电视端点击刷新"))
        }
        val bodyBytes = TvPairingProtocol.json
            .encodeToString(
                TvPairHandshakeBody(
                    mobileDevice = currentMobileDeviceName(),
                    mobileUser = mobileUser,
                    mobileLoggedIn = mobileLoggedIn,
                ),
            )
            .toByteArray(Charsets.UTF_8)

        var lastNetworkError: String? = null
        for (host in payload.hosts) {
            val outcome = executeSignedPost(
                payload = payload,
                host = host,
                path = TvPairingProtocol.PATH_HANDSHAKE,
                bodyBytes = bodyBytes,
            )
            if (outcome.isSuccess) {
                val resp = outcome.getOrThrow()
                if (resp.ok) {
                    return@withContext Result.success(
                        TvHandshakeResult(
                            connectedHost = host,
                            tvDevice = resp.tvDevice.ifBlank { payload.tvDevice },
                            message = resp.msg.ifBlank { "已连接电视" },
                        ),
                    )
                }
                // 已触达电视且返回明确业务拒绝（如过期/已消费/验签失败），不再继续试其他网卡
                return@withContext Result.failure(
                    IllegalStateException(resp.msg.ifBlank { "电视端拒绝本次配对（${resp.code}）" }),
                )
            } else {
                lastNetworkError = outcome.exceptionOrNull()?.message
            }
        }

        val hint = if (payload.hosts.all { it.startsWith("10.0.2.") || it == "127.0.0.1" }) {
            "电视端当前位于隔离 NAT 网络，请将电视与手机接入同一局域网 Wi-Fi，或直接使用遥控器手动登录"
        } else {
            "无法连接到电视，请确认手机与电视在同一局域网 Wi-Fi 下"
        }
        val detail = lastNetworkError?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        Result.failure(IllegalStateException("$hint$detail"))
    }

    suspend fun commit(
        payload: TvPairQrPayload,
        connectedHost: String,
        commitBody: TvPairCommitBody,
    ): Result<TvPairApiResponse> = withContext(Dispatchers.IO) {
        if (payload.isExpired()) {
            return@withContext Result.failure(IllegalStateException("电视二维码已过期，请在电视端刷新后重扫"))
        }
        val bodyBytes = TvPairingProtocol.json
            .encodeToString(commitBody.copy(mobileDevice = currentMobileDeviceName()))
            .toByteArray(Charsets.UTF_8)

        executeSignedPost(
            payload = payload,
            host = connectedHost,
            path = TvPairingProtocol.PATH_COMMIT,
            bodyBytes = bodyBytes,
        ).fold(
            onSuccess = { resp ->
                if (resp.ok) {
                    Result.success(resp)
                } else {
                    Result.failure(IllegalStateException(resp.msg.ifBlank { "电视端授权失败（${resp.code}）" }))
                }
            },
            onFailure = { err ->
                Result.failure(IllegalStateException("发送授权失败：${err.message ?: "网络连接中断"}"))
            },
        )
    }

    private fun executeSignedPost(
        payload: TvPairQrPayload,
        host: String,
        path: String,
        bodyBytes: ByteArray,
    ): Result<TvPairApiResponse> = runCatching {
        val ts = System.currentTimeMillis()
        val sig = TvPairingProtocol.signRequest(
            secretKey = payload.secretKey,
            pairId = payload.pairId,
            timestampMs = ts,
            method = "POST",
            path = path,
            bodyBytes = bodyBytes,
        )
        val url = "http://$host:${payload.port}$path"
        val req = Request.Builder()
            .url(url)
            .post(bodyBytes.toRequestBody(jsonMediaType))
            .header(TvPairingProtocol.CLIENT_HEADER, TvPairingProtocol.CLIENT_VALUE)
            .header(TvPairingProtocol.PAIR_ID_HEADER, payload.pairId)
            .header(TvPairingProtocol.TIMESTAMP_HEADER, ts.toString())
            .header(TvPairingProtocol.SIGNATURE_HEADER, sig)
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            runCatching {
                TvPairingProtocol.json.decodeFromString<TvPairApiResponse>(raw)
            }.getOrElse {
                TvPairApiResponse(
                    ok = resp.isSuccessful,
                    code = "HTTP_${resp.code}",
                    msg = if (resp.isSuccessful) "操作成功" else "电视端返回异常（HTTP ${resp.code}）",
                )
            }
        }
    }
}
