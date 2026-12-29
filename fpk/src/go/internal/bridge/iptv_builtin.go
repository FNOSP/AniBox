// Package bridge —— iptv_builtin.go：内置 akiralereal/iptv（GPL-3.0）子进程托管、反代前缀适配与安全管理代理。
//
// 职责（与 danmu_builtin.go 保持完全一致的托管架构）：
//   1. 复用飞牛前置依赖 nodejs_v22 托管 $TRIM_APPDEST/iptv_api/app.js 监听 127.0.0.1 内部端口（默认 22352），
//      数据与配置持久化于 $TRIM_PKGVAR/iptv_api_data（覆盖升级零丢失），支持异常退出自动退避守护重启。
//   2. 通过 AniBox 主端口（22350）反向代理 /iptv/* 与 /app/anibox/iptv/*，自动注入 X-Forwarded-Prefix，
//      令下发的 M3U / TXT / EPG / HLS / 台标地址全量带上正确前缀；同时严格阻断上游原生 /admin HTML 后台暴露。
//   3. 暴露 /app/anibox/api/bridge/iptv-builtin/* 供 Web 设置页「直播源引擎」安全管理全部上游 /api/*，
//      并暴露 /api/v1/iptv/*（ABK1_ 授权码）供桌面端/手机端连接 NAS 后直接共享 800+ 频道与 EPG。
package bridge

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const (
	builtinIptvSettingEnabled = "builtin_iptv_api_enabled"
	builtinIptvDefaultPort    = 22352
	builtinIptvMaxLogs        = 160
)

var reAnsiEscape = regexp.MustCompile(`\x1b\[[0-9;]*[a-zA-Z]`)

// builtinIptvLoopbackTransport 专用回环反代传输层：显式禁用代理，允许长连接流式传输直播流。
var builtinIptvLoopbackTransport = &http.Transport{
	Proxy:                 nil,
	DialContext:           (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
	MaxIdleConns:          64,
	MaxIdleConnsPerHost:   32,
	IdleConnTimeout:       60 * time.Second,
	ResponseHeaderTimeout: 0,
}

// BuiltinIptvStatus 对外暴露的内置 akiralereal/iptv 运行状态。
type BuiltinIptvStatus struct {
	Enabled     bool     `json:"enabled"`
	Running     bool     `json:"running"`
	Available   bool     `json:"available"`
	Version     string   `json:"version,omitempty"`
	NodePath    string   `json:"nodePath"`
	NodeVersion string   `json:"nodeVersion"`
	EntryPath   string   `json:"entryPath"`
	DataDir     string   `json:"dataDir"`
	Port        int      `json:"port"`
	PID         int      `json:"pid"`
	Pass        string   `json:"pass,omitempty"`
	HasPass     bool     `json:"hasPass"`
	LastError   string   `json:"lastError,omitempty"`
	StartedAt   int64    `json:"startedAt,omitempty"`
	RecentLogs  []string `json:"recentLogs,omitempty"`
}

type builtinIptvManager struct {
	mu           sync.Mutex
	cmd          *exec.Cmd
	port         int
	pid          int
	running      bool
	starting     bool
	wantRunning  bool
	startedAt    int64
	lastError    string
	logs         []string
	stopCh       chan struct{}
	crashTimes   []time.Time
	appVersion   string
	versionCheck bool
}

func newBuiltinIptvManager() *builtinIptvManager {
	return &builtinIptvManager{
		logs: make([]string, 0, builtinIptvMaxLogs),
	}
}

func (m *builtinIptvManager) appendLog(line string) {
	line = strings.TrimSpace(reAnsiEscape.ReplaceAllString(line, ""))
	if line == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.logs) >= builtinIptvMaxLogs {
		m.logs = m.logs[1:]
	}
	m.logs = append(m.logs, time.Now().Format("15:04:05")+" "+line)
}

func (m *builtinIptvManager) clearLogs() {
	m.mu.Lock()
	m.logs = m.logs[:0]
	m.mu.Unlock()
}

func (b *Bridge) builtinIptvDataDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = os.TempDir()
	}
	dir := filepath.Join(base, "iptv_api_data")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) resolveBuiltinIptvEntry() string {
	var candidates []string
	if strings.TrimSpace(b.destDir) != "" {
		candidates = append(candidates,
			filepath.Join(b.destDir, "iptv_api", "app.js"),
			filepath.Join(b.destDir, "app", "iptv_api", "app.js"),
		)
	}
	if exe, err := os.Executable(); err == nil {
		dir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(dir, "..", "iptv_api", "app.js"),
			filepath.Join(dir, "iptv_api", "app.js"),
		)
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

func (b *Bridge) readBuiltinIptvVersion(entry string) string {
	m := b.builtinIptv
	m.mu.Lock()
	if m.versionCheck {
		v := m.appVersion
		m.mu.Unlock()
		return v
	}
	m.mu.Unlock()

	ver := ""
	if entry != "" {
		pkgPath := filepath.Join(filepath.Dir(entry), "package.json")
		if raw, err := os.ReadFile(pkgPath); err == nil {
			var pkg struct {
				Version string `json:"version"`
			}
			if json.Unmarshal(raw, &pkg) == nil {
				ver = strings.TrimSpace(pkg.Version)
			}
		}
	}
	m.mu.Lock()
	m.appVersion = ver
	m.versionCheck = true
	m.mu.Unlock()
	return ver
}

type builtinIptvSysConfigDisk struct {
	Pass      string `json:"pass"`
	AdminPath string `json:"adminPath"`
}

func (b *Bridge) readBuiltinIptvSysConfig() builtinIptvSysConfigDisk {
	out := builtinIptvSysConfigDisk{AdminPath: "admin"}
	raw, err := os.ReadFile(filepath.Join(b.builtinIptvDataDir(), "system-config.json"))
	if err != nil {
		return out
	}
	var parsed builtinIptvSysConfigDisk
	if json.Unmarshal(raw, &parsed) == nil {
		out.Pass = strings.TrimSpace(parsed.Pass)
		if strings.TrimSpace(parsed.AdminPath) != "" {
			out.AdminPath = strings.Trim(strings.TrimSpace(parsed.AdminPath), "/")
		}
	}
	return out
}

func (b *Bridge) isBuiltinIptvEnabled() bool {
	if b == nil || b.cfg == nil {
		return false
	}
	raw, ok := b.cfg.GetSetting(builtinIptvSettingEnabled)
	if !ok || strings.TrimSpace(raw) == "" {
		// 合规要求：所有第三方在线直播源引擎默认关闭，须由用户手动确认后开启
		return false
	}
	v := strings.ToLower(strings.TrimSpace(raw))
	return v == "1" || v == "true" || v == "yes" || v == "on"
}

func (b *Bridge) setBuiltinIptvEnabled(on bool) error {
	val := "0"
	if on {
		val = "1"
	}
	return b.cfg.SetSetting(builtinIptvSettingEnabled, val)
}

func pickFreeIptvLocalPort(preferred int, exclude ...int) int {
	ex := make(map[int]bool, len(exclude))
	for _, p := range exclude {
		if p > 0 {
			ex[p] = true
		}
	}
	for p := preferred; p < preferred+40; p++ {
		if ex[p] {
			continue
		}
		ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p))
		if err == nil {
			_ = ln.Close()
			return p
		}
	}
	return preferred
}

// StartBuiltinIptvIfEnabled 在应用启动时按配置拉起内置 akiralereal/iptv。
func (b *Bridge) StartBuiltinIptvIfEnabled() {
	if b == nil || b.builtinIptv == nil {
		return
	}
	if !b.isBuiltinIptvEnabled() {
		return
	}
	go func() {
		_ = b.StartBuiltinIptv()
	}()
}

// StartBuiltinIptv 启动内置 akiralereal/iptv Node.js 子进程。
func (b *Bridge) StartBuiltinIptv() error {
	if b == nil || b.builtinIptv == nil {
		return fmt.Errorf("bridge 未初始化")
	}
	m := b.builtinIptv
	m.mu.Lock()
	if (m.running && m.cmd != nil && m.cmd.Process != nil) || m.starting {
		m.mu.Unlock()
		return nil
	}
	m.starting = true
	m.wantRunning = true
	m.mu.Unlock()
	defer func() {
		m.mu.Lock()
		m.starting = false
		m.mu.Unlock()
	}()

	// 复用内置弹幕引擎的 Node.js 探测逻辑
	b.builtinDanmu.mu.Lock()
	nodePath, _ := b.builtinDanmu.detectNodeLocked()
	danmuPort := b.builtinDanmu.port
	b.builtinDanmu.mu.Unlock()

	entry := b.resolveBuiltinIptvEntry()
	if nodePath == "" {
		m.mu.Lock()
		m.lastError = "未检测到 Node.js 运行时（请在飞牛应用中心安装 Node.js v22）"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}
	if entry == "" {
		m.mu.Lock()
		m.lastError = "未找到内置 akiralereal/iptv（iptv_api/app.js）"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}

	port := pickFreeIptvLocalPort(builtinIptvDefaultPort, danmuPort, b.getSelfPort())
	workDir := filepath.Dir(entry)
	dataDir := b.builtinIptvDataDir()

	cmd := exec.Command(nodePath, entry)
	cmd.Dir = workDir
	cmd.Env = append(os.Environ(),
		"mport="+strconv.Itoa(port),
		"mdataDir="+dataDir,
		"DATA_DIR="+dataDir,
		"PUPPETEER_SKIP_DOWNLOAD=true",
		"mbrowserConcurrency=1",
		"TZ=Asia/Shanghai",
		"NO_COLOR=1",
	)

	stdout, _ := cmd.StdoutPipe()
	stderr, _ := cmd.StderrPipe()
	if err := cmd.Start(); err != nil {
		m.mu.Lock()
		m.lastError = "启动内置直播源引擎失败: " + err.Error()
		m.mu.Unlock()
		return err
	}

	stopCh := make(chan struct{})
	m.mu.Lock()
	m.cmd = cmd
	m.port = port
	m.pid = cmd.Process.Pid
	m.running = true
	m.startedAt = time.Now().UnixMilli()
	m.lastError = ""
	m.stopCh = stopCh
	m.mu.Unlock()

	m.appendLog(fmt.Sprintf("内置 akiralereal/iptv 已启动 (PID=%d, 127.0.0.1:%d, 数据目录=%s)", cmd.Process.Pid, port, dataDir))

	pump := func(r io.Reader) {
		if r == nil {
			return
		}
		sc := bufio.NewScanner(r)
		sc.Buffer(make([]byte, 0, 64*1024), 512*1024)
		for sc.Scan() {
			m.appendLog(sc.Text())
		}
	}
	go pump(stdout)
	go pump(stderr)

	go func(c *exec.Cmd, ch chan struct{}) {
		err := c.Wait()
		m.mu.Lock()
		intentionalStop := false
		select {
		case <-ch:
			intentionalStop = true
		default:
		}
		shouldRespawn := false
		backoff := 2500 * time.Millisecond
		if m.cmd == c {
			m.running = false
			m.pid = 0
			m.cmd = nil
			if !intentionalStop && m.wantRunning && b.isBuiltinIptvEnabled() {
				now := time.Now()
				recent := m.crashTimes[:0]
				for _, t := range m.crashTimes {
					if now.Sub(t) < 60*time.Second {
						recent = append(recent, t)
					}
				}
				recent = append(recent, now)
				m.crashTimes = recent
				if len(recent) > 5 {
					m.lastError = "直播源引擎 1 分钟内连续异常退出超过 5 次，已暂停自动拉起（请查看日志后手动重启）"
				} else {
					shouldRespawn = true
					backoff = time.Duration(len(recent)*2500) * time.Millisecond
					if err != nil {
						m.lastError = "直播源引擎进程已退出，正在自动拉起: " + err.Error()
					}
				}
			}
		}
		m.mu.Unlock()

		if err != nil && !intentionalStop {
			m.appendLog("进程退出: " + err.Error())
		} else {
			m.appendLog("进程已停止")
		}
		if shouldRespawn {
			time.Sleep(backoff)
			m.mu.Lock()
			stillWant := m.wantRunning && !m.running && !m.starting && b.isBuiltinIptvEnabled()
			m.mu.Unlock()
			if stillWant {
				m.appendLog("守护进程自动拉起内置直播源引擎...")
				_ = b.StartBuiltinIptv()
			}
		}
	}(cmd, stopCh)

	return nil
}

// StopBuiltinIptv 优雅停止内置 akiralereal/iptv 子进程。
func (b *Bridge) StopBuiltinIptv() {
	if b == nil || b.builtinIptv == nil {
		return
	}
	m := b.builtinIptv
	m.mu.Lock()
	m.wantRunning = false
	cmd := m.cmd
	ch := m.stopCh
	m.stopCh = nil
	m.running = false
	m.pid = 0
	m.cmd = nil
	m.mu.Unlock()

	if ch != nil {
		close(ch)
	}
	if cmd != nil && cmd.Process != nil {
		_ = cmd.Process.Kill()
	}
}

// BuiltinIptvStatusSnapshot 返回当前内置 akiralereal/iptv 运行状态快照。
func (b *Bridge) BuiltinIptvStatusSnapshot() BuiltinIptvStatus {
	b.builtinDanmu.mu.Lock()
	nodePath, nodeVer := b.builtinDanmu.detectNodeLocked()
	b.builtinDanmu.mu.Unlock()

	entry := b.resolveBuiltinIptvEntry()
	ver := b.readBuiltinIptvVersion(entry)
	sysCfg := b.readBuiltinIptvSysConfig()

	m := b.builtinIptv
	m.mu.Lock()
	logsCopy := make([]string, len(m.logs))
	copy(logsCopy, m.logs)
	st := BuiltinIptvStatus{
		Enabled:     b.isBuiltinIptvEnabled(),
		Running:     m.running,
		Available:   nodePath != "" && entry != "",
		Version:     ver,
		NodePath:    nodePath,
		NodeVersion: nodeVer,
		EntryPath:   entry,
		DataDir:     b.builtinIptvDataDir(),
		Port:        m.port,
		PID:         m.pid,
		HasPass:     sysCfg.Pass != "",
		LastError:   m.lastError,
		StartedAt:   m.startedAt,
		RecentLogs:  logsCopy,
	}
	m.mu.Unlock()
	return st
}

// BuiltinIptvLocalBase 返回本机回环调用基址（含端口，不含密码前缀）。
func (b *Bridge) BuiltinIptvLocalBase() string {
	if b == nil || b.builtinIptv == nil {
		return ""
	}
	m := b.builtinIptv
	m.mu.Lock()
	running := m.running
	port := m.port
	m.mu.Unlock()
	if !running || port <= 0 {
		return ""
	}
	return fmt.Sprintf("http://127.0.0.1:%d", port)
}

// ───────────────────────── 对外公开订阅与流播放反代（/iptv/*）─────────────────────────

func isBuiltinIptvBlockedPublicPath(rest, adminPath, pass string) bool {
	p := "/" + strings.TrimLeft(rest, "/")
	if pass != "" && (p == "/"+pass || strings.HasPrefix(p, "/"+pass+"/")) {
		p = strings.TrimPrefix(p, "/"+pass)
		if p == "" {
			p = "/"
		}
	}
	if adminPath == "" {
		adminPath = "admin"
	}
	low := strings.ToLower(p)
	// 严格阻断原生管理后台 HTML、原生网页播放器 HTML 及未走管理桥的 /api/* 直访
	if low == "/"+strings.ToLower(adminPath) || strings.HasPrefix(low, "/"+strings.ToLower(adminPath)+"/") {
		return true
	}
	if low == "/player" || strings.HasPrefix(low, "/player/") || strings.HasPrefix(low, "/player-assets/") {
		return true
	}
	if strings.HasPrefix(low, "/api/") || low == "/api" {
		return true
	}
	return false
}

// BuiltinIptvProxyHandler 反代 /iptv/* 与 /app/anibox/iptv/* 到内置 akiralereal/iptv。
func (b *Bridge) BuiltinIptvProxyHandler(stripPrefix string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		b.proxyToBuiltinIptvPublic(w, r, stripPrefix)
	}
}

// rewriteYspCastPrefixInM3U8 为 M3U8 清单中裸 /ysp-cast/... 根相对路径补齐反代前缀（如 /iptv）。
func rewriteYspCastPrefixInM3U8(raw []byte, pubPrefix string) []byte {
	prefix := strings.TrimRight(strings.TrimSpace(pubPrefix), "/")
	if prefix == "" || !bytes.Contains(raw, []byte("/ysp-cast/")) {
		return raw
	}
	lines := strings.Split(string(raw), "\n")
	changed := false
	for i, line := range lines {
		trimmed := strings.TrimSpace(line)
		if strings.HasPrefix(trimmed, "/ysp-cast/") {
			lines[i] = prefix + trimmed
			changed = true
		} else if strings.Contains(line, `URI="/ysp-cast/`) {
			lines[i] = strings.ReplaceAll(line, `URI="/ysp-cast/`, `URI="`+prefix+`/ysp-cast/`)
			changed = true
		}
	}
	if !changed {
		return raw
	}
	return []byte(strings.Join(lines, "\n"))
}

func (b *Bridge) proxyToBuiltinIptvPublic(w http.ResponseWriter, r *http.Request, stripPrefix string) {
	base := b.BuiltinIptvLocalBase()
	if base == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置直播源引擎未运行，请在设置「直播源引擎」中启用")
		return
	}

	rest := strings.TrimPrefix(r.URL.Path, stripPrefix)
	if rest == "" {
		rest = "/"
	}
	if !strings.HasPrefix(rest, "/") {
		rest = "/" + rest
	}

	// 兼容常见别名（/playlist.m3u -> /interface.m3u、/playlist.txt -> /txt、/epg.xml -> /playback.xml）
	switch rest {
	case "/playlist.m3u", "/playlist.m3u8":
		rest = "/interface.m3u"
	case "/playlist.txt":
		rest = "/txt"
	case "/epg.xml":
		rest = "/playback.xml"
	}

	sysCfg := b.readBuiltinIptvSysConfig()
	if isBuiltinIptvBlockedPublicPath(rest, sysCfg.AdminPath, sysCfg.Pass) {
		if strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/html") {
			http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
			return
		}
		writeJSON(w, http.StatusGone, map[string]any{
			"ok":      false,
			"error":   "内置直播源引擎原生后台已移除，请在 AniBox Web 设置「直播源引擎」中进行管理",
			"setting": "/app/anibox/web/",
		})
		return
	}

	// 兼容浏览器直接访问根路径 /iptv/：若非播放器（带 Accept: text/html），跳转回 AniBox Web
	if rest == "/" && strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/html") {
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
		return
	}

	target, err := url.Parse(base)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "内置直播源引擎地址异常")
		return
	}

	origHost := r.Host
	origProto := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		origProto = "https"
	}
	pubPrefix := strings.TrimRight(stripPrefix, "/")
	if pubPrefix == "" {
		pubPrefix = "/iptv"
	}

	rp := httputil.NewSingleHostReverseProxy(target)
	rp.Transport = builtinIptvLoopbackTransport
	rp.FlushInterval = -1
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		req.URL.Path = rest
		req.URL.RawPath = ""
		req.Host = origHost
		req.Header.Set("X-Forwarded-Host", origHost)
		req.Header.Set("X-Forwarded-Proto", origProto)
		req.Header.Set("X-Forwarded-Prefix", pubPrefix)
	}
	rp.ModifyResponse = func(resp *http.Response) error {
		// 拦截上游意外下发的原生 HTML 管理页（accessDeniedPage 403 例外保留其状态码或转 JSON）
		ct := strings.ToLower(resp.Header.Get("Content-Type"))
		if resp.StatusCode == http.StatusOK && strings.Contains(ct, "text/html") {
			_ = resp.Body.Close()
			body := []byte(`{"ok":false,"error":"请在 AniBox 设置页「直播源引擎」进行管理"}`)
			resp.StatusCode = http.StatusGone
			resp.Header.Set("Content-Type", "application/json; charset=utf-8")
			resp.Header.Set("Content-Length", strconv.Itoa(len(body)))
			resp.Body = io.NopCloser(bytes.NewReader(body))
			return nil
		}
		// 央视频投屏网关（gateway.js）下发的单行主清单可能缺失 /iptv 代理前缀（直接输出 /ysp-cast/...），
		// 补全 pubPrefix 保证所有端 HLS 播放器沿正确反代路径续拉子清单与分片，避免掉入飞牛 HTML 反代导致黑屏。
		if resp.StatusCode == http.StatusOK && pubPrefix != "" &&
			(strings.Contains(ct, "mpegurl") || strings.HasSuffix(strings.ToLower(rest), ".m3u8")) {
			raw, rerr := io.ReadAll(io.LimitReader(resp.Body, 4<<20))
			_ = resp.Body.Close()
			if rerr == nil {
				rewritten := rewriteYspCastPrefixInM3U8(raw, pubPrefix)
				resp.Header.Del("Content-Encoding")
				resp.Header.Set("Content-Length", strconv.Itoa(len(rewritten)))
				resp.Body = io.NopCloser(bytes.NewReader(rewritten))
			}
		}
		return nil
	}
	rp.ErrorHandler = func(rw http.ResponseWriter, req *http.Request, e error) {
		writeErr(rw, http.StatusBadGateway, "连接内置直播源引擎失败: "+e.Error())
	}
	rp.ServeHTTP(w, r)
}

// ───────────────────────── Web 设置页「直播源引擎」安全管理接口 ─────────────────────────

// MountBuiltinIptv 注册 /app/anibox/api/bridge/iptv-builtin/* 路由。
func (b *Bridge) MountBuiltinIptv(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/iptv-builtin/status", b.handleWebBuiltinIptvStatus)
	mux.Handle("/app/anibox/api/bridge/iptv-builtin/toggle", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinIptvToggle)))
	mux.Handle("/app/anibox/api/bridge/iptv-builtin/restart", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinIptvRestart)))
	mux.Handle("/app/anibox/api/bridge/iptv-builtin/logs/clear", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinIptvLogsClear)))
	mux.Handle("/app/anibox/api/bridge/iptv-builtin/sync-danmu-proxy", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinIptvSyncDanmuProxy)))
	mux.HandleFunc("/app/anibox/api/bridge/iptv-builtin/admin/", b.handleWebBuiltinIptvAdminProxy)
}

func (b *Bridge) handleWebBuiltinIptvStatus(w http.ResponseWriter, r *http.Request) {
	st := b.BuiltinIptvStatusSnapshot()
	if isBuiltinDanmuAdminRequest(r) {
		st.Pass = b.readBuiltinIptvSysConfig().Pass
	}
	danmuProxy := b.readBuiltinDanmuProxyConfig()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":              true,
		"status":          st,
		"danmuProxyReady": danmuProxy.Enabled && strings.TrimSpace(danmuProxy.Server) != "",
	})
}

func (b *Bridge) handleWebBuiltinIptvToggle(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	var req struct {
		Enabled bool `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "参数解析失败")
		return
	}
	if err := b.setBuiltinIptvEnabled(req.Enabled); err != nil {
		writeErr(w, http.StatusInternalServerError, "保存设置失败: "+err.Error())
		return
	}
	if req.Enabled {
		if err := b.StartBuiltinIptv(); err != nil {
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":     false,
				"error":  err.Error(),
				"status": b.BuiltinIptvStatusSnapshot(),
			})
			return
		}
	} else {
		b.StopBuiltinIptv()
	}
	st := b.BuiltinIptvStatusSnapshot()
	st.Pass = b.readBuiltinIptvSysConfig().Pass
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": st,
	})
}

func (b *Bridge) handleWebBuiltinIptvRestart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	b.StopBuiltinIptv()
	time.Sleep(350 * time.Millisecond)
	_ = b.setBuiltinIptvEnabled(true)
	if err := b.StartBuiltinIptv(); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     false,
			"error":  err.Error(),
			"status": b.BuiltinIptvStatusSnapshot(),
		})
		return
	}
	st := b.BuiltinIptvStatusSnapshot()
	st.Pass = b.readBuiltinIptvSysConfig().Pass
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": st,
	})
}

func (b *Bridge) handleWebBuiltinIptvLogsClear(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	b.builtinIptv.clearLogs()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

// handleWebBuiltinIptvSyncDanmuProxy 一键将弹幕引擎正向代理写入 akiralereal/iptv 的网络代理配置。
func (b *Bridge) handleWebBuiltinIptvSyncDanmuProxy(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	dp := b.readBuiltinDanmuProxyConfig()
	if !dp.Enabled || strings.TrimSpace(dp.Server) == "" {
		writeErr(w, http.StatusBadRequest, "弹幕引擎尚未启用或填写网络代理")
		return
	}
	base := b.BuiltinIptvLocalBase()
	if base == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置直播源引擎未运行")
		return
	}
	sysCfg := b.readBuiltinIptvSysConfig()
	upPath := "/api/system-config"
	if sysCfg.Pass != "" {
		upPath = "/" + url.PathEscape(sysCfg.Pass) + upPath
	}
	payload, _ := json.Marshal(map[string]any{"proxy": strings.TrimSpace(dp.Server)})
	req, err := http.NewRequestWithContext(r.Context(), http.MethodPost, base+upPath, bytes.NewReader(payload))
	if err != nil {
		writeErr(w, http.StatusInternalServerError, err.Error())
		return
	}
	req.Header.Set("Content-Type", "application/json")
	client := &http.Client{Timeout: 10 * time.Second, Transport: builtinIptvLoopbackTransport}
	resp, err := client.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "同步代理失败: "+err.Error())
		return
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 256*1024))
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(resp.StatusCode)
	_, _ = w.Write(body)
}

// handleWebBuiltinIptvAdminProxy 安全代理上游 akiralereal/iptv 全部 /api/* 管理接口。
func (b *Bridge) handleWebBuiltinIptvAdminProxy(w http.ResponseWriter, r *http.Request) {
	base := b.BuiltinIptvLocalBase()
	if base == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置直播源引擎未运行")
		return
	}

	rawSub := strings.TrimPrefix(r.URL.Path, "/app/anibox/api/bridge/iptv-builtin/admin")
	cleanSub, ok := gateway.SafeCleanPath(rawSub)
	if !ok || !strings.HasPrefix(cleanSub, "/api/") {
		writeErr(w, http.StatusForbidden, "仅允许访问内置直播源引擎 /api/* 管理接口")
		return
	}

	isAdmin := isBuiltinDanmuAdminRequest(r)
	isWrite := r.Method != http.MethodGet && r.Method != http.MethodHead
	if isWrite && !isAdmin {
		writeErr(w, http.StatusForbidden, "仅管理员可执行直播源引擎修改操作")
		return
	}
	if !isAdmin && (cleanSub == "/api/config-backup" || cleanSub == "/api/users") {
		writeErr(w, http.StatusForbidden, "仅管理员可访问备份与用户令牌")
		return
	}

	sysCfg := b.readBuiltinIptvSysConfig()
	targetPath := cleanSub
	if sysCfg.Pass != "" {
		targetPath = "/" + sysCfg.Pass + cleanSub
	}

	target, err := url.Parse(base)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "引擎地址无效")
		return
	}

	rp := httputil.NewSingleHostReverseProxy(target)
	rp.Transport = builtinIptvLoopbackTransport
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		req.URL.Path = targetPath
		req.URL.RawPath = ""
		req.Host = target.Host
		req.Header.Del("X-Forwarded-For")
		req.Header.Del("X-Real-IP")
	}
	rp.ModifyResponse = func(resp *http.Response) error {
		// 非管理员读取 /api/system-config 时脱敏 pass
		if !isAdmin && cleanSub == "/api/system-config" && resp.StatusCode == http.StatusOK {
			raw, rerr := io.ReadAll(io.LimitReader(resp.Body, 2<<20))
			_ = resp.Body.Close()
			if rerr == nil {
				var obj map[string]any
				if json.Unmarshal(raw, &obj) == nil {
					if p, ok := obj["pass"].(string); ok && p != "" {
						obj["pass"] = maskProxyURLForNonAdmin(p)
					}
					if b2, merr := json.Marshal(obj); merr == nil {
						raw = b2
					}
				}
				resp.Header.Del("Content-Encoding")
				resp.Header.Set("Content-Length", strconv.Itoa(len(raw)))
				resp.Body = io.NopCloser(bytes.NewReader(raw))
			}
		}
		return nil
	}
	rp.ErrorHandler = func(rw http.ResponseWriter, req *http.Request, e error) {
		writeErr(rw, http.StatusBadGateway, "请求内置直播源引擎管理接口失败: "+e.Error())
	}
	rp.ServeHTTP(w, r)
}

// ───────────────────────── 对外跨端 ABK1_ 接口（/api/v1/iptv/*）─────────────────────────

// handleV1IptvProxy 供桌面端 / 手机端 / TV 端通过 ABK1_ 授权码访问 NAS 内置 akiralereal/iptv。
func (b *Bridge) handleV1IptvProxy(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	rest := strings.TrimPrefix(r.URL.Path, "/api/v1/iptv/")
	rest = strings.TrimPrefix(rest, "/")
	st := b.BuiltinIptvStatusSnapshot()
	sysCfg := b.readBuiltinIptvSysConfig()
	passPrefix := ""
	if sysCfg.Pass != "" {
		passPrefix = "/" + url.PathEscape(sysCfg.Pass)
	}

	if rest == "status" {
		writeClientAPIJSON(w, map[string]any{
			"status":      st,
			"playlistM3U": "/iptv" + passPrefix + "/interface.m3u",
			"compatM3U":   "/iptv" + passPrefix + "/interface.m3u?relay=1",
			"relayM3U":    "/iptv" + passPrefix + "/interface.m3u?relay=2",
			"playlistTXT": "/iptv" + passPrefix + "/txt",
			"epgXML":      "/iptv" + passPrefix + "/playback.xml",
		})
		return
	}

	if rest == "channels" {
		baseURL := requestOriginBase(r)
		relayMode := strings.TrimSpace(r.URL.Query().Get("relay"))
		data, err := b.fetchBuiltinIptvParsedChannels(baseURL+"/iptv", relayMode)
		if err != nil {
			writeClientAPIError(w, http.StatusBadGateway, 5002, err.Error())
			return
		}
		writeClientAPIJSON(w, data)
		return
	}

	// 其余路径（如 interface.m3u / txt / playback.xml）直接透传给内置引擎并补齐密码与前缀
	if sysCfg.Pass != "" && !strings.HasPrefix(rest, sysCfg.Pass+"/") {
		r2 := r.Clone(r.Context())
		r2.URL.Path = "/iptv/" + sysCfg.Pass + "/" + rest
		b.proxyToBuiltinIptvPublic(w, r2, "/iptv")
		return
	}
	b.proxyToBuiltinIptvPublic(w, r, "/api/v1/iptv")
}

// requestOriginBase 构造请求来源基址（协议+Host）。
func requestOriginBase(r *http.Request) string {
	scheme := "http"
	if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
		scheme = "https"
	}
	if r.Host == "" {
		return ""
	}
	return scheme + "://" + r.Host
}

// fetchBuiltinIptvParsedChannels 从本机 akiralereal/iptv 拉取最新 M3U 并解析为 AniBox 发现页/跨端标准频道结构。
// publicPrefix 例如 "/iptv"（同源相对路径，适合 Web）或 "http://192.168.1.10:22350/iptv"（适合外部端）。
func (b *Bridge) fetchBuiltinIptvParsedChannels(publicPrefix, relayParam string) (map[string]any, error) {
	base := b.BuiltinIptvLocalBase()
	if base == "" {
		return nil, fmt.Errorf("内置直播源引擎未运行")
	}
	sysCfg := b.readBuiltinIptvSysConfig()
	path := "/interface.m3u"
	if sysCfg.Pass != "" {
		path = "/" + url.PathEscape(sysCfg.Pass) + path
	}
	if relayParam != "" {
		path += "?relay=" + url.QueryEscape(relayParam)
	}
	req, err := http.NewRequest(http.MethodGet, base+path, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "AniBox/1.0")
	req.Header.Set("X-Forwarded-Prefix", "/iptv")
	client := &http.Client{Timeout: 15 * time.Second, Transport: builtinIptvLoopbackTransport}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	raw, err := io.ReadAll(io.LimitReader(resp.Body, 24<<20))
	if err != nil {
		return nil, err
	}
	if resp.StatusCode == http.StatusServiceUnavailable {
		return nil, fmt.Errorf("内置直播源引擎正在初始化频道列表，请约 15 秒后刷新")
	}
	if resp.StatusCode >= 400 {
		return nil, fmt.Errorf("内置直播源引擎返回 HTTP %d", resp.StatusCode)
	}

	text := string(raw)
	// 将本机回环前缀 http://127.0.0.1:<port>/iptv 替换为调用方可见前缀（Web 同源 "/iptv" 或外部完整 URL）
	localOrigin := base + "/iptv"
	if publicPrefix != "" {
		text = strings.ReplaceAll(text, localOrigin, strings.TrimRight(publicPrefix, "/"))
	}

	groups, multiLine := parseAkiraM3UToGroups(text)
	return map[string]any{
		"updated":   time.Now().UnixMilli(),
		"groups":    groups,
		"sources":   1,
		"multiLine": multiLine,
		"custom":    true,
		"engine":    true,
	}, nil
}

// parseAkiraM3UToGroups 解析 akiralereal/iptv 输出的标准 #EXTM3U，保留原始分组名与同台多线合并。
func parseAkiraM3UToGroups(text string) ([]map[string]any, int) {
	var groupOrder []string
	groupChans := make(map[string][]map[string]any)
	chanIndex := make(map[string]map[string]any)

	var curName, curLogo, curGroup string
	haveExtInf := false
	reAttr := regexp.MustCompile(`([A-Za-z0-9_-]+)="([^"]*)"`)

	for _, rawLine := range strings.Split(strings.ReplaceAll(text, "\r\n", "\n"), "\n") {
		line := strings.TrimSpace(rawLine)
		if line == "" {
			continue
		}
		if strings.HasPrefix(line, "#EXTINF") {
			haveExtInf = true
			attrs := line
			name := ""
			if idx := strings.LastIndex(line, ","); idx >= 0 {
				attrs = line[:idx]
				name = strings.TrimSpace(line[idx+1:])
			}
			am := map[string]string{}
			for _, m := range reAttr.FindAllStringSubmatch(attrs, -1) {
				am[strings.ToLower(m[1])] = strings.TrimSpace(m[2])
			}
			if name == "" {
				name = am["tvg-name"]
			}
			curName = name
			curLogo = am["tvg-logo"]
			curGroup = am["group-title"]
			if curGroup == "" {
				curGroup = "其他"
			}
			continue
		}
		if strings.HasPrefix(line, "#") || !haveExtInf {
			continue
		}
		haveExtInf = false
		if curGroup == "公告" || curGroup == "更新时间" || curName == "" {
			continue
		}
		u := line
		if _, ok := groupChans[curGroup]; !ok {
			groupOrder = append(groupOrder, curGroup)
			groupChans[curGroup] = []map[string]any{}
		}
		ck := curGroup + "|" + strings.ToLower(curName)
		if ex, ok := chanIndex[ck]; ok {
			urls := ex["urls"].([]string)
			dup := false
			for _, x := range urls {
				if x == u {
					dup = true
					break
				}
			}
			if !dup {
				ex["urls"] = append(urls, u)
			}
			if strOf(ex["logo"]) == "" && curLogo != "" {
				ex["logo"] = curLogo
			}
		} else {
			ch := map[string]any{
				"name": curName,
				"logo": curLogo,
				"url":  u,
				"urls": []string{u},
			}
			chanIndex[ck] = ch
			groupChans[curGroup] = append(groupChans[curGroup], ch)
		}
	}

	groups := make([]map[string]any, 0, len(groupOrder))
	multiLine := 0
	for _, gn := range groupOrder {
		chs := groupChans[gn]
		if len(chs) == 0 {
			continue
		}
		for _, c := range chs {
			if len(c["urls"].([]string)) > 1 {
				multiLine++
			}
		}
		groups = append(groups, map[string]any{
			"name":     gn,
			"channels": chs,
		})
	}
	return groups, multiLine
}
