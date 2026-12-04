// desktop_artwork.go —— 详情页与首页轮播「艺术图」偏好持久化（对齐桌面 Rust artwork 命令族）。
//
// 命令：
//   · read_detail_artwork       { owner }                 → { poster?, backdrop?, logo? }
//   · read_detail_artwork_batch { owners: string[] }      → { [owner]: { poster?, backdrop?, logo? } }
//   · set_detail_artwork        { owner, role, src|null } → string（"tmdb-pref:/xxx.jpg" 或 ""）
//
// 存储位置：<configDir>/detail-artwork/prefs.json（原子重命名落盘 + 互斥锁，跨设备/重启不丢）。
// 网页端不走桌面 `artwork.localhost` 本地盘协议，而是校验合法 TMDB file_path 并返回规范前缀
// `tmdb-pref:<file_path>`，前端 `artworkUrl()` 按角色映射为对应清晰度的 `tmdbImg()` 镜像地址。
package bridge

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
)

const webArtworkPrefPrefix = "tmdb-pref:"

var (
	artworkMu           sync.Mutex
	// 对齐桌面端 owner 串 `["tmdb","tv","12345"]`（同时兼容 `tmdb:tv:12345` 简写）
	artworkOwnerRe      = regexp.MustCompile(`^(?:\["tmdb","(movie|tv)","[1-9]\d{0,11}"\]|tmdb:(movie|tv):[1-9]\d{0,11})$`)
	artworkTmdbPathRe   = regexp.MustCompile(`^/[A-Za-z0-9._-]+\.(?i:jpe?g|png|webp|avif)$`)
	validArtworkRoleMap = map[string]bool{"poster": true, "backdrop": true, "logo": true}
)

type artworkPrefStore map[string]map[string]string

func (b *Bridge) artworkStorePath() string {
	dir := ""
	if b.cfg != nil {
		dir = strings.TrimSpace(b.cfg.Dir())
	}
	if dir == "" {
		return ""
	}
	sub := filepath.Join(dir, "detail-artwork")
	_ = os.MkdirAll(sub, 0o755)
	return filepath.Join(sub, "prefs.json")
}

func (b *Bridge) loadArtworkStoreLocked() artworkPrefStore {
	out := artworkPrefStore{}
	p := b.artworkStorePath()
	if p == "" {
		return out
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) < 2 {
		return out
	}
	var parsed artworkPrefStore
	if json.Unmarshal(raw, &parsed) == nil && parsed != nil {
		for owner, roles := range parsed {
			if !artworkOwnerRe.MatchString(owner) || len(roles) == 0 {
				continue
			}
			clean := map[string]string{}
			for r, v := range roles {
				if validArtworkRoleMap[r] && isValidStoredArtworkVal(v) {
					clean[r] = v
				}
			}
			if len(clean) > 0 {
				out[owner] = clean
			}
		}
	}
	return out
}

func (b *Bridge) saveArtworkStoreLocked(store artworkPrefStore) error {
	p := b.artworkStorePath()
	if p == "" {
		return nil
	}
	data, err := json.MarshalIndent(store, "", "  ")
	if err != nil {
		return err
	}
	tmp := p + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, p)
}

func isValidStoredArtworkVal(v string) bool {
	if !strings.HasPrefix(v, webArtworkPrefPrefix) {
		return false
	}
	fp := strings.TrimPrefix(v, webArtworkPrefPrefix)
	return artworkTmdbPathRe.MatchString(fp)
}

func cloneRoleMap(m map[string]string) map[string]string {
	out := map[string]string{}
	for k, v := range m {
		out[k] = v
	}
	return out
}

func (b *Bridge) handleReadDetailArtwork(a map[string]any) (any, error) {
	owner := strings.TrimSpace(strOf(a["owner"]))
	if !artworkOwnerRe.MatchString(owner) {
		return map[string]string{}, nil
	}
	artworkMu.Lock()
	defer artworkMu.Unlock()
	store := b.loadArtworkStoreLocked()
	if rec, ok := store[owner]; ok {
		return cloneRoleMap(rec), nil
	}
	return map[string]string{}, nil
}

func (b *Bridge) handleReadDetailArtworkBatch(a map[string]any) (any, error) {
	out := map[string]map[string]string{}
	rawOwners, ok := a["owners"].([]any)
	if !ok || len(rawOwners) == 0 {
		return out, nil
	}
	artworkMu.Lock()
	defer artworkMu.Unlock()
	store := b.loadArtworkStoreLocked()
	for _, it := range rawOwners {
		owner := strings.TrimSpace(strOf(it))
		if !artworkOwnerRe.MatchString(owner) {
			continue
		}
		if rec, exists := store[owner]; exists && len(rec) > 0 {
			out[owner] = cloneRoleMap(rec)
		}
	}
	return out, nil
}

func (b *Bridge) handleSetDetailArtwork(a map[string]any) (any, error) {
	owner := strings.TrimSpace(strOf(a["owner"]))
	role := strings.TrimSpace(strOf(a["role"]))
	src := strings.TrimSpace(strOf(a["src"]))

	if !artworkOwnerRe.MatchString(owner) {
		return nil, fmt.Errorf("无效的作品标识: %s", owner)
	}
	if !validArtworkRoleMap[role] {
		return nil, fmt.Errorf("不支持的艺术图类型: %s", role)
	}

	artworkMu.Lock()
	defer artworkMu.Unlock()
	store := b.loadArtworkStoreLocked()

	// src 为空或 null → 恢复默认（删除该 role 偏好）
	if src == "" {
		if rec, exists := store[owner]; exists {
			delete(rec, role)
			if len(rec) == 0 {
				delete(store, owner)
			} else {
				store[owner] = rec
			}
			if err := b.saveArtworkStoreLocked(store); err != nil {
				return nil, fmt.Errorf("保存艺术图偏好失败: %w", err)
			}
		}
		return "", nil
	}

	// 允许传原始 TMDB file_path（/abc.jpg）或已带前缀的值
	fp := strings.TrimPrefix(src, webArtworkPrefPrefix)
	if !artworkTmdbPathRe.MatchString(fp) {
		return nil, fmt.Errorf("不支持的艺术图来源（仅支持 TMDB 图片路径）")
	}
	val := webArtworkPrefPrefix + fp
	rec := store[owner]
	if rec == nil {
		rec = map[string]string{}
	}
	rec[role] = val
	store[owner] = rec
	if err := b.saveArtworkStoreLocked(store); err != nil {
		return nil, fmt.Errorf("保存艺术图偏好失败: %w", err)
	}
	return val, nil
}
