package com.anibox.core.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * 面向飞牛 NAS、OpenList/Alist STRM 与外部网盘直链的 Media3 OkHttp 数据源工厂：
 * 1. 信任局域网自签 HTTPS（与 libmpv / FnApiClient 一致），消除自签 NAS 切 ExoPlayer 必报 SSLHandshakeException；
 * 2. 手动跟随 301/302/303/307/308（支持 HTTP↔HTTPS 跨协议重定向），并在跨主机跳转时自动剥离飞牛私密鉴权头
 *    （Authorization / Authx / Trim-MC-token Cookie），防止外部 OpenList 或网盘 CDN 因收到非法鉴权头拒收返回 400/403；
 * 3. 命中夸克/UC CDN 域名时自动补齐 Referer；
 * 4. 拦截伪装 200 OK 的 JSON/HTML 错误响应，输出可读诊断原因而非模糊的 Source error。
 */
@OptIn(UnstableApi::class)
internal class RedirectSafeOkHttpDataSourceFactory(
    private val userAgent: String,
    private val defaultHeaders: Map<String, String>,
) : DataSource.Factory {

    override fun createDataSource(): DataSource = RedirectSafeOkHttpDataSource(
        client = sharedClient,
        userAgent = userAgent,
        defaultHeaders = defaultHeaders,
    )

    companion object {
        private const val MAX_REDIRECTS = 8
        private val QUARK_HOSTS = listOf("quark.cn", "uc.cn", "ucweb.com")

        private val sharedClient: OkHttpClient by lazy {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslCtx = SSLContext.getInstance("TLS").apply {
                init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
            }
            OkHttpClient.Builder()
                .connectionPool(ConnectionPool(8, 3, TimeUnit.MINUTES))
                .sslSocketFactory(sslCtx.socketFactory, trustAll)
                .hostnameVerifier { _, _ -> true }
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(true)
                .build()
        }

        internal fun hostOf(url: String): String =
            runCatching { URI(url).host?.lowercase().orEmpty() }.getOrDefault("")

        internal fun isDifferentHost(originUrl: String, targetUrl: String): Boolean {
            val h1 = hostOf(originUrl)
            val h2 = hostOf(targetUrl)
            return h1.isNotBlank() && h2.isNotBlank() && h1 != h2
        }

        internal fun looksLikeQuark(url: String): Boolean {
            val host = hostOf(url)
            return host.isNotBlank() && QUARK_HOSTS.any { host.contains(it) }
        }

        internal fun buildHeadersForHop(
            originUrl: String,
            currentUrl: String,
            userAgent: String,
            defaultHeaders: Map<String, String>,
            extraHeaders: Map<String, String>,
        ): Map<String, String> = buildMap {
            val crossHost = isDifferentHost(originUrl, currentUrl)
            val merged = LinkedHashMap<String, String>(defaultHeaders.size + extraHeaders.size + 2)
            defaultHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) merged[k.trim()] = v.trim()
            }
            extraHeaders.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) merged[k.trim()] = v.trim()
            }
            merged.forEach { (k, v) ->
                val lower = k.lowercase()
                if (crossHost) {
                    if (lower == "authorization" ||
                        lower == "authx" ||
                        lower == "signx" ||
                        lower == "host" ||
                        lower.startsWith("x-trim-") ||
                        lower.startsWith("x-fn-") ||
                        lower.startsWith("x-nas-")
                    ) {
                        return@forEach
                    }
                    if (lower == "cookie" && v.contains("Trim-MC-token=", ignoreCase = true)) {
                        return@forEach
                    }
                }
                put(k, v)
            }
            if (keys.none { it.equals("User-Agent", ignoreCase = true) } && userAgent.isNotBlank()) {
                put("User-Agent", userAgent)
            }
            if (looksLikeQuark(currentUrl) && keys.none { it.equals("Referer", ignoreCase = true) }) {
                put("Referer", "https://pan.quark.cn/")
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class RedirectSafeOkHttpDataSource(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val defaultHeaders: Map<String, String>,
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var bytesToRead: Long = C.LENGTH_UNSET.toLong()
    private var bytesRead: Long = 0L
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        val originUrl = dataSpec.uri.toString()
        currentUri = dataSpec.uri
        bytesRead = 0L
        transferInitializing(dataSpec)

        var curUrl = originUrl
        var finalResp: Response? = null
        try {
            for (hop in 0 until 8) {
                val rb = Request.Builder()
                    .url(curUrl)
                    .get()
                    .header("Accept-Encoding", "identity")
                val hopHeaders = RedirectSafeOkHttpDataSourceFactory.buildHeadersForHop(
                    originUrl = originUrl,
                    currentUrl = curUrl,
                    userAgent = userAgent,
                    defaultHeaders = defaultHeaders,
                    extraHeaders = dataSpec.httpRequestHeaders,
                )
                hopHeaders.forEach { (k, v) -> rb.header(k, v) }

                if (dataSpec.position > 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
                    val end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                        (dataSpec.position + dataSpec.length - 1).toString()
                    } else {
                        ""
                    }
                    rb.header("Range", "bytes=${dataSpec.position}-$end")
                }

                val resp = client.newCall(rb.build()).execute()
                val code = resp.code
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = resp.header("Location")?.trim().orEmpty()
                    resp.close()
                    if (loc.isEmpty()) {
                        throw IOException("重定向缺少 Location (HTTP $code)")
                    }
                    val safeLoc = sanitizeLocationForUri(loc)
                    val resolved = runCatching { URI(curUrl).resolve(safeLoc).toString() }.getOrNull()
                        ?: throw IOException("重定向地址非法: $loc")
                    curUrl = resolved
                    currentUri = Uri.parse(curUrl)
                    continue
                }
                finalResp = resp
                break
            }
        } catch (e: HttpDataSource.HttpDataSourceException) {
            closeQuietly()
            throw e
        } catch (e: IOException) {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }

        val resp = finalResp ?: run {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "重定向次数过多",
                dataSpec,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        response = resp

        if (!resp.isSuccessful) {
            val code = resp.code
            val msg = resp.message
            val hdrMap = resp.headers.toMultimap()
            closeQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                msg,
                null,
                hdrMap,
                dataSpec,
                ByteArray(0),
            )
        }

        val ct = resp.header("Content-Type").orEmpty().lowercase().substringBefore(';').trim()
        if (ct == "application/json" || ct.endsWith("+json") || ct == "text/html" || ct == "application/xhtml+xml") {
            val snippet = runCatching {
                resp.body?.source()?.let { src ->
                    src.request(256)
                    src.buffer.clone().readUtf8(minOf(src.buffer.size, 256L))
                }
            }.getOrNull().orEmpty().replace(Regex("\\s+"), " ").trim().take(96)
            closeQuietly()
            val detail = if (snippet.isNotEmpty()) "视频源返回非媒体内容($ct): $snippet" else "视频源返回非媒体内容($ct)"
            throw HttpDataSource.HttpDataSourceException(
                detail,
                dataSpec,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }

        val body = resp.body ?: run {
            closeQuietly()
            throw HttpDataSource.HttpDataSourceException(
                "视频流响应体为空",
                dataSpec,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        inputStream = body.byteStream()
        val contentLength = body.contentLength()
        bytesToRead = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLength >= 0L -> contentLength
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length.toLong(), remaining).toInt()
            return readInternal(buffer, offset, toRead)
        }
        return readInternal(buffer, offset, length)
    }

    private fun readInternal(buffer: ByteArray, offset: Int, length: Int): Int {
        val stream = inputStream ?: return C.RESULT_END_OF_INPUT
        val read = try {
            stream.read(buffer, offset, length)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                DataSpec(currentUri ?: Uri.EMPTY),
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesRead += read
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        closeQuietly()
    }

    private fun sanitizeLocationForUri(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        val hex = "0123456789ABCDEF"
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%' && i + 2 < raw.length &&
                raw[i + 1].isHexDigitChar() && raw[i + 2].isHexDigitChar()
            ) {
                sb.append(ch).append(raw[i + 1]).append(raw[i + 2])
                i += 3
                continue
            }
            if (ch.code in 0x21..0x7E && ch != '<' && ch != '>' && ch != '"' && ch != '{' && ch != '}' && ch != '|' && ch != '\\' && ch != '^' && ch != '`') {
                sb.append(ch)
                i++
                continue
            }
            val cp = raw.codePointAt(i)
            val cnt = Character.charCount(cp)
            val bytes = raw.substring(i, i + cnt).toByteArray(Charsets.UTF_8)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                sb.append('%').append(hex[v ushr 4]).append(hex[v and 0x0F])
            }
            i += cnt
        }
        return sb.toString()
    }

    private fun Char.isHexDigitChar(): Boolean =
        (this in '0'..'9') || (this in 'a'..'f') || (this in 'A'..'F')

    private fun closeQuietly() {
        runCatching { inputStream?.close() }
        runCatching { response?.close() }
        inputStream = null
        response = null
    }
}
