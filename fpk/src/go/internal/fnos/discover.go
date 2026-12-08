// Package fnos —— 飞牛影视本机上游智能发现与连通验证。
//
// 解决三类真机常见故障：
//  1. 旧版将 http://127.0.0.1:17777 作为第一兜底并写死进 config.json，导致非 17777 端口
//     （默认 5666/5667 或自定义系统 Web 端口）的用户登录永久报 connection refused；
//  2. 用户关闭了 HTTP 5666 仅开 HTTPS 5667（或自定义 HTTPS 端口），仅测 HTTP 会漏判；
//  3. 开机启动顺序竞态（AniBox 先于飞牛影视启动）或用户后续修改飞牛 Web 端口时，
//     支持运行时按需重新探测并热更新上游，无需卸载重装或手动 SSH 改配置。
package fnos

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"os"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// DiscoverOptions 控制飞牛上游自动发现行为。
type DiscoverOptions struct {
	Explicit        string   // 命令行 --upstream
	EnvUpstream     string   // 环境变量 FNTV_UPSTREAM
	ExcludePorts    []int    // 排除的本地端口（如 AniBox 自身监听端口，防自探测死循环）
	ExtraCandidates []string // 额外候选（主要供测试或特定环境注入）
	ScanProcNet     bool     // 常用端口未命中时是否从 /proc/net/tcp{,6} 发现本机自定义监听端口
}

var probeClient = &http.Client{
	Timeout: 900 * time.Millisecond,
	Transport: &http.Transport{
		Proxy:               nil,
		DisableKeepAlives:   true,
		TLSClientConfig:     &tls.Config{InsecureSkipVerify: true},
		DialContext:         (&net.Dialer{Timeout: 450 * time.Millisecond}).DialContext,
		TLSHandshakeTimeout: 500 * time.Millisecond,
	},
	CheckRedirect: func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	},
}

// nonWebPorts 扫描 /proc/net/tcp 监听端口时直接跳过的常见非飞牛 Web 服务端口。
var nonWebPorts = map[int]bool{
	22: true, 25: true, 53: true, 111: true, 139: true, 445: true,
	548: true, 631: true, 873: true, 2049: true, 3306: true,
	5353: true, 5432: true, 6379: true, 9100: true, 11211: true, 27017: true,
}

// IsLoopbackURL 判断 URL 是否指向本机回环地址。
func IsLoopbackURL(raw string) bool {
	u, err := url.Parse(strings.TrimSpace(raw))
	if err != nil || u.Host == "" {
		return false
	}
	return isLoopbackHost(u.Hostname())
}

func isLoopbackHost(host string) bool {
	h := strings.ToLower(strings.Trim(strings.TrimSpace(host), "[]"))
	if h == "localhost" || strings.HasSuffix(h, ".localhost") {
		return true
	}
	addr, err := netip.ParseAddr(h)
	if err != nil {
		return false
	}
	return addr.Unmap().IsLoopback()
}

// ProbeUpstream 验证 rawBase 是否指向真正可响应的飞牛影视服务。
// 若该端口为 HTTP→HTTPS 强制跳转（如 5666→5667），会跟随跳转并优先返回可直接连通的最终基准地址。
func ProbeUpstream(ctx context.Context, rawBase string) (string, bool) {
	base := strings.TrimRight(strings.TrimSpace(rawBase), "/")
	if base == "" {
		return "", false
	}
	baseU, err := url.Parse(base)
	if err != nil || (baseU.Scheme != "http" && baseU.Scheme != "https") || baseU.Host == "" {
		return "", false
	}
	if ctx == nil {
		ctx = context.Background()
	}

	curURL := base + "/v/api/v1/sys/config"
	finalBase := base
	for hop := 0; hop < 4; hop++ {
		curU, err := url.Parse(curURL)
		if err != nil {
			return "", false
		}
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, curURL, nil)
		if err != nil {
			return "", false
		}
		req.Header.Set("User-Agent", "Mozilla/5.0 anibox-probe")

		resp, err := probeClient.Do(req)
		if err != nil && hop > 0 && !isLoopbackHost(curU.Hostname()) {
			// 重定向指向局域网 IP（如 https://192.168.0.201:5667）而本机回环直拨同端口可达时回退 127.0.0.1
			if p := curU.Port(); p != "" {
				fb := *curU
				fb.Host = net.JoinHostPort("127.0.0.1", p)
				fbReq, rerr := http.NewRequestWithContext(ctx, http.MethodGet, fb.String(), nil)
				if rerr == nil {
					fbReq.Header.Set("User-Agent", "Mozilla/5.0 anibox-probe")
					if fbResp, ferr := probeClient.Do(fbReq); ferr == nil {
						resp, err = fbResp, nil
						curU = &fb
						curURL = fb.String()
					}
				}
			}
		}
		if err != nil {
			return "", false
		}

		if resp.StatusCode == http.StatusMovedPermanently ||
			resp.StatusCode == http.StatusFound ||
			resp.StatusCode == http.StatusSeeOther ||
			resp.StatusCode == http.StatusTemporaryRedirect ||
			resp.StatusCode == http.StatusPermanentRedirect {
			loc := strings.TrimSpace(resp.Header.Get("Location"))
			_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
			_ = resp.Body.Close()
			if loc == "" {
				return "", false
			}
			nextU, perr := curU.Parse(loc)
			if perr != nil || nextU.Host == "" {
				return "", false
			}
			// 若原始就是本机回环，且跳到同机其它端口（如 5666→5667），优先用回环地址继续探
			if isLoopbackHost(baseU.Hostname()) && !isLoopbackHost(nextU.Hostname()) && nextU.Port() != "" {
				loopNext := *nextU
				loopNext.Host = net.JoinHostPort("127.0.0.1", nextU.Port())
				curURL = loopNext.String()
				finalBase = loopNext.Scheme + "://" + loopNext.Host
			} else {
				curURL = nextU.String()
				finalBase = nextU.Scheme + "://" + nextU.Host
			}
			continue
		}

		body, _ := io.ReadAll(io.LimitReader(resp.Body, 64*1024))
		_ = resp.Body.Close()
		if looksLikeFnOSSysConfig(resp.StatusCode, body) {
			return strings.TrimRight(finalBase, "/"), true
		}
		return "", false
	}
	return "", false
}

// looksLikeFnOSSysConfig 校验响应是否符合飞牛影视 /v/api/v1/sys/config 的 JSON 响应特征。
func looksLikeFnOSSysConfig(status int, body []byte) bool {
	if status < 200 || status >= 500 || len(body) < 2 {
		return false
	}
	trimmed := strings.TrimSpace(string(body))
	if !strings.HasPrefix(trimmed, "{") {
		return false
	}
	var doc map[string]any
	if err := json.Unmarshal([]byte(trimmed), &doc); err != nil {
		return false
	}
	codeRaw, hasCode := doc["code"]
	if !hasCode {
		return false
	}
	codeNum, ok := codeRaw.(float64)
	if !ok {
		return false
	}
	if codeNum == 0 {
		if dataObj, ok := doc["data"].(map[string]any); ok {
			if _, ok := dataObj["nas_oauth"]; ok {
				return true
			}
			if _, ok := dataObj["version"]; ok {
				return true
			}
			if _, ok := dataObj["server_id"]; ok {
				return true
			}
			if len(dataObj) > 0 {
				return true
			}
		}
		return false
	}
	// 部分版本对未带完整 Authx 的请求返回带 code+msg 的飞牛标准 JSON（如 code=5000 invalid sign），也确认是飞牛影视接口
	if msg, ok := doc["msg"].(string); ok && strings.TrimSpace(msg) != "" {
		return true
	}
	return false
}

// DiscoverUpstream 按优先级自动发现本机真实可达的飞牛影视上游地址：
//  1. 显式 --upstream / FNTV_UPSTREAM；
//  2. fnOS 注入环境变量（TRIM_SYS_WEB_PORT / TRIM_SYS_WEB_HTTPS_PORT / TRIM_SYS_HTTPS_PORT）；
//  3. 飞牛标准与常见端口（5666 HTTP、5667 HTTPS、8005、17777、80、443）；
//  4. 若以上均未命中且开启 ScanProcNet，只读扫描 /proc/net/tcp{,6} 中的本机 LISTEN 端口并发验证；
//  5. 全部不可达时返回官方默认 http://127.0.0.1:5666 且 verified=false（绝不默认死 17777）。
func DiscoverUpstream(ctx context.Context, opts DiscoverOptions) (string, bool) {
	if ctx == nil {
		ctx = context.Background()
	}
	excluded := map[int]bool{}
	for _, p := range opts.ExcludePorts {
		if p > 0 {
			excluded[p] = true
		}
	}

	// 1) 显式指定优先
	for _, raw := range []string{opts.Explicit, opts.EnvUpstream} {
		raw = strings.TrimRight(strings.TrimSpace(raw), "/")
		if raw == "" {
			continue
		}
		if res, ok := ProbeUpstream(ctx, raw); ok {
			return res, true
		}
		// 显式指定时即便暂时未连通也尊重调用方配置
		if u, err := url.Parse(raw); err == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Host != "" {
			return raw, false
		}
	}

	// 2) 组装标准候选列表（去重 + 排除自身端口）
	var candidates []string
	seen := map[string]bool{}
	triedPorts := map[int]bool{}
	addCandidate := func(raw string) {
		raw = strings.TrimRight(strings.TrimSpace(raw), "/")
		if raw == "" || seen[raw] {
			return
		}
		u, err := url.Parse(raw)
		if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
			return
		}
		if isLoopbackHost(u.Hostname()) {
			if p := portOfURL(u); p > 0 {
				if excluded[p] {
					return
				}
				triedPorts[p] = true
			}
		}
		seen[raw] = true
		candidates = append(candidates, raw)
	}

	for _, extra := range opts.ExtraCandidates {
		addCandidate(extra)
	}
	if p := strings.TrimSpace(os.Getenv("TRIM_SYS_WEB_PORT")); p != "" {
		addCandidate("http://127.0.0.1:" + p)
		addCandidate("https://127.0.0.1:" + p)
	}
	for _, envKey := range []string{"TRIM_SYS_WEB_HTTPS_PORT", "TRIM_SYS_HTTPS_PORT"} {
		if p := strings.TrimSpace(os.Getenv(envKey)); p != "" {
			addCandidate("https://127.0.0.1:" + p)
		}
	}
	// fnOS 官方默认 5666(HTTP) / 5667(HTTPS) 优先，其次兼容端口
	addCandidate("http://127.0.0.1:5666")
	addCandidate("https://127.0.0.1:5667")
	addCandidate("http://127.0.0.1:8005")
	addCandidate("http://127.0.0.1:17777")
	addCandidate("https://127.0.0.1:17777")
	addCandidate("http://127.0.0.1:80")
	addCandidate("https://127.0.0.1:443")

	for _, c := range candidates {
		if res, ok := ProbeUpstream(ctx, c); ok {
			return res, true
		}
	}

	// 3) 常用端口全未命中：读取 Linux /proc/net/tcp{,6} 监听端口并发探测自定义飞牛端口
	if opts.ScanProcNet {
		ports := discoverLocalListenPorts(excluded, triedPorts)
		if len(ports) > 0 {
			scanCtx, cancel := context.WithTimeout(ctx, 2500*time.Millisecond)
			defer cancel()
			if res, ok := probePortsConcurrent(scanCtx, ports); ok {
				return res, true
			}
		}
	}

	// 4) 兜底返回官方默认 5666（标记 verified=false，提示调用方不要写死进 config.json）
	if p := strings.TrimSpace(os.Getenv("TRIM_SYS_WEB_PORT")); p != "" {
		return "http://127.0.0.1:" + p, false
	}
	return "http://127.0.0.1:5666", false
}

func portOfURL(u *url.URL) int {
	if u == nil {
		return 0
	}
	if p := u.Port(); p != "" {
		n, _ := strconv.Atoi(p)
		return n
	}
	if u.Scheme == "https" {
		return 443
	}
	if u.Scheme == "http" {
		return 80
	}
	return 0
}

func discoverLocalListenPorts(excluded, alreadyTried map[int]bool) []int {
	portSet := map[int]bool{}
	for _, procFile := range []string{"/proc/net/tcp", "/proc/net/tcp6"} {
		b, err := os.ReadFile(procFile)
		if err != nil {
			continue
		}
		for _, p := range parseProcNetTCPListeners(string(b)) {
			if p < 80 || p > 65535 || excluded[p] || alreadyTried[p] || nonWebPorts[p] {
				continue
			}
			portSet[p] = true
		}
	}
	ports := make([]int, 0, len(portSet))
	for p := range portSet {
		ports = append(ports, p)
	}
	sort.Slice(ports, func(i, j int) bool {
		return portPriority(ports[i]) < portPriority(ports[j])
	})
	if len(ports) > 24 {
		ports = ports[:24]
	}
	return ports
}

// parseProcNetTCPListeners 解析 /proc/net/tcp 或 /proc/net/tcp6，提取处于 LISTEN（0A）状态的本地端口。
func parseProcNetTCPListeners(content string) []int {
	seen := map[int]bool{}
	var out []int
	lines := strings.Split(content, "\n")
	for idx, line := range lines {
		if idx == 0 {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 4 {
			continue
		}
		if !strings.EqualFold(fields[3], "0A") { // 0A == TCP_LISTEN
			continue
		}
		localAddr := fields[1]
		colon := strings.LastIndexByte(localAddr, ':')
		if colon < 0 || colon+1 >= len(localAddr) {
			continue
		}
		p64, err := strconv.ParseUint(localAddr[colon+1:], 16, 16)
		if err != nil || p64 == 0 {
			continue
		}
		p := int(p64)
		if !seen[p] {
			seen[p] = true
			out = append(out, p)
		}
	}
	return out
}

func portPriority(p int) int {
	switch {
	case p >= 5600 && p <= 5700:
		return 10000 + p
	case p >= 8000 && p <= 9999:
		return 20000 + p
	case p >= 10000 && p <= 29999:
		return 30000 + p
	default:
		return 40000 + p
	}
}

func probePortsConcurrent(ctx context.Context, ports []int) (string, bool) {
	ctx, cancel := context.WithCancel(ctx)
	defer cancel()

	var (
		wg    sync.WaitGroup
		sem   = make(chan struct{}, 6)
		found = make(chan string, 1)
	)
	for _, p := range ports {
		p := p
		wg.Add(1)
		go func() {
			defer wg.Done()
			select {
			case sem <- struct{}{}:
				defer func() { <-sem }()
			case <-ctx.Done():
				return
			}
			pStr := strconv.Itoa(p)
			for _, candidate := range []string{"http://127.0.0.1:" + pStr, "https://127.0.0.1:" + pStr} {
				if ctx.Err() != nil {
					return
				}
				if res, ok := ProbeUpstream(ctx, candidate); ok {
					select {
					case found <- res:
						cancel()
					default:
					}
					return
				}
			}
		}()
	}

	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()

	select {
	case res := <-found:
		return res, true
	case <-done:
		select {
		case res := <-found:
			return res, true
		default:
			return "", false
		}
	case <-ctx.Done():
		select {
		case res := <-found:
			return res, true
		default:
			return "", false
		}
	}
}
