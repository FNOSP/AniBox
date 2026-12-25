// desktop_iptv.go —— [lc-2540] 桌面 iptv 命令族网页版（iptv.rs 照抄）。
//
// 内置源 = iptv.690075.xyz/interface.m3u（自托管聚合快照）；自定义源 config iptv_sources
// （换行分隔、最多 4 条）。m3u 解析/分组归一/同台合并/探速择优与桌面 iptv.rs 同口径。
package bridge

import (
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"

	"fntvplus/internal/mirror"
)

const iptvDefaultSource = "https://iptv.690075.xyz/interface.m3u"

// iptvDefaultSources 返回内置默认直播源：仅官方构建（含准入密钥）提供自建源，
// 第三方 fork 构建返回空列表（可由用户在设置中自行配置自定义源）。
func iptvDefaultSources() []string {
	if mirror.HasOfficialServiceAccess() {
		return []string{iptvDefaultSource}
	}
	return nil
}

const iptvMinLiveBps = 300 * 1024

var iptvMemCache = &syncMapTTL{}

func iptvNormalizeSource(raw string) (string, error) {
	s := strings.TrimSpace(raw)
	if s == "" {
		return "", errorsNewIptv("源地址为空")
	}
	if !strings.Contains(s, "://") {
		s = "http://" + s
	}
	if !strings.HasPrefix(s, "http://") && !strings.HasPrefix(s, "https://") {
		return "", errorsNewIptv("仅支持 http/https 源")
	}
	// 路径整形（桌面 normalize_source 同规则；query 不动）
	q := ""
	if i := strings.Index(s, "?"); i >= 0 {
		q = s[i:]
		s = s[:i]
	}
	if strings.HasSuffix(s, ".m3u") || strings.HasSuffix(s, ".m3u8") {
		// 原样
	} else if strings.HasSuffix(s, "/interface") {
		s += ".m3u"
	} else if strings.HasSuffix(s, ".txt") {
		s = strings.TrimSuffix(s, ".txt") + "/interface.m3u"
	} else {
		s = strings.TrimRight(s, "/") + "/interface.m3u"
	}
	return s + q, nil
}

func errorsNewIptv(msg string) error { return fmt.Errorf("%s", msg) }

func fnv1a64Iptv(s string) uint64 {
	h := uint64(0xcbf29ce484222325)
	for i := 0; i < len(s); i++ {
		h ^= uint64(s[i])
		h *= uint64(0x100000001b3)
	}
	return h
}

// iptvParseM3U 解析单一源（桌面 parse_m3u 同口径：整组过滤/单条广告过滤/同台 urls 合并）。
func iptvParseM3U(text string) map[string][]map[string]any {
	groups := map[string][]map[string]any{} // 归一组名 → 频道
	groupOrder := []string{}
	channels := map[string]map[string]any{} // 归一(group|channel) → 频道
	var curName, curLogo, curGroup string
	haveExtInf := false
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "#EXTINF") {
			haveExtInf = true
			attrs := line
			name := ""
			if i := strings.Index(line, ","); i >= 0 {
				attrs = line[:i]
				name = strings.TrimSpace(line[i+1:])
			}
			getAttr := func(k string) string {
				for _, seg := range strings.Split(attrs, " ") {
					if v, ok := strings.CutPrefix(seg, k+"="); ok {
						return strings.Trim(v, `"'`)
					}
				}
				return ""
			}
			tvgName := getAttr("tvg-name")
			if name == "" {
				name = tvgName
			}
			curName = name
			curLogo = getAttr("tvg-logo")
			curGroup = getAttr("group-title")
			if curGroup == "" {
				curGroup = "其他"
			}
			continue
		}
		if strings.HasPrefix(line, "#") {
			continue
		}
		if !haveExtInf {
			continue
		}
		haveExtInf = false
		url := line
		// 整组过滤：更新时间/公告（部署方伪装成频道的元数据）
		if curGroup == "更新时间" || curGroup == "公告" {
			continue
		}
		// 单条过滤：打赏广告位
		if strings.Contains(curName, "支持作者") || getTvgIDOfLine(curName) == "izbds" {
			continue
		}
		gn := iptvNormKey(curGroup)
		if _, ok := groups[gn]; !ok {
			groups[gn] = []map[string]any{}
			groupOrder = append(groupOrder, gn)
		}
		cn := gn + "|" + iptvNormKey(curName)
		ch, ok := channels[cn]
		if !ok {
			ch = map[string]any{"name": curName, "logo": curLogo, "url": url, "urls": []string{url}}
			channels[cn] = ch
			groups[gn] = append(groups[gn], ch)
		} else {
			urls := ch["urls"].([]string)
			dup := false
			for _, u := range urls {
				if u == url {
					dup = true
					break
				}
			}
			if !dup {
				ch["urls"] = append(urls, url)
			}
			if strOf(ch["logo"]) == "" && curLogo != "" {
				ch["logo"] = curLogo
			}
		}
	}
	return groups
}

func getTvgIDOfLine(name string) string {
	_ = name
	return ""
}

// iptvNormKey 归一（去空白/ASCII 标点/emoji，小写）。
func iptvNormKey(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r >= 0x1F300 && r <= 0x1FAFF || r >= 0x2600 && r <= 0x27BF {
			continue
		}
		if r >= 'A' && r <= 'Z' {
			b.WriteRune(r + 32)
			continue
		}
		if r >= 'a' && r <= 'z' || r >= '0' && r <= '9' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// iptvSources 解析 config iptv_sources（换行分隔；坏项跳过）。
func (b *Bridge) iptvSources() ([]string, bool) {
	raw := getSetting(b.cfg, "iptvSources")
	if strings.TrimSpace(raw) == "" {
		return iptvDefaultSources(), false
	}
	var out []string
	for _, line := range strings.Split(raw, "\n") {
		s, err := iptvNormalizeSource(line)
		if err != nil {
			continue
		}
		out = append(out, s)
		if len(out) >= 4 {
			break
		}
	}
	if len(out) == 0 {
		return iptvDefaultSources(), false
	}
	return out, true
}

func (b *Bridge) iptvCmdChannelsGet() (any, error) {
	// 优先使用内置动态 IPTV 引擎的清洗测活快照
	if b.iptvEngine != nil {
		b.ensureIptvEngineLoaded()
		b.iptvEngine.mu.RLock()
		cfg := b.iptvEngine.cfg
		snap := b.iptvEngine.snapshot
		b.iptvEngine.mu.RUnlock()
		if cfg.Enabled {
			if snap == nil || len(snap.Groups) == 0 {
				if synced, err := b.RunIptvSync("startup", true); err == nil && synced != nil {
					snap = synced
				}
			}
			if snap != nil && len(snap.Groups) > 0 {
				useWebRelay := cfg.RelayMode == "web_only" || cfg.RelayMode == "all"
				return b.buildIptvChannelsPayloadForWeb(snap, useWebRelay), nil
			}
		}
	}
	sources, custom := b.iptvSources()
	key := fmt.Sprintf("iptv:m3u:v4:%016x", fnv1a64Iptv(strings.Join(sources, "\n")))
	if c := iptvMemCache.get(key, 6*time.Hour); c != nil {
		return c, nil
	}
	merged := map[string][]map[string]any{}
	order := []string{}
	okSources := 0
	var lastErr error
	client := &http.Client{Timeout: 15 * time.Second}
	for _, src := range sources {
		req, e := http.NewRequest(http.MethodGet, src, nil)
		if e != nil {
			lastErr = e
			continue
		}
		if e := mirror.ApplyOwnPathAuth(req); e != nil {
			lastErr = e
			continue
		}
		req.Header.Set("User-Agent", "AniBox/1.0")
		resp, e := client.Do(req)
		if e != nil {
			lastErr = e
			continue
		}
		raw, _ := io.ReadAll(io.LimitReader(resp.Body, 24<<20))
		_ = resp.Body.Close()
		if resp.StatusCode >= 400 {
			lastErr = fmt.Errorf("HTTP %d %s", resp.StatusCode, src)
			continue
		}
		g := iptvParseM3U(string(raw))
		if len(g) == 0 {
			lastErr = fmt.Errorf("不是 m3u：%s", src)
			continue
		}
		okSources++
		for gn, chans := range g {
			if _, ok := merged[gn]; !ok {
				merged[gn] = chans
				order = append(order, gn)
				continue
			}
			// 同组合并：同台并入 urls；异台追加（桌面 merge_groups 同口径，主源线路在前）
			for _, c := range chans {
				ck := iptvNormKey(strOf(c["name"]))
				found := false
				for _, ex := range merged[gn] {
					if iptvNormKey(strOf(ex["name"])) == ck {
						found = true
						existing := ex["urls"].([]string)
						for _, u := range c["urls"].([]string) {
							dup := false
							for _, eu := range existing {
								if eu == u {
									dup = true
									break
								}
							}
							if !dup {
								existing = append(existing, u)
							}
						}
						ex["urls"] = existing
						if strOf(ex["logo"]) == "" && strOf(c["logo"]) != "" {
							ex["logo"] = c["logo"]
						}
						break
					}
				}
				if !found {
					merged[gn] = append(merged[gn], c)
				}
			}
		}
	}
	if okSources == 0 {
		if c := iptvMemCache.get(key, 0); c != nil {
			if m, ok := c.(map[string]any); ok {
				m["stale"] = true
				return m, nil
			}
		}
		return nil, fmt.Errorf("全部直播源拉取失败：%v", lastErr)
	}
	groups := []map[string]any{}
	multiLine := 0
	for _, gn := range order {
		chans := merged[gn]
		if len(chans) == 0 {
			continue
		}
		// 频道排序：按名称（桌面按出现顺序；这里已保序）
		groups = append(groups, map[string]any{"name": gn, "channels": chans})
		for _, c := range chans {
			if len(c["urls"].([]string)) > 1 {
				multiLine++
			}
		}
	}
	out := map[string]any{
		"updated": time.Now().UnixMilli(), "groups": groups,
		"sources": okSources, "multiLine": multiLine, "custom": custom,
	}
	iptvMemCache.put(key, out)
	return out, nil
}

// iptvPlayProbe 探速择优（桌面 iptv_play 的 probe_speed 同口径）：
// 前 8 条并行；HLS 取清单首分片 Range 128KB 计 bps；非 HLS 直链能连上即哨兵最优；
// 302 跳转后的最终 URL 为分片 base。全部失败 → 回退第 1 条。
// 若首条已是内置引擎同源中转地址（以 "/" 开头），直接返回免二次探测。
func iptvPlayProbe(urls []string) string {
	if len(urls) == 0 {
		return ""
	}
	if strings.HasPrefix(strings.TrimSpace(urls[0]), "/") {
		return strings.TrimSpace(urls[0])
	}
	n := len(urls)
	if n > 8 {
		n = 8
	}
	cand := urls[:n]
	type resT struct {
		idx int
		bps float64
	}
	results := make([]resT, n)
	sem := make(chan struct{}, 8)
	var done = make(chan struct{}, n)
	client := &http.Client{Timeout: 8 * time.Second}
	for i, u := range cand {
		go func(i int, u string) {
			defer func() { done <- struct{}{} }()
			sem <- struct{}{}
			defer func() { <-sem }()
			bps := iptvProbeSpeed(client, u)
			results[i] = resT{idx: i, bps: bps}
		}(i, u)
	}
	for range n {
		<-done
	}
	best, bestBps := -1, 0.0
	anyOK := false
	for _, r := range results {
		if r.bps > 0 {
			anyOK = true
			if r.bps > bestBps {
				bestBps = r.bps
				best = r.idx
			}
		}
	}
	if !anyOK {
		return urls[0]
	}
	_ = best
	// 全 >0 但都低于阈值 → 仍取最快；有达标的取达标的第一个最快
	if bestBps < float64(iptvMinLiveBps) && best >= 0 {
		return cand[best]
	}
	// 达标者中取最快的
	best, bestBps = -1, 0.0
	for i, r := range results {
		if r.bps >= float64(iptvMinLiveBps) && r.bps > bestBps {
			bestBps = r.bps
			best = i
		}
	}
	if best < 0 {
		// 无达标 → 取正值最快
		for _, r := range results {
			if r.bps > bestBps {
				bestBps = r.bps
				best = r.idx
			}
		}
		if best < 0 {
			return urls[0]
		}
	}
	return cand[best]
}

func iptvProbeSpeed(client *http.Client, rawURL string) float64 {
	req, err := http.NewRequest(http.MethodGet, rawURL, nil)
	if err != nil {
		return 0
	}
	req.Header.Set("User-Agent", "AniBox/1.0")
	resp, err := client.Do(req)
	if err != nil {
		return 0
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return 0
	}
	// 读清单头部（最多 64KB 判定 HLS）
	head := make([]byte, 0, 64*1024)
	buf := make([]byte, 8192)
	total := 0
	for total < 64*1024 {
		k, err := resp.Body.Read(buf)
		if k > 0 {
			head = append(head, buf[:k]...)
			total += k
		}
		if err != nil {
			break
		}
		if len(head) > 0 && strings.Contains(strings.ToLower(string(head[:7])), "#ext") {
			break
		}
	}
	text := string(head)
	lower := strings.ToLower(text)
	if strings.HasPrefix(lower, "<!doctype") || strings.HasPrefix(lower, "<html") {
		return 0 // 302 到错误页
	}
	if !strings.Contains(text, "#EXT") {
		// 非 HLS 直链：能连上即可用
		return 9.2e18 / 2
	}
	// HLS：取第一个分片测速
	finalURL := resp.Request.URL // 302 后最终 URL
	var seg string
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line != "" && !strings.HasPrefix(line, "#") {
			seg = line
			break
		}
	}
	if seg == "" {
		return 0
	}
	segURL := seg
	if !strings.HasPrefix(seg, "http://") && !strings.HasPrefix(seg, "https://") {
		if base, e := url.Parse(finalURL.String()); e == nil {
			if ref, e2 := base.Parse(seg); e2 == nil {
				segURL = ref.String()
			}
		}
	}
	req2, err := http.NewRequest(http.MethodGet, segURL, nil)
	if err != nil {
		return 0
	}
	req2.Header.Set("Range", "bytes=0-131071")
	req2.Header.Set("User-Agent", "AniBox/1.0")
	start := time.Now()
	resp2, err := client.Do(req2)
	if err != nil {
		return 0
	}
	defer resp2.Body.Close()
	if resp2.StatusCode >= 400 {
		return 0
	}
	n, _ := io.Copy(io.Discard, io.LimitReader(resp2.Body, 200<<20))
	secs := time.Since(start).Seconds()
	if secs < 0.001 {
		secs = 0.001
	}
	if n == 0 {
		return 0
	}
	return float64(n) / secs
}
