package com.anibox.core.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 将 Media3 ExoPlayer 笼统的 `Source error` 解包为人类可读的精确根因文案，并输出完整诊断链供日志追踪。
 */
@OptIn(UnstableApi::class)
object ExoErrorFormatter {
    data class FormattedError(
        val userMessage: String,
        val technicalDetail: String,
    )

    fun format(error: PlaybackException): FormattedError {
        val chain = collectCauseChain(error)
        val detail = chain.joinToString(" -> ") { t ->
            val msg = t.message?.trim().orEmpty()
            if (msg.isNotEmpty()) "${t.javaClass.simpleName}($msg)" else t.javaClass.simpleName
        }

        val userMsg = formatFromChain(error, chain)
        return FormattedError(
            userMessage = userMsg,
            technicalDetail = detail,
        )
    }

    internal fun formatHttpStatus(code: Int): String = when (code) {
        401, 403 -> "视频源拒绝访问 (HTTP $code)，直链签名或权限可能已失效"
        404 -> "视频资源不存在或已被移除 (HTTP 404)"
        410, 412 -> "网盘直链已过期或触发防盗链 (HTTP $code)"
        416 -> "视频流不支持当前进度跳转 (HTTP 416)"
        in 500..599 -> "上游视频服务异常 (HTTP $code)"
        else -> "视频源返回异常状态 (HTTP $code)"
    }

    internal fun formatFromChain(error: PlaybackException, chain: List<Throwable>): String =
        formatByCodeAndChain(
            errorCode = error.errorCode,
            errorCodeName = error.errorCodeName,
            rawMessage = error.localizedMessage.orEmpty(),
            chain = chain,
        )

    internal fun formatByCodeAndChain(
        errorCode: Int,
        errorCodeName: String,
        rawMessage: String,
        chain: List<Throwable>,
    ): String {
        chain.firstNotNullOfOrNull { it as? HttpDataSource.InvalidResponseCodeException }?.let { httpErr ->
            return formatHttpStatus(httpErr.responseCode)
        }

        chain.firstNotNullOfOrNull { it as? UnrecognizedInputFormatException }?.let {
            return "无法识别媒体格式，视频源可能返回了非视频内容或链接已失效"
        }

        chain.firstOrNull { it is SocketTimeoutException }?.let {
            return "连接视频流超时，请检查网络或视频源可达性"
        }

        chain.firstOrNull { it is ConnectException || it is NoRouteToHostException }?.let {
            return "无法连接视频源（内网地址当前不可达或服务未启动）"
        }

        chain.firstOrNull { it is UnknownHostException }?.let {
            return "无法解析视频源域名，请检查网络"
        }

        chain.firstOrNull { it is SSLException }?.let {
            return "视频源 HTTPS 握手失败"
        }

        chain.firstNotNullOfOrNull { it as? HttpDataSource.HttpDataSourceException }?.let { httpEx ->
            val msg = httpEx.message?.trim().orEmpty()
            if (msg.isNotEmpty() && !msg.equals("Source error", ignoreCase = true)) {
                return msg
            }
        }

        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> "无法连接视频源（网络不可达）"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "连接视频流超时"
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE -> "视频源返回非媒体内容（可能为鉴权/报错页）"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "视频源返回异常 HTTP 状态"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "不支持该媒体封装格式"
            else -> {
                val raw = rawMessage.trim()
                if (raw.isNotBlank() && !raw.equals("Source error", ignoreCase = true)) {
                    raw
                } else {
                    "视频源加载失败 ($errorCodeName)"
                }
            }
        }
    }

    private fun collectCauseChain(root: Throwable): List<Throwable> {
        val list = ArrayList<Throwable>(6)
        var cur: Throwable? = root
        var depth = 0
        while (cur != null && depth < 8) {
            list += cur
            val next = cur.cause
            if (next === cur) break
            cur = next
            depth++
        }
        return list
    }
}
