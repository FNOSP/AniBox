// desktop_subtitle.go —— [lc-2548] 字幕搜索/下载网页版（subtitle_sources.rs 四纯 API 源：
// xunlei / assrt / opensubtitles / guangya。acgrip/subhd 需登录与正则抓页，暂缓）。
//
// OpenSubtitles key：编译期注入 ANIBOX_OPENSUB_KEY（build-fpk 从 secrets/opensubtitles.local 读）。
// 网页端不做本地缓存落盘与 mpv 挂载：下载返回 base64 字节给前端（播放页 blob 加载字幕）。
package bridge

import (
	"crypto/sha1"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const assrtBuiltinToken = "tNjXZUnOJWcHznHDyalNMYqqP6IdDdpQ"

// OpenSubBuiltinKey 编译期注入（-X fntvplus/internal/bridge.OpenSubBuiltinKey=...）。
var OpenSubBuiltinKey = ""

func (b *Bridge) subOSubKey() string {
	if k := getSetting(b.cfg, "sub_osub_key"); k != "" {
		return k
	}
	return OpenSubBuiltinKey
}

func (b *Bridge) subAssrtToken() string {
	if t := getSetting(b.cfg, "sub_assrt_token"); t != "" {
		return t
	}
	return assrtBuiltinToken
}

var subHTTPClient = &http.Client{Timeout: 20 * time.Second}

func subGet(u string, headers map[string]string) ([]byte, int, error) {
	req, err := http.NewRequest(http.MethodGet, u, nil)
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := subHTTPClient.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	return raw, resp.StatusCode, nil
}

func subPostJSON(u string, body string, headers map[string]string) ([]byte, int, error) {
	req, err := http.NewRequest(http.MethodPost, u, strings.NewReader(body))
	if err != nil {
		return nil, 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "Mozilla/5.0 AniBox/4")
	for k, v := range headers {
		req.Header.Set(k, v)
	}
	resp, err := subHTTPClient.Do(req)
	if err != nil {
		return nil, 0, err
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 32<<20))
	return raw, resp.StatusCode, nil
}

// handleSubtitleSearch 六源并发扇出（桌面 subtitle_search 同形状；本轮四纯 API 源）。
func (b *Bridge) handleSubtitleSearch(arg map[string]any) (any, error) {
	query := strings.TrimSpace(strOf(arg["query"]))
	if query == "" {
		return nil, errors.New("搜索关键词为空")
	}
	type itemT struct {
		kind, id, title, hint string
	}
	mu := sync.Mutex{}
	items := []map[string]any{}
	var wg sync.WaitGroup

	// 1. xunlei
	wg.Add(1)
	go func() {
		defer wg.Done()
		raw, st, err := subGet("https://api-shoulei-ssl.xunlei.com/oracle/subtitle?gcid=&cid=&name="+url.QueryEscape(query), nil)
		if err != nil || st >= 400 {
			return
		}
		var v struct {
			Data []map[string]any `json:"data"`
		}
		if json.Unmarshal(raw, &v) != nil {
			return
		}
		mu.Lock()
		defer mu.Unlock()
		for i, d := range v.Data {
			if i >= 10 {
				break
			}
			u := strOf(d["url"])
			if u == "" {
				continue
			}
			ext := strOf(d["ext"])
			hint := "迅雷·" + ext
			if sn := strOf(d["simple_name"]); sn != "" {
				hint = "迅雷·" + sn
			}
			items = append(items, map[string]any{"kind": "xunlei", "id": u, "title": strOf(d["name"]), "hint": hint})
		}
	}()

	// 2. assrt
	wg.Add(1)
	go func() {
		defer wg.Done()
		raw, st, err := subGet(fmt.Sprintf("https://api.assrt.net/v1/sub/search?token=%s&q=%s&no_muxer=1&pos=0", b.subAssrtToken(), url.QueryEscape(query)), nil)
		if err != nil || st >= 400 {
			return
		}
		var v struct {
			Status string `json:"status"`
			Sub    struct {
				Subs []map[string]any `json:"subs"`
			} `json:"sub"`
		}
		if json.Unmarshal(raw, &v) != nil || v.Status != "0" {
			return
		}
		mu.Lock()
		defer mu.Unlock()
		for i, s := range v.Sub.Subs {
			if i >= 10 {
				break
			}
			id := strOf(s["id"])
			if id == "" {
				id = strOf(s["fileid"])
			}
			title := strOr(s["video_chinese_name"], strOr(s["native_name"], strOf(s["videoname"])))
			langDesc := ""
			if lang, ok := s["lang"].(map[string]any); ok {
				langDesc = strOf(lang["desc"])
			}
			items = append(items, map[string]any{"kind": "assrt", "id": id, "title": title, "hint": "assrt·" + langDesc})
		}
	}()

	// 3. opensubtitles
	wg.Add(1)
	go func() {
		defer wg.Done()
		key := b.subOSubKey()
		if key == "" {
			return
		}
		raw, st, err := subGet("https://api.opensubtitles.com/api/v1/subtitles?query="+url.QueryEscape(query)+"&languages=zh-cn,zh,en",
			map[string]string{"Api-Key": key, "User-Agent": "AniBox v4"})
		if err != nil || st >= 400 {
			return
		}
		var v struct {
			Data []map[string]any `json:"data"`
		}
		if json.Unmarshal(raw, &v) != nil {
			return
		}
		mu.Lock()
		defer mu.Unlock()
		for i, d := range v.Data {
			if i >= 10 {
				break
			}
			attrs, _ := d["attributes"].(map[string]any)
			files, _ := attrs["files"].([]any)
			if len(files) == 0 {
				continue
			}
			f0, _ := files[0].(map[string]any)
			fileID := int64Of(f0["file_id"])
			if fileID <= 0 {
				continue
			}
			title := strOf(f0["file_name"])
			if title == "" {
				title = strOf(attrs["release"])
			}
			items = append(items, map[string]any{
				"kind": "osub", "id": fmt.Sprint(fileID), "title": title,
				"hint": "OpenSubs·" + strOf(attrs["language"]),
			})
		}
	}()

	// 4. guangya（匿名；gcid 缺失用 SHA1(query) 顶替）
	wg.Add(1)
	go func() {
		defer wg.Done()
		h := sha1.Sum([]byte(query))
		gcid := strings.ToUpper(hex.EncodeToString(h[:]))
		body := mustJSONCommunity(map[string]any{"gcid": gcid, "name": query, "duration": 0})
		raw, st, err := subPostJSON("https://api.guangyapan.com/misc/v1/get_subtitles", body, nil)
		if err != nil || st >= 400 {
			return
		}
		var v struct {
			Code int `json:"code"`
			Data struct {
				List []map[string]any `json:"list"`
			} `json:"data"`
		}
		if json.Unmarshal(raw, &v) != nil || v.Code != 0 {
			return
		}
		mu.Lock()
		defer mu.Unlock()
		for i, d := range v.Data.List {
			if i >= 10 {
				break
			}
			u := strOf(d["url"])
			if u == "" {
				continue
			}
			items = append(items, map[string]any{"kind": "guangya", "id": u, "title": strOf(d["name"]), "hint": "光雅·" + strOf(d["ext"])})
		}
	}()

	wg.Wait()
	return map[string]any{"query": query, "items": items}, nil
}

var subExtAllowed = map[string]bool{"ass": true, "srt": true, "ssa": true, "vtt": true}

// handleSubtitleDownload 按源取直链下载 → base64 返回（前端 blob 挂载）。
func (b *Bridge) handleSubtitleDownload(arg map[string]any) (any, error) {
	kind := strings.TrimSpace(strOf(arg["kind"]))
	id := strings.TrimSpace(strOf(arg["id"]))
	filename := strings.TrimSpace(strOf(arg["filename"]))
	if kind == "" || id == "" {
		return nil, errors.New("缺少 kind/id")
	}
	direct := id
	title := filename
	switch kind {
	case "xunlei", "guangya":
		// id 即直链
	case "assrt":
		raw, st, err := subGet(fmt.Sprintf("https://api.assrt.net/v1/sub/detail?token=%s&id=%s", b.subAssrtToken(), id), nil)
		if err != nil || st >= 400 {
			return nil, errors.New("assrt 详情请求失败")
		}
		var v struct {
			Status string `json:"status"`
			Sub    struct {
				Subs []struct {
					Filelist []struct {
						URL string `json:"url"`
						F   string `json:"f"`
					} `json:"filelist"`
				} `json:"subs"`
			} `json:"sub"`
		}
		if json.Unmarshal(raw, &v) != nil || v.Status != "0" || len(v.Sub.Subs) == 0 || len(v.Sub.Subs[0].Filelist) == 0 {
			return nil, errors.New("assrt 无可用文件")
		}
		pick := v.Sub.Subs[0].Filelist[0]
		for _, f := range v.Sub.Subs[0].Filelist {
			if subExtAllowed[strings.ToLower(strOf(f.F))] {
				pick = f
				break
			}
		}
		direct = pick.URL
		if title == "" {
			title = pick.F
		}
	case "osub":
		key := b.subOSubKey()
		if key == "" {
			return nil, errors.New("OpenSubtitles 密钥未配置")
		}
		var fileID int64
		fmt.Sscanf(id, "%d", &fileID)
		raw, st, err := subPostJSON("https://api.opensubtitles.com/api/v1/download",
			mustJSONCommunity(map[string]any{"file_id": fileID}),
			map[string]string{"Api-Key": key, "User-Agent": "AniBox v4"})
		if err != nil || st >= 400 {
			return nil, errors.New("OpenSubtitles 下载请求失败")
		}
		var v struct {
			Link     string `json:"link"`
			FileName string `json:"file_name"`
		}
		if json.Unmarshal(raw, &v) != nil || v.Link == "" {
			return nil, errors.New("OpenSubtitles 无下载链接")
		}
		direct = v.Link
		if title == "" {
			title = v.FileName
		}
	default:
		return nil, errors.New("不支持的字幕源（网页端支持 xunlei/assrt/osub/guangya）")
	}

	raw, st, err := subGet(direct, nil)
	if err != nil || st >= 400 {
		return nil, errors.New("字幕下载失败")
	}
	if len(raw) == 0 {
		return nil, errors.New("字幕内容为空")
	}
	if title == "" {
		title = "subtitle"
	}
	return map[string]any{
		"mounted": false,
		"title":   title,
		"data":    base64.StdEncoding.EncodeToString(raw),
	}, nil
}
