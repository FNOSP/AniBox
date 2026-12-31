package com.anibox.tv.diagnostics

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import com.anibox.core.model.FnSession
import com.anibox.core.network.SharedHttpClient
import com.anibox.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TvProbeEndpoint(
    val name: String,
    val url: String,
)

data class TvProbeResult(
    val name: String,
    val ok: Boolean,
    val code: Int,
    val latencyMs: Long,
    val note: String,
)

data class TvVideoFormatSample(
    val title: String,
    val badge: String,
    val desc: String,
    val url: String,
)

/**
 * TV 端硬件能力、解码器、主流视音频格式基准流与全链路网络探活检验器（完整移植自手机端 DiagnosticsLabDialog 并增强电视刷新率/HDR 检视）：
 * - 最近一次网络探活结果会自动缓存，一键扫码上报日志时一并写入诊断报告，方便远程定位网络与解码故障。
 */
object TvDeviceCapabilityInspector {
    @Volatile
    private var cachedProbeResults: List<TvProbeResult> = emptyList()

    val formatTestSamples: List<TvVideoFormatSample> = listOf(
        TvVideoFormatSample(
            title = "Dolby Vision 杜比视界 (HLS)",
            badge = "DV",
            desc = "检验杜比视界 Profile 5/8 与 16bit FBO 色调映射",
            url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8",
        ),
        TvVideoFormatSample(
            title = "Dolby Digital Plus (E-AC-3 5.1)",
            badge = "EAC3",
            desc = "检验多声道环绕音轨解码与 HDMI 源码透传",
            url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_adv_example_hevc/master.m3u8",
        ),
        TvVideoFormatSample(
            title = "DTS / AC-3 5.1 环绕音效",
            badge = "DTS",
            desc = "检验 libmpv FFmpeg 原生环绕声解码输出",
            url = "https://media.w3.org/2010/05/sintel/trailer.mp4",
        ),
        TvVideoFormatSample(
            title = "HDR10 / HEVC 10bit",
            badge = "HDR10",
            desc = "检验 BT.2020 10bit HDR 播放与色调映射",
            url = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8",
        ),
        TvVideoFormatSample(
            title = "4K UHD H.264 / 60fps",
            badge = "4K 60",
            desc = "检验高码率硬解吞吐与 Anime4K 负载表现",
            url = "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
        ),
        TvVideoFormatSample(
            title = "AV1 现代编码",
            badge = "AV1",
            desc = "检验 MediaCodec AV1 硬解或 dav1d 软解回退",
            url = "https://storage.googleapis.com/exoplayer-test-media-1/mp4/frame-counter-one-hour.mp4",
        ),
    )

    fun lastProbeResults(): List<TvProbeResult> = cachedProbeResults

    fun formatLastProbeSummary(): String {
        val list = cachedProbeResults
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { r ->
            if (r.ok) {
                "[OK] ${r.name}: HTTP ${r.code} (${r.latencyMs}ms)"
            } else {
                "[FAIL] ${r.name}: ${r.note} (${r.latencyMs}ms)"
            }
        }
    }

    @Suppress("DEPRECATION")
    fun detectDisplayAndHdrCapabilities(context: Context): String {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            ?: return "无法读取电视显示设备信息"
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display }.getOrNull() ?: wm.defaultDisplay
        } else {
            wm.defaultDisplay
        } ?: return "未检测到主显示输出"

        val modeDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val mode = display.mode
            if (mode != null) {
                String.format(
                    Locale.US,
                    "当前输出：%dx%d @ %.2fHz",
                    mode.physicalWidth,
                    mode.physicalHeight,
                    mode.refreshRate,
                )
            } else {
                String.format(Locale.US, "当前刷新率：%.2fHz", display.refreshRate)
            }
        } else {
            val dm = DisplayMetrics()
            runCatching { display.getRealMetrics(dm) }
            if (dm.widthPixels > 0 && dm.heightPixels > 0) {
                String.format(Locale.US, "当前输出：%dx%d @ %.2fHz", dm.widthPixels, dm.heightPixels, display.refreshRate)
            } else {
                String.format(Locale.US, "当前刷新率：%.2fHz", display.refreshRate)
            }
        }
        val rates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            display.supportedModes
                ?.map { String.format(Locale.US, "%.2fHz", it.refreshRate) }
                ?.distinct()
                ?.take(8)
                .orEmpty()
        } else {
            emptyList()
        }
        val rateLine = if (rates.isNotEmpty()) "支持刷新率：${rates.joinToString(" / ")}" else ""

        val hdrLine = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val caps = display.hdrCapabilities
            if (caps == null) {
                "HDR 能力：仅支持 SDR"
            } else {
                val types = caps.supportedHdrTypes.map { t ->
                    when (t) {
                        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
                        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                        else -> "HDR($t)"
                    }
                }
                val peak = caps.desiredMaxLuminance.toInt()
                if (types.isEmpty()) {
                    "HDR 能力：仅支持 SDR"
                } else {
                    val peakText = if (peak > 0) "，峰值亮度 ${peak} nits" else ""
                    "HDR 硬件支持：${types.joinToString(" / ")}$peakText"
                }
            }
        } else {
            "HDR 能力：仅支持 SDR（Android ${Build.VERSION.RELEASE} 不提供系统 HDR 探测）"
        }
        return listOf(modeDesc, rateLine, hdrLine).filter { it.isNotBlank() }.joinToString("\n")
    }

    fun detectMediaCodecCapabilities(): String = runCatching {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        fun probe(mime: String, requireMain10: Boolean = false): String {
            val matched = codecs.filter { info ->
                info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
            if (matched.isEmpty()) return "不支持"
            val hw = matched.firstOrNull { info ->
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated
                } else {
                    val n = info.name.lowercase()
                    !n.startsWith("omx.google.") && !n.startsWith("c2.android.") && !n.contains("sw")
                }
                if (!isHw) return@firstOrNull false
                if (!requireMain10) return@firstOrNull true
                runCatching {
                    info.getCapabilitiesForType(mime).profileLevels.any {
                        it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                            it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                    }
                }.getOrDefault(false)
            }
            if (hw != null) return "硬解 (${hw.name.substringAfterLast('.')})"
            val sw = matched.first()
            return "软解 (${sw.name.substringAfterLast('.')})"
        }
        listOf(
            "视频  HEVC 10bit：${probe("video/hevc", requireMain10 = true)}",
            "视频  Dolby Vision：${probe("video/dolby-vision")}",
            "视频  AV1：${probe("video/av01")}  VP9：${probe("video/x-vnd.on2.vp9")}",
            "音频  Dolby AC-3：${probe("audio/ac3")}  E-AC-3：${probe("audio/eac3")}",
            "音频  DTS：${probe("audio/vnd.dts")}  TrueHD：${probe("audio/true-hd")}",
            "音频  FLAC：${probe("audio/flac")}  Opus：${probe("audio/opus")}（libmpv 软解兜底）",
        ).joinToString("\n")
    }.getOrElse { "解码器检测失败：${it.message}" }

    suspend fun runNetworkProbes(session: FnSession?): List<TvProbeResult> = withContext(Dispatchers.IO) {
        val targets = buildList {
            if (session != null && session.server.isNotBlank()) {
                add(TvProbeEndpoint("飞牛影视服务器", session.server.trimEnd('/') + "/"))
            }
            if (BuildConfig.FNTV_TMDB_SECRET.isNotBlank()) {
                add(TvProbeEndpoint("TMDB 自建镜像", "https://tmdb.690075.xyz/"))
            }
            if (BuildConfig.FNTV_BGM_SECRET.isNotBlank()) {
                add(TvProbeEndpoint("Bangumi 镜像", "https://bgm.690075.xyz/"))
                add(TvProbeEndpoint("Trakt 镜像", "https://trakt.690075.xyz/"))
                add(TvProbeEndpoint("社区与账号服务", "https://inbox.690075.xyz/"))
                add(TvProbeEndpoint("工单反馈服务", "https://stats.690075.xyz/"))
            }
            add(TvProbeEndpoint("手机扫码中继服务", "https://690075.xyz/api/app-version"))
            add(TvProbeEndpoint("弹弹play 接口", "https://api.dandanplay.net/api/v2/homepage"))
            add(TvProbeEndpoint("腾讯 CNB 更新清单", "https://cnb.cool/anibox-releases/app/-/git/raw/main/update-tv.json"))
            add(TvProbeEndpoint("GitHub Releases", "https://api.github.com/repos/FNOSP/AniBox/releases?per_page=1"))
        }
        val results = coroutineScope {
            targets.map { ep -> async { probeOnce(ep) } }.awaitAll()
        }
        cachedProbeResults = results
        results
    }

    private fun probeOnce(ep: TvProbeEndpoint): TvProbeResult {
        val start = System.currentTimeMillis()
        return runCatching {
            val client = SharedHttpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
            val req = Request.Builder()
                .url(ep.url)
                .header("User-Agent", "AniBox-TV/${BuildConfig.VERSION_NAME}")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                val ms = (System.currentTimeMillis() - start).coerceAtLeast(1L)
                TvProbeResult(
                    name = ep.name,
                    ok = code in 200..499,
                    code = code,
                    latencyMs = ms,
                    note = "HTTP $code",
                )
            }
        }.getOrElse { e ->
            TvProbeResult(
                name = ep.name,
                ok = false,
                code = 0,
                latencyMs = (System.currentTimeMillis() - start).coerceAtLeast(1L),
                note = e.javaClass.simpleName,
            )
        }
    }
}
