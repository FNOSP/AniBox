package com.anibox.tv.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

sealed interface TvLanPushEvent {
    data class FnLogin(
        val server: String,
        val username: String,
        val password: String,
    ) : TvLanPushEvent

    data class ConfigPush(
        val nasBaseUrl: String,
        val nasAuthCode: String,
        val customM3uUrl: String,
        val customDanmuUrl: String,
    ) : TvLanPushEvent

    data class SearchPush(
        val keyword: String,
    ) : TvLanPushEvent
}

/**
 * 嵌入式局域网零打字推送服务（纯 JDK ServerSocket，零外部依赖）：
 * 手机扫描 TV 二维码打开本地配置页，即可一键发送飞牛登录凭据、NAS/M3U/弹幕源地址或搜索关键词。
 */
class TvLanPushServer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val _events = MutableSharedFlow<TvLanPushEvent>(extraBufferCapacity = 12)
    val events: SharedFlow<TvLanPushEvent> = _events.asSharedFlow()

    @Volatile
    var port: Int = 0
        private set

    fun start(): String {
        if (serverSocket != null && !serverSocket!!.isClosed) {
            return buildUrl()
        }
        val socket = runCatching { ServerSocket(PREFERRED_PORT) }
            .getOrElse { ServerSocket(0) }
        serverSocket = socket
        port = socket.localPort
        acceptJob = scope.launch {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch { handleClient(client) }
            }
        }
        return buildUrl()
    }

    fun buildUrl(tab: String = "login"): String {
        val ip = detectLanIp().ifBlank { "127.0.0.1" }
        val p = if (port > 0) port else PREFERRED_PORT
        return "http://$ip:$p/?tab=$tab"
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readUntilHeadersEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty().split(' ')
            val method = reqLine.getOrNull(0).orEmpty().uppercase()
            val rawPath = reqLine.getOrNull(1).orEmpty()
            val path = rawPath.substringBefore('?')

            val contentLength = lines.drop(1)
                .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?.coerceIn(0, 64 * 1024) ?: 0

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
            val bodyStr = bodyBytes.toString(Charsets.UTF_8)

            when {
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeResponse(s, 200, "text/html; charset=utf-8", buildConsoleHtml())
                }
                method == "POST" && path == "/api/login" -> {
                    val obj = runCatching { JSONObject(bodyStr) }.getOrNull()
                    val server = obj?.optString("server").orEmpty().trim()
                    val user = obj?.optString("username").orEmpty().trim()
                    val pass = obj?.optString("password").orEmpty()
                    if (server.isBlank() || user.isBlank()) {
                        writeResponse(s, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"请填写服务器地址与用户名"}""")
                    } else {
                        _events.tryEmit(TvLanPushEvent.FnLogin(server, user, pass))
                        writeResponse(s, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"已推送至电视端，正在自动登录"}""")
                    }
                }
                method == "POST" && path == "/api/config" -> {
                    val obj = runCatching { JSONObject(bodyStr) }.getOrNull()
                    _events.tryEmit(
                        TvLanPushEvent.ConfigPush(
                            nasBaseUrl = obj?.optString("nasBaseUrl").orEmpty().trim(),
                            nasAuthCode = obj?.optString("nasAuthCode").orEmpty().trim(),
                            customM3uUrl = obj?.optString("customM3uUrl").orEmpty().trim(),
                            customDanmuUrl = obj?.optString("customDanmuUrl").orEmpty().trim(),
                        ),
                    )
                    writeResponse(s, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"配置已送达电视端并生效"}""")
                }
                method == "POST" && path == "/api/search" -> {
                    val obj = runCatching { JSONObject(bodyStr) }.getOrNull()
                    val kw = obj?.optString("keyword").orEmpty().trim()
                    if (kw.isBlank()) {
                        writeResponse(s, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"请输入关键词"}""")
                    } else {
                        _events.tryEmit(TvLanPushEvent.SearchPush(kw))
                        writeResponse(s, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"搜索词已发送到电视"}""")
                    }
                }
                else -> {
                    writeResponse(s, 404, "text/plain; charset=utf-8", "Not Found")
                }
            }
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

    private fun writeResponse(socket: Socket, code: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val header = "HTTP/1.1 $code $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        runCatching {
            val out = socket.getOutputStream()
            out.write(header.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    private fun detectLanIp(): String {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching ""
            val candidates = mutableListOf<String>()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            candidates += ip
                        }
                    }
                }
            }
            candidates.firstOrNull().orEmpty()
        }.getOrDefault("")
    }

    private fun buildConsoleHtml(): String = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1" />
<title>AniBox TV 扫码助手</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text","PingFang SC",sans-serif; background:#07090e; color:#f5f7fb; padding:24px 16px 48px; }
  .wrap { max-width:460px; margin:0 auto; }
  h1 { font-size:22px; font-weight:700; margin:0 0 6px; letter-spacing:-0.3px; }
  .sub { font-size:13px; color:#8d99ae; margin:0 0 20px; }
  .tabs { display:flex; gap:8px; background:#111520; padding:5px; border-radius:999px; border:1px solid rgba(255,255,255,0.1); margin-bottom:20px; }
  .tab { flex:1; border:0; background:transparent; color:#b3bdce; font-size:14px; font-weight:600; padding:10px 0; border-radius:999px; cursor:pointer; }
  .tab.on { background:#f5f7fb; color:#0b0e14; }
  .card { background:#111520; border:1px solid rgba(255,255,255,0.1); border-radius:20px; padding:20px; display:none; }
  .card.on { display:block; }
  label { display:block; font-size:13px; color:#b3bdce; margin:12px 0 6px; }
  input { width:100%; box-sizing:border-box; padding:12px 14px; border-radius:12px; border:1px solid rgba(255,255,255,0.14); background:#0a0d14; color:#fff; font-size:15px; outline:none; }
  input:focus { border-color:#6b93ff; }
  button.btn { width:100%; margin-top:18px; padding:13px; border:0; border-radius:999px; background:#f5f7fb; color:#0b0e14; font-size:15px; font-weight:700; cursor:pointer; }
  .msg { margin-top:14px; font-size:13px; min-height:20px; color:#6b93ff; text-align:center; }
</style>
</head>
<body>
<div class="wrap">
  <h1>AniBox TV 手机助手</h1>
  <p class="sub">在同一局域网内直接向电视端推送登录、直播源与搜索词</p>
  <div class="tabs">
    <button class="tab" id="t-login" onclick="sw('login')">飞牛登录</button>
    <button class="tab" id="t-search" onclick="sw('search')">远程搜片</button>
    <button class="tab" id="t-config" onclick="sw('config')">直播与弹幕</button>
  </div>
  <div class="card" id="p-login">
    <label>飞牛服务器地址</label>
    <input id="l-srv" placeholder="http://192.168.x.x:5666 或公网地址" />
    <label>用户名</label>
    <input id="l-usr" placeholder="飞牛账号用户名" />
    <label>密码</label>
    <input id="l-pwd" type="password" placeholder="密码" />
    <button class="btn" onclick="sendLogin()">发送到电视并登录</button>
  </div>
  <div class="card" id="p-search">
    <label>影片或番剧名称</label>
    <input id="s-kw" placeholder="输入片名，例如：葬送的芙莉莲" />
    <button class="btn" onclick="sendSearch()">发送到电视搜索</button>
  </div>
  <div class="card" id="p-config">
    <label>自定义 IPTV 订阅地址（M3U / M3U8）</label>
    <input id="c-m3u" placeholder="http://.../iptv.m3u" />
    <label>AniBox NAS 增强服务地址（可选）</label>
    <input id="c-nas" placeholder="http://192.168.x.x:8096" />
    <label>NAS 授权码 ABK1_（可选）</label>
    <input id="c-code" placeholder="ABK1_..." />
    <label>自建弹幕服务地址（可选）</label>
    <input id="c-dm" placeholder="http://.../danmu-api" />
    <button class="btn" onclick="sendConfig()">同步到电视端</button>
  </div>
  <div class="msg" id="msg"></div>
</div>
<script>
function sw(k){
  ['login','search','config'].forEach(function(id){
    document.getElementById('t-'+id).className='tab'+(id===k?' on':'');
    document.getElementById('p-'+id).className='card'+(id===k?' on':'');
  });
}
var q=new URLSearchParams(location.search).get('tab')||'login';
sw(['login','search','config'].indexOf(q)>=0?q:'login');
async function post(url,data){
  var m=document.getElementById('msg');
  m.textContent='正在发送...';
  try{
    var r=await fetch(url,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(data)});
    var j=await r.json();
    m.textContent=j.msg||(j.ok?'发送成功':'发送失败');
  }catch(e){ m.textContent='连接失败，请确认与电视处于同一局域网'; }
}
function sendLogin(){ post('/api/login',{server:document.getElementById('l-srv').value,username:document.getElementById('l-usr').value,password:document.getElementById('l-pwd').value}); }
function sendSearch(){ post('/api/search',{keyword:document.getElementById('s-kw').value}); }
function sendConfig(){ post('/api/config',{customM3uUrl:document.getElementById('c-m3u').value,nasBaseUrl:document.getElementById('c-nas').value,nasAuthCode:document.getElementById('c-code').value,customDanmuUrl:document.getElementById('c-dm').value}); }
</script>
</body>
</html>
    """.trimIndent()

    companion object {
        private const val PREFERRED_PORT = 18666
    }
}
