// Package bridge —— music_qq_native.go：参考 chenpingonline/fnos-music-ext 纯 Go 标准库
// 实现 QQ 音乐 zzc 请求签名、桌面端搜索、高清专辑封面与歌词（含翻译）解码。
package bridge

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/sha1"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

const qqMusicNativeUA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// qqRequestSign 参考 chenpingonline/fnos-music-ext internal/qqmusic/native.go 的 zzc 签名校验。
func qqRequestSign(body []byte) string {
	digest := sha1.Sum(body)
	h := strings.ToUpper(hex.EncodeToString(digest[:]))
	var a, b strings.Builder
	for _, i := range []int{23, 14, 6, 36, 16, 7, 19} {
		a.WriteByte(h[i])
	}
	for _, i := range []int{16, 1, 32, 12, 19, 27, 8, 5} {
		b.WriteByte(h[i])
	}
	mask := [20]byte{89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179}
	for i := range digest {
		digest[i] ^= mask[i]
	}
	mix := strings.NewReplacer("/", "", "+", "", "=", "").Replace(base64.StdEncoding.EncodeToString(digest[:]))
	return strings.ToLower("zzc" + a.String() + mix + b.String())
}

func (b *Bridge) qqMusicCGI(ctx context.Context, module, method string, param any) (json.RawMessage, error) {
	guidBytes := make([]byte, 16)
	_, _ = rand.Read(guidBytes)
	body, _ := json.Marshal(map[string]any{
		"comm": map[string]any{
			"ct":     19,
			"cv":     2201,
			"format": "json",
			"guid":   hex.EncodeToString(guidBytes),
		},
		"req_0": map[string]any{
			"module": module,
			"method": method,
			"param":  param,
		},
	})
	endpoint := "https://u.y.qq.com/cgi-bin/musicu.fcg"
	if module == "music.search.SearchCgiService" {
		endpoint = "https://u.y.qq.com/cgi-bin/musics.fcg?sign=" + qqRequestSign(body)
	}
	if ctx == nil {
		ctx = context.Background()
	}
	reqCtx, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	req, err := http.NewRequestWithContext(reqCtx, http.MethodPost, endpoint, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Referer", "https://y.qq.com/")
	req.Header.Set("User-Agent", qqMusicNativeUA)
	resp, err := b.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("QQ 音乐接口返回 HTTP %d", resp.StatusCode)
	}
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
	if err != nil {
		return nil, err
	}
	var reply struct {
		Code int `json:"code"`
		Item struct {
			Code int             `json:"code"`
			Data json.RawMessage `json:"data"`
		} `json:"req_0"`
	}
	if err := json.Unmarshal(raw, &reply); err != nil {
		return nil, err
	}
	if reply.Code != 0 || reply.Item.Code != 0 || len(reply.Item.Data) == 0 {
		return nil, fmt.Errorf("QQ 音乐接口错误 (%d/%d)", reply.Code, reply.Item.Code)
	}
	return reply.Item.Data, nil
}

func qqAlbumCoverURL(albumMid string) string {
	albumMid = strings.TrimSpace(albumMid)
	if albumMid == "" {
		return ""
	}
	return "https://y.qq.com/music/photo_new/T002R500x500M000" + albumMid + ".jpg"
}

func (b *Bridge) searchQQMusicNative(ctx context.Context, keyword string, page, count int) ([]MusicOnlineTrack, error) {
	if page < 1 {
		page = 1
	}
	if count <= 0 || count > 30 {
		count = 20
	}
	raw, err := b.qqMusicCGI(ctx, "music.search.SearchCgiService", "DoSearchForQQMusicDesktop", map[string]any{
		"query":        keyword,
		"search_type":  0,
		"num_per_page": count,
		"page_num":     page,
	})
	if err != nil {
		return nil, err
	}
	var data struct {
		Body struct {
			Song struct {
				List []map[string]any `json:"list"`
			} `json:"song"`
		} `json:"body"`
	}
	if err := json.Unmarshal(raw, &data); err != nil {
		return nil, err
	}
	out := make([]MusicOnlineTrack, 0, len(data.Body.Song.List))
	for _, row := range data.Body.Song.List {
		mid := anyToString(row["mid"])
		if mid == "" {
			mid = anyToString(row["songmid"])
		}
		title := anyToString(row["title"])
		if title == "" {
			title = anyToString(row["name"])
		}
		if mid == "" || title == "" {
			continue
		}
		var artists []string
		if singers, ok := row["singer"].([]any); ok {
			for _, s := range singers {
				if sm, ok2 := s.(map[string]any); ok2 {
					if nm := anyToString(sm["name"]); nm != "" {
						artists = append(artists, nm)
					}
				}
			}
		}
		albumName := ""
		albumMid := ""
		if am, ok := row["album"].(map[string]any); ok {
			albumName = anyToString(am["title"])
			if albumName == "" {
				albumName = anyToString(am["name"])
			}
			albumMid = anyToString(am["mid"])
		}
		dur := anyToInt64(row["interval"]) * 1000
		out = append(out, MusicOnlineTrack{
			ID:       mid,
			Title:    title,
			Artist:   strings.Join(artists, " / "),
			Artists:  artists,
			Album:    albumName,
			Source:   "tencent",
			PicID:    albumMid,
			UrlID:    mid,
			LyricID:  mid,
			CoverURL: qqAlbumCoverURL(albumMid),
			Duration: dur,
		})
	}
	if len(out) == 0 {
		return nil, errors.New("QQ 音乐搜索无结果")
	}
	return out, nil
}

func (b *Bridge) getQQMusicLyricsNative(ctx context.Context, songMid string) (string, string, error) {
	raw, err := b.qqMusicCGI(ctx, "music.musichallSong.PlayLyricInfo", "GetPlayLyricInfo", map[string]any{
		"songMid": songMid,
		"crypt":   0,
		"qrc":     0,
		"qrc_t":   0,
		"lrc_t":   0,
		"trans":   1,
		"trans_t": 0,
		"roma":    0,
		"roma_t":  0,
		"type":    1,
	})
	if err != nil {
		return "", "", err
	}
	var obj map[string]any
	if err := json.Unmarshal(raw, &obj); err != nil {
		return "", "", err
	}
	decode := func(s string) string {
		s = strings.TrimSpace(s)
		if s == "" {
			return ""
		}
		if b64, err := base64.StdEncoding.DecodeString(s); err == nil {
			return string(b64)
		}
		return s
	}
	return decode(anyToString(obj["lyric"])), decode(anyToString(obj["trans"])), nil
}
