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
)

const (
	builtinDanmuSettingEnabled = "builtin_danmu_api_enabled"
	builtinDanmuDefaultPort    = 22351
	builtinDanmuMaxLogs        = 80
)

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
		return true // 默认随 FPK 开启（前置依赖 nodejs_v22）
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
	// 启动前确保持久化 .env 已同步至工作目录（升级不丢配置 + 默认开启主流源与关闭本机限流）
	_, _ = b.ensureBuiltinDanmuEnv()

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
		for sc.Scan() {
			m.appendLog(sc.Text())
		}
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

// BuiltinDanmuLocalBase 若内置引擎正在运行，返回内部回环地址（若配置了自定义 TOKEN 自动附加前缀）。
func (b *Bridge) BuiltinDanmuLocalBase() string {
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
	base := fmt.Sprintf("http://127.0.0.1:%d", port)
	if tok := strings.TrimSpace(b.readBuiltinDanmuConfig().Token); tok != "" && tok != "87654321" {
		base += "/" + url.PathEscape(tok)
	}
	return base
}

// proxyToBuiltinDanmu 将去掉 stripPrefix 后的路径透明反代至内置 danmu_api。
func (b *Bridge) proxyToBuiltinDanmu(w http.ResponseWriter, r *http.Request, stripPrefix string) {
	base := b.BuiltinDanmuLocalBase()
	if base == "" {
		writeErr(w, http.StatusServiceUnavailable, "内置 danmu_api 服务未运行，请先在设置页启用")
		return
	}
	target, err := url.Parse(base)
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "无效的内部弹幕地址")
		return
	}
	rp := httputil.NewSingleHostReverseProxy(target)
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		trimmed := strings.TrimPrefix(req.URL.Path, stripPrefix)
		if !strings.HasPrefix(trimmed, "/") {
			trimmed = "/" + trimmed
		}
		// 若客户端直接请求 /api/v2/... 且配置了自定义 TOKEN，自动补齐 /<TOKEN> 前缀防止 401
		if strings.HasPrefix(trimmed, "/api/v2/") {
			tok := strings.TrimSpace(b.readBuiltinDanmuConfig().Token)
			if tok != "" && tok != "87654321" {
				trimmed = "/" + url.PathEscape(tok) + trimmed
			}
		}
		req.URL.Path = trimmed
		req.URL.RawPath = ""
		req.Host = target.Host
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
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/toggle", b.handleWebBuiltinDanmuToggle)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/restart", b.handleWebBuiltinDanmuRestart)
	mux.HandleFunc("/app/anibox/api/bridge/danmu-builtin/config", b.handleWebBuiltinDanmuConfig)
}

func (b *Bridge) handleWebBuiltinDanmuStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.BuiltinDanmuStatus(),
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
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     startErr == "",
		"error":  startErr,
		"status": b.BuiltinDanmuStatus(),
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
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     startErr == "",
		"error":  startErr,
		"status": b.BuiltinDanmuStatus(),
	})
}
