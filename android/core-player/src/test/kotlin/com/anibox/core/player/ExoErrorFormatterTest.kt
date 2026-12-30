package com.anibox.core.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException

@OptIn(UnstableApi::class)
class ExoErrorFormatterTest {
    @Test
    fun formatsHttpStatusesAndNetworkErrorsInsteadOfGenericSourceError() {
        assertTrue(ExoErrorFormatter.formatHttpStatus(403).contains("HTTP 403"))
        assertTrue(ExoErrorFormatter.formatHttpStatus(412).contains("HTTP 412"))
        assertTrue(ExoErrorFormatter.formatHttpStatus(404).contains("HTTP 404"))
        assertTrue(ExoErrorFormatter.formatHttpStatus(502).contains("HTTP 502"))

        val msgConnect = ExoErrorFormatter.formatByCodeAndChain(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            errorCodeName = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
            rawMessage = "Source error",
            chain = listOf(ConnectException("Failed to connect to /192.168.110.46:5255")),
        )
        assertTrue(msgConnect.contains("不可达") || msgConnect.contains("无法连接"))
        assertFalse(msgConnect.equals("Source error", ignoreCase = true))

        val msgTimeout = ExoErrorFormatter.formatByCodeAndChain(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            errorCodeName = "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
            rawMessage = "Source error",
            chain = listOf(SocketTimeoutException("connect timed out")),
        )
        assertTrue(msgTimeout.contains("超时"))

        val msgSsl = ExoErrorFormatter.formatByCodeAndChain(
            errorCode = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            errorCodeName = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
            rawMessage = "Source error",
            chain = listOf(SSLHandshakeException("untrusted cert")),
        )
        assertTrue(msgSsl.contains("HTTPS"))

        val msgBadContentType = ExoErrorFormatter.formatByCodeAndChain(
            errorCode = PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            errorCodeName = "ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE",
            rawMessage = "Source error",
            chain = emptyList(),
        )
        assertTrue(msgBadContentType.contains("非媒体内容"))
    }

    @Test
    fun redirectSafeHeadersStripFnAuthAcrossHostsAndKeepSameHostAuth() {
        val fnHeaders = mapOf(
            "Authorization" to "fn-token",
            "Authx" to "nonce=1&timestamp=2&sign=xyz",
            "Cookie" to "mode=relay; Trim-MC-token=fn-token",
        )
        val sameHost = RedirectSafeOkHttpDataSourceFactory.buildHeadersForHop(
            originUrl = "http://192.168.1.2:5666/v/api/v1/media/range/abc",
            currentUrl = "http://192.168.1.2:5666/v/api/v1/media/range/abc",
            userAgent = "Mozilla/5.0",
            defaultHeaders = fnHeaders,
            extraHeaders = emptyMap(),
        )
        assertEquals("fn-token", sameHost["Authorization"])
        assertEquals("nonce=1&timestamp=2&sign=xyz", sameHost["Authx"])

        val crossHostQuark = RedirectSafeOkHttpDataSourceFactory.buildHeadersForHop(
            originUrl = "http://192.168.1.2:5666/v/api/v1/media/range/abc",
            currentUrl = "https://dl-pc-01.quark.cn/file.mp4",
            userAgent = "Mozilla/5.0",
            defaultHeaders = fnHeaders,
            extraHeaders = emptyMap(),
        )
        assertNull(crossHostQuark["Authorization"])
        assertNull(crossHostQuark["Authx"])
        assertNull(crossHostQuark["Cookie"])
        assertEquals("https://pan.quark.cn/", crossHostQuark["Referer"])
    }
}
