// Package bridge —— danmu_builtin.go：内置 huangxd-/danmu_api（AGPL-3.0）子进程托管与反代。
//
// 职责：
//   1. 自动探测飞牛前置依赖 nodejs_v22（/var/apps/nodejs_v22/target/bin/node）或系统 PATH 中的 node。
//   2. 托管 $TRIM_APPDEST/danmu_api/danmu_api/server.js 监听 127.0.0.1 内部端口（默认 22351）。
//   3. 通过 AniBox 主端口（22350）反向代理 /danmu-api/* 与 /api/v1/danmu/*，
//      同时让 Web 端现有 danmu_api.go 在未填外部地址时自动零配置对接内置引擎。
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
	"strconv"
	"strings"
	"sync"
	"time"

	"fntvplus/internal/gateway"
)

const (
	builtinDanmuSettingEnabled = "builtin_danmu_api_enabled"
	builtinDanmuDefaultPort    = 22351
	builtinDanmuMaxLogs        = 80
)

// builtinDanmuLoopbackTransport 专用回环反代传输层：
// 显式禁用环境 HTTP_PROXY 避免 127.0.0.1 被系统代理劫持挂死，并复用连接池。
var builtinDanmuLoopbackTransport = &http.Transport{
	Proxy:                 nil,
	DialContext:           (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
	MaxIdleConns:          64,
	MaxIdleConnsPerHost:   32,
	IdleConnTimeout:       60 * time.Second,
	ResponseHeaderTimeout: 90 * time.Second,
}

// builtinDanmuStreamTransport 供 SSE 流式多源聚合使用，放宽响应头等待避免提前截断。
var builtinDanmuStreamTransport = &http.Transport{
	Proxy:                 nil,
	DialContext:           (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
	MaxIdleConns:          32,
	MaxIdleConnsPerHost:   16,
	IdleConnTimeout:       60 * time.Second,
	ResponseHeaderTimeout: 0,
}

// BuiltinDanmuStatus 对外暴露的内置 danmu_api 运行状态。
type BuiltinDanmuStatus struct {
	Enabled     bool     `json:"enabled"`
	Running     bool     `json:"running"`
	Available   bool     `json:"available"`
	NodePath    string   `json:"nodePath"`
	NodeVersion string   `json:"nodeVersion"`
	EntryPath   string   `json:"entryPath"`
	Port        int      `json:"port"`
	PID         int      `json:"pid"`
	Token       string   `json:"token,omitempty"`
	LastError   string   `json:"lastError,omitempty"`
	StartedAt   int64    `json:"startedAt,omitempty"`
	RecentLogs  []string `json:"recentLogs,omitempty"`
}

type builtinDanmuManager struct {
	mu          sync.Mutex
	cmd         *exec.Cmd
	port        int
	pid         int
	running     bool
	startedAt   int64
	lastError   string
	logs        []string
	stopCh      chan struct{}
	nodePath    string
	nodeVersion string
	nodeChecked bool
	socksBridge *danmuSocks5Bridge
}

func newBuiltinDanmuManager() *builtinDanmuManager {
	return &builtinDanmuManager{
		logs: make([]string, 0, builtinDanmuMaxLogs),
	}
}

func (m *builtinDanmuManager) appendLog(line string) {
	line = strings.TrimSpace(line)
	if line == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.logs) >= builtinDanmuMaxLogs {
		m.logs = m.logs[1:]
	}
	m.logs = append(m.logs, time.Now().Format("15:04:05")+" "+line)
}

func (m *builtinDanmuManager) detectNodeLocked() (string, string) {
	if m.nodeChecked {
		return m.nodePath, m.nodeVersion
	}
	m.nodeChecked = true
	candidates := []string{
		"/var/apps/nodejs_v22/target/bin/node",
		"/var/apps/nodejs_v20/target/bin/node",
		"/usr/local/bin/node",
		"/usr/bin/node",
	}
	if p, err := exec.LookPath("node"); err == nil && p != "" {
		candidates = append([]string{p}, candidates...)
	}
	// 优先选飞牛 nodejs_v22
	if st, err := os.Stat("/var/apps/nodejs_v22/target/bin/node"); err == nil && !st.IsDir() {
		candidates = append([]string{"/var/apps/nodejs_v22/target/bin/node"}, candidates...)
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err != nil || st.IsDir() {
			continue
		}
		out, err := exec.Command(c, "-v").Output()
		if err == nil {
			m.nodePath = c
			m.nodeVersion = strings.TrimSpace(string(out))
			return m.nodePath, m.nodeVersion
		}
	}
	return "", ""
}

func (b *Bridge) resolveBuiltinDanmuEntry() string {
	var candidates []string
	if strings.TrimSpace(b.destDir) != "" {
		candidates = append(candidates,
			filepath.Join(b.destDir, "danmu_api", "danmu_api", "server.js"),
			filepath.Join(b.destDir, "app", "danmu_api", "danmu_api", "server.js"),
		)
	}
	if exe, err := os.Executable(); err == nil {
		dir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(dir, "..", "danmu_api", "danmu_api", "server.js"),
			filepath.Join(dir, "danmu_api", "danmu_api", "server.js"),
		)
	}
	for _, c := range candidates {
		if st, err := os.Stat(c); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

func (b *Bridge) builtinDanmuEnabled() bool {
	if b == nil || b.cfg == nil {
		return false
	}
	v, ok := b.cfg.GetSetting(builtinDanmuSettingEnabled)
	if !ok {
		return false // 合规要求：所有第三方在线源引擎默认关闭，须由用户手动确认后开启
	}
	s := strings.ToLower(strings.TrimSpace(v))
	return s == "1" || s == "true" || s == "yes"
}

func pickFreeLocalPort(start int) int {
	for p := start; p < start+20; p++ {
		ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p))
		if err == nil {
			_ = ln.Close()
			return p
		}
	}
	return start
}

// StartBuiltinDanmuIfEnabled 在服务启动时按开关拉起内置 danmu_api。
func (b *Bridge) StartBuiltinDanmuIfEnabled() {
	if b == nil || b.builtinDanmu == nil {
		return
	}
	if !b.builtinDanmuEnabled() {
		return
	}
	if err := b.StartBuiltinDanmu(); err != nil {
		logf("[danmu_builtin] 自动启动跳过/失败: %v", err)
	}
}

// StartBuiltinDanmu 启动内置 danmu_api Node.js 子进程。
func (b *Bridge) StartBuiltinDanmu() error {
	if b == nil || b.builtinDanmu == nil {
		return fmt.Errorf("manager not initialized")
	}
	m := b.builtinDanmu
	m.mu.Lock()
	if m.running && m.cmd != nil && m.cmd.Process != nil {
		m.mu.Unlock()
		return nil
	}
	nodePath, _ := m.detectNodeLocked()
	entry := b.resolveBuiltinDanmuEntry()
	if nodePath == "" {
		m.lastError = "未检测到 Node.js 运行时，请在飞牛应用中心安装 Node.js (nodejs_v22)"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}
	if entry == "" {
		m.lastError = "未找到内置 danmu_api 程序文件"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}

	port := pickFreeLocalPort(builtinDanmuDefaultPort)
	workDir := filepath.Dir(filepath.Dir(entry)) // danmu_api 根目录（含 package.json 与 config/）
	// 启动前确保持久化 .env 与代理桥已同步至工作目录（升级不丢配置 + 默认开启国内高速源与关闭本机限流）
	_, _ = b.ensureBuiltinDanmuEnv()
	b.syncBuiltinDanmuProxyRuntime()

	cmd := exec.Command(nodePath, entry)
	cmd.Dir = workDir
	cmd.Env = append(os.Environ(),
		"DANMU_API_PORT="+strconv.Itoa(port),
		"NODE_ENV=production",
		"DANMU_API_PUBLIC_PROTO=http",
	)
	stdout, _ := cmd.StdoutPipe()
	stderr, _ := cmd.StderrPipe()

	if err := cmd.Start(); err != nil {
		m.lastError = "启动内置 danmu_api 失败: " + err.Error()
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}

	m.cmd = cmd
	m.port = port
	m.pid = cmd.Process.Pid
	m.running = true
	m.startedAt = time.Now().UnixMilli()
	m.lastError = ""
	stopCh := make(chan struct{})
	m.stopCh = stopCh
	m.mu.Unlock()

	m.appendLog(fmt.Sprintf("已启动 PID=%d 端口=127.0.0.1:%d (%s)", cmd.Process.Pid, port, nodePath))

	pipeReader := func(r io.Reader) {
		if r == nil {
			return
		}
		sc := bufio.NewScanner(r)
		// 扩充单行缓冲至 512KB，防止子进程输出超长 JSON/堆栈时 Scanner 中断引发管道写满死锁
		sc.Buffer(make([]byte, 0, 64*1024), 512*1024)
		for sc.Scan() {
			m.appendLog(sc.Text())
		}
		// 即便超长报错也继续排干管道，避免阻塞子进程
		_, _ = io.Copy(io.Discard, r)
	}
	go pipeReader(stdout)
	go pipeReader(stderr)

	go func() {
		err := cmd.Wait()
		m.mu.Lock()
		if m.cmd == cmd {
			m.running = false
			m.pid = 0
			if err != nil {
				select {
				case <-stopCh:
				default:
					m.lastError = "进程退出: " + err.Error()
				}
			}
		}
		m.mu.Unlock()
		m.appendLog("内置 danmu_api 进程已退出")
	}()

	return nil
}

// StopBuiltinDanmu 优雅停止内置 danmu_api 子进程。
func (b *Bridge) StopBuiltinDanmu() {
	if b == nil || b.builtinDanmu == nil {
		return
	}
	m := b.builtinDanmu
	m.mu.Lock()
	cmd := m.cmd
	stopCh := m.stopCh
	sb := m.socksBridge
	m.running = false
	m.pid = 0
	m.cmd = nil
	m.stopCh = nil
	m.mu.Unlock()

	if stopCh != nil {
		close(stopCh)
	}
	if cmd != nil && cmd.Process != nil {
		_ = cmd.Process.Kill()
	}
	if sb != nil {
		sb.close()
	}
}

// BuiltinDanmuStatus 返回当前运行状态快照。
func (b *Bridge) BuiltinDanmuStatus() BuiltinDanmuStatus {
	if b == nil || b.builtinDanmu == nil {
		return BuiltinDanmuStatus{}
	}
	m := b.builtinDanmu
	m.mu.Lock()
	defer m.mu.Unlock()
	nodePath, nodeVer := m.detectNodeLocked()
	entry := b.resolveBuiltinDanmuEntry()
	logsCopy := make([]string, len(m.logs))
	copy(logsCopy, m.logs)
	return BuiltinDanmuStatus{
		Enabled:     b.builtinDanmuEnabled(),
		Running:     m.running,
		Available:   nodePath != "" && entry != "",
		NodePath:    nodePath,
		NodeVersion: nodeVer,
		EntryPath:   entry,
		Port:        m.port,
		PID:         m.pid,
		LastError:   m.lastError,
		StartedAt:   m.startedAt,
		RecentLogs:  logsCopy,
	}
}

// builtinDanmuRawLoopbackBase 返回内置引擎纯回环基址（不附带任何 token 前缀）。
func (b *Bridge) builtinDanmuRawLoopbackBase() string {
	if b == nil || b.builtinDanmu == nil || !b.builtinDanmuEnabled() {
		return ""
	}
	m := b.builtinDanmu
	m.mu.Lock()
	running := m.running
	port := m.port
	m.mu.Unlock()
	if !running || port <= 0 {
		return ""
	}
	return fmt.Sprintf("http://127.0.0.1:%d", port)
}

// BuiltinDanmuLocalBase 若内置引擎正在运行，返回内部回环地址（若配置了自定义 TOKEN 自动附加前缀）。
func (b *Bridge) BuiltinDanmuLocalBase() string {
	base := b.builtinDanmuRawLoopbackBase()
	if base == "" {
		return ""
	}
	if tok := strings.TrimSpace(b.readBuiltinDanmuToken()); tok != "" && tok != "87654321" {
		base += "/" + url.PathEscape(tok)
	}
	return base
}

// isBuiltinDanmuNativeUIRequest 判断请求是否试图访问 danmu_api 自带的原生 Web 控制台页面。
// 原生后台已彻底移除，仅放行弹幕数据接口（/api/v2/*、/danmaku、FongMi ?name=、POST / 等）。
func isBuiltinDanmuNativeUIRequest(r *http.Request, trimmed string) bool {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		return false
	}
	if r.URL.Query().Has("name") {
		return false
	}
	clean := strings.Trim(trimmed, "/")
	if clean == "" {
		return true
	}
	segs := strings.Split(clean, "/")
	if len(segs) == 1 {
		// 单段路径中仅 /danmaku 与 /favicon.ico / /robots.txt 非原生后台入口，其余（如 /<TOKEN>、/<ADMIN_TOKEN>）
		// 在 danmu_api/worker.js 中均会落到 handleUI() 返回原生管理页 HTML。
		switch strings.ToLower(segs[0]) {
		case "danmaku", "favicon.ico", "robots.txt":
			return false
		default:
			return true
		}
	}
	return false
}

func respondNativeDanmuUIRemoved(w http.ResponseWriter, r *http.Request) {
	if strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/html") {
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
		return
	}
	writeErr(w, http.StatusGone, "原生弹幕控制台已移除，请在 AniBox 设置页管理内置弹幕引擎")
}

// proxyToBuiltinDanmu 将去掉 stripPrefix 后的路径反代至内置 danmu_api，并拦截全部原生 HTML 控制台页。
func (b *Bridge) proxyToBuiltinDanmu(w http.ResponseWriter, r *http.Request, stripPrefix string) {
	rawBase := b.builtinDanmuRawLoopbackBase()
	if rawBase == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置 danmu_api 服务未运行，请先在设置页启用")
		return
	}
	trimmed := strings.TrimPrefix(r.URL.Path, stripPrefix)
	if !strings.HasPrefix(trimmed, "/") {
		trimmed = "/" + trimmed
	}
	if isBuiltinDanmuNativeUIRequest(r, trimmed) {
		respondNativeDanmuUIRemoved(w, r)
		return
	}
	target, err := url.Parse(rawBase)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "无效的内部弹幕地址")
		return
	}
	rp := httputil.NewSingleHostReverseProxy(target)
	rp.Transport = builtinDanmuLoopbackTransport
	// 对 /api/stream/* SSE 流式端点关闭反代缓冲，确保手机端与 TV 端 350ms 毫秒级收到首包
	if strings.HasPrefix(trimmed, "/api/stream/") || strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/event-stream") {
		rp.FlushInterval = -1
	}
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		pathOut := trimmed
		// 若客户端直接请求 /api/v2/... 或 /api/stream/... 且配置了自定义 TOKEN，自动补齐 /<TOKEN> 前缀防止 401
		if strings.HasPrefix(pathOut, "/api/v2/") || strings.HasPrefix(pathOut, "/api/stream/") {
			tok := strings.TrimSpace(b.readBuiltinDanmuToken())
			if tok != "" && tok != "87654321" {
				pathOut = "/" + url.PathEscape(tok) + pathOut
			}
		}
		req.URL.Path = pathOut
		req.URL.RawPath = ""
		req.Host = target.Host
	}
	// 双保险：若上游意外返回 text/html（原生控制台页），一律拦截不向外暴露
	rp.ModifyResponse = func(resp *http.Response) error {
		ct := strings.ToLower(resp.Header.Get("Content-Type"))
		if strings.Contains(ct, "text/html") {
			_ = resp.Body.Close()
			if strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/html") {
				resp.StatusCode = http.StatusFound
				resp.Status = fmt.Sprintf("%d %s", http.StatusFound, http.StatusText(http.StatusFound))
				resp.Header = make(http.Header)
				resp.Header.Set("Location", "/app/anibox/web/")
				resp.Body = io.NopCloser(bytes.NewReader(nil))
				resp.ContentLength = 0
				return nil
			}
			payload := []byte(`{"ok":false,"error":"原生弹幕控制台已移除，请在 AniBox 设置页管理内置弹幕引擎"}`)
			resp.StatusCode = http.StatusGone
			resp.Status = fmt.Sprintf("%d %s", http.StatusGone, http.StatusText(http.StatusGone))
			resp.Header = make(http.Header)
			resp.Header.Set("Content-Type", "application/json; charset=utf-8")
			resp.Header.Set("Content-Length", strconv.Itoa(len(payload)))
			resp.Body = io.NopCloser(bytes.NewReader(payload))
			resp.ContentLength = int64(len(payload))
		}
		return nil
	}
	rp.ErrorHandler = func(rw http.ResponseWriter, _ *http.Request, perr error) {
		writeErr(rw, http.StatusBadGateway, "内置 danmu_api 转发失败: "+perr.Error())
	}
	rp.ServeHTTP(w, r)
}

// BuiltinDanmuProxyHandler 供主端口挂载 /danmu-api/* 与 /app/anibox/danmu-api/*。
func (b *Bridge) BuiltinDanmuProxyHandler(stripPrefix string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		b.proxyToBuiltinDanmu(w, r, stripPrefix)
	}
}

// handleV1DanmuProxy 供外部客户端通过 /api/v1/danmu/*（带 ABK1_ 授权码）访问内置弹幕引擎。
func (b *Bridge) handleV1DanmuProxy(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	b.proxyToBuiltinDanmu(w, r, "/api/v1/danmu")
}

// ───────────────────────── Web 管理端接口（/app/anibox/api/bridge/danmu-builtin/*） ─────────────────────────

func (b *Bridge) MountBuiltinDanmu(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/status", b.handleWebBuiltinDanmuStatus)
	mux.Handle("/app/anibox/api/bridge/danmu-builtin/toggle", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDanmuToggle)))
	mux.Handle("/app/anibox/api/bridge/danmu-builtin/restart", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDanmuRestart)))
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/config", b.handleWebBuiltinDanmuConfig)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/env", b.handleWebBuiltinDanmuEnv)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/proxy", b.handleWebBuiltinDanmuProxy)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/proxy-test", b.handleWebBuiltinDanmuProxyTest)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/admin/", b.handleWebBuiltinDanmuAdminProxy)
}

func isBuiltinDanmuAdminRequest(r *http.Request) bool {
	u := gateway.FromContext(r.Context())
	return !u.ViaGateway || u.IsAdmin
}

func (b *Bridge) handleWebBuiltinDanmuStatus(w http.ResponseWriter, r *http.Request) {
	st := b.BuiltinDanmuStatus()
	if isBuiltinDanmuAdminRequest(r) {
		st.Token = strings.TrimSpace(b.readBuiltinDanmuToken())
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": st,
	})
}

func (b *Bridge) handleWebBuiltinDanmuToggle(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		Enabled bool `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	val := "0"
	if body.Enabled {
		val = "1"
	}
	_ = b.cfg.SetSetting(builtinDanmuSettingEnabled, val)
	var startErr string
	if body.Enabled {
		if err := b.StartBuiltinDanmu(); err != nil {
			startErr = err.Error()
		}
	} else {
		b.StopBuiltinDanmu()
	}
	st := b.BuiltinDanmuStatus()
	st.Token = strings.TrimSpace(b.readBuiltinDanmuToken())
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     startErr == "",
		"error":  startErr,
		"status": st,
	})
}

func (b *Bridge) handleWebBuiltinDanmuRestart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	b.StopBuiltinDanmu()
	time.Sleep(300 * time.Millisecond)
	var startErr string
	if err := b.StartBuiltinDanmu(); err != nil {
		startErr = err.Error()
	}
	st := b.BuiltinDanmuStatus()
	st.Token = strings.TrimSpace(b.readBuiltinDanmuToken())
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     startErr == "",
		"error":  startErr,
		"status": st,
	})
}

func isBuiltinDanmuNonAdminReadPath(apiPath string) bool {
	if apiPath == "/api/config" || apiPath == "/api/logs" || apiPath == "/api/reqrecords" ||
		apiPath == "/api/v2/favorite/list" || apiPath == "/api/local-danmu/list" ||
		apiPath == "/api/v2/local-danmu/list" {
		return true
	}
	return strings.HasPrefix(apiPath, "/api/interface-detail/")
}

func isBuiltinDanmuEnvMutatingPath(apiPath string) bool {
	switch apiPath {
	case "/api/env/set", "/api/env/add", "/api/env/del", "/api/cookie/save":
		return true
	default:
		return false
	}
}

// handleWebBuiltinDanmuAdminProxy 供 AniBox 设置页内部调用内置 danmu_api 全部管理与调试接口。
// 后端自动注入 ADMIN_TOKEN（绝不暴露给浏览器 URL），并在写入环境变量后同步落盘持久化。
func (b *Bridge) handleWebBuiltinDanmuAdminProxy(w http.ResponseWriter, r *http.Request) {
	const prefix = "/app/anibox/api/bridge/danmu-builtin/admin"
	rawSub := strings.TrimPrefix(r.URL.Path, prefix)
	cleanSub, ok := gateway.SafeCleanPath(rawSub)
	if !ok || !strings.HasPrefix(cleanSub, "/api/") {
		writeErr(w, http.StatusForbidden, "不允许访问非 API 路径")
		return
	}

	isAdmin := isBuiltinDanmuAdminRequest(r)
	if !isAdmin {
		if (r.Method != http.MethodGet && r.Method != http.MethodHead) || !isBuiltinDanmuNonAdminReadPath(cleanSub) {
			writeErr(w, http.StatusForbidden, "需要 NAS 管理员权限才能操作内置弹幕引擎")
			return
		}
	}

	rawBase := b.builtinDanmuRawLoopbackBase()
	if rawBase == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置弹幕引擎未运行，请先启用引擎")
		return
	}

	target, err := url.Parse(rawBase)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "无效的内部弹幕地址")
		return
	}

	// 管理员注入 ADMIN_TOKEN，非管理员只读注入普通 TOKEN（上游自动脱敏）
	injectTok := ""
	if isAdmin {
		injectTok = strings.TrimSpace(b.readBuiltinDanmuAdminToken())
	} else {
		injectTok = strings.TrimSpace(b.readBuiltinDanmuToken())
	}

	needSyncPersist := isAdmin && r.Method == http.MethodPost && isBuiltinDanmuEnvMutatingPath(cleanSub)
	needRedactAdminToken := cleanSub == "/api/config" && r.Method == http.MethodGet
	isStreamReq := strings.HasPrefix(cleanSub, "/api/stream/") || strings.Contains(strings.ToLower(r.Header.Get("Accept")), "text/event-stream")

	rp := httputil.NewSingleHostReverseProxy(target)
	if isStreamReq {
		rp.Transport = builtinDanmuStreamTransport
		rp.FlushInterval = -1
	} else {
		rp.Transport = builtinDanmuLoopbackTransport
	}
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		if injectTok != "" {
			req.URL.Path = "/" + url.PathEscape(injectTok) + cleanSub
		} else {
			req.URL.Path = cleanSub
		}
		req.URL.RawPath = ""
		req.Host = target.Host
		if needRedactAdminToken || isStreamReq {
			req.Header.Del("Accept-Encoding")
		}
	}
	rp.ModifyResponse = func(resp *http.Response) error {
		if needSyncPersist && resp.StatusCode >= 200 && resp.StatusCode < 300 {
			_ = b.syncBuiltinDanmuWorkEnvToPersist()
		}
		if needRedactAdminToken && resp.StatusCode >= 200 && resp.StatusCode < 300 {
			raw, readErr := io.ReadAll(io.LimitReader(resp.Body, 4*1024*1024))
			_ = resp.Body.Close()
			if readErr == nil {
				redacted := redactAdminTokenInConfigJSON(raw)
				resp.Body = io.NopCloser(bytes.NewReader(redacted))
				resp.ContentLength = int64(len(redacted))
				resp.Header.Del("Content-Encoding")
				resp.Header.Set("Content-Length", strconv.Itoa(len(redacted)))
			} else {
				resp.Body = io.NopCloser(bytes.NewReader(raw))
			}
		}
		return nil
	}
	rp.ErrorHandler = func(rw http.ResponseWriter, _ *http.Request, perr error) {
		writeErr(rw, http.StatusBadGateway, "内置弹幕引擎响应失败: "+perr.Error())
	}
	rp.ServeHTTP(w, r)
}

func redactAdminTokenInConfigJSON(raw []byte) []byte {
	var payload map[string]any
	if err := json.Unmarshal(raw, &payload); err != nil {
		return raw
	}
	changed := false
	for _, field := range []string{"originalEnvVars", "envs"} {
		if m, ok := payload[field].(map[string]any); ok {
			if tok, exists := m["ADMIN_TOKEN"].(string); exists && tok != "" {
				m["ADMIN_TOKEN"] = strings.Repeat("*", len([]rune(tok)))
				changed = true
			}
		}
	}
	if !changed {
		return raw
	}
	out, err := json.Marshal(payload)
	if err != nil {
		return raw
	}
	return out
}
