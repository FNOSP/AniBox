package com.anibox.mobile.tvbox

import android.content.Context
import android.os.Build
import com.anibox.core.network.TvboxEpisode
import com.anibox.core.network.TvboxResolvedPlay
import com.anibox.core.network.TvboxRoad
import com.anibox.core.network.TvboxSearchItem
import com.anibox.core.network.TvboxVodSource
import com.github.catvod.crawler.Spider
import dalvik.system.DexClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Android 原生 TVBox CSP 插件运行时：
 * - 下载并只读缓存 spider.jar（兼容 Android 14+ 只读 DEX 策略）；
 * - 自动解压 JAR 内对应 ABI 的 native .so；
 * - 通过 DexClassLoader 加载并缓存 Spider 实例，执行 searchContent / detailContent / playerContent。
 */
class AndroidCspSpiderRuntime(context: Context) {
    private val appContext = context.applicationContext
    private val jarCacheDir = File(appContext.codeCacheDir, "tvbox_jars").apply { mkdirs() }
    private val optCacheDir = File(appContext.codeCacheDir, "tvbox_opt").apply { mkdirs() }
    private val libCacheDir = File(appContext.codeCacheDir, "tvbox_libs").apply { mkdirs() }

    private val classLoaders = ConcurrentHashMap<String, DexClassLoader>()
    private val spiderCache = ConcurrentHashMap<String, Spider>()
    private val jarLocks = ConcurrentHashMap<String, Any>()

    private val http: OkHttpClient = buildHttpClient()

    suspend fun search(source: TvboxVodSource, keyword: String): List<TvboxSearchItem> =
        withContext(Dispatchers.IO) {
            val spider = getOrCreateSpider(source)
            val rawJson = spider.searchContent(keyword, false).trim()
            if (rawJson.isBlank()) return@withContext emptyList()
            val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return@withContext emptyList()
            val list = root.optJSONArray("list") ?: JSONArray()
            buildList {
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    val vodId = o.optString("vod_id", "").trim()
                    val vodName = o.optString("vod_name", "").trim()
                    if (vodId.isEmpty() || vodName.isEmpty()) continue
                    add(
                        TvboxSearchItem(
                            sourceId = source.id,
                            sourceName = source.name,
                            kind = source.kind,
                            vodId = vodId,
                            title = vodName,
                            remarks = o.optString("vod_remarks", "").trim(),
                            pic = o.optString("vod_pic", "").trim(),
                        ),
                    )
                    if (size >= 20) break
                }
            }
        }

    suspend fun fetchRoads(source: TvboxVodSource, vodId: String): Result<List<TvboxRoad>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val spider = getOrCreateSpider(source)
                val rawJson = spider.detailContent(listOf(vodId)).trim()
                val root = JSONObject(rawJson)
                val first = root.optJSONArray("list")?.optJSONObject(0)
                    ?: throw IllegalStateException("未获取到该影片详情")
                val playFrom = first.optString("vod_play_from", "")
                val playUrl = first.optString("vod_play_url", "")
                val fromParts = playFrom.split("$$$").map { it.trim() }
                val urlParts = playUrl.split("$$$").map { it.trim() }
                val roads = mutableListOf<TvboxRoad>()
                urlParts.forEachIndexed { idx, group ->
                    if (group.isBlank()) return@forEachIndexed
                    val flag = fromParts.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "线路 ${idx + 1}"
                    val eps = group.split('#').map { it.trim() }.filter { it.isNotEmpty() }
                        .mapIndexedNotNull { epIdx, entry ->
                            val d = entry.indexOf('$')
                            val (epName, rawId) = if (d > 0) {
                                entry.substring(0, d).trim() to entry.substring(d + 1).trim()
                            } else {
                                "第 ${epIdx + 1} 集" to entry
                            }
                            if (rawId.isBlank()) return@mapIndexedNotNull null
                            TvboxEpisode(
                                name = epName.ifBlank { "第 ${epIdx + 1} 集" },
                                url = encodeCspPlayRef(flag, rawId),
                            )
                        }
                    if (eps.isNotEmpty()) {
                        roads += TvboxRoad(name = flag, episodes = eps)
                    }
                }
                if (roads.isEmpty()) throw IllegalStateException("未解析到有效选集")
                roads
            }
        }

    suspend fun resolvePlayUrl(
        source: TvboxVodSource,
        episodeUrl: String,
    ): Result<TvboxResolvedPlay> = withContext(Dispatchers.IO) {
        runCatching {
            val (flag, playId) = decodeCspPlayRef(episodeUrl)
            val spider = getOrCreateSpider(source)
            val rawJson = spider.playerContent(flag, playId, emptyList()).trim()
            if (rawJson.isBlank()) throw IllegalStateException("插件未返回播放信息")
            val obj = JSONObject(rawJson)
            val urlField = obj.opt("url")
            val resolvedUrl = when (urlField) {
                is String -> urlField.trim()
                is JSONArray -> {
                    // 部分插件返回 ["画质", "http://...", ...] 成对数组
                    var picked = ""
                    for (i in 0 until urlField.length()) {
                        val candidate = urlField.optString(i, "").trim()
                        if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) {
                            picked = candidate
                            break
                        }
                    }
                    picked
                }
                else -> ""
            }
            if (resolvedUrl.isBlank()) {
                throw IllegalStateException("该源未解析出有效播放地址，请切换其他源")
            }
            val lowResolved = resolvedUrl.lowercase()
            if (lowResolved.contains("://127.0.0.1") ||
                lowResolved.contains("://localhost") ||
                lowResolved.startsWith("magnet:") ||
                lowResolved.startsWith("thunder:") ||
                lowResolved.startsWith("ed2k:") ||
                lowResolved.startsWith("jianpian:")
            ) {
                throw IllegalStateException("该源需要网盘登录或本地代理，请切换其他可用源")
            }

            var ua = obj.optString("ua", "").trim()
            var referer = obj.optString("referer", "").trim()
            val headerVal = obj.opt("header")
            val headerObj = when (headerVal) {
                is JSONObject -> headerVal
                is String -> runCatching { JSONObject(headerVal) }.getOrNull()
                else -> null
            }
            if (headerObj != null) {
                if (ua.isBlank()) {
                    ua = headerObj.optString("User-Agent", "").ifBlank { headerObj.optString("user-agent", "") }
                }
                if (referer.isBlank()) {
                    referer = headerObj.optString("Referer", "").ifBlank { headerObj.optString("referer", "") }
                }
            }
            TvboxResolvedPlay(
                url = resolvedUrl,
                referer = referer.ifBlank { source.referer },
                userAgent = ua,
            )
        }
    }

    private fun getOrCreateSpider(source: TvboxVodSource): Spider {
        val jarUrl = normalizeJarUrl(source.jar)
        require(jarUrl.isNotBlank()) { "缺少 spider.jar 地址" }
        val cacheKey = "$jarUrl|${source.api}|${source.ext}"
        spiderCache[cacheKey]?.let { return it }

        val loader = getOrLoadClassLoader(jarUrl)
        val rawClassName = source.api.trim().removePrefix("csp_").removePrefix("CSP_")
        val fullClassName = if (rawClassName.contains('.')) {
            rawClassName
        } else {
            "com.github.catvod.spider.$rawClassName"
        }

        val clazz = loader.loadClass(fullClassName)
        val instance = clazz.getDeclaredConstructor().newInstance() as? Spider
            ?: throw IllegalStateException("类 $fullClassName 未继承 Spider")
        if (source.ext.isNotBlank()) {
            instance.init(appContext, source.ext)
        } else {
            instance.init(appContext)
        }
        spiderCache[cacheKey] = instance
        return instance
    }

    private fun normalizeJarUrl(raw: String): String {
        val cleaned = raw.trim().substringBefore(";md5;").substringBefore(';').trim()
        return cleaned
    }

    private fun getOrLoadClassLoader(rawJarUrl: String): DexClassLoader {
        val jarUrl = normalizeJarUrl(rawJarUrl)
        classLoaders[jarUrl]?.let { return it }
        val lock = jarLocks.computeIfAbsent(jarUrl) { Any() }
        synchronized(lock) {
            classLoaders[jarUrl]?.let { return it }
            val key = sha1Hex(jarUrl)
            val jarFile = File(jarCacheDir, "$key.jar")
            val nativeDir = File(libCacheDir, key).apply { mkdirs() }
            if (!jarFile.exists() || jarFile.length() < 1024L) {
                downloadJar(jarUrl, jarFile)
                extractNativeLibs(jarFile, nativeDir)
            }
            // Android 14+ 强制要求动态加载的 dex/jar 文件必须是只读权限
            jarFile.setWritable(false, false)
            jarFile.setReadable(true, false)

            val loader = DexClassLoader(
                jarFile.absolutePath,
                optCacheDir.absolutePath,
                nativeDir.absolutePath,
                appContext.classLoader,
            )
            // 先安装第三方插件 Toast 过滤守卫，再调用 spider.jar 的全局 Init.init(Context)
            SpiderDialogGuard.installToastFilter()
            runCatching {
                val initCls = loader.loadClass("com.github.catvod.spider.Init")
                val initMethod = initCls.getMethod("init", Context::class.java)
                initMethod.invoke(null, appContext)
            }
            SpiderDialogGuard.scheduleShortSweep()
            classLoaders[jarUrl] = loader
            return loader
        }
    }

    private fun downloadJar(url: String, target: File) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "okhttp/3.12.0")
            .get()
            .build()
        val bytes = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("下载插件包失败：HTTP ${resp.code}")
            resp.body?.bytes() ?: throw IllegalStateException("插件包内容为空")
        }
        // 部分伪装图片后缀的 spider.jar 可能在文件头有几字节伪装，定位 ZIP 魔数 PK\x03\x04
        val pkOffset = findZipHeaderOffset(bytes)
        if (pkOffset < 0) {
            throw IllegalStateException("插件包不是有效的 Android DEX JAR 格式")
        }
        val tmp = File(target.parentFile, "${target.name}.tmp")
        if (tmp.exists()) tmp.delete()
        tmp.outputStream().use { out ->
            out.write(bytes, pkOffset, bytes.size - pkOffset)
        }
        if (target.exists()) {
            target.setWritable(true, false)
            target.delete()
        }
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun extractNativeLibs(jarFile: File, targetDir: File) {
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        runCatching {
            ZipInputStream(jarFile.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (!entry.isDirectory && name.startsWith("lib/") && name.endsWith(".so")) {
                        val parts = name.split('/')
                        if (parts.size >= 3) {
                            val abi = parts[1]
                            val soName = parts.last()
                            if (abi in supportedAbis) {
                                val outFile = File(targetDir, soName)
                                if (!outFile.exists()) {
                                    outFile.outputStream().use { zis.copyTo(it) }
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
        }
    }

    private fun findZipHeaderOffset(bytes: ByteArray): Int {
        val maxScan = minOf(bytes.size - 4, 65536)
        for (i in 0..maxScan) {
            if (bytes[i] == 0x50.toByte() &&
                bytes[i + 1] == 0x4B.toByte() &&
                bytes[i + 2] == 0x03.toByte() &&
                bytes[i + 3] == 0x04.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    private fun encodeCspPlayRef(flag: String, id: String): String {
        val enc = URLEncoder.encode(flag, "UTF-8")
        return "$CSP_PLAY_PREFIX$enc/$id"
    }

    private fun decodeCspPlayRef(raw: String): Pair<String, String> {
        val rest = raw.removePrefix(CSP_PLAY_PREFIX)
        val slash = rest.indexOf('/')
        if (slash < 0) return "" to raw
        val encFlag = rest.substring(0, slash)
        val playId = rest.substring(slash + 1)
        val flag = runCatching { URLDecoder.decode(encFlag, "UTF-8") }.getOrDefault(encFlag)
        return flag to playId
    }

    private fun sha1Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildHttpClient(): OkHttpClient {
        val trustAll = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
        return OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    companion object {
        private const val CSP_PLAY_PREFIX = "cspplay://"
    }
}
