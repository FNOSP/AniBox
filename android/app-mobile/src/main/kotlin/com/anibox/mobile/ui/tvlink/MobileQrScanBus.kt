package com.anibox.mobile.ui.tvlink

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 全 App 统一「扫一扫」联动请求：
 * - 任何页面（我的、问题反馈、问题诊断、NAS 增强服务、音乐源引擎、在线源、登录页）均可呼起同一原生扫一扫引擎；
 * - 优先执行调用方的自定义识别（如回填订阅/配对链接）；若未消费，则由统一引擎自动识别并路由至
 *   AniBox TV 登录授权 / 同步配置 / 远程搜片 / 一键发布电视日志工单 / Web NAS 配对激活。
 */
data class MobileQrScanRequest(
    val title: String = "扫一扫",
    val hint: String = "支持扫描 AniBox 电视二维码、电视日志码与 NAS 配对码",
    val onCustomRawResult: ((String) -> Boolean)? = null,
    val onTicketSubmitted: ((ticketId: String) -> Unit)? = null,
    val id: Long = System.nanoTime(),
)

object MobileQrScanBus {
    private val _activeRequest = MutableStateFlow<MobileQrScanRequest?>(null)
    val activeRequest: StateFlow<MobileQrScanRequest?> = _activeRequest.asStateFlow()

    fun open(
        title: String = "扫一扫",
        hint: String = "支持扫描 AniBox 电视二维码、电视日志码与 NAS 配对码",
        onCustomRawResult: ((String) -> Boolean)? = null,
        onTicketSubmitted: ((ticketId: String) -> Unit)? = null,
    ) {
        _activeRequest.value = MobileQrScanRequest(
            title = title,
            hint = hint,
            onCustomRawResult = onCustomRawResult,
            onTicketSubmitted = onTicketSubmitted,
        )
    }

    fun dismiss() {
        _activeRequest.value = null
    }
}
