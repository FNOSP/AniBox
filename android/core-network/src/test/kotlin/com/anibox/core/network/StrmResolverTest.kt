package com.anibox.core.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class StrmResolverTest {
    @Test
    fun stripsFnPrivateHeadersAcrossHostsAndAddsQuarkReferer() {
        val baseHeaders = mapOf(
            "Authorization" to "fn-token-secret",
            "Authx" to "nonce=1&timestamp=2&sign=abc",
            "Cookie" to "mode=relay; Trim-MC-token=fn-token-secret",
            "User-Agent" to "trim_player",
        )
        val crossToQuark = StrmResolver.buildStepHeaders(
            baseHeaders = baseHeaders,
            targetUrl = "https://dl-pc-01.quark.cn/file.mp4",
            differentFromOrigin = true,
            preserveExternalHeaders = true,
        )
        assertNull(crossToQuark["Authorization"])
        assertNull(crossToQuark["Authx"])
        assertNull(crossToQuark["Cookie"])
        assertEquals("https://pan.quark.cn/", crossToQuark["Referer"])
        assertTrue(crossToQuark["User-Agent"].orEmpty().contains("Chrome/"))

        val crossWithCloudCookie = StrmResolver.buildStepHeaders(
            baseHeaders = mapOf(
                "Cookie" to "__puus=quark-cookie-val",
                "Authorization" to "fn-token",
            ),
            targetUrl = "https://dl-pc-01.quark.cn/file.mp4",
            differentFromOrigin = true,
            preserveExternalHeaders = true,
        )
        assertEquals("__puus=quark-cookie-val", crossWithCloudCookie["Cookie"])
        assertNull(crossWithCloudCookie["Authorization"])
    }

    @Test
    fun followsOpenListRedirectToMediaAndReportsTotalSize() = runBlocking {
        withMockHttpServer(
            handler = { path ->
                when {
                    path.startsWith("/d/") -> {
                        "HTTP/1.1 302 Found\r\n" +
                            "Location: /cdn/video.mp4\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                    }
                    else -> {
                        val payload = ByteArray(16) { 0x1A }
                        "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: video/mp4\r\n" +
                            "Content-Range: bytes 0-15/104857600\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n" +
                            String(payload, Charsets.ISO_8859_1)
                    }
                }
            },
            maxRequests = 2,
        ) { port ->
            val url = "http://127.0.0.1:$port/d/%E5%A4%B8%E5%85%8BTV/S01E06.mp4?sign=abc=:0"
            val trace = StrmResolver.resolve(
                inputUrl = url,
                originHostUrl = "https://nas.example.com/v/api/v1/media/range/m1",
                preserveExternalHeaders = true,
            )
            assertTrue("expected reachable media, err=${trace.error}", trace.isReachableMedia)
            assertEquals(206, trace.statusCode)
            assertEquals(104857600L, trace.totalSize)
            assertTrue(trace.finalUrl.endsWith("/cdn/video.mp4"))
        }
    }

    @Test
    fun rejectsFake200OpenListJsonErrorResponse() = runBlocking {
        val errJson = """{"code":401,"message":"sign invalid","data":null}"""
        withMockHttpServer(
            handler = {
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${errJson.toByteArray().size}\r\n" +
                    "Connection: close\r\n\r\n" +
                    errJson
            },
            maxRequests = 1,
        ) { port ->
            val trace = StrmResolver.resolve(
                inputUrl = "http://127.0.0.1:$port/d/test.mp4?sign=expired:0",
                originHostUrl = "https://nas.example.com/v/api/v1/media/range/m1",
                preserveExternalHeaders = true,
            )
            assertFalse(trace.isReachableMedia)
            assertNotNull(trace.error)
            assertTrue(trace.error.orEmpty().contains("JSON"))
        }
    }

    @Test
    fun parsesBomStrmTextAndMarksUnreachableTargetFailed() = runBlocking {
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val strmBody = "\uFEFFhttp://127.0.0.1:$closedPort/d/offline.mp4?sign=x:0"
        withMockHttpServer(
            handler = {
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/plain; charset=utf-8\r\n" +
                    "Content-Length: ${strmBody.toByteArray().size}\r\n" +
                    "Connection: close\r\n\r\n" +
                    strmBody
            },
            maxRequests = 1,
        ) { port ->
            val trace = StrmResolver.resolve(
                inputUrl = "http://127.0.0.1:$port/movie.strm",
                originHostUrl = "http://127.0.0.1:$port/movie.strm",
            )
            assertTrue(trace.isStrmText)
            assertFalse(trace.isReachableMedia)
            assertNotNull(trace.error)
        }
    }

    private suspend fun withMockHttpServer(
        handler: (path: String) -> String,
        maxRequests: Int,
        block: suspend (port: Int) -> Unit,
    ) {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            repeat(maxRequests) {
                val sock = runCatching { server.accept() }.getOrNull() ?: return@thread
                sock.use { s ->
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.ISO_8859_1))
                    val reqLine = reader.readLine().orEmpty()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val path = reqLine.split(' ').getOrNull(1).orEmpty()
                    val resp = handler(path)
                    s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            block(server.localPort)
        } finally {
            runCatching { server.close() }
            worker.join(1000L)
        }
    }
}
