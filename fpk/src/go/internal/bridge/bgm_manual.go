// bgm_manual.go —— Bangumi 手动纠正匹配（照桌面 bgm.rs e9553efe 的 bgm_search /
// bgm_match_override / bgm_match_clear）。
//
// 用途：详情页 Bangumi 区「纠正匹配」弹窗 —— 用户搜词条、选一条、覆盖自动匹配结果。
// 网页端此前没有这三条命令，纠正入口点了没反应（前端 catch 静默降级）。
//
// 桌面把手动结果落在磁盘 match_manual（按 cacheKey，即 item guid）。网页端同语义
// 落 config 键 bgm_match_manual（JSON map: cacheKey → 条目），服务端多用户共享一份
// 配置，与网页端其它个人设置一致（fpk 是单实例单用户部署）。
package bridge

import (
	"encoding/json"
	"errors"
	"net/http"
	"strings"
)

const bgmManualSettingKey = "bgm_match_manual"

// bgmManualGet 读取手动匹配表（cacheKey → 条目）。
func (b *Bridge) bgmManualGet() map[string]any {
	raw := getSetting(b.cfg, bgmManualSettingKey)
	out := map[string]any{}
	if strings.TrimSpace(raw) != "" {
		_ = json.Unmarshal([]byte(raw), &out)
	}
	return out
}

// bgmManualPut 写回手动匹配表。
func (b *Bridge) bgmManualPut(m map[string]any) error {
	raw, err := json.Marshal(m)
	if err != nil {
		return err
	}
	return b.cfg.SetSetting(bgmManualSettingKey, string(raw))
}

// bgmSearchRaw 原始候选列表（POST /v0/search/subjects，不打分不挑选）。
// 照桌面 search_subjects：不限定 type（动画/真人剧/电影都可能命中）。
func (b *Bridge) bgmSearchRaw(query string, limit int) ([]any, error) {
	q := strings.TrimSpace(query)
	if q == "" {
		return nil, nil
	}
	if limit <= 0 {
		limit = 15
	}
	if limit > 50 {
		limit = 50
	}
	raw, err := b.bgmCall(http.MethodPost, "/v0/search/subjects", "", mustJSONCommunity(map[string]any{
		"keyword": q,
	}))
	if err != nil {
		return nil, err
	}
	var v struct {
		Data []any `json:"data"`
	}
	if json.Unmarshal(raw, &v) != nil {
		return nil, errors.New("搜索响应异常")
	}
	if len(v.Data) > limit {
		v.Data = v.Data[:limit]
	}
	return v.Data, nil
}

// bgmCmdSearch 桌面 bgm_search：返回 {items:[{subject_id,name,name_cn,date,platform,eps,score,rank,images}]}。
func (b *Bridge) bgmCmdSearch(a map[string]any) (any, error) {
	query := strOr(a["query"], strOf(a["keyword"]))
	limit := int(int64Of(a["limit"]))
	if limit <= 0 {
		limit = 15
	}
	data, err := b.bgmSearchRaw(query, limit)
	if err != nil {
		return nil, err
	}
	items := make([]map[string]any, 0, len(data))
	for _, it := range data {
		m, ok := it.(map[string]any)
		if !ok {
			continue
		}
		var score, rank any
		if v, ok := m["score"]; ok && v != nil {
			score = v
		} else if r, ok := m["rating"].(map[string]any); ok {
			score = r["score"]
			rank = r["rank"]
		}
		if v, ok := m["rank"]; ok && v != nil {
			rank = v
		}
		eps := int64Of(m["eps"])
		if eps == 0 {
			eps = int64Of(m["total_episodes"])
		}
		items = append(items, map[string]any{
			"subject_id": int64Of(m["id"]),
			"name":       strOf(m["name"]),
			"name_cn":    strOf(m["name_cn"]),
			"date":       strOf(m["date"]),
			"platform":   strOf(m["platform"]),
			"eps":        eps,
			"score":      score,
			"rank":       rank,
			"images":     m["images"],
		})
	}
	return map[string]any{"items": items}, nil
}

// bgmMatchItem 把 subject 详情归一成前端 BgmMatch 形状（照桌面 format_match_item）。
func bgmMatchItem(subj map[string]any, matchedBy string) map[string]any {
	rating, _ := subj["rating"].(map[string]any)
	out := map[string]any{
		"subject_id": int64Of(subj["id"]),
		"name":       strOf(subj["name"]),
		"name_cn":    strOf(subj["name_cn"]),
		"date":       strOf(subj["date"]),
		"images":     subj["images"],
		"matched_by": matchedBy,
	}
	if rating != nil {
		out["score"] = rating["score"]
		out["rank"] = rating["rank"]
	}
	return out
}

// bgmCmdMatchOverride 手动选定某条目（写 bgm_match_manual 并返回 BgmMatch）。
func (b *Bridge) bgmCmdMatchOverride(a map[string]any) (any, error) {
	ck := strings.TrimSpace(strOf(a["cacheKey"]))
	sid := int64Of(a["subjectId"])
	if sid <= 0 {
		sid = int64Of(a["subject_id"])
	}
	if ck == "" || sid <= 0 {
		return nil, errors.New("无效的 cacheKey 或 subjectId")
	}
	subj, err := b.bgmCmdSubject(map[string]any{"id": sid})
	if err != nil {
		return nil, err
	}
	sm, ok := subj.(map[string]any)
	if !ok {
		return nil, errors.New("拉取 Bangumi 条目失败")
	}
	out := bgmMatchItem(sm, "manual")
	m := b.bgmManualGet()
	m[ck] = out
	if err := b.bgmManualPut(m); err != nil {
		return nil, err
	}
	// 自动匹配缓存作废，下一次 bgm_match 才会重新走打分（但手动优先，见 bgmCmdMatch 前置）
	bgmMemCache.del("json:bgm:match:" + ck)
	return out, nil
}

// bgmCmdMatchClear disable=true 表示明确解除绑定；false 表示恢复自动匹配（照桌面）。
func (b *Bridge) bgmCmdMatchClear(a map[string]any) (any, error) {
	ck := strings.TrimSpace(strOf(a["cacheKey"]))
	if ck == "" {
		return nil, errors.New("无效的 cacheKey")
	}
	disable, _ := a["disable"].(bool)
	m := b.bgmManualGet()
	if disable {
		m[ck] = map[string]any{"disabled": true}
	} else {
		m[ck] = map[string]any{"cleared": true}
	}
	if err := b.bgmManualPut(m); err != nil {
		return nil, err
	}
	bgmMemCache.del("json:bgm:match:" + ck)
	return map[string]any{"ok": true}, nil
}

// bgmManualFor 取某条目的手动匹配（undefined = 没手动过）。
// bgmCmdMatch 要先查它：手动结果优先于自动打分。
func (b *Bridge) bgmManualFor(cacheKey string) (map[string]any, bool) {
	if strings.TrimSpace(cacheKey) == "" {
		return nil, false
	}
	m := b.bgmManualGet()
	v, ok := m[cacheKey]
	if !ok {
		return nil, false
	}
	vm, ok := v.(map[string]any)
	return vm, ok
}
