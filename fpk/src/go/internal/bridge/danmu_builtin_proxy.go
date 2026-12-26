// Package bridge —— danmu_builtin_proxy.go：内置弹幕引擎代理配置、纯 Go HTTP-to-SOCKS5 桥与连通性测试。
//
// 职责：
//   1. 管理内置 danmu_api 的正向代理设置（支持 http:// / https:// / socks5:// / socks5h://，含账密），
//      通过 NODE_USE_ENV_PROXY / HTTP_PROXY / HTTPS_PROXY / NO_PROXY 注入，热更新即时生效。
//   2. 当用户填写 socks5:// 或 socks5h:// 时，自动在 127.0.0.1 启动轻量本地 HTTP-to-SOCKS5 桥，
//      令 Node.js undici.ProxyAgent 零额外依赖即可无缝穿透 SOCKS5 代理。
//   3. 提供「仅海外源走代理（国内源高速直连）」与「全部流量走代理」分流模式，并兼容原生 PROXY_URL 反代规则。
//   4. 提供 /proxy-test 连通性探测，并发实测经代理访问巴哈姆特与 TMDB 并返回状态与延迟。
package bridge

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

// 国内主流弹幕与影视平台域名白名单（分流模式为「仅海外源走代理」时自动写入 NO_PROXY 走高速直连）。
const builtinDanmuChinaNoProxy = "127.0.0.1,localhost,qq.com,youku.com,iqiyi.com,mgtv.com,bilibili.com,biliapi.net,miguvideo.com,douban.com,doubanio.com,360kan.com,sohu.com,le.com,ixigua.com,renren.pro,hanjutv.com,hongguo.com"

// BuiltinDanmuProxyConfig 前端读写的代理配置模型。
type BuiltinDanmuProxyConfig struct {
	Enabled      bool   `json:"enabled"`
	Mode         string `json:"mode"`         // "overseas" | "all"
	Server       string `json:"server"`       // http(s)://... 或 socks5(h)://...
	ExtraNoProxy string `json:"extraNoProxy"` // 用户额外直连域名（逗号分隔）
	ReverseProxy string `json:"reverseProxy"` // 兼容原生 PROXY_URL（如 bahamut@https://... 或 @https://...）
	EffectiveUrl string `json:"effectiveUrl"` // 当前实际注入给 Node 的代理地址（仅展示是否经 SOCKS5 桥）
}

// BuiltinDanmuProxyProbeItem 单个探测目标的连通测试结果。
type BuiltinDanmuProxyProbeItem struct {
	Name       string `json:"name"`
	Target     string `json:"target"`
	OK         bool   `json:"ok"`
	StatusCode int    `json:"statusCode,omitempty"`
	LatencyMs  int64  `json:"latencyMs"`
	Error      string `json:"error,omitempty"`
}

func isSocks5Scheme(raw string) bool {
	s := strings.ToLower(strings.TrimSpace(raw))
	return strings.HasPrefix(s, "socks5://") || strings.HasPrefix(s, "socks5h://")
}

func normalizeProxyMode(mode string) string {
	if strings.EqualFold(strings.TrimSpace(mode), "all") {
		return "all"
	}
	return "overseas"
}

func buildEffectiveNoProxy(mode, extra string) string {
	base := "127.0.0.1,localhost"
	if normalizeProxyMode(mode) == "overseas" {
		base = builtinDanmuChinaNoProxy
	}
	seen := make(map[string]bool)
	var parts []string
	addList := func(raw string) {
		for _, seg := range strings.Split(raw, ",") {
			t := strings.TrimSpace(seg)
			if t == "" {
				continue
			}
			k := strings.ToLower(t)
			if !seen[k] {
				seen[k] = true
				parts = append(parts, t)
			}
		}
	}
	addList(base)
	addList(extra)
	return strings.Join(parts, ",")
}

func maskProxyURLForNonAdmin(raw string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	return strings.Repeat("*", len([]rune(raw)))
}

// ───────────────────────── 纯 Go 轻量 HTTP-to-SOCKS5 代理桥 ─────────────────────────

type danmuSocks5Bridge struct {
	mu       sync.Mutex
	upstream string
	ln       net.Listener
	srv      *http.Server
	localURL string
}

func (sb *danmuSocks5Bridge) ensure(upstream string) (string, error) {
	upstream = strings.TrimSpace(upstream)
	sb.mu.Lock()
	defer sb.mu.Unlock()
	if sb.ln != nil && sb.upstream == upstream && sb.localURL != "" {
		return sb.localURL, nil
	}
	sb.closeLocked()

	u, err := url.Parse(upstream)
	if err != nil || u.Host == "" {
		return "", fmt.Errorf("无效的 SOCKS5 代理地址")
	}
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return "", fmt.Errorf("启动本地 SOCKS5 代理桥失败: %w", err)
	}
	srv := &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method == http.MethodConnect {
				handleSocks5BridgeConnect(w, r, u)
			} else {
				handleSocks5BridgeHTTP(w, r, u)
			}
		}),
		ReadHeaderTimeout: 15 * time.Second,
	}
	sb.upstream = upstream
	sb.ln = ln
	sb.srv = srv
	sb.localURL = "http://" + ln.Addr().String()
	go func() {
		_ = srv.Serve(ln)
	}()
	return sb.localURL, nil
}

func (sb *danmuSocks5Bridge) close() {
	if sb == nil {
		return
	}
	sb.mu.Lock()
	defer sb.mu.Unlock()
	sb.closeLocked()
}

func (sb *danmuSocks5Bridge) closeLocked() {
	if sb.srv != nil {
		_ = sb.srv.Close()
		sb.srv = nil
	}
	if sb.ln != nil {
		_ = sb.ln.Close()
		sb.ln = nil
	}
	sb.upstream = ""
	sb.localURL = ""
}

// dialViaSocks5 通过标准 RFC 1928 / RFC 1929 SOCKS5 协议连接目标 host:port（由远端解析域名）。
func dialViaSocks5(ctx context.Context, proxyURL *url.URL, targetAddr string) (net.Conn, error) {
	host, portStr, err := net.SplitHostPort(targetAddr)
	if err != nil {
		return nil, err
	}
	portNum, err := net.LookupPort("tcp", portStr)
	if err != nil || portNum <= 0 || portNum > 65535 {
		return nil, fmt.Errorf("无效目标端口: %s", portStr)
	}

	dialer := &net.Dialer{Timeout: 10 * time.Second}
	conn, err := dialer.DialContext(ctx, "tcp", proxyURL.Host)
	if err != nil {
		return nil, fmt.Errorf("连接 SOCKS5 代理失败: %w", err)
	}
	if dl, ok := ctx.Deadline(); ok {
		_ = conn.SetDeadline(dl)
	} else {
		_ = conn.SetDeadline(time.Now().Add(15 * time.Second))
	}

	var user, pass string
	hasAuth := false
	if proxyURL.User != nil {
		user = proxyURL.User.Username()
		pass, _ = proxyURL.User.Password()
		if user != "" || pass != "" {
			hasAuth = true
		}
	}

	// 1. 协商鉴权方式
	if hasAuth {
		if _, err = conn.Write([]byte{0x05, 0x02, 0x00, 0x02}); err != nil {
			_ = conn.Close()
			return nil, err
		}
	} else {
		if _, err = conn.Write([]byte{0x05, 0x01, 0x00}); err != nil {
			_ = conn.Close()
			return nil, err
		}
	}
	var methodResp [2]byte
	if _, err = io.ReadFull(conn, methodResp[:]); err != nil {
		_ = conn.Close()
		return nil, fmt.Errorf("SOCKS5 握手失败: %w", err)
	}
	if methodResp[0] != 0x05 {
		_ = conn.Close()
		return nil, fmt.Errorf("代理协议不是 SOCKS5")
	}
	switch methodResp[1] {
	case 0x00:
		// 无鉴权
	case 0x02:
		if len(user) > 255 || len(pass) > 255 {
			_ = conn.Close()
			return nil, fmt.Errorf("SOCKS5 账号或密码过长")
		}
		buf := make([]byte, 0, 3+len(user)+len(pass))
		buf = append(buf, 0x01, byte(len(user)))
		buf = append(buf, user...)
		buf = append(buf, byte(len(pass)))
		buf = append(buf, pass...)
		if _, err = conn.Write(buf); err != nil {
			_ = conn.Close()
			return nil, err
		}
		var authResp [2]byte
		if _, err = io.ReadFull(conn, authResp[:]); err != nil {
			_ = conn.Close()
			return nil, err
		}
		if authResp[1] != 0x00 {
			_ = conn.Close()
			return nil, fmt.Errorf("SOCKS5 账号或密码认证失败")
		}
	default:
		_ = conn.Close()
		return nil, fmt.Errorf("SOCKS5 代理拒绝当前鉴权方式 (0x%02x)", methodResp[1])
	}

	// 2. 发送 CONNECT 命令
	req := make([]byte, 0, 7+len(host))
	req = append(req, 0x05, 0x01, 0x00)
	if ip := net.ParseIP(host); ip != nil {
		if ip4 := ip.To4(); ip4 != nil {
			req = append(req, 0x01)
			req = append(req, ip4...)
		} else {
			req = append(req, 0x04)
			req = append(req, ip.To16()...)
		}
	} else {
		if len(host) > 255 {
			_ = conn.Close()
			return nil, fmt.Errorf("目标域名过长")
		}
		req = append(req, 0x03, byte(len(host)))
		req = append(req, host...)
	}
	var portBuf [2]byte
	binary.BigEndian.PutUint16(portBuf[:], uint16(portNum))
	req = append(req, portBuf[:]...)

	if _, err = conn.Write(req); err != nil {
		_ = conn.Close()
		return nil, err
	}

	// 3. 读取 CONNECT 响应
	var hdr [4]byte
	if _, err = io.ReadFull(conn, hdr[:]); err != nil {
		_ = conn.Close()
		return nil, fmt.Errorf("SOCKS5 建连响应异常: %w", err)
	}
	if hdr[0] != 0x05 || hdr[1] != 0x00 {
		_ = conn.Close()
		return nil, fmt.Errorf("SOCKS5 代理建连失败 (code=0x%02x)", hdr[1])
	}
	var addrLen int
	switch hdr[3] {
	case 0x01:
		addrLen = 4
	case 0x04:
		addrLen = 16
	case 0x03:
		var lb [1]byte
		if _, err = io.ReadFull(conn, lb[:]); err != nil {
			_ = conn.Close()
			return nil, err
		}
		addrLen = int(lb[0])
	default:
		_ = conn.Close()
		return nil, fmt.Errorf("SOCKS5 返回未知地址类型")
	}
	discard := make([]byte, addrLen+2)
	if _, err = io.ReadFull(conn, discard); err != nil {
		_ = conn.Close()
		return nil, err
	}

	_ = conn.SetDeadline(time.Time{})
	return conn, nil
}

func handleSocks5BridgeConnect(w http.ResponseWriter, r *http.Request, proxyURL *url.URL) {
	ctx, cancel := context.WithTimeout(r.Context(), 15*time.Second)
	defer cancel()
	dstConn, err := dialViaSocks5(ctx, proxyURL, r.Host)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	hj, ok := w.(http.Hijacker)
	if !ok {
		_ = dstConn.Close()
		http.Error(w, "hijack unsupported", http.StatusInternalServerError)
		return
	}
	clientConn, clientRW, err := hj.Hijack()
	if err != nil {
		_ = dstConn.Close()
		return
	}
	_, _ = clientConn.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n"))

	go func() {
		defer dstConn.Close()
		defer clientConn.Close()
		if clientRW != nil && clientRW.Reader.Buffered() > 0 {
			_, _ = io.CopyN(dstConn, clientRW, int64(clientRW.Reader.Buffered()))
		}
		_, _ = io.Copy(dstConn, clientConn)
	}()
	_, _ = io.Copy(clientConn, dstConn)
	_ = dstConn.Close()
	_ = clientConn.Close()
}

func handleSocks5BridgeHTTP(w http.ResponseWriter, r *http.Request, proxyURL *url.URL) {
	tr := &http.Transport{
		DialContext: func(ctx context.Context, _ string, addr string) (net.Conn, error) {
			return dialViaSocks5(ctx, proxyURL, addr)
		},
		TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
	}
	defer tr.CloseIdleConnections()
	outReq := r.Clone(r.Context())
	outReq.RequestURI = ""
	outReq.Header.Del("Proxy-Connection")
	resp, err := tr.RoundTrip(outReq)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	for k, vals := range resp.Header {
		for _, v := range vals {
			w.Header().Add(k, v)
		}
	}
	w.WriteHeader(resp.StatusCode)
	_, _ = io.Copy(w, bufio.NewReader(resp.Body))
}

// ───────────────────────── 代理配置读写与运行时同步 ─────────────────────────

func (b *Bridge) readBuiltinDanmuProxyConfig() BuiltinDanmuProxyConfig {
	raw, _ := b.ensureBuiltinDanmuEnv()
	kv := parseEnvMap(raw)

	enabled := strings.EqualFold(strings.TrimSpace(kv["ANIBOX_PROXY_ENABLED"]), "true") ||
		strings.EqualFold(strings.TrimSpace(kv["NODE_USE_ENV_PROXY"]), "true")
	mode := normalizeProxyMode(kv["ANIBOX_PROXY_MODE"])
	server := strings.TrimSpace(kv["ANIBOX_PROXY_SERVER"])
	if server == "" {
		server = strings.TrimSpace(kv["HTTPS_PROXY"])
	}
	if server == "" {
		server = strings.TrimSpace(kv["HTTP_PROXY"])
	}
	extraNoProxy := strings.TrimSpace(kv["ANIBOX_PROXY_EXTRA_NO_PROXY"])
	reverseProxy := strings.TrimSpace(kv["PROXY_URL"])

	effective := ""
	if enabled && server != "" {
		if isSocks5Scheme(server) && b.builtinDanmu != nil && b.builtinDanmu.socksBridge != nil {
			b.builtinDanmu.socksBridge.mu.Lock()
			effective = b.builtinDanmu.socksBridge.localURL
			b.builtinDanmu.socksBridge.mu.Unlock()
		} else {
			effective = server
		}
	}
	return BuiltinDanmuProxyConfig{
		Enabled:      enabled,
		Mode:         mode,
		Server:       server,
		ExtraNoProxy: extraNoProxy,
		ReverseProxy: reverseProxy,
		EffectiveUrl: effective,
	}
}

func (b *Bridge) getOrCreateDanmuSocksBridge() *danmuSocks5Bridge {
	m := b.builtinDanmu
	if m == nil {
		return nil
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.socksBridge == nil {
		m.socksBridge = &danmuSocks5Bridge{}
	}
	return m.socksBridge
}

func (b *Bridge) closeDanmuSocksBridge() {
	m := b.builtinDanmu
	if m == nil {
		return
	}
	m.mu.Lock()
	sb := m.socksBridge
	m.mu.Unlock()
	if sb != nil {
		sb.close()
	}
}

// syncBuiltinDanmuProxyRuntime 在引擎启动前根据持久化代理配置准备本地 SOCKS5 桥（如需要）并更新 .env 中实际生效键。
// 注意：本函数可能在 StartBuiltinDanmu 持有 m.mu 期间被调用，因此单独抽锁内/锁外路径。
func (b *Bridge) syncBuiltinDanmuProxyRuntime() {
	if b == nil || b.builtinDanmu == nil {
		return
	}
	cfg := b.readBuiltinDanmuProxyConfig()
	if !cfg.Enabled || strings.TrimSpace(cfg.Server) == "" {
		if b.builtinDanmu.socksBridge != nil {
			b.builtinDanmu.socksBridge.close()
		}
		return
	}
	if isSocks5Scheme(cfg.Server) {
		if b.builtinDanmu.socksBridge == nil {
			b.builtinDanmu.socksBridge = &danmuSocks5Bridge{}
		}
		localURL, err := b.builtinDanmu.socksBridge.ensure(cfg.Server)
		if err != nil {
			// 注意此处调用方可能已持 m.mu，不直接调 appendLog 避免自死锁
			logf("[danmu_builtin] SOCKS5 代理桥初始化失败: %v", err)
			return
		}
		updates := map[string]string{
			"NODE_USE_ENV_PROXY": "true",
			"HTTP_PROXY":         localURL,
			"HTTPS_PROXY":        localURL,
			"NO_PROXY":           buildEffectiveNoProxy(cfg.Mode, cfg.ExtraNoProxy),
		}
		builtinEnvFileMu.Lock()
		raw, _ := b.ensureBuiltinDanmuEnvLocked()
		nextRaw := applyEnvUpdates(raw, updates)
		_ = b.writeBuiltinDanmuEnvRawLocked(nextRaw)
		builtinEnvFileMu.Unlock()
	}
}

func (b *Bridge) handleWebBuiltinDanmuProxy(w http.ResponseWriter, r *http.Request) {
	isAdmin := isBuiltinDanmuAdminRequest(r)
	switch r.Method {
	case http.MethodGet:
		cfg := b.readBuiltinDanmuProxyConfig()
		if !isAdmin {
			cfg.Server = maskProxyURLForNonAdmin(cfg.Server)
			cfg.ReverseProxy = maskProxyURLForNonAdmin(cfg.ReverseProxy)
			cfg.EffectiveUrl = ""
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": cfg,
		})
	case http.MethodPost:
		if !isAdmin {
			writeErr(w, http.StatusForbidden, "需要 NAS 管理员权限才能修改代理设置")
			return
		}
		var in BuiltinDanmuProxyConfig
		if err := json.NewDecoder(io.LimitReader(r.Body, 64*1024)).Decode(&in); err != nil {
			writeErr(w, http.StatusBadRequest, "bad json")
			return
		}
		server := strings.TrimSpace(in.Server)
		mode := normalizeProxyMode(in.Mode)
		extraNoProxy := strings.TrimSpace(in.ExtraNoProxy)
		reverseProxy := strings.TrimSpace(in.ReverseProxy)

		if in.Enabled {
			if server == "" {
				writeErr(w, http.StatusBadRequest, "启用代理前请先填写代理服务器地址")
				return
			}
			u, err := url.Parse(server)
			if err != nil || u == nil {
				writeErr(w, http.StatusBadRequest, "代理地址格式无效，支持 http://、https://、socks5://、socks5h://")
				return
			}
			scheme := strings.ToLower(u.Scheme)
			if u.Host == "" || (scheme != "http" && scheme != "https" && scheme != "socks5" && scheme != "socks5h") {
				writeErr(w, http.StatusBadRequest, "代理地址格式无效，支持 http://、https://、socks5://、socks5h://")
				return
			}
		}

		updates := map[string]string{
			"ANIBOX_PROXY_ENABLED":        map[bool]string{true: "true", false: "false"}[in.Enabled],
			"ANIBOX_PROXY_MODE":           mode,
			"ANIBOX_PROXY_SERVER":         server,
			"ANIBOX_PROXY_EXTRA_NO_PROXY": extraNoProxy,
		}
		deletes := make(map[string]bool)

		if reverseProxy != "" {
			updates["PROXY_URL"] = reverseProxy
		} else {
			deletes["PROXY_URL"] = true
		}

		if in.Enabled && server != "" {
			effectiveProxy := server
			if isSocks5Scheme(server) {
				sb := b.getOrCreateDanmuSocksBridge()
				if sb == nil {
					writeErr(w, http.StatusInternalServerError, "弹幕管理器未初始化")
					return
				}
				localURL, err := sb.ensure(server)
				if err != nil {
					writeErr(w, http.StatusInternalServerError, err.Error())
					return
				}
				effectiveProxy = localURL
			} else {
				b.closeDanmuSocksBridge()
			}
			updates["NODE_USE_ENV_PROXY"] = "true"
			updates["HTTP_PROXY"] = effectiveProxy
			updates["HTTPS_PROXY"] = effectiveProxy
			updates["NO_PROXY"] = buildEffectiveNoProxy(mode, extraNoProxy)
		} else {
			b.closeDanmuSocksBridge()
			updates["NODE_USE_ENV_PROXY"] = "false"
			deletes["HTTP_PROXY"] = true
			deletes["HTTPS_PROXY"] = true
			deletes["NO_PROXY"] = true
		}

		builtinEnvFileMu.Lock()
		raw, err := b.ensureBuiltinDanmuEnvLocked()
		if err != nil {
			builtinEnvFileMu.Unlock()
			writeErr(w, http.StatusInternalServerError, "读取持久化配置失败: "+err.Error())
			return
		}
		nextRaw := applyEnvMutations(raw, updates, deletes)
		if err := b.writeBuiltinDanmuEnvRawLocked(nextRaw); err != nil {
			builtinEnvFileMu.Unlock()
			writeErr(w, http.StatusInternalServerError, "写入持久化配置失败: "+err.Error())
			return
		}
		builtinEnvFileMu.Unlock()

		b.notifyBuiltinDanmuEnvMutations(updates, deletes)

		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     true,
			"config": b.readBuiltinDanmuProxyConfig(),
		})
	default:
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
	}
}

func (b *Bridge) handleWebBuiltinDanmuProxyTest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	if !isBuiltinDanmuAdminRequest(r) {
		writeErr(w, http.StatusForbidden, "需要 NAS 管理员权限")
		return
	}
	var in struct {
		Server string `json:"server"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 16*1024)).Decode(&in); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	server := strings.TrimSpace(in.Server)
	if server == "" {
		server = b.readBuiltinDanmuProxyConfig().Server
	}
	if server == "" {
		writeErr(w, http.StatusBadRequest, "请先填写代理服务器地址")
		return
	}
	proxyURL, err := url.Parse(server)
	if err != nil || proxyURL == nil {
		writeErr(w, http.StatusBadRequest, "代理地址格式无效，支持 http://、https://、socks5://、socks5h://")
		return
	}
	scheme := strings.ToLower(proxyURL.Scheme)
	if proxyURL.Host == "" || (scheme != "http" && scheme != "https" && scheme != "socks5" && scheme != "socks5h") {
		writeErr(w, http.StatusBadRequest, "代理地址格式无效，支持 http://、https://、socks5://、socks5h://")
		return
	}

	var tr *http.Transport
	if scheme == "socks5" || scheme == "socks5h" {
		tr = &http.Transport{
			DialContext: func(ctx context.Context, _ string, addr string) (net.Conn, error) {
				return dialViaSocks5(ctx, proxyURL, addr)
			},
			TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
		}
	} else {
		tr = &http.Transport{
			Proxy:           http.ProxyURL(proxyURL),
			DialContext:     (&net.Dialer{Timeout: 8 * time.Second}).DialContext,
			TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12},
		}
	}
	defer tr.CloseIdleConnections()
	client := &http.Client{Transport: tr, Timeout: 10 * time.Second}

	targets := []struct {
		Name   string
		Target string
	}{
		{Name: "巴哈姆特", Target: "https://api.gamer.com.tw/mobile_app/anime/v1/search.php?kw=test"},
		{Name: "TMDB", Target: "https://api.themoviedb.org/3/configuration"},
	}

	results := make([]BuiltinDanmuProxyProbeItem, len(targets))
	var wg sync.WaitGroup
	for i, tgt := range targets {
		wg.Add(1)
		go func(idx int, name, target string) {
			defer wg.Done()
			started := time.Now()
			req, _ := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
			req.Header.Set("User-Agent", "AniBox-ProxyCheck/1.0")
			resp, reqErr := client.Do(req)
			cost := time.Since(started).Milliseconds()
			if reqErr != nil {
				results[idx] = BuiltinDanmuProxyProbeItem{
					Name:      name,
					Target:    target,
					OK:        false,
					LatencyMs: cost,
					Error:     reqErr.Error(),
				}
				return
			}
			_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
			_ = resp.Body.Close()
			// TMDB 无 key 返回 401 也说明代理链路与 TLS 完全打通
			ok := resp.StatusCode >= 200 && resp.StatusCode < 500
			results[idx] = BuiltinDanmuProxyProbeItem{
				Name:       name,
				Target:     target,
				OK:         ok,
				StatusCode: resp.StatusCode,
				LatencyMs:  cost,
			}
		}(i, tgt.Name, tgt.Target)
	}
	wg.Wait()

	anyOK := false
	for _, item := range results {
		if item.OK {
			anyOK = true
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      anyOK,
		"results": results,
	})
}
