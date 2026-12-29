// Package bridge —— music_storage.go：参考 javycoder/fnos_music_ext 与 chenpingonline/fnos-music-ext
// 实现「边听边存进 NAS 本地曲库」及自动补全高清封面 (.jpg) 与同步歌词 (.lrc)。
package bridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"
)

// SavedMusicRecord 已落盘到 NAS 本地曲库的单曲台账。
type SavedMusicRecord struct {
	Key        string `json:"key"`
	ID         string `json:"id"`
	Source     string `json:"source"`
	Title      string `json:"title"`
	Artist     string `json:"artist"`
	Album      string `json:"album,omitempty"`
	Quality    string `json:"quality,omitempty"`
	AudioPath  string `json:"audioPath"`
	LyricPath  string `json:"lyricPath,omitempty"`
	CoverPath  string `json:"coverPath,omitempty"`
	SizeBytes  int64  `json:"sizeBytes"`
	SavedAt    int64  `json:"savedAt"`
}

var (
	musicSaveMu      sync.Mutex
	musicSaveInflight = map[string]bool{}
	reUnsafeFilename = regexp.MustCompile(`[\\/:*?"<>|\r\n\t]+`)
)

func (b *Bridge) effectiveMusicSaveDir(cfg MusicOnlineConfig) string {
	dir := strings.TrimSpace(cfg.SaveDir)
	if dir != "" {
		clean := filepath.Clean(dir)
		if filepath.IsAbs(clean) {
			if err := os.MkdirAll(clean, 0o755); err == nil {
				return clean
			}
		}
	}
	fallback := filepath.Join(b.musicEngineRootDir(), "library")
	_ = os.MkdirAll(fallback, 0o755)
	return fallback
}

func (b *Bridge) musicSavedIndexPath() string {
	return filepath.Join(b.musicEngineRootDir(), "saved_tracks.json")
}

func (b *Bridge) ListSavedMusicTracks() ([]SavedMusicRecord, int64) {
	musicSaveMu.Lock()
	defer musicSaveMu.Unlock()
	raw, err := os.ReadFile(b.musicSavedIndexPath())
	if err != nil || len(raw) == 0 {
		return []SavedMusicRecord{}, 0
	}
	var list []SavedMusicRecord
	if err := json.Unmarshal(raw, &list); err != nil {
		return []SavedMusicRecord{}, 0
	}
	sort.SliceStable(list, func(i, j int) bool { return list[i].SavedAt > list[j].SavedAt })
	var totalBytes int64
	for _, r := range list {
		totalBytes += r.SizeBytes
	}
	return list, totalBytes
}

func (b *Bridge) recordSavedMusicTrack(rec SavedMusicRecord) {
	musicSaveMu.Lock()
	defer musicSaveMu.Unlock()
	var list []SavedMusicRecord
	if raw, err := os.ReadFile(b.musicSavedIndexPath()); err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &list)
	}
	replaced := false
	for i := range list {
		if list[i].Key == rec.Key {
			list[i] = rec
			replaced = true
			break
		}
	}
	if !replaced {
		list = append([]SavedMusicRecord{rec}, list...)
	}
	data, _ := json.MarshalIndent(list, "", "  ")
	tmp := b.musicSavedIndexPath() + ".tmp"
	if os.WriteFile(tmp, data, 0o644) == nil {
		_ = os.Rename(tmp, b.musicSavedIndexPath())
	}
}

func (b *Bridge) DeleteSavedMusicTrack(key string) error {
	musicSaveMu.Lock()
	defer musicSaveMu.Unlock()
	var list []SavedMusicRecord
	if raw, err := os.ReadFile(b.musicSavedIndexPath()); err == nil && len(raw) > 0 {
		_ = json.Unmarshal(raw, &list)
	}
	next := make([]SavedMusicRecord, 0, len(list))
	for _, r := range list {
		if r.Key == key {
			if r.AudioPath != "" {
				_ = os.Remove(r.AudioPath)
			}
			if r.LyricPath != "" {
				_ = os.Remove(r.LyricPath)
			}
			if r.CoverPath != "" {
				_ = os.Remove(r.CoverPath)
			}
			continue
		}
		next = append(next, r)
	}
	data, _ := json.MarshalIndent(next, "", "  ")
	return os.WriteFile(b.musicSavedIndexPath(), data, 0o644)
}

func sanitizeMusicFileStem(artist, title, fallbackID string) string {
	a := strings.TrimSpace(reUnsafeFilename.ReplaceAllString(artist, "_"))
	t := strings.TrimSpace(reUnsafeFilename.ReplaceAllString(title, "_"))
	stem := ""
	switch {
	case a != "" && t != "":
		stem = a + " - " + t
	case t != "":
		stem = t
	default:
		stem = "track_" + reUnsafeFilename.ReplaceAllString(fallbackID, "_")
	}
	runes := []rune(stem)
	if len(runes) > 96 {
		stem = string(runes[:96])
	}
	return strings.Trim(stem, ". ")
}

func inferAudioExt(contentType, audioURL string) string {
	ct := strings.ToLower(contentType)
	lu := strings.ToLower(audioURL)
	switch {
	case strings.Contains(ct, "flac") || strings.Contains(lu, ".flac"):
		return ".flac"
	case strings.Contains(ct, "mp4") || strings.Contains(ct, "aac") || strings.Contains(lu, ".m4a"):
		return ".m4a"
	case strings.Contains(ct, "ogg") || strings.Contains(lu, ".ogg"):
		return ".ogg"
	case strings.Contains(ct, "wav") || strings.Contains(lu, ".wav"):
		return ".wav"
	default:
		return ".mp3"
	}
}

// SaveTrackToNASLibrary 将指定在线曲目（音频 + 同目录 .lrc 歌词 + .jpg 封面）落盘到 NAS 本地曲库目录。
func (b *Bridge) SaveTrackToNASLibrary(ctx context.Context, cfg MusicOnlineConfig, track MusicOnlineTrack, br string) (SavedMusicRecord, error) {
	if strings.TrimSpace(track.ID) == "" {
		return SavedMusicRecord{}, errors.New("缺少曲目 ID")
	}
	src := strings.ToLower(strings.TrimSpace(track.Source))
	if src == "" {
		src = cfg.Source
	}
	key := src + ":" + track.ID
	musicSaveMu.Lock()
	if musicSaveInflight[key] {
		musicSaveMu.Unlock()
		return SavedMusicRecord{}, errors.New("该曲目正在转存中")
	}
	musicSaveInflight[key] = true
	musicSaveMu.Unlock()
	defer func() {
		musicSaveMu.Lock()
		delete(musicSaveInflight, key)
		musicSaveMu.Unlock()
	}()

	if ctx == nil {
		ctx = context.Background()
	}
	dlCtx, cancel := context.WithTimeout(ctx, 90*time.Second)
	defer cancel()

	audioURL, actualQ, err := b.musicOnlineResolveAudioURLWithMeta(cfg, track.ID, src, br, track.Title, track.Artist)
	if err != nil {
		return SavedMusicRecord{}, err
	}
	req, err := http.NewRequestWithContext(dlCtx, http.MethodGet, audioURL, nil)
	if err != nil {
		return SavedMusicRecord{}, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
	resp, err := webrsHTTP().Do(req)
	if err != nil {
		return SavedMusicRecord{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return SavedMusicRecord{}, fmt.Errorf("下载音频失败: HTTP %d", resp.StatusCode)
	}

	saveDir := b.effectiveMusicSaveDir(cfg)
	stem := sanitizeMusicFileStem(track.Artist, track.Title, track.ID)
	ext := inferAudioExt(resp.Header.Get("Content-Type"), audioURL)
	audioPath := filepath.Join(saveDir, stem+ext)
	tmpPath := audioPath + ".part"
	f, err := os.Create(tmpPath)
	if err != nil {
		return SavedMusicRecord{}, fmt.Errorf("创建本地文件失败: %w", err)
	}
	written, copyErr := io.Copy(f, io.LimitReader(resp.Body, 250<<20))
	closeErr := f.Close()
	if copyErr != nil || closeErr != nil || written < 4096 {
		_ = os.Remove(tmpPath)
		if copyErr != nil {
			return SavedMusicRecord{}, copyErr
		}
		return SavedMusicRecord{}, errors.New("下载音频数据不完整")
	}
	if err := os.Rename(tmpPath, audioPath); err != nil {
		_ = os.Remove(tmpPath)
		return SavedMusicRecord{}, err
	}

	rec := SavedMusicRecord{
		Key:       key,
		ID:        track.ID,
		Source:    src,
		Title:     track.Title,
		Artist:    track.Artist,
		Album:     track.Album,
		Quality:   actualQ,
		AudioPath: audioPath,
		SizeBytes: written,
		SavedAt:   time.Now().UnixMilli(),
	}

	// 自动补全同名 .lrc 歌词
	if cfg.SaveLyric {
		if lrc, tlrc, lErr := b.musicOnlineResolveLyric(cfg, track.ID, src); lErr == nil && strings.TrimSpace(lrc) != "" {
			fullLrc := strings.TrimSpace(lrc)
			if strings.TrimSpace(tlrc) != "" {
				fullLrc += "\n\n" + strings.TrimSpace(tlrc)
			}
			lrcPath := filepath.Join(saveDir, stem+".lrc")
			if os.WriteFile(lrcPath, []byte(fullLrc), 0o644) == nil {
				rec.LyricPath = lrcPath
			}
		}
	}

	// 自动补全封面 .jpg
	if cfg.SaveCover {
		coverURL := strings.TrimSpace(track.CoverURL)
		if coverURL == "" {
			picID := track.PicID
			if picID == "" {
				picID = track.ID
			}
			if u, cErr := b.musicOnlineResolveCoverURL(cfg, picID, src, 500); cErr == nil {
				coverURL = u
			}
		}
		if strings.HasPrefix(coverURL, "http") {
			if cReq, err := http.NewRequestWithContext(dlCtx, http.MethodGet, coverURL, nil); err == nil {
				cReq.Header.Set("User-Agent", "Mozilla/5.0")
				if cResp, err := webrsHTTP().Do(cReq); err == nil {
					if cResp.StatusCode == http.StatusOK {
						if imgBytes, err := io.ReadAll(io.LimitReader(cResp.Body, 10<<20)); err == nil && len(imgBytes) > 512 {
							coverPath := filepath.Join(saveDir, stem+".jpg")
							if os.WriteFile(coverPath, imgBytes, 0o644) == nil {
								rec.CoverPath = coverPath
							}
						}
					}
					_ = cResp.Body.Close()
				}
			}
		}
	}

	b.recordSavedMusicTrack(rec)
	return rec, nil
}

// triggerSaveOnPlayAsync 边听边存异步钩子（同一曲目去重，绝不阻塞播流）。
func (b *Bridge) triggerSaveOnPlayAsync(cfg MusicOnlineConfig, id, source, title, artist, album, coverURL, br string) {
	if !cfg.SaveOnPlay || strings.TrimSpace(id) == "" {
		return
	}
	go func() {
		_, _ = b.SaveTrackToNASLibrary(context.Background(), cfg, MusicOnlineTrack{
			ID:       id,
			Source:   source,
			Title:    title,
			Artist:   artist,
			Album:    album,
			CoverURL: coverURL,
		}, br)
	}()
}
