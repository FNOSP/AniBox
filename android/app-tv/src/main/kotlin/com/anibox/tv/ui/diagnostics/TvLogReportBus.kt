package com.anibox.tv.ui.diagnostics

import com.anibox.tv.diagnostics.TvCrashRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 唤起 TV 端「手机扫码一键发布日志」弹窗的请求上下文。
 */
data class TvLogReportLaunchRequest(
    val triggerSource: String,
    val errorSummary: String = "",
    val focusRecord: TvCrashRecord? = null,
    val extraContext: String = "",
    val id: Long = System.nanoTime(),
)

/**
 * 全站低耦合扫码上报触发总线：
 * 播放器、直播播放器、闪退恢复弹窗、问题诊断页及任意业务错误态均可一键呼起扫码发日志弹窗，
 * 无需向深层页面层层透传回调。
 */
object TvLogReportBus {
    private val _activeRequest = MutableStateFlow<TvLogReportLaunchRequest?>(null)
    val activeRequest: StateFlow<TvLogReportLaunchRequest?> = _activeRequest.asStateFlow()

    fun open(
        triggerSource: String,
        errorSummary: String = "",
        focusRecord: TvCrashRecord? = null,
        extraContext: String = "",
    ) {
        _activeRequest.value = TvLogReportLaunchRequest(
            triggerSource = triggerSource,
            errorSummary = errorSummary,
            focusRecord = focusRecord,
            extraContext = extraContext,
        )
    }

    fun dismiss() {
        _activeRequest.value = null
    }
}
