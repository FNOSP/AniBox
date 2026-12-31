package com.anibox.tv.diagnostics

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.Window
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class TvPerformanceSampleResult(
    val capturedAt: String,
    val elapsedMs: Long,
    val viewport: String,
    val refreshRateHz: Int,
    val samples: Int,
    val medianMs: Double,
    val p95Ms: Double,
    val longFrames: Int,
) {
    fun toJsonString(): String = JSONObject().apply {
        put("at", capturedAt)
        put("elapsedMs", elapsedMs)
        put("viewport", viewport)
        put("refreshRateHz", refreshRateHz)
        put("samples", samples)
        put("medianMs", medianMs)
        put("p95Ms", p95Ms)
        put("longFramesOver50ms", longFrames)
    }.toString(2)

    fun summaryLine(): String {
        val jankPct = if (samples > 0) ((longFrames * 100.0) / samples) else 0.0
        return String.format(
            Locale.US,
            "%s  %dHz  采样 %d 帧  P50 %.1f ms / P95 %.1f ms  超 50 ms：%d 帧（%.1f%%）",
            viewport,
            refreshRateHz,
            samples,
            medianMs,
            p95Ms,
            longFrames,
            jankPct,
        )
    }
}

data class TvPerformanceSamplerState(
    val running: Boolean = false,
    val remainingSec: Int = 0,
    val lastResult: TvPerformanceSampleResult? = null,
)

/**
 * TV 端原生 UI 流畅度 15 秒采样器（完整移植自手机端 UiPerformanceSampler）：
 * - Android 7.0+（API 24+）：基于 Window.OnFrameMetricsAvailableListener 统计真实帧总耗时；
 * - Android 5.0–6.0（API 21–23）：自动回退 Choreographer.FrameCallback 统计相邻帧间隔耗时，保证全版本无崩溃；
 * - 自动在 15 秒后落盘并更新 StateFlow，供诊断页查看及扫码发布日志时自动附带。
 */
object TvUiPerformanceSampler {
    private const val PREFS_NAME = "anibox_tv_perf_sample_v1"
    private const val KEY_LAST_JSON = "last_sample_json"
    private const val SAMPLE_DURATION_MS = 15_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(TvPerformanceSamplerState())
    val state: StateFlow<TvPerformanceSamplerState> = _state.asStateFlow()

    private var stopActiveHook: (() -> Unit)? = null
    private var tickRunnable: Runnable? = null

    fun ensureLoaded(context: Context) {
        if (_state.value.lastResult != null) return
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_JSON, null) ?: return
        parseJson(raw)?.let { parsed ->
            _state.value = _state.value.copy(lastResult = parsed)
        }
    }

    fun startSampling(activity: Activity, onFinished: ((TvPerformanceSampleResult) -> Unit)? = null): Boolean {
        if (_state.value.running) return false
        val appCtx = activity.applicationContext
        val window = activity.window ?: return false
        val frameDurationsMs = ArrayList<Double>(2048)
        val startMs = System.currentTimeMillis()

        stopActiveHook = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Api24FrameMetricsHook.attach(window, mainHandler) { durationMs ->
                synchronized(frameDurationsMs) {
                    if (frameDurationsMs.size < 4000) {
                        frameDurationsMs.add(durationMs)
                    }
                }
            }
        } else {
            attachLegacyChoreographerHook { durationMs ->
                synchronized(frameDurationsMs) {
                    if (frameDurationsMs.size < 4000) {
                        frameDurationsMs.add(durationMs)
                    }
                }
            }
        }
        _state.value = _state.value.copy(running = true, remainingSec = (SAMPLE_DURATION_MS / 1000L).toInt())

        val dm = appCtx.resources.displayMetrics
        val viewport = "${dm.widthPixels}x${dm.heightPixels}"
        @Suppress("DEPRECATION")
        val refreshRate = runCatching {
            val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display
            } else {
                activity.windowManager.defaultDisplay
            }
            disp?.refreshRate?.roundToInt()?.coerceAtLeast(30) ?: 60
        }.getOrDefault(60)

        val ticker = object : Runnable {
            override fun run() {
                val elapsed = System.currentTimeMillis() - startMs
                val remainMs = SAMPLE_DURATION_MS - elapsed
                if (remainMs > 0L) {
                    _state.value = _state.value.copy(
                        running = true,
                        remainingSec = ((remainMs + 999L) / 1000L).toInt().coerceAtLeast(1),
                    )
                    mainHandler.postDelayed(this, 500L)
                } else {
                    val result = finishSampling(appCtx, startMs, viewport, refreshRate, frameDurationsMs)
                    onFinished?.invoke(result)
                }
            }
        }
        tickRunnable = ticker
        mainHandler.postDelayed(ticker, 500L)
        return true
    }

    fun stopIfRunning() {
        tickRunnable?.let { mainHandler.removeCallbacks(it) }
        tickRunnable = null
        stopActiveHook?.invoke()
        stopActiveHook = null
        if (_state.value.running) {
            _state.value = _state.value.copy(running = false, remainingSec = 0)
        }
    }

    private fun attachLegacyChoreographerHook(onFrameMs: (Double) -> Unit): () -> Unit {
        var stopped = false
        var lastFrameNs = 0L
        val choreographer = runCatching { Choreographer.getInstance() }.getOrNull() ?: return {}
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (stopped) return
                if (lastFrameNs > 0L && frameTimeNanos > lastFrameNs) {
                    val deltaMs = (frameTimeNanos - lastFrameNs) / 1_000_000.0
                    if (deltaMs in 1.0..1000.0) {
                        onFrameMs(deltaMs)
                    }
                }
                lastFrameNs = frameTimeNanos
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
        return {
            stopped = true
            runCatching { choreographer.removeFrameCallback(callback) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.N)
    private object Api24FrameMetricsHook {
        fun attach(
            window: Window,
            handler: Handler,
            onFrameMs: (Double) -> Unit,
        ): () -> Unit {
            val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
                val totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
                if (totalNs > 0L) {
                    onFrameMs(totalNs / 1_000_000.0)
                }
            }
            window.addOnFrameMetricsAvailableListener(listener, handler)
            return {
                runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
            }
        }
    }

    private fun finishSampling(
        appCtx: Context,
        startMs: Long,
        viewport: String,
        refreshRate: Int,
        frameDurationsMs: List<Double>,
    ): TvPerformanceSampleResult {
        stopIfRunning()
        val sorted = synchronized(frameDurationsMs) {
            frameDurationsMs.filter { it.isFinite() && it > 0.0 }.sorted()
        }
        val median = if (sorted.isEmpty()) 0.0 else sorted[sorted.size / 2]
        val p95 = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
        val longFrames = sorted.count { it > 50.0 }
        val result = TvPerformanceSampleResult(
            capturedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
            elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
            viewport = viewport,
            refreshRateHz = refreshRate,
            samples = sorted.size,
            medianMs = (median * 100.0).roundToInt() / 100.0,
            p95Ms = (p95 * 100.0).roundToInt() / 100.0,
            longFrames = longFrames,
        )
        appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_JSON, result.toJsonString())
            .apply()
        _state.value = TvPerformanceSamplerState(
            running = false,
            remainingSec = 0,
            lastResult = result,
        )
        return result
    }

    private fun parseJson(raw: String): TvPerformanceSampleResult? = runCatching {
        val o = JSONObject(raw)
        TvPerformanceSampleResult(
            capturedAt = o.optString("at", ""),
            elapsedMs = o.optLong("elapsedMs", 0L),
            viewport = o.optString("viewport", ""),
            refreshRateHz = o.optInt("refreshRateHz", 60),
            samples = o.optInt("samples", 0),
            medianMs = o.optDouble("medianMs", 0.0),
            p95Ms = o.optDouble("p95Ms", 0.0),
            longFrames = o.optInt("longFramesOver50ms", 0),
        )
    }.getOrNull()
}
