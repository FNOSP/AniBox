package com.anibox.mobile.ui.tvlink

import android.os.Build
import com.anibox.core.network.MirrorSigner
import com.anibox.core.network.SharedHttpClient
import com.anibox.core.network.TvLogReportPayload
import com.anibox.core.network.TvPairApiResponse
import com.anibox.core.network.TvPairCommitBody
import com.anibox.core.network.TvPairPurpose
import com.anibox.core.network.TvPairQrPayload
import com.anibox.core.network.TvPairingProtocol
import com.anibox.core.network.TvRelayCommitRequest
import com.anibox.core.network.TvRelayHandshakeRequest
import com.anibox.mobile.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class TvHandshakeResult(
    val tvDevice: String,
    val message: String,
    val serverPurpose: String = "",
    val tvLogReport: TvLogReportPayload? = null,
)

/**
 * 手机端 <-> AniBox TV 跨网端到端加密（E2EE）扫码配对客户端：
 * - 不限制同一局域网（5G / 不同 Wi-Fi / 模拟器 NAT 均可直连官网云端中继）；
 * - 手机端使用二维码内的 AES-256 密钥在本地完成 AES-GCM 加密后才上传密文，中继服务器无法读取任何明文。
 */
internal object TvLinkClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val mobileUserAgent = "AniBox-Mobile/${BuildConfig.VERSION_NAME}"
    private val client = SharedHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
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
    ): Result<TvHandshakeResult> = withContext(Dispatchers.IO) {
        if (payload.isExpired()) {
            return@withContext Result.failure(IllegalStateException("电视二维码已过期，请在电视端点击刷新"))
        }
        val bodyStr = TvPairingProtocol.json.encodeToString(
            TvRelayHandshakeRequest(
                pairId = payload.pairId,
                mobileDevice = currentMobileDeviceName(),
                mobileUser = mobileUser,
            ),
        )
        executeRelayPost(
            baseUrl = payload.effectiveRelayBase,
            path = TvPairingProtocol.PATH_HANDSHAKE,
            bodyJson = bodyStr,
        ).fold(
            onSuccess = { resp ->
                if (resp.ok) {
                    val decodedLog = if (payload.parsedPurpose == TvPairPurpose.LOG_REPORT) {
                        if (resp.tvCipher.isBlank() || resp.tvIv.isBlank()) {
                            return@fold Result.failure(
                                IllegalStateException("未获取到电视端加密日志载荷，请在电视端刷新二维码后重试"),
                            )
                        }
                        TvPairingProtocol.decryptTvLogPayload(
                            secretKeyB64 = payload.secretKey,
                            cipherB64 = resp.tvCipher,
                            ivB64 = resp.tvIv,
                        ).getOrElse { err ->
                            return@fold Result.failure(
                                IllegalStateException("解密电视端日志失败：${err.message ?: "密钥校验不通过"}"),
                            )
                        }
                    } else {
                        null
                    }
                    Result.success(
                        TvHandshakeResult(
                            tvDevice = resp.tvDevice.ifBlank { payload.tvDevice },
                            message = resp.msg.ifBlank { "已连接电视，请确认授权" },
                            serverPurpose = resp.purpose.trim(),
                            tvLogReport = decodedLog,
                        ),
                    )
                } else {
                    Result.failure(IllegalStateException(resp.msg.ifBlank { "电视端拒绝本次配对（${resp.code}）" }))
                }
            },
            onFailure = { err ->
                Result.failure(IllegalStateException("连接云端授权服务失败，请检查网络连接（${err.message ?: "网络异常"}）"))
            },
        )
    }

    suspend fun commit(
        payload: TvPairQrPayload,
        commitBody: TvPairCommitBody,
    ): Result<TvPairApiResponse> = withContext(Dispatchers.IO) {
        if (payload.isExpired()) {
            return@withContext Result.failure(IllegalStateException("电视二维码已过期，请在电视端刷新后重扫"))
        }
        val deviceName = currentMobileDeviceName()
        val encrypted = runCatching {
            TvPairingProtocol.encryptCommitBody(
                secretKeyB64 = payload.secretKey,
                pairId = payload.pairId,
                purpose = payload.purpose,
                body = commitBody.copy(mobileDevice = deviceName),
            )
        }.getOrElse { err ->
            return@withContext Result.failure(IllegalStateException("本地加密失败：${err.message ?: "密钥无效"}"))
        }

        val bodyStr = TvPairingProtocol.json.encodeToString(
            TvRelayCommitRequest(
                pairId = payload.pairId,
                cipher = encrypted.cipher,
                iv = encrypted.iv,
                mobileDevice = deviceName,
            ),
        )
        executeRelayPost(
            baseUrl = payload.effectiveRelayBase,
            path = TvPairingProtocol.PATH_COMMIT,
            bodyJson = bodyStr,
        ).fold(
            onSuccess = { resp ->
                if (resp.ok) {
                    Result.success(resp)
                } else {
                    Result.failure(IllegalStateException(resp.msg.ifBlank { "电视端授权失败（${resp.code}）" }))
                }
            },
            onFailure = { err ->
                Result.failure(IllegalStateException("发送加密授权失败：${err.message ?: "网络中断"}"))
            },
        )
    }

    private fun executeRelayPost(
        baseUrl: String,
        path: String,
        bodyJson: String,
    ): Result<TvPairApiResponse> = runCatching {
        val fullUrl = "$baseUrl$path"
        val bgmSecret = BuildConfig.FNTV_BGM_SECRET
        if (MirrorSigner.isOwnServiceUrl(fullUrl) && bgmSecret.isBlank()) {
            error("当前为非官方构建，未启用官方跨网扫码中继服务")
        }
        val rb = Request.Builder()
            .url(fullUrl)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .header("User-Agent", mobileUserAgent)
            .header(TvPairingProtocol.CLIENT_HEADER, TvPairingProtocol.MOBILE_CLIENT_VALUE)
            .header(TvPairingProtocol.CAPABILITIES_HEADER, TvPairingProtocol.MOBILE_CAPABILITIES_VALUE)
        if (MirrorSigner.isOwnServiceUrl(fullUrl) && bgmSecret.isNotBlank()) {
            MirrorSigner.applyOwnPathAuth(
                builder = rb,
                secret = bgmSecret,
                method = "POST",
                pathWithQuery = path,
            )
        }
        val req = rb.build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            runCatching {
                TvPairingProtocol.json.decodeFromString<TvPairApiResponse>(raw)
            }.getOrElse {
                TvPairApiResponse(
                    ok = resp.isSuccessful,
                    code = "HTTP_${resp.code}",
                    msg = if (resp.isSuccessful) "操作成功" else "服务端返回异常（HTTP ${resp.code}）",
                )
            }
        }
    }
}
