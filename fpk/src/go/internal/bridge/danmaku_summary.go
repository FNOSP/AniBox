// danmaku_summary.go —— 详情页弹幕三源摘要（照桌面 danmaku/summary.rs afce9a55）。
//
// 用途：影院版式（polaris）详情页「技术规格」区多一张弹幕卡片，展示当前分集
// 三源（自建源 / B站 / 弹弹play）的命中状态与条数。
//
// 与桌面的差异（如实）：桌面经本地 Node 弹幕 shim 拿实时数据；网页端改用
// **已落盘的弹幕缓存 meta**（danmuReadCache 的 meta.sources 明细），
// 缓存未命中时按各源启用状态给 ready/miss 提示，**不跑完整源链** ——
// 详情页不该为了一个摘要卡片去拉三源弹幕（那会拖慢首屏几秒）。
// 条数/命中与播放时的实际结果一致，因为播放走同一份缓存。
package bridge

import (
	"net/http"
	"strings"
)

const danmakuSummaryCachePrefix = "json:danmaku:summary:v1:"

// danmakuSummaryFor 组装目标集的弹幕三源摘要。
// title 为空时返回"无分集"的空摘要，前端据此渲染占位。
func (b *Bridge) danmakuSummaryFor(title string, season, ep int64, isMovie bool) map[string]any {
	epLabel := ""
	if isMovie {
		epLabel = "影片"
	} else if ep > 0 {
		if season > 0 {
			epLabel = "S" + itoa64(season) + "E" + itoa64(ep)
		} else {
			epLabel = "第" + itoa64(ep) + "集"
		}
	}
	empty := func() map[string]any {
		srcs := []map[string]any{
			{"id": "danmu_api", "label": "自建源", "status": "disabled", "count": nil, "detail": "未配置"},
			{"id": "bilibili", "label": "B站", "status": "miss", "count": nil, "detail": "无缓存"},
			{"id": "dandanplay", "label": "弹弹play", "status": "ready", "count": nil, "detail": "播放时自动叠加"},
		}
		return map[string]any{
			"totalCount": 0, "hitSources": 0, "readySources": 1,
			"episodeLabel": epLabel, "sources": srcs, "extraCount": 0,
			"biliLoggedIn": strings.TrimSpace(getSetting(b.cfg, "bili_cookie")) != "",
		}
	}
	if strings.TrimSpace(title) == "" {
		return empty()
	}

	cachePath := b.danmuCachePath(title, season, ep)
	items, kept, meta := b.danmuReadCache(cachePath)
	if items == nil {
		return empty() // 该集还没有播放过 → 无缓存，给占位而不是去拉上游
	}

	details := danmuSourcesFromMeta(meta)
	byKey := map[string]danmuSourceDetail{}
	for _, d := range details {
		byKey[d.Key] = d
	}

	srcs := make([]map[string]any, 0, 3)
	total := 0
	hit, ready := 0, 0
	for _, key := range danmuSourceKeys {
		label := danmuShortLabelOf(key, key)
		d, has := byKey[key]
		row := map[string]any{"id": key, "label": label, "count": nil, "detail": ""}
		switch {
		case !has || !d.Enabled:
			row["status"] = "disabled"
			row["detail"] = "未启用"
		case d.Used && d.Count > 0:
			row["status"] = "hit"
			row["count"] = d.Count
			row["detail"] = firstNonEmptyStr(d.MatchedTitle, d.Note, "已命中")
			hit++
			total += d.Count
		case d.Count > 0:
			row["status"] = "mapped"
			row["count"] = d.Count
			row["detail"] = strOr(d.Note, "已匹配")
			hit++
			total += d.Count
		case key == "dandanplay":
			// 弹弹play 在播放时由客户端按共享映射实时叠加，详情页不预拉
			row["status"] = "ready"
			row["detail"] = "播放时自动叠加"
			ready++
		default:
			row["status"] = "miss"
			row["detail"] = strOr(d.Note, "未命中")
		}
		srcs = append(srcs, row)
	}

	extra := 0
	if total == 0 && len(kept) > 0 {
		total = len(kept)
		extra = len(kept)
	}
	return map[string]any{
		"totalCount": total, "hitSources": hit, "readySources": ready,
		"episodeLabel": epLabel, "sources": srcs, "extraCount": extra,
		"biliLoggedIn": strings.TrimSpace(getSetting(b.cfg, "bili_cookie")) != "",
	}
}

// handleDanmakuDetailSummary 桌面 danmaku_detail_summary 的网页端同名实现。
// 入参：{ title, season, episode, isMovie }。
func (b *Bridge) handleDanmakuDetailSummary(a map[string]any) (any, error) {
	title := strings.TrimSpace(strOf(a["title"]))
	season := int64Of(a["season"])
	ep := int64Of(a["episode"])
	isMovie, _ := a["isMovie"].(bool)
	key := danmakuSummaryCachePrefix + title + "|" + itoa64(season) + "|" + itoa64(ep)
	if c := traktMemCache.get(key, 10*60*1e9); c != nil {
		return c, nil
	}
	out := b.danmakuSummaryFor(title, season, ep, isMovie)
	traktMemCache.put(key, out)
	return out, nil
}

// itoa64 int64 → 十进制串（本包内多处要，避免每处 fmt.Sprintf）。
func itoa64(v int64) string {
	if v == 0 {
		return "0"
	}
	neg := v < 0
	if neg {
		v = -v
	}
	var buf [20]byte
	i := len(buf)
	for v > 0 {
		i--
		buf[i] = byte('0' + v%10)
		v /= 10
	}
	if neg {
		i--
		buf[i] = '-'
	}
	return string(buf[i:])
}

// firstNonEmptyStr 取第一个非空串（本文件专用）。
func firstNonEmptyStr(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

var _ = http.StatusOK
