package com.anibox.mobile.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Environment
import com.anibox.core.model.DanmakuItem
import com.anibox.core.model.DanmakuMode
import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnSession
import com.anibox.core.network.DandanplayClient
import com.anibox.core.network.FnMediaRepository
import com.anibox.mobile.BuildConfig
import com.anibox.mobile.device.AniBoxHaptics
import com.anibox.mobile.device.HapticEvent
import com.anibox.mobile.ui.profile.DanmakuSourceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.anibox.core.network.SharedHttpClient
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 剧集离线缓存管理器：
 * - 支持多选批量缓存 NAS 剧集、断点续传、并发数限制（1/2/3）与仅 Wi-Fi 缓存保护；
 * - 缓存视频时同步拉取并落盘该集弹幕 JSON，实现断网离线播放依然带完整弹幕。
 */
object OfflineCacheManager {

    private const val PREFS_NAME = "anibox_offline_cache_prefs"
    private const val MANIFEST_FILE = "manifest.json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient: OkHttpClient = SharedHttpClient.newInsecureBuilder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _tasks = MutableStateFlow<List<OfflineCacheTask>>(emptyList())
    val tasks: StateFlow<List<OfflineCacheTask>> = _tasks.asStateFlow()

    private val _settings = MutableStateFlow(OfflineCacheSettings())
    val settings: StateFlow<OfflineCacheSettings> = _settings.asStateFlow()

    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val manifestLock = Any()
    @Volatile
    private var initialized = false
    @Volatile
    private var lastSession: FnSession? = null
    @Volatile
    private var lastRepository: FnMediaRepository? = null

    suspend fun ensureInitializedAsync(context: Context) {
        if (initialized) return
        withContext(Dispatchers.IO) {
            ensureInitialized(context)
        }
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _settings.value = OfflineCacheSettings(
                wifiOnly = prefs.getBoolean("wifi_only", true),
                maxConcurrent = prefs.getInt("max_concurrent", 2).coerceIn(1, 3),
            )
            _tasks.value = loadManifest(appCtx)
            initialized = true
        }
    }

    fun updateSettings(context: Context, next: OfflineCacheSettings) {
        ensureInitialized(context)
        val clamped = next.copy(maxConcurrent = next.maxConcurrent.coerceIn(1, 3))
        _settings.value = clamped
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean("wifi_only", clamped.wifiOnly)
            .putInt("max_concurrent", clamped.maxConcurrent)
            .apply()
        scheduleNext(context.applicationContext)
    }

    fun enqueueEpisodes(
        context: Context,
        session: FnSession,
        repository: FnMediaRepository,
        seriesTitle: String,
        episodes: List<FnEpisode>,
        posterPath: String?,
    ): Int {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        lastSession = session
        lastRepository = repository

        val existing = _tasks.value.associateBy { it.guid }.toMutableMap()
        var addedCount = 0
        val dir = resolveStorageDir(appCtx)

        episodes.forEach { ep ->
            val old = existing[ep.guid]
            if (old != null && (old.status == OfflineDownloadStatus.COMPLETED || old.status == OfflineDownloadStatus.DOWNLOADING || old.status == OfflineDownloadStatus.QUEUED)) {
                return@forEach
            }
            val safeId = sanitizeId(ep.guid)
            val videoFile = File(dir, "$safeId.mp4")
            val dmFile = File(dir, "$safeId.danmaku.json")
            existing[ep.guid] = OfflineCacheTask(
                guid = ep.guid,
                seriesTitle = seriesTitle,
                episodeTitle = ep.title,
                seasonNumber = ep.seasonNumber.coerceAtLeast(1),
                episodeNumber = ep.episodeNumber.coerceAtLeast(1),
                posterPath = ep.stillPath ?: posterPath,
                localVideoPath = videoFile.absolutePath,
                localDanmakuPath = dmFile.absolutePath,
                status = OfflineDownloadStatus.QUEUED,
                createdAtMs = System.currentTimeMillis() + addedCount,
            )
            addedCount++
        }

        val updated = existing.values.sortedByDescending { it.createdAtMs }
        _tasks.value = updated
        persistManifest(appCtx, updated)
        scheduleNext(appCtx)
        return addedCount
    }

    fun pauseTask(context: Context, guid: String) {
        ensureInitialized(context)
        activeCalls.remove(guid)?.cancel()
        runningJobs.remove(guid)?.cancel()
        mutateTask(context.applicationContext, guid) {
            it.copy(
                status = OfflineDownloadStatus.PAUSED,
                speedBytesPerSec = 0L,
                error = "",
            )
        }
        scheduleNext(context.applicationContext)
    }

    fun resumeTask(
        context: Context,
        session: FnSession?,
        repository: FnMediaRepository?,
        guid: String,
    ) {
        ensureInitialized(context)
        if (session != null) lastSession = session
        if (repository != null) lastRepository = repository
        mutateTask(context.applicationContext, guid) {
            if (it.status == OfflineDownloadStatus.COMPLETED) it
            else it.copy(status = OfflineDownloadStatus.QUEUED, error = "")
        }
        scheduleNext(context.applicationContext)
    }

    fun deleteTask(context: Context, guid: String) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        activeCalls.remove(guid)?.cancel()
        runningJobs.remove(guid)?.cancel()
        val target = _tasks.value.firstOrNull { it.guid == guid }
        if (target != null) {
            runCatching { File(target.localVideoPath).delete() }
            runCatching { File("${target.localVideoPath}.part").delete() }
            runCatching { File(target.localDanmakuPath).delete() }
        }
        var snapshot: List<OfflineCacheTask> = emptyList()
        _tasks.update { list ->
            list.filterNot { it.guid == guid }.also { snapshot = it }
        }
        persistManifest(appCtx, snapshot)
        scheduleNext(appCtx)
    }

    fun clearAll(context: Context) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        activeCalls.values.forEach { it.cancel() }
        activeCalls.clear()
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
        _tasks.value.forEach { task ->
            runCatching { File(task.localVideoPath).delete() }
            runCatching { File("${task.localVideoPath}.part").delete() }
            runCatching { File(task.localDanmakuPath).delete() }
        }
        _tasks.value = emptyList()
        persistManifest(appCtx, emptyList())
    }

    /**
     * 根据本地视频路径匹配同任务打包的离线弹幕文件路径（供离线播放自动加载）。
     */
    fun findOfflineDanmakuPath(context: Context, videoUrlOrPath: String): String? {
        ensureInitialized(context)
        val clean = videoUrlOrPath.removePrefix("file://")
        val task = _tasks.value.firstOrNull {
            it.localVideoPath == clean || it.localVideoPath == videoUrlOrPath
        }
        val dmPath = task?.localDanmakuPath?.takeIf { it.isNotBlank() && File(it).isFile }
        if (dmPath != null) return dmPath
        val sibling = File(clean.removeSuffix(".mp4") + ".danmaku.json")
        return sibling.takeIf { it.isFile }?.absolutePath
    }

    suspend fun loadOfflineDanmaku(danmakuPath: String): List<DanmakuItem> = withContext(Dispatchers.IO) {
        val file = File(danmakuPath)
        if (!file.isFile) return@withContext emptyList()
        runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val mode = when (obj.optInt("m", 0)) {
                        1 -> DanmakuMode.TOP
                        2 -> DanmakuMode.BOTTOM
                        else -> DanmakuMode.SCROLL
                    }
                    add(
                        DanmakuItem(
                            timeSec = obj.optDouble("t", 0.0),
                            text = obj.optString("x", ""),
                            colorRgb = obj.optInt("c", 0xFFFFFF),
                            mode = mode,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun totalCachedBytes(): Long = _tasks.value.sumOf { task ->
        val f = File(task.localVideoPath)
        val part = File("${task.localVideoPath}.part")
        val dm = File(task.localDanmakuPath)
        (if (f.isFile) f.length() else 0L) +
            (if (part.isFile) part.length() else 0L) +
            (if (dm.isFile) dm.length() else 0L)
    }

    private fun scheduleNext(appCtx: Context) {
        val cfg = _settings.value
        val activeCount = runningJobs.size
        if (activeCount >= cfg.maxConcurrent) return

        val queued = _tasks.value.filter { it.status == OfflineDownloadStatus.QUEUED }
        val slots = (cfg.maxConcurrent - activeCount).coerceAtLeast(0)
        queued.take(slots).forEach { task ->
            if (runningJobs.containsKey(task.guid)) return@forEach
            val job = scope.launch {
                runDownloadTask(appCtx, task.guid)
            }
            runningJobs[task.guid] = job
            job.invokeOnCompletion {
                runningJobs.remove(task.guid)
                if (runningJobs.isEmpty()) {
                    OfflineDownloadService.stop(appCtx)
                }
                scheduleNext(appCtx)
            }
        }
    }

    private suspend fun runDownloadTask(appCtx: Context, guid: String) {
        val task = _tasks.value.firstOrNull { it.guid == guid } ?: return
        if (_settings.value.wifiOnly && !isOnWifi(appCtx)) {
            mutateTask(appCtx, guid) {
                it.copy(
                    status = OfflineDownloadStatus.PAUSED,
                    speedBytesPerSec = 0L,
                    error = "当前非 Wi-Fi，已暂停（可在设置中关闭仅 Wi-Fi 缓存）",
                )
            }
            return
        }

        val session = lastSession
        val repo = lastRepository
        if (session == null || repo == null) {
            mutateTask(appCtx, guid) {
                it.copy(
                    status = OfflineDownloadStatus.FAILED,
                    speedBytesPerSec = 0L,
                    error = "未连接飞牛 NAS，请登录后重试",
                )
            }
            return
        }

        mutateTask(appCtx, guid) {
            it.copy(status = OfflineDownloadStatus.DOWNLOADING, error = "")
        }

        try {
            // 1. 后台并行打包该集离线弹幕（失败不阻塞视频缓存）
            val danmakuJob = scope.launch {
                val count = fetchAndSaveOfflineDanmaku(appCtx, task)
                if (count > 0) {
                    mutateTask(appCtx, guid) { it.copy(danmakuCount = count) }
                }
            }

            // 2. 解析飞牛 NAS 直链与鉴权头
            val playInfo = repo.fetchPlayInfo(session, guid).getOrThrow()
            if (playInfo.isLive || playInfo.streamUrl.isBlank()) {
                throw IllegalStateException("该条目不支持离线缓存")
            }

            val finalFile = File(task.localVideoPath).apply { parentFile?.mkdirs() }
            val partFile = File("${task.localVideoPath}.part")
            val existingBytes = if (partFile.isFile) partFile.length() else 0L

            OfflineDownloadService.updateProgress(
                context = appCtx,
                title = task.displayName,
                progress = (task.progressFraction * 100f).toInt(),
                activeCount = runningJobs.size.coerceAtLeast(1),
                speedText = "",
            )

            if (HlsOfflineDownloader.isHlsUrl(playInfo.streamUrl)) {
                HlsOfflineDownloader.downloadAndMerge(
                    client = httpClient,
                    playlistUrl = playInfo.streamUrl,
                    headers = playInfo.headers,
                    outputPartFile = partFile,
                ) { downloaded, estTotal, speed ->
                    mutateTask(appCtx, guid, persist = false) {
                        it.copy(
                            downloadedBytes = downloaded,
                            totalBytes = estTotal,
                            speedBytesPerSec = speed,
                        )
                    }
                    val pct = if (estTotal > 0L) ((downloaded * 100L) / estTotal).toInt() else 0
                    OfflineDownloadService.updateProgress(
                        context = appCtx,
                        title = task.displayName,
                        progress = pct,
                        activeCount = runningJobs.size.coerceAtLeast(1),
                        speedText = if (speed > 0L) "${formatCacheBytes(speed)}/s" else "",
                    )
                }
            } else {
                val reqBuilder = Request.Builder().url(playInfo.streamUrl)
                playInfo.headers.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
                }
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                val call = httpClient.newCall(reqBuilder.build())
                activeCalls[guid] = call
                try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IllegalStateException("下载请求失败 HTTP ${resp.code}")
                    }
                    val contentType = resp.header("Content-Type")
                    if (HlsOfflineDownloader.isHlsUrl(playInfo.streamUrl, contentType)) {
                        resp.close()
                        HlsOfflineDownloader.downloadAndMerge(
                            client = httpClient,
                            playlistUrl = playInfo.streamUrl,
                            headers = playInfo.headers,
                            outputPartFile = partFile,
                        ) { downloaded, estTotal, speed ->
                            mutateTask(appCtx, guid, persist = false) {
                                it.copy(
                                    downloadedBytes = downloaded,
                                    totalBytes = estTotal,
                                    speedBytesPerSec = speed,
                                )
                            }
                        }
                    } else {
                        val isResume = resp.code == 206 && existingBytes > 0L
                        val body = resp.body ?: throw IllegalStateException("空响应体")
                        val contentLen = body.contentLength()
                        val totalLen = when {
                            isResume && contentLen > 0L -> existingBytes + contentLen
                            contentLen > 0L -> contentLen
                            else -> task.totalBytes
                        }

                        var downloaded = if (isResume) existingBytes else 0L
                        var lastReportMs = System.currentTimeMillis()
                        var lastReportBytes = downloaded

                        FileOutputStream(partFile, isResume).use { out ->
                            val buf = ByteArray(64 * 1024)
                            val input = body.byteStream()
                            while (true) {
                                kotlin.coroutines.coroutineContext.ensureActive()
                                val read = input.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 280L) {
                                    val dt = (now - lastReportMs).coerceAtLeast(1L)
                                    val speed = ((downloaded - lastReportBytes) * 1000L) / dt
                                    lastReportMs = now
                                    lastReportBytes = downloaded
                                    val totalClamped = totalLen.coerceAtLeast(downloaded)
                                    mutateTask(appCtx, guid, persist = false) {
                                        it.copy(
                                            downloadedBytes = downloaded,
                                            totalBytes = totalClamped,
                                            speedBytesPerSec = speed.coerceAtLeast(0L),
                                        )
                                    }
                                    val pct = if (totalClamped > 0L) ((downloaded * 100L) / totalClamped).toInt() else 0
                                    OfflineDownloadService.updateProgress(
                                        context = appCtx,
                                        title = task.displayName,
                                        progress = pct,
                                        activeCount = runningJobs.size.coerceAtLeast(1),
                                        speedText = if (speed > 0L) "${formatCacheBytes(speed)}/s" else "",
                                    )
                                }
                            }
                            out.flush()
                        }
                    }
                }
                } finally {
                    activeCalls.remove(guid, call)
                }
            }

            // 落盘前校验文件头与完整性，防止缓存到错误页或截断文件
            when (val validation = MediaPayloadValidator.validate(partFile)) {
                is MediaPayloadValidator.ValidationResult.Invalid -> {
                    runCatching { partFile.delete() }
                    throw IllegalStateException(validation.reason)
                }
                MediaPayloadValidator.ValidationResult.Valid -> Unit
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }

            danmakuJob.join()
            mutateTask(appCtx, guid, persist = true) {
                it.copy(
                    downloadedBytes = finalFile.length(),
                    totalBytes = finalFile.length(),
                    speedBytesPerSec = 0L,
                    status = OfflineDownloadStatus.COMPLETED,
                    error = "",
                )
            }
            OfflineDownloadService.notifyComplete(appCtx, task.displayName, success = true)
            AniBoxHaptics.trigger(appCtx, HapticEvent.DOWNLOAD_COMPLETE)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val errMsg = t.message?.take(60) ?: "缓存失败"
            mutateTask(appCtx, guid, persist = true) {
                it.copy(
                    status = OfflineDownloadStatus.FAILED,
                    speedBytesPerSec = 0L,
                    error = errMsg,
                )
            }
            OfflineDownloadService.notifyComplete(appCtx, task.displayName, success = false, detail = errMsg)
        }
    }

    private suspend fun fetchAndSaveOfflineDanmaku(appCtx: Context, task: OfflineCacheTask): Int {
        return runCatching {
            val srcCfg = DanmakuSourceStore(appCtx).load()
            val useCustom = srcCfg.useCustomDandanplay
            val client = DandanplayClient(
                appId = if (useCustom && srcCfg.customDandanAppId.isNotBlank()) srcCfg.customDandanAppId else BuildConfig.DANDANPLAY_APP_ID,
                appSecret = if (useCustom && srcCfg.customDandanAppSecret.isNotBlank()) srcCfg.customDandanAppSecret else BuildConfig.DANDANPLAY_APP_SECRET,
                baseUrl = if (useCustom && srcCfg.customDandanBaseUrl.isNotBlank()) srcCfg.customDandanBaseUrl else "https://api.dandanplay.net",
            )
            val result = client.fetchDanmakuForEpisode(
                seriesTitle = task.seriesTitle,
                episodeNumber = task.episodeNumber,
                seasonNumber = task.seasonNumber,
            )
            if (result.items.isEmpty()) return 0
            val arr = JSONArray()
            result.items.forEach { item ->
                val obj = JSONObject()
                obj.put("t", item.timeSec)
                obj.put("x", item.text)
                obj.put("c", item.colorRgb)
                obj.put(
                    "m",
                    when (item.mode) {
                        DanmakuMode.TOP -> 1
                        DanmakuMode.BOTTOM -> 2
                        DanmakuMode.SCROLL -> 0
                    },
                )
                arr.put(obj)
            }
            val file = File(task.localDanmakuPath).apply { parentFile?.mkdirs() }
            file.writeText(arr.toString(), Charsets.UTF_8)
            result.items.size
        }.getOrDefault(0)
    }

    private fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun resolveStorageDir(appCtx: Context): File {
        val base = appCtx.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: appCtx.filesDir
        return File(base, "anibox_offline").apply { mkdirs() }
    }

    private fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(64).ifBlank { "ep_${raw.hashCode()}" }

    private fun mutateTask(
        appCtx: Context,
        guid: String,
        persist: Boolean = true,
        transform: (OfflineCacheTask) -> OfflineCacheTask,
    ) {
        var snapshot: List<OfflineCacheTask> = emptyList()
        _tasks.update { list ->
            list.map { if (it.guid == guid) transform(it) else it }.also { snapshot = it }
        }
        if (persist) persistManifest(appCtx, snapshot)
    }

    private fun persistManifest(appCtx: Context, list: List<OfflineCacheTask>) {
        synchronized(manifestLock) {
            runCatching {
                val dir = File(appCtx.filesDir, "offline_cache").apply { mkdirs() }
                val arr = JSONArray()
                list.forEach { t ->
                    val obj = JSONObject()
                    obj.put("guid", t.guid)
                    obj.put("seriesTitle", t.seriesTitle)
                    obj.put("episodeTitle", t.episodeTitle)
                    obj.put("seasonNumber", t.seasonNumber)
                    obj.put("episodeNumber", t.episodeNumber)
                    obj.put("posterPath", t.posterPath ?: "")
                    obj.put("localVideoPath", t.localVideoPath)
                    obj.put("localDanmakuPath", t.localDanmakuPath)
                    obj.put("danmakuCount", t.danmakuCount)
                    obj.put("downloadedBytes", t.downloadedBytes)
                    obj.put("totalBytes", t.totalBytes)
                    obj.put("status", t.status.name)
                    obj.put("error", t.error)
                    obj.put("createdAtMs", t.createdAtMs)
                    arr.put(obj)
                }
                val target = File(dir, MANIFEST_FILE)
                val tmp = File(dir, "$MANIFEST_FILE.tmp")
                tmp.writeText(arr.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(target)) {
                    target.writeText(arr.toString(), Charsets.UTF_8)
                    tmp.delete()
                }
            }
        }
    }

    private fun loadManifest(appCtx: Context): List<OfflineCacheTask> {
        val file = File(File(appCtx.filesDir, "offline_cache"), MANIFEST_FILE)
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawStatus = runCatching {
                        OfflineDownloadStatus.valueOf(obj.optString("status", "PAUSED"))
                    }.getOrDefault(OfflineDownloadStatus.PAUSED)
                    val restoredStatus = if (rawStatus == OfflineDownloadStatus.DOWNLOADING || rawStatus == OfflineDownloadStatus.QUEUED) {
                        OfflineDownloadStatus.PAUSED
                    } else {
                        rawStatus
                    }
                    val videoPath = obj.optString("localVideoPath", "")
                    val validCompleted = restoredStatus == OfflineDownloadStatus.COMPLETED && File(videoPath).isFile
                    add(
                        OfflineCacheTask(
                            guid = obj.optString("guid", ""),
                            seriesTitle = obj.optString("seriesTitle", ""),
                            episodeTitle = obj.optString("episodeTitle", ""),
                            seasonNumber = obj.optInt("seasonNumber", 1),
                            episodeNumber = obj.optInt("episodeNumber", 1),
                            posterPath = obj.optString("posterPath", "").takeIf { it.isNotBlank() },
                            localVideoPath = videoPath,
                            localDanmakuPath = obj.optString("localDanmakuPath", ""),
                            danmakuCount = obj.optInt("danmakuCount", 0),
                            downloadedBytes = obj.optLong("downloadedBytes", 0L),
                            totalBytes = obj.optLong("totalBytes", 0L),
                            status = if (restoredStatus == OfflineDownloadStatus.COMPLETED && !validCompleted) OfflineDownloadStatus.FAILED else restoredStatus,
                            error = if (restoredStatus == OfflineDownloadStatus.COMPLETED && !validCompleted) "本地缓存文件已丢失" else obj.optString("error", ""),
                            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                        )
                    )
                }
            }.filter { it.guid.isNotBlank() }
        }.getOrDefault(emptyList())
    }
}
