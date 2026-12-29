// Package bridge —— duanju_builtin.go：内置 sunnysky123/hongguo-web（MIT）红果短剧引擎子进程托管与跨端反代。
//
// 职责（与 danmu_builtin.go / iptv_builtin.go 保持完全一致的托管架构）：
//  1. 复用飞牛前置依赖 nodejs_v22 托管红果短剧纯 JS 零依赖服务端，监听 127.0.0.1 内部端口（默认 22353）；
//     支持启动时自动比较「随包版本」与「热更新版本」，优先运行版本更高的内核（FPK 升级绝不倒退）。
//  2. 所有运行时数据（apikeys.json / device_id / stream-cache / download）持久化于 $TRIM_PKGVAR/hongguo_api_data，
//     热更新内核存放于 $TRIM_PKGVAR/hongguo_api_runtime，覆盖升级零丢失，支持异常退出指数退避自动守护重启。
//  3. 自动注入飞牛本机 ffmpeg（HONGGUO_FFMPEG）支持 ByteVC2/VVC → H.264 离线转码；
//     Go 反代层透明持有并注入内部 x-api-key，严格屏蔽上游 /ui、/admin/*、/api-key 等内部后台路径。
//  4. 对内暴露 /app/anibox/duanju-api/* 与 /app/anibox/api/bridge/duanju-builtin/* 供 Web 端管理与发现页消费；
//     对外暴露 /api/v1/duanju/*（ABK1_ 授权码）供 PC 桌面端与 Android 手机端直接连接使用。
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

	"fntvplus/internal/gateway"
)

const (
	builtinDuanjuSettingEnabled    = "builtin_duanju_api_enabled"
	builtinDuanjuSettingAutoUpdate = "builtin_duanju_auto_update"
	builtinDuanjuDefaultPort       = 22353
	builtinDuanjuMaxLogs           = 160
)

// builtinDuanjuLoopbackTransport 专用回环反代传输层：显式禁用系统代理，支持 MP4 Range 流式直出与转码等待。
var builtinDuanjuLoopbackTransport = &http.Transport{
	Proxy:                 nil,
	DialContext:           (&net.Dialer{Timeout: 5 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
	MaxIdleConns:          64,
	MaxIdleConnsPerHost:   32,
	IdleConnTimeout:       60 * time.Second,
	ResponseHeaderTimeout: 0,
}

// BuiltinDuanjuStatus 对外暴露的内置红果短剧引擎运行与内核更新状态快照。
type BuiltinDuanjuStatus struct {
	Enabled         bool     `json:"enabled"`
	Running         bool     `json:"running"`
	Available       bool     `json:"available"`
	Version         string   `json:"version,omitempty"`
	BundledVersion  string   `json:"bundledVersion,omitempty"`
	Source          string   `json:"source,omitempty"` // "updated" | "bundled"
	NodePath        string   `json:"nodePath"`
	NodeVersion     string   `json:"nodeVersion"`
	EntryPath       string   `json:"entryPath"`
	DataDir         string   `json:"dataDir"`
	RuntimeDir      string   `json:"runtimeDir"`
	Port            int      `json:"port"`
	PID             int      `json:"pid"`
	FfmpegAvailable bool     `json:"ffmpegAvailable"`
	CacheFiles      int      `json:"cacheFiles"`
	CacheBytes      int64    `json:"cacheBytes"`
	AutoUpdate      bool     `json:"autoUpdate"`
	Updating        bool     `json:"updating"`
	UpdatePhase     string   `json:"updatePhase,omitempty"`
	LatestVersion   string   `json:"latestVersion,omitempty"`
	HasUpdate       bool     `json:"hasUpdate"`
	LastCheckAt     int64    `json:"lastCheckAt,omitempty"`
	LastUpdateAt    int64    `json:"lastUpdateAt,omitempty"`
	LastUpdateError string   `json:"lastUpdateError,omitempty"`
	CanRollback     bool     `json:"canRollback"`
	LastError       string   `json:"lastError,omitempty"`
	StartedAt       int64    `json:"startedAt,omitempty"`
	RecentLogs      []string `json:"recentLogs,omitempty"`
}

type builtinDuanjuManager struct {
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
	autoStopCh   chan struct{}
	autoStarted  bool
	crashTimes   []time.Time
	apiKey       string
	activeVer    string
	activeSource string
	activeEntry  string

	// 内核更新状态
	updateMu        sync.Mutex
	updating        bool
	updatePhase     string
	latestVersion   string
	latestTag       string
	lastCheckAt     int64
	lastUpdateAt    int64
	lastUpdateError string
	stateLoaded     bool
}

func newBuiltinDuanjuManager() *builtinDuanjuManager {
	return &builtinDuanjuManager{
		logs: make([]string, 0, builtinDuanjuMaxLogs),
	}
}

func (m *builtinDuanjuManager) appendLog(line string) {
	line = strings.TrimSpace(reAnsiEscape.ReplaceAllString(line, ""))
	if line == "" {
		return
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	if len(m.logs) >= builtinDuanjuMaxLogs {
		m.logs = m.logs[1:]
	}
	m.logs = append(m.logs, time.Now().Format("15:04:05")+" "+line)
}

func (m *builtinDuanjuManager) clearLogs() {
	m.mu.Lock()
	m.logs = m.logs[:0]
	m.mu.Unlock()
}

func (b *Bridge) builtinDuanjuDataDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = os.TempDir()
	}
	dir := filepath.Join(base, "hongguo_api_data")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) builtinDuanjuRuntimeDir() string {
	base := strings.TrimSpace(b.varDir)
	if base == "" {
		base = os.TempDir()
	}
	dir := filepath.Join(base, "hongguo_api_runtime")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func (b *Bridge) builtinDuanjuStreamCacheDir() string {
	dir := filepath.Join(b.builtinDuanjuDataDir(), "stream-cache")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

func readHongguoPackageVersion(rootDir string) string {
	if strings.TrimSpace(rootDir) == "" {
		return ""
	}
	raw, err := os.ReadFile(filepath.Join(rootDir, "package.json"))
	if err != nil {
		return ""
	}
	var pkg struct {
		Version string `json:"version"`
	}
	if json.Unmarshal(raw, &pkg) != nil {
		return ""
	}
	return strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(pkg.Version, "v"), "V"))
}

// compareSemver 比较点分版本号（如 "1.4.8" vs "1.4.12"），a > b 返回 1，相等返回 0，a < b 返回 -1。
func compareSemver(a, b string) int {
	pa := parseSemverParts(a)
	pb := parseSemverParts(b)
	n := len(pa)
	if len(pb) > n {
		n = len(pb)
	}
	for i := 0; i < n; i++ {
		var va, vb int
		if i < len(pa) {
			va = pa[i]
		}
		if i < len(pb) {
			vb = pb[i]
		}
		if va > vb {
			return 1
		}
		if va < vb {
			return -1
		}
	}
	return 0
}

func parseSemverParts(v string) []int {
	v = strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(v, "v"), "V"))
	if idx := strings.IndexAny(v, "-+"); idx >= 0 {
		v = v[:idx]
	}
	if v == "" {
		return nil
	}
	segs := strings.Split(v, ".")
	out := make([]int, 0, len(segs))
	for _, s := range segs {
		n, err := strconv.Atoi(strings.TrimSpace(s))
		if err != nil {
			n = 0
		}
		out = append(out, n)
	}
	return out
}

func (b *Bridge) resolveBundledDuanjuRoot() string {
	var candidates []string
	if strings.TrimSpace(b.destDir) != "" {
		candidates = append(candidates,
			filepath.Join(b.destDir, "hongguo_api"),
			filepath.Join(b.destDir, "app", "hongguo_api"),
		)
	}
	if exe, err := os.Executable(); err == nil {
		dir := filepath.Dir(exe)
		candidates = append(candidates,
			filepath.Join(dir, "..", "hongguo_api"),
			filepath.Join(dir, "hongguo_api"),
		)
	}
	for _, c := range candidates {
		entry := filepath.Join(c, "server", "src", "main.js")
		if st, err := os.Stat(entry); err == nil && !st.IsDir() {
			return c
		}
	}
	return ""
}

// resolveActiveDuanjuRoot 在「随包内核」与「已热更新内核」间择优选择版本更高的一份。
func (b *Bridge) resolveActiveDuanjuRoot() (rootDir, entryPath, version, source, bundledVer string) {
	bundledRoot := b.resolveBundledDuanjuRoot()
	bundledVer = readHongguoPackageVersion(bundledRoot)

	updatedRoot := filepath.Join(b.builtinDuanjuRuntimeDir(), "current")
	updatedEntry := filepath.Join(updatedRoot, "server", "src", "main.js")
	hasUpdated := false
	updatedVer := ""
	if st, err := os.Stat(updatedEntry); err == nil && !st.IsDir() {
		hasUpdated = true
		updatedVer = readHongguoPackageVersion(updatedRoot)
	}

	if hasUpdated && (bundledRoot == "" || compareSemver(updatedVer, bundledVer) >= 0) {
		return updatedRoot, updatedEntry, updatedVer, "updated", bundledVer
	}
	if bundledRoot != "" {
		return bundledRoot, filepath.Join(bundledRoot, "server", "src", "main.js"), bundledVer, "bundled", bundledVer
	}
	return "", "", "", "", ""
}

func (b *Bridge) isBuiltinDuanjuEnabled() bool {
	if b == nil || b.cfg == nil {
		return false
	}
	raw, ok := b.cfg.GetSetting(builtinDuanjuSettingEnabled)
	if !ok || strings.TrimSpace(raw) == "" {
		return false // 合规要求：所有第三方短剧在线源引擎默认关闭，须由用户手动确认后开启
	}
	v := strings.ToLower(strings.TrimSpace(raw))
	return v == "1" || v == "true" || v == "yes" || v == "on"
}

func (b *Bridge) setBuiltinDuanjuEnabled(on bool) error {
	val := "0"
	if on {
		val = "1"
	}
	return b.cfg.SetSetting(builtinDuanjuSettingEnabled, val)
}

func (b *Bridge) isBuiltinDuanjuAutoUpdate() bool {
	if b == nil || b.cfg == nil {
		return true
	}
	raw, ok := b.cfg.GetSetting(builtinDuanjuSettingAutoUpdate)
	if !ok || strings.TrimSpace(raw) == "" {
		return true // 默认开启上游内核自动更新
	}
	v := strings.ToLower(strings.TrimSpace(raw))
	return v == "1" || v == "true" || v == "yes" || v == "on"
}

func (b *Bridge) setBuiltinDuanjuAutoUpdate(on bool) error {
	val := "0"
	if on {
		val = "1"
	}
	return b.cfg.SetSetting(builtinDuanjuSettingAutoUpdate, val)
}

// StartBuiltinDuanjuIfEnabled 在应用启动时按配置拉起内置红果短剧引擎与后台自动更新调度。
func (b *Bridge) StartBuiltinDuanjuIfEnabled() {
	if b == nil || b.builtinDuanju == nil {
		return
	}
	b.loadDuanjuKernelStateOnce()
	if !b.isBuiltinDuanjuEnabled() {
		return
	}
	go func() {
		if err := b.StartBuiltinDuanju(); err != nil {
			logf("[duanju_builtin] 自动启动跳过/失败: %v", err)
		}
		b.startDuanjuAutoUpdateLoop()
	}()
}

// StartBuiltinDuanju 启动内置红果短剧 Node.js 子进程。
func (b *Bridge) StartBuiltinDuanju() error {
	if b == nil || b.builtinDuanju == nil {
		return fmt.Errorf("bridge 未初始化")
	}
	m := b.builtinDuanju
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

	b.builtinDanmu.mu.Lock()
	nodePath, _ := b.builtinDanmu.detectNodeLocked()
	danmuPort := b.builtinDanmu.port
	b.builtinDanmu.mu.Unlock()

	b.builtinIptv.mu.Lock()
	iptvPort := b.builtinIptv.port
	b.builtinIptv.mu.Unlock()

	rootDir, entry, ver, source, _ := b.resolveActiveDuanjuRoot()
	if nodePath == "" {
		m.mu.Lock()
		m.lastError = "未检测到 Node.js 运行时（请在飞牛应用中心安装 Node.js v22）"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}
	if entry == "" {
		m.mu.Lock()
		m.lastError = "未找到内置红果短剧引擎（hongguo_api/server/src/main.js）"
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
	}

	// 启动前确保持久化钩子在位（保护升级后或手动替换后的目录）
	_ = patchHongguoKeystoreFile(rootDir)

	port := pickFreeIptvLocalPort(builtinDuanjuDefaultPort, danmuPort, iptvPort, b.getSelfPort())
	dataDir := b.builtinDuanjuDataDir()
	cacheDir := b.builtinDuanjuStreamCacheDir()
	dlDir := filepath.Join(dataDir, "download")
	_ = os.MkdirAll(dlDir, 0o755)
	keysFile := filepath.Join(dataDir, "apikeys.json")

	env := append(os.Environ(),
		"PORT="+strconv.Itoa(port),
		"BIND_HOST=127.0.0.1",
		"HG_OPEN_BROWSER=0",
		"RATE_PER_MIN=600",
		"HONGGUO_DATA_DIR="+dataDir,
		"HONGGUO_KEYS_FILE="+keysFile,
		"HONGGUO_STREAM_CACHE="+cacheDir,
		"HONGGUO_DOWNLOAD_DIR="+dlDir,
		"HONGGUO_CACHE_MAX_FILES=30",
		"TZ=Asia/Shanghai",
		"NO_COLOR=1",
	)
	if ff := findFfmpegBinary(); ff != "" {
		env = append(env, "HONGGUO_FFMPEG="+ff)
	}

	cmd := exec.Command(nodePath, entry)
	cmd.Dir = rootDir
	cmd.Env = env

	stdout, _ := cmd.StdoutPipe()
	stderr, _ := cmd.StderrPipe()
	if err := cmd.Start(); err != nil {
		m.mu.Lock()
		m.lastError = "启动红果短剧引擎失败: " + err.Error()
		m.mu.Unlock()
		return fmt.Errorf("%s", m.lastError)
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
	m.apiKey = ""
	m.activeVer = ver
	m.activeSource = source
	m.activeEntry = entry
	m.mu.Unlock()

	m.appendLog(fmt.Sprintf("已启动 PID=%d 端口=127.0.0.1:%d 内核=v%s (%s)", cmd.Process.Pid, port, ver, source))

	pipeReader := func(r io.Reader) {
		if r == nil {
			return
		}
		sc := bufio.NewScanner(r)
		buf := make([]byte, 0, 64*1024)
		sc.Buffer(buf, 512*1024)
		for sc.Scan() {
			m.appendLog(sc.Text())
		}
	}
	go pipeReader(stdout)
	go pipeReader(stderr)

	// 异步预取内部 api_key，避免首个代理请求冷等
	go func(p int, sc chan struct{}) {
		for i := 0; i < 30; i++ {
			select {
			case <-sc:
				return
			default:
			}
			if k := b.fetchBuiltinDuanjuAPIKey(p); k != "" {
				m.mu.Lock()
				if m.port == p && m.running {
					m.apiKey = k
				}
				m.mu.Unlock()
				return
			}
			time.Sleep(400 * time.Millisecond)
		}
	}(port, stopCh)

	// 守护退出并按指数退避自动拉起（60 秒内超过 5 次连续崩溃即熔断，避免无限重启风暴）
	go func() {
		err := cmd.Wait()
		shouldRestart := false
		backoff := 3 * time.Second
		m.mu.Lock()
		if m.cmd == cmd {
			m.running = false
			m.pid = 0
			m.apiKey = ""
			select {
			case <-stopCh:
			default:
				if err != nil {
					m.lastError = "进程退出: " + err.Error()
				}
				if m.wantRunning && b.isBuiltinDuanjuEnabled() {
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
						m.lastError = "红果短剧引擎 1 分钟内连续异常退出超过 5 次，已暂停自动拉起（请查看日志后手动重启）"
					} else {
						shouldRestart = true
						backoff = time.Duration(len(recent)*3) * time.Second
					}
				}
			}
		}
		m.mu.Unlock()
		m.appendLog("红果短剧引擎进程已退出")
		if shouldRestart {
			time.Sleep(backoff)
			m.updateMu.Lock()
			updating := m.updating
			m.updateMu.Unlock()
			m.mu.Lock()
			stillWant := m.wantRunning && !m.running && !m.starting && !updating
			m.mu.Unlock()
			if stillWant && b.isBuiltinDuanjuEnabled() {
				m.appendLog("异常退出，自动重新拉起红果短剧引擎…")
				_ = b.StartBuiltinDuanju()
			}
		}
	}()

	return nil
}

// StopBuiltinDuanju 优雅停止内置红果短剧引擎子进程与后台自动更新调度协程。
func (b *Bridge) StopBuiltinDuanju() {
	if b == nil || b.builtinDuanju == nil {
		return
	}
	m := b.builtinDuanju
	m.mu.Lock()
	m.wantRunning = false
	cmd := m.cmd
	stopCh := m.stopCh
	autoStopCh := m.autoStopCh
	m.running = false
	m.pid = 0
	m.cmd = nil
	m.stopCh = nil
	m.autoStopCh = nil
	m.autoStarted = false
	m.apiKey = ""
	m.mu.Unlock()

	if stopCh != nil {
		close(stopCh)
	}
	if autoStopCh != nil {
		close(autoStopCh)
	}
	if cmd != nil && cmd.Process != nil {
		_ = cmd.Process.Kill()
	}
}

func (b *Bridge) builtinDuanjuCacheStats() (count int, size int64) {
	entries, err := os.ReadDir(b.builtinDuanjuStreamCacheDir())
	if err != nil {
		return 0, 0
	}
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		if info, err := e.Info(); err == nil {
			count++
			size += info.Size()
		}
	}
	return count, size
}

func (b *Bridge) clearBuiltinDuanjuCache() (removed int, freed int64) {
	dir := b.builtinDuanjuStreamCacheDir()
	entries, err := os.ReadDir(dir)
	if err != nil {
		return 0, 0
	}
	for _, e := range entries {
		if e.IsDir() || e.Name() == ".gitkeep" {
			continue
		}
		p := filepath.Join(dir, e.Name())
		if info, err := e.Info(); err == nil {
			freed += info.Size()
		}
		if os.Remove(p) == nil {
			removed++
		}
	}
	if removed > 0 {
		b.builtinDuanju.appendLog(fmt.Sprintf("已清理视频缓存 %d 个文件（释放 %.1f MB）", removed, float64(freed)/1048576.0))
	}
	return removed, freed
}

// BuiltinDuanjuStatusSnapshot 返回当前内置红果短剧引擎与内核更新状态快照。
func (b *Bridge) BuiltinDuanjuStatusSnapshot() BuiltinDuanjuStatus {
	if b == nil || b.builtinDuanju == nil {
		return BuiltinDuanjuStatus{}
	}
	b.loadDuanjuKernelStateOnce()

	b.builtinDanmu.mu.Lock()
	nodePath, nodeVer := b.builtinDanmu.detectNodeLocked()
	b.builtinDanmu.mu.Unlock()

	_, activeEntry, activeVer, activeSource, bundledVer := b.resolveActiveDuanjuRoot()
	cacheFiles, cacheBytes := b.builtinDuanjuCacheStats()

	m := b.builtinDuanju
	m.mu.Lock()
	logsCopy := make([]string, len(m.logs))
	copy(logsCopy, m.logs)
	running := m.running
	port := m.port
	pid := m.pid
	lastErr := m.lastError
	startedAt := m.startedAt
	if running && m.activeVer != "" {
		activeVer = m.activeVer
		activeSource = m.activeSource
		activeEntry = m.activeEntry
	}
	m.mu.Unlock()

	m.updateMu.Lock()
	updating := m.updating
	updatePhase := m.updatePhase
	latestVer := m.latestVersion
	lastCheckAt := m.lastCheckAt
	lastUpdateAt := m.lastUpdateAt
	lastUpdateErr := m.lastUpdateError
	m.updateMu.Unlock()

	hasUpdate := latestVer != "" && activeVer != "" && compareSemver(latestVer, activeVer) > 0
	canRollback := activeSource == "updated" && (b.resolveBundledDuanjuRoot() != "" || len(b.listDuanjuBackups()) > 0)

	return BuiltinDuanjuStatus{
		Enabled:         b.isBuiltinDuanjuEnabled(),
		Running:         running,
		Available:       nodePath != "" && activeEntry != "",
		Version:         activeVer,
		BundledVersion:  bundledVer,
		Source:          activeSource,
		NodePath:        nodePath,
		NodeVersion:     nodeVer,
		EntryPath:       activeEntry,
		DataDir:         b.builtinDuanjuDataDir(),
		RuntimeDir:      b.builtinDuanjuRuntimeDir(),
		Port:            port,
		PID:             pid,
		FfmpegAvailable: findFfmpegBinary() != "",
		CacheFiles:      cacheFiles,
		CacheBytes:      cacheBytes,
		AutoUpdate:      b.isBuiltinDuanjuAutoUpdate(),
		Updating:        updating,
		UpdatePhase:     updatePhase,
		LatestVersion:   latestVer,
		HasUpdate:       hasUpdate,
		LastCheckAt:     lastCheckAt,
		LastUpdateAt:    lastUpdateAt,
		LastUpdateError: lastUpdateErr,
		CanRollback:     canRollback,
		LastError:       lastErr,
		StartedAt:       startedAt,
		RecentLogs:      logsCopy,
	}
}

// BuiltinDuanjuLocalBase 返回当前运行中的红果引擎回环基址（未运行返回空串）。
func (b *Bridge) BuiltinDuanjuLocalBase() string {
	if b == nil || b.builtinDuanju == nil || !b.isBuiltinDuanjuEnabled() {
		return ""
	}
	m := b.builtinDuanju
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.running || m.port <= 0 {
		return ""
	}
	return fmt.Sprintf("http://127.0.0.1:%d", m.port)
}

func (b *Bridge) readBuiltinDuanjuKeyFromDisk() string {
	raw, err := os.ReadFile(filepath.Join(b.builtinDuanjuDataDir(), "apikeys.json"))
	if err != nil {
		return ""
	}
	var doc struct {
		Keys []struct {
			Key     string `json:"key"`
			Enabled bool   `json:"enabled"`
		} `json:"keys"`
	}
	if json.Unmarshal(raw, &doc) != nil {
		return ""
	}
	for _, k := range doc.Keys {
		if k.Enabled && strings.TrimSpace(k.Key) != "" {
			return strings.TrimSpace(k.Key)
		}
	}
	return ""
}

func (b *Bridge) fetchBuiltinDuanjuAPIKey(port int) string {
	if port <= 0 {
		return ""
	}
	client := &http.Client{Timeout: 3 * time.Second, Transport: builtinDuanjuLoopbackTransport}
	resp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d/api-key", port))
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return ""
	}
	var payload struct {
		APIKey string `json:"api_key"`
	}
	if json.NewDecoder(io.LimitReader(resp.Body, 16*1024)).Decode(&payload) != nil {
		return ""
	}
	return strings.TrimSpace(payload.APIKey)
}

func (b *Bridge) ensureBuiltinDuanjuAPIKey() string {
	if b == nil || b.builtinDuanju == nil {
		return ""
	}
	m := b.builtinDuanju
	m.mu.Lock()
	key := m.apiKey
	port := m.port
	m.mu.Unlock()
	if key != "" {
		return key
	}
	if diskKey := b.readBuiltinDuanjuKeyFromDisk(); diskKey != "" {
		m.mu.Lock()
		m.apiKey = diskKey
		m.mu.Unlock()
		return diskKey
	}
	if fetched := b.fetchBuiltinDuanjuAPIKey(port); fetched != "" {
		m.mu.Lock()
		m.apiKey = fetched
		m.mu.Unlock()
		return fetched
	}
	return ""
}

// isAllowedDuanjuProxyPath 白名单校验：仅放行红果数据、媒体流、封面与转码接口，
// 严禁对外暴露上游原生 /ui、/admin/*、/api-key、/stats、/download/* 等敏感/高危路径。
func isAllowedDuanjuProxyPath(p string) bool {
	switch p {
	case "/health",
		"/rank",
		"/latest",
		"/filters",
		"/browse",
		"/search",
		"/search/page",
		"/episodes",
		"/seasons",
		"/metrics/batch",
		"/play",
		"/video_url",
		"/stream",
		"/prewarm",
		"/img",
		"/share/resolve",
		"/transcode/start",
		"/transcode/status":
		return true
	default:
		return false
	}
}

// BuiltinDuanjuProxyHandler 返回 Web 端同源反代处理器（/app/anibox/duanju-api/* 与 /duanju-api/*）。
func (b *Bridge) BuiltinDuanjuProxyHandler(stripPrefix string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		b.proxyToBuiltinDuanju(w, r, stripPrefix)
	}
}

func (b *Bridge) proxyToBuiltinDuanju(w http.ResponseWriter, r *http.Request, stripPrefix string) {
	base := b.BuiltinDuanjuLocalBase()
	if base == "" {
		msg := "内置红果短剧引擎未启用或正在启动中"
		if st := b.BuiltinDuanjuStatusSnapshot(); st.Updating {
			msg = "红果短剧内核正在更新中，请稍候片刻"
		} else if !b.isBuiltinDuanjuEnabled() {
			msg = "内置红果短剧引擎已关闭，请在设置「NAS 服务」中开启"
		}
		writeErr(w, http.StatusServiceUnavailable, msg)
		return
	}

	rawSub := strings.TrimPrefix(r.URL.Path, stripPrefix)
	if rawSub == "" {
		rawSub = "/"
	}
	cleanSub, ok := gateway.SafeCleanPath(rawSub)
	if !ok || !isAllowedDuanjuProxyPath(cleanSub) {
		writeErr(w, http.StatusForbidden, "不允许访问该红果引擎内部路径")
		return
	}

	target, err := url.Parse(base)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "内置红果短剧引擎地址异常")
		return
	}
	apiKey := b.ensureBuiltinDuanjuAPIKey()

	// 剥离外部 ABK1_ token 参数，避免透传给上游子进程
	cleanQuery := r.URL.Query()
	cleanQuery.Del("token")
	cleanQuery.Del("api_key")
	encodedQuery := cleanQuery.Encode()

	rp := httputil.NewSingleHostReverseProxy(target)
	rp.Transport = builtinDuanjuLoopbackTransport
	rp.FlushInterval = -1
	origDirector := rp.Director
	rp.Director = func(req *http.Request) {
		origDirector(req)
		req.URL.Path = cleanSub
		req.URL.RawPath = ""
		req.URL.RawQuery = encodedQuery
		req.Header.Del("Authorization")
		req.Header.Del("X-Anibox-Auth")
		req.Header.Del("X-Anibox-Instance-Id")
		req.Header.Del("Cookie")
		if apiKey != "" {
			req.Header.Set("x-api-key", apiKey)
		}
	}
	rp.ErrorHandler = func(rw http.ResponseWriter, req *http.Request, e error) {
		writeErr(rw, http.StatusBadGateway, "连接内置红果短剧引擎失败: "+e.Error())
	}
	rp.ServeHTTP(w, r)
}

// ───────────────────────── 对外跨端 ABK1_ 接口（/api/v1/duanju/*）─────────────────────────

// handleV1DuanjuProxy 供 PC 桌面端 / Android 手机端通过 ABK1_ 授权码访问内置红果短剧引擎。
func (b *Bridge) handleV1DuanjuProxy(w http.ResponseWriter, r *http.Request) {
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	rest := strings.TrimPrefix(r.URL.Path, "/api/v1/duanju")
	if rest == "" || rest == "/" || rest == "/status" {
		st := b.BuiltinDuanjuStatusSnapshot()
		writeClientAPIJSON(w, map[string]any{
			"enabled":         st.Enabled,
			"running":         st.Running,
			"available":       st.Available,
			"version":         st.Version,
			"source":          st.Source,
			"updating":        st.Updating,
			"updatePhase":     st.UpdatePhase,
			"ffmpegAvailable": st.FfmpegAvailable,
			"endpoint":        "/api/v1/duanju",
		})
		return
	}
	b.proxyToBuiltinDuanju(w, r, "/api/v1/duanju")
}

// ───────────────────────── Web 管理端接口（/app/anibox/api/bridge/duanju-builtin/*）─────────────────────────

// MountBuiltinDuanju 注册 /app/anibox/api/bridge/duanju-builtin/* 路由。
func (b *Bridge) MountBuiltinDuanju(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/duanju-builtin/status", b.handleWebBuiltinDuanjuStatus)
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/toggle", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuToggle)))
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/restart", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuRestart)))
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/cache/clear", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuCacheClear)))
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/logs/clear", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuLogsClear)))
	mux.HandleFunc("/app/anibox/api/bridge/duanju-builtin/update/check", b.handleWebBuiltinDuanjuUpdateCheck)
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/update/run", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuUpdateRun)))
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/update/auto", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuUpdateAuto)))
	mux.Handle("/app/anibox/api/bridge/duanju-builtin/update/rollback", gateway.RequireAdmin(http.HandlerFunc(b.handleWebBuiltinDuanjuRollback)))
}

func (b *Bridge) handleWebBuiltinDuanjuStatus(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuToggle(w http.ResponseWriter, r *http.Request) {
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
	if err := b.setBuiltinDuanjuEnabled(req.Enabled); err != nil {
		writeErr(w, http.StatusInternalServerError, "保存设置失败: "+err.Error())
		return
	}
	if req.Enabled {
		if err := b.StartBuiltinDuanju(); err != nil {
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":     false,
				"error":  err.Error(),
				"status": b.BuiltinDuanjuStatusSnapshot(),
			})
			return
		}
		b.startDuanjuAutoUpdateLoop()
	} else {
		b.StopBuiltinDuanju()
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuRestart(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	b.StopBuiltinDuanju()
	time.Sleep(350 * time.Millisecond)
	_ = b.setBuiltinDuanjuEnabled(true)
	if err := b.StartBuiltinDuanju(); err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     false,
			"error":  err.Error(),
			"status": b.BuiltinDuanjuStatusSnapshot(),
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuCacheClear(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	removed, freed := b.clearBuiltinDuanjuCache()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"removed": removed,
		"freed":   freed,
		"status":  b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuLogsClear(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	b.builtinDuanju.clearLogs()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}

func (b *Bridge) handleWebBuiltinDuanjuUpdateCheck(w http.ResponseWriter, r *http.Request) {
	res, err := b.CheckBuiltinDuanjuUpdate(r.Context())
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     false,
			"error":  err.Error(),
			"status": b.BuiltinDuanjuStatusSnapshot(),
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"check":  res,
		"status": b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuUpdateRun(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	started, msg := b.TriggerBuiltinDuanjuUpdateAsync()
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      started,
		"message": msg,
		"status":  b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuUpdateAuto(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	var req struct {
		AutoUpdate bool `json:"autoUpdate"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&req); err != nil {
		writeErr(w, http.StatusBadRequest, "参数解析失败")
		return
	}
	if err := b.setBuiltinDuanjuAutoUpdate(req.AutoUpdate); err != nil {
		writeErr(w, http.StatusInternalServerError, "保存设置失败: "+err.Error())
		return
	}
	if req.AutoUpdate {
		b.startDuanjuAutoUpdateLoop()
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":     true,
		"status": b.BuiltinDuanjuStatusSnapshot(),
	})
}

func (b *Bridge) handleWebBuiltinDuanjuRollback(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "仅支持 POST")
		return
	}
	msg, err := b.RollbackBuiltinDuanjuKernel()
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":     false,
			"error":  err.Error(),
			"status": b.BuiltinDuanjuStatusSnapshot(),
		})
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"message": msg,
		"status":  b.BuiltinDuanjuStatusSnapshot(),
	})
}
