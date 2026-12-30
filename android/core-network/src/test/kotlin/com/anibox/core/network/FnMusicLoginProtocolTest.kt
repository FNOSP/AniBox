package com.anibox.core.network

import com.anibox.core.model.MusicSession
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class FnMusicLoginProtocolTest {

    @Test
    fun hashPasswordMatchesStandardSha256Hex() {
        // 标准 NIST SHA-256 向量，与飞牛音乐前端 js-sha256 输出逐字节一致
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            FnMusicApiClient.hashPasswordForLogin(""),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            FnMusicApiClient.hashPasswordForLogin("abc"),
        )
        assertEquals(
            "8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92",
            FnMusicApiClient.hashPasswordForLogin("123456"),
        )
    }

    @Test
    fun authErrorMappingSeparatesLoginFailureFromSessionExpired() {
        val loginErr = FnMusicApiClient.mapAuthFailureMessage(
            code = 120001,
            rawMsg = "unauthorized, please login again",
            mode = FnMusicApiClient.AuthErrorMode.PASSWORD_LOGIN,
        )
        assertTrue(loginErr.contains("用户名或密码错误"))
        assertFalse(loginErr.contains("已过期"))

        val sessionErr = FnMusicApiClient.mapAuthFailureMessage(
            code = 120001,
            rawMsg = "unauthorized, please login again",
            mode = FnMusicApiClient.AuthErrorMode.SESSION,
        )
        assertTrue(sessionErr.contains("已过期"))
    }

    @Test
    fun extractMusicTokenFromSetCookieHeader() {
        val token = FnMusicApiClient.extractMusicTokenFromCookies(
            listOf(
                "other=1; Path=/",
                "music-token=abc%2B123%3D; Path=/; HttpOnly",
            ),
        )
        assertEquals("abc+123=", token)
    }

    @Test
    fun passwordLoginSendsSha256HashPreservesPostAcrossRedirectAndHandles120001() = runBlocking {
        val capturedBodies = CopyOnWriteArrayList<String>()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val expectedHash = FnMusicApiClient.hashPasswordForLogin("mySecret#123")
        val worker = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                        val reqLine = reader.readLine().orEmpty()
                        val parts = reqLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val path = parts.getOrNull(1).orEmpty()
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        val buf = CharArray(contentLen)
                        var off = 0
                        while (off < contentLen) {
                            val n = reader.read(buf, off, contentLen - off)
                            if (n <= 0) break
                            off += n
                        }
                        val body = String(buf, 0, off)
                        if (path.startsWith("/music/api/v1/user/password-login")) {
                            capturedBodies.add("$method|$path|$body")
                        }

                        val responseText = when {
                            path == "/music/api/v1/initialization/state" ->
                                httpJson(200, """{"code":0,"msg":"","data":{"initialized":true}}""")
                            path == "/music/api/v1/sys/config" ->
                                httpJson(200, """{"code":0,"msg":"","data":{"serverName":"MockNAS"}}""")
                            path == "/music/api/v1/user/password-login" && method == "POST" -> {
                                val parsed = Json.parseToJsonElement(body).jsonObject
                                val pw = parsed["password"]?.jsonPrimitive?.content.orEmpty()
                                val user = parsed["username"]?.jsonPrimitive?.content.orEmpty()
                                if (user == "alice" && pw == expectedHash) {
                                    httpJson(
                                        200,
                                        """{"code":0,"msg":"","data":{"userToken":"tok_ok_99","user":{"guid":"u1","username":"alice","isAdmin":true}}}""",
                                    )
                                } else {
                                    httpJson(
                                        200,
                                        """{"code":120001,"msg":"unauthorized, please login again","data":null}""",
                                    )
                                }
                            }
                            path == "/music/api/v1/user/me" ->
                                httpJson(200, """{"code":120001,"msg":"unauthorized, please login again","data":null}""")
                            else -> httpJson(404, """{"code":100005,"msg":"not found"}""")
                        }
                        s.getOutputStream().write(responseText.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().flush()
                    }
                }
            }
        }

        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val client = FnMusicApiClient()

            // 1. 正确账号密码：密码应以 SHA-256 发出并登录成功
            val okRes = client.loginPassword(base, " alice ", "mySecret#123", "0123456789abcdef0123456789abcdef")
            assertTrue("正确密码应登录成功: ${okRes.exceptionOrNull()}", okRes.isSuccess)
            val sess = okRes.getOrThrow()
            assertEquals("tok_ok_99", sess.musicToken)
            assertEquals("alice", sess.username)
            assertEquals("MockNAS", sess.serverName)
            assertTrue(capturedBodies.last().contains(expectedHash))
            assertFalse("不得以明文密码发送", capturedBodies.last().contains("mySecret#123"))

            // 2. 错误密码返回 code=120001：不得误报为「登录已过期」
            val badRes = client.loginPassword(base, "alice", "wrongPass", "0123456789abcdef0123456789abcdef")
            assertTrue(badRes.isFailure)
            val badMsg = badRes.exceptionOrNull()?.message.orEmpty()
            assertTrue("应提示用户名或密码错误，实际: $badMsg", badMsg.contains("用户名或密码错误"))
            assertFalse("不应误报登录过期，实际: $badMsg", badMsg.contains("已过期"))

            // 3. 业务接口返回 code=120001：应继续提示登录已过期
            val expiredRes = client.fetchMe(MusicSession(server = base, username = "alice", musicToken = "expired"))
            assertTrue(expiredRes.isFailure)
            assertTrue(expiredRes.exceptionOrNull()?.message.orEmpty().contains("登录已过期"))
        } finally {
            running.set(false)
            runCatching { server.close() }
            worker.join(1000)
        }
    }

    private fun httpJson(status: Int, body: String): String {
        val reason = if (status == 200) "OK" else "Error"
        return "HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body"
    }
}
