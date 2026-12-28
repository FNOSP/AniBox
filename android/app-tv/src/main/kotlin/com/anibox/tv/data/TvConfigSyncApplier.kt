package com.anibox.tv.data

import com.anibox.tv.app.TvAppContainer
import com.anibox.tv.ui.components.TvToastBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 统一落地手机端扫码推送的全部配置（NAS / M3U / 自定义弹幕 / 在线源清单），
 * 供登录页（LOGIN 附带同步）与主外壳（CONFIG 独立同步）共用，保持唯一事实源。
 */
object TvConfigSyncApplier {
    fun apply(
        container: TvAppContainer,
        bundle: TvConfigSyncBundle?,
        scope: CoroutineScope,
        fromDevice: String = "",
        showToast: Boolean = true,
    ) {
        if (bundle == null || !bundle.hasAny) return

        val fallbackM3u = bundle.customM3uUrl.ifBlank {
            if (container.prefStore.nasIptvPrefs.value.customM3uUrl.isBlank()) {
                bundle.tvboxLiveSources.firstOrNull { it.url.isNotBlank() }?.url.orEmpty()
            } else {
                ""
            }
        }

        if (bundle.nasBaseUrl.isNotBlank() || bundle.nasAuthCode.isNotBlank() || fallbackM3u.isNotBlank()) {
            container.prefStore.updateNasIptvPrefs { cur ->
                cur.copy(
                    nasBaseUrl = bundle.nasBaseUrl.ifBlank { cur.nasBaseUrl },
                    nasAuthCode = bundle.nasAuthCode.ifBlank { cur.nasAuthCode },
                    customM3uUrl = fallbackM3u.ifBlank { cur.customM3uUrl },
                )
            }
        }

        if (bundle.customDanmuUrl.isNotBlank()) {
            container.prefStore.updateDanmakuPrefs { it.copy(customApiUrl = bundle.customDanmuUrl) }
        }

        var onlineSummary: TvOnlineSyncSummary? = null
        if (bundle.tvboxSyncProvided) {
            onlineSummary = container.onlineSourceStore.applySyncedFromMobile(
                panelEnabled = bundle.tvboxPanelEnabled,
                lastConfigUrl = bundle.tvboxLastConfigUrl,
                vodSources = bundle.tvboxVodSources,
                liveSources = bundle.tvboxLiveSources,
                fromDevice = fromDevice,
            )
        }

        val hasIptvSource = bundle.hasNasOrIptv || fallbackM3u.isNotBlank()
        if (showToast) {
            val parts = buildList {
                onlineSummary?.let { s ->
                    add("在线源 ${s.totalVod} 个（启用 ${s.enabledVod} 个）")
                }
                if (bundle.nasBaseUrl.isNotBlank()) add("NAS 服务（直播与短剧）")
                if (fallbackM3u.isNotBlank()) add("直播订阅")
                if (bundle.customDanmuUrl.isNotBlank()) add("自建弹幕")
            }
            if (parts.isNotEmpty()) {
                TvToastBus.show("已同步 ${parts.joinToString("、")}")
            }
        }

        val latest = container.prefStore.nasIptvPrefs.value
        if (hasIptvSource) {
            scope.launch {
                container.iptvRepository.sync(latest, force = true)
                    .onSuccess { count ->
                        if (showToast && count > 0) {
                            TvToastBus.show("已同步 $count 个直播频道")
                        }
                    }
                    .onFailure { err ->
                        if (showToast) {
                            TvToastBus.show(err.message.orEmpty().ifBlank { "拉取直播频道失败" })
                        }
                    }
            }
        }

        if (latest.nasBaseUrl.isNotBlank() && latest.nasAuthCode.isNotBlank()) {
            scope.launch {
                container.duanjuRepository.probeStatus(latest)
            }
        }
    }
}
