package com.anibox.tv.data

import com.anibox.core.model.FnEpisode
import com.anibox.core.model.FnMediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 本地刚上报/退出播放的单条进度快照，用于退出播放器返回详情页/首页时的 0ms 乐观同步。
 */
data class TvPlaybackProgressOverride(
    val itemGuid: String,
    val seriesTitle: String = "",
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val episodeTitle: String = "",
    val positionSec: Double,
    val durationSec: Double,
    val watched: Boolean,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * TV 端播放进度跨页同步总线：
 * - 播放器退出/切集瞬间写入本地进度覆盖，确保详情页与首页 0ms 展示最新集数与进度条；
 * - 飞牛服务端 `reportPlayProgress` 落库成功后递增 [syncTick]，驱动详情页与首页静默拉取权威数据。
 */
class TvPlaybackSyncBus {
    private val _progressOverrides = MutableStateFlow<Map<String, TvPlaybackProgressOverride>>(emptyMap())
    val progressOverrides: StateFlow<Map<String, TvPlaybackProgressOverride>> = _progressOverrides.asStateFlow()

    private val _syncTick = MutableStateFlow(0)
    val syncTick: StateFlow<Int> = _syncTick.asStateFlow()

    fun recordLocalProgress(
        itemGuid: String,
        seriesTitle: String,
        seasonNumber: Int,
        episodeNumber: Int,
        episodeTitle: String,
        positionSec: Double,
        durationSec: Double,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cleanGuid = itemGuid.trim()
        if (cleanGuid.isEmpty() || positionSec < 0.0 || durationSec <= 1.0) return
        val clampedPos = positionSec.coerceIn(0.0, durationSec)
        val watched = isPlaybackConsideredWatched(clampedPos, durationSec)
        val entry = TvPlaybackProgressOverride(
            itemGuid = cleanGuid,
            seriesTitle = seriesTitle.trim(),
            seasonNumber = seasonNumber.coerceAtLeast(0),
            episodeNumber = episodeNumber.coerceAtLeast(0),
            episodeTitle = episodeTitle.trim(),
            positionSec = clampedPos,
            durationSec = durationSec,
            watched = watched,
            updatedAtMs = nowMs,
        )
        _progressOverrides.update { prev ->
            val next = LinkedHashMap(prev)
            next[cleanGuid] = entry
            while (next.size > MAX_OVERRIDE_ENTRIES) {
                val oldestKey = next.entries.minByOrNull { it.value.updatedAtMs }?.key ?: break
                next.remove(oldestKey)
            }
            next
        }
    }

    fun notifyServerSynced() {
        _syncTick.update { it + 1 }
    }

    fun clear() {
        _progressOverrides.value = emptyMap()
        _syncTick.value = 0
    }

    companion object {
        private const val MAX_OVERRIDE_ENTRIES = 64
    }
}

internal fun isPlaybackConsideredWatched(positionSec: Double, durationSec: Double): Boolean {
    if (durationSec <= 10.0) return false
    val ratio = positionSec / durationSec
    return ratio >= 0.95
}

/**
 * 严格判定是否允许向 `fetchPlayInfo` 透传 `preferredMediaGuid`：
 * - 只有当该条目确有多个可选版本（`availableVersionCount > 1`）且目标 `targetGuid`
 *   与拉取该 `streamInfo` 的 `streamOwnerGuid` 严格一致时，才传递选中的版本 `mediaGuid`；
 * - 跨集播放（如详情页加载的是第 1 集流信息，用户点击第 11 集）或仅单版本时一律返回 `null`，
 *   彻底杜绝第 1 集的 `mediaGuid` 覆盖其他集数导致「选第 11 集却播第 1 集」。
 */
internal fun resolvePreferredMediaGuidForTarget(
    targetGuid: String,
    streamOwnerGuid: String,
    selectedMediaGuid: String?,
    availableVersionCount: Int,
): String? {
    val cleanTarget = targetGuid.trim()
    val cleanOwner = streamOwnerGuid.trim()
    val cleanMedia = selectedMediaGuid?.trim().orEmpty()
    if (availableVersionCount <= 1) return null
    if (cleanTarget.isEmpty() || cleanOwner.isEmpty() || cleanMedia.isEmpty()) return null
    return if (cleanTarget == cleanOwner) cleanMedia else null
}

/**
 * 将本地最新播放进度覆盖合并至分集列表，使退回详情页时每集进度条与已看状态 0ms 同步。
 */
internal fun applyOverridesToEpisodes(
    episodes: List<FnEpisode>,
    overrides: Map<String, TvPlaybackProgressOverride>,
): List<FnEpisode> {
    if (episodes.isEmpty() || overrides.isEmpty()) return episodes
    var changed = false
    val mapped = episodes.map { ep ->
        val ov = overrides[ep.guid] ?: return@map ep
        changed = true
        ep.copy(
            watchedSec = ov.positionSec,
            durationSec = if (ov.durationSec > 0.0) ov.durationSec else ep.durationSec,
            watched = ov.watched,
        )
    }
    return if (changed) mapped else episodes
}

/**
 * 详情页主播放按钮续播集判定（对齐手机端并优先响应刚播放退出的集数）：
 * 1. 若有本地最新播放过的未看完集（`watchedSec > 1.0`），按最近更新时间优先命中它；
 * 2. 若本地最新播放的一集已看完，优先推进到它的下一集；
 * 3. 否则回落到列表中靠后的未看完在看集（`lastOrNull`），避免更早看了一半的第 1 集抢占第 11 集；
 * 4. 再回落到首个未看集，最后回落第 1 集。
 */
internal fun resolveDetailResumeEpisode(
    episodes: List<FnEpisode>,
    overrides: Map<String, TvPlaybackProgressOverride>,
): FnEpisode? {
    if (episodes.isEmpty()) return null
    val merged = applyOverridesToEpisodes(episodes, overrides)
    val recentLocalIdx = merged.indices
        .mapNotNull { idx -> overrides[merged[idx].guid]?.let { ov -> idx to ov } }
        .maxByOrNull { (_, ov) -> ov.updatedAtMs }
        ?.first
    if (recentLocalIdx != null) {
        val recentEp = merged[recentLocalIdx]
        if (!recentEp.watched && recentEp.watchedSec > 1.0) {
            return recentEp
        }
        if (recentEp.watched) {
            merged.getOrNull(recentLocalIdx + 1)?.let { return it }
        }
    }
    return merged.lastOrNull { !it.watched && it.watchedSec > 5.0 }
        ?: merged.firstOrNull { !it.watched }
        ?: merged.firstOrNull()
}

/**
 * 将本地最新播放进度乐观合并至首页「继续观看」列表：
 * - 命中同 `guid` 条目直接更新进度与集号并置顶；
 * - 若播放了同剧集的新一集（如从第 1 集切到第 11 集），通过规范化剧名匹配原续播卡，
 *   同步替换其 `guid`、集号、集名与最新进度并置顶，让首页 Hero 按钮与继续观看控制台 0ms 同步。
 */
internal fun applyOverridesToContinueWatching(
    continueWatching: List<FnMediaItem>,
    overrides: Map<String, TvPlaybackProgressOverride>,
): List<FnMediaItem> {
    if (continueWatching.isEmpty() || overrides.isEmpty()) return continueWatching
    val sortedOverrides = overrides.values.sortedByDescending { it.updatedAtMs }
    val mutable = continueWatching.toMutableList()
    var changed = false

    // 按时间从旧到新依次应用并置顶，确保最新播放的条目最终排在首位
    for (ov in sortedOverrides.asReversed()) {
        val directIdx = mutable.indexOfFirst { it.guid == ov.itemGuid }
        if (directIdx >= 0) {
            val existing = mutable.removeAt(directIdx)
            val updated = existing.copy(
                watchedSec = ov.positionSec,
                durationSec = if (ov.durationSec > 0.0) ov.durationSec else existing.durationSec,
                watched = ov.watched,
                seasonNumber = if (ov.seasonNumber > 0) ov.seasonNumber else existing.seasonNumber,
                episodeNumber = if (ov.episodeNumber > 0) ov.episodeNumber else existing.episodeNumber,
                episodeTitle = ov.episodeTitle.ifBlank { existing.episodeTitle },
            )
            mutable.add(0, updated)
            changed = true
            continue
        }

        val normSeries = normalizeSyncTitle(ov.seriesTitle)
        if (normSeries.isNotEmpty() && ov.episodeNumber > 0) {
            val seriesIdx = mutable.indexOfFirst { item ->
                val isMovie = item.type.equals("Movie", ignoreCase = true) ||
                    item.type.equals("LiveChannel", ignoreCase = true)
                !isMovie && normalizeSyncTitle(item.title) == normSeries
            }
            if (seriesIdx >= 0) {
                val existing = mutable.removeAt(seriesIdx)
                val updated = existing.copy(
                    guid = ov.itemGuid,
                    watchedSec = ov.positionSec,
                    durationSec = if (ov.durationSec > 0.0) ov.durationSec else existing.durationSec,
                    watched = ov.watched,
                    seasonNumber = if (ov.seasonNumber > 0) ov.seasonNumber else existing.seasonNumber,
                    episodeNumber = ov.episodeNumber,
                    episodeTitle = ov.episodeTitle.ifBlank { existing.episodeTitle },
                )
                mutable.add(0, updated)
                changed = true
            }
        }
    }
    return if (changed) mutable else continueWatching
}

private fun normalizeSyncTitle(raw: String): String =
    raw.trim().lowercase().replace(Regex("\\s+"), " ")
