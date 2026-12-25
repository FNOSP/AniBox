// Package bridge —— duanju_updater.go：红果短剧内核（sunnysky123/hongguo-web）自动检查、下载、冒烟实测、热切换与回滚。
//
// 设计（纯 Go 标准库实现，零 Python 依赖，amd64 + arm64 全架构通用）：
//  1. 检查上游 sunnysky123/hongguo-web 最新 Release（GitHub API 优先，失败/限流自动回退 /releases/latest 重定向解析 + 多镜像）。
//  2. 下载纯源码归档 zip（archive/refs/tags/<tag>.zip，约 300KB，不含平台绑定 Node 二进制，跨双架构秒下完）。
//  3. 安全解压至临时 staging 目录 → 剔除 web/ 非运行期文件 → 自动注入 HONGGUO_KEYS_FILE / HONGGUO_DATA_DIR 持久化钩子。
//  4. 独立临时端口拉起新内核做实测冒烟（/health → /api-key → /browse 或 /rank → /episodes → /stream Range 校验 MP4 ftyp 头）。
//  5. 冒烟通过后停旧进程 → 备份旧版本（保留最近 2 份）→ 原子切换 current/ → 重启并校验 /health；启动失败自动秒级回滚。
//  6. 内置后台定时调度：启动延迟 3 分钟首次检查，之后每 24 小时自动检查；开启自动更新时自动静默完成热更新。
package bridge

import (
	"archive/zip"
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

const (
	hongguoRepoSlug          = "sunnysky123/hongguo-web"
	hongguoReleaseAPIURL     = "https://api.github.com/repos/" + hongguoRepoSlug + "/releases/latest"
	hongguoReleaseLatestPage = "https://github.com/" + hongguoRepoSlug + "/releases/latest"
	hongguoUpdaterUA         = "AniBox-Hongguo-Updater/1.0"
	hongguoMaxArchiveBytes   = 60 * 1024 * 1024
	hongguoKeepBackups       = 2
)

var hongguoDownloadMirrors = []string{
	"",
	"https://ghfast.top/",
	"https://gh-proxy.com/",
	"https://ghproxy.net/",
}

// DuanjuUpdateCheckResult 上游内核版本检查结果。
type DuanjuUpdateCheckResult struct {
	CurrentVersion string `json:"currentVersion"`
	LatestVersion  string `json:"latestVersion"`
	Tag            string `json:"tag"`
	ArchiveURL     string `json:"archiveUrl"`
	HasUpdate      bool   `json:"hasUpdate"`
	CheckedAt      int64  `json:"checkedAt"`
}

type duanjuKernelStateDisk struct {
	LatestVersion   string `json:"latestVersion,omitempty"`
	LatestTag       string `json:"latestTag,omitempty"`
	LastCheckAt     int64  `json:"lastCheckAt,omitempty"`
	LastUpdateAt    int64  `json:"lastUpdateAt,omitempty"`
	LastUpdateError string `json:"lastUpdateError,omitempty"`
	UpdatedVersion  string `json:"updatedVersion,omitempty"`
	PreviousVersion string `json:"previousVersion,omitempty"`
}

func (b *Bridge) duanjuKernelStatePath() string {
	return filepath.Join(b.builtinDuanjuRuntimeDir(), "kernel_state.json")
}

func (b *Bridge) loadDuanjuKernelStateOnce() {
	if b == nil || b.builtinDuanju == nil {
		return
	}
	m := b.builtinDuanju
	m.updateMu.Lock()
	if m.stateLoaded {
		m.updateMu.Unlock()
		return
	}
	m.stateLoaded = true
	m.updateMu.Unlock()

	raw, err := os.ReadFile(b.duanjuKernelStatePath())
	if err != nil || len(raw) == 0 {
		return
	}
	var st duanjuKernelStateDisk
	if json.Unmarshal(raw, &st) != nil {
		return
	}
	m.updateMu.Lock()
	m.latestVersion = strings.TrimSpace(st.LatestVersion)
	m.latestTag = strings.TrimSpace(st.LatestTag)
	m.lastCheckAt = st.LastCheckAt
	m.lastUpdateAt = st.LastUpdateAt
	m.lastUpdateError = st.LastUpdateError
	m.updateMu.Unlock()
}

func (b *Bridge) saveDuanjuKernelStateLocked(prevVer, newVer string) {
	m := b.builtinDuanju
	doc := duanjuKernelStateDisk{
		LatestVersion:   m.latestVersion,
		LatestTag:       m.latestTag,
		LastCheckAt:     m.lastCheckAt,
		LastUpdateAt:    m.lastUpdateAt,
		LastUpdateError: m.lastUpdateError,
		UpdatedVersion:  newVer,
		PreviousVersion: prevVer,
	}
	raw, err := json.MarshalIndent(doc, "", "  ")
	if err != nil {
		return
	}
	_ = os.WriteFile(b.duanjuKernelStatePath(), raw, 0o644)
}

func (b *Bridge) duanjuHTTPClients() []*http.Client {
	clients := []*http.Client{
		{Timeout: 25 * time.Second},
	}
	// 如果用户配了自定义代理或弹幕 HTTP 代理，附带一个代理客户端兜底
	if p := b.customProxyURL(); p != "" {
		if pu, err := url.Parse(p); err == nil {
			clients = append(clients, &http.Client{
				Timeout:   25 * time.Second,
				Transport: &http.Transport{Proxy: http.ProxyURL(pu)},
			})
		}
	}
	return clients
}

func (b *Bridge) fetchLatestHongguoRelease(ctx context.Context) (version, tag, archiveURL string, err error) {
	clients := b.duanjuHTTPClients()
	var lastErr error

	// 1) 优先调用 GitHub Releases API
	for _, cli := range clients {
		req, rerr := http.NewRequestWithContext(ctx, http.MethodGet, hongguoReleaseAPIURL, nil)
		if rerr != nil {
			lastErr = rerr
			continue
		}
		req.Header.Set("User-Agent", hongguoUpdaterUA)
		req.Header.Set("Accept", "application/vnd.github+json")
		resp, derr := cli.Do(req)
		if derr != nil {
			lastErr = derr
			continue
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 512*1024))
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusOK {
			var rel struct {
				TagName string `json:"tag_name"`
			}
			if json.Unmarshal(body, &rel) == nil && strings.TrimSpace(rel.TagName) != "" {
				tag = strings.TrimSpace(rel.TagName)
				version = strings.TrimLeft(tag, "vV")
				archiveURL = fmt.Sprintf("https://github.com/%s/archive/refs/tags/%s.zip", hongguoRepoSlug, tag)
				return version, tag, archiveURL, nil
			}
		} else {
			lastErr = fmt.Errorf("GitHub API HTTP %d", resp.StatusCode)
		}
	}

	// 2) 兜底：通过 releases/latest 的 302 Location 拿 tag（免 API 限流，且可经加速镜像访问）
	for _, mirrorPrefix := range hongguoDownloadMirrors {
		target := mirrorPrefix + hongguoReleaseLatestPage
		noRedirect := &http.Client{
			Timeout: 18 * time.Second,
			CheckRedirect: func(req *http.Request, via []*http.Request) error {
				return http.ErrUseLastResponse
			},
		}
		req, rerr := http.NewRequestWithContext(ctx, http.MethodGet, target, nil)
		if rerr != nil {
			lastErr = rerr
			continue
		}
		req.Header.Set("User-Agent", hongguoUpdaterUA)
		resp, derr := noRedirect.Do(req)
		if derr != nil {
			lastErr = derr
			continue
		}
		loc := resp.Header.Get("Location")
		_ = resp.Body.Close()
		if idx := strings.LastIndex(loc, "/tag/"); idx >= 0 {
			t := strings.TrimSpace(loc[idx+len("/tag/"):])
			if q := strings.IndexAny(t, "?#/"); q >= 0 {
				t = t[:q]
			}
			if t != "" {
				tag = t
				version = strings.TrimLeft(t, "vV")
				archiveURL = fmt.Sprintf("https://github.com/%s/archive/refs/tags/%s.zip", hongguoRepoSlug, tag)
				return version, tag, archiveURL, nil
			}
		}
	}

	if lastErr == nil {
		lastErr = fmt.Errorf("无法获取上游最新版本信息")
	}
	return "", "", "", lastErr
}

// CheckBuiltinDuanjuUpdate 检查上游 sunnysky123/hongguo-web 最新版本。
func (b *Bridge) CheckBuiltinDuanjuUpdate(ctx context.Context) (*DuanjuUpdateCheckResult, error) {
	if b == nil || b.builtinDuanju == nil {
		return nil, fmt.Errorf("bridge 未初始化")
	}
	b.loadDuanjuKernelStateOnce()
	_, _, curVer, _, _ := b.resolveActiveDuanjuRoot()

	ver, tag, archiveURL, err := b.fetchLatestHongguoRelease(ctx)
	now := time.Now().UnixMilli()
	m := b.builtinDuanju
	if err != nil {
		m.updateMu.Lock()
		m.lastCheckAt = now
		m.lastUpdateError = "检查更新失败: " + err.Error()
		b.saveDuanjuKernelStateLocked("", "")
		m.updateMu.Unlock()
		return nil, err
	}

	hasUpdate := ver != "" && (curVer == "" || compareSemver(ver, curVer) > 0)
	m.updateMu.Lock()
	m.latestVersion = ver
	m.latestTag = tag
	m.lastCheckAt = now
	m.lastUpdateError = ""
	b.saveDuanjuKernelStateLocked("", "")
	m.updateMu.Unlock()

	return &DuanjuUpdateCheckResult{
		CurrentVersion: curVer,
		LatestVersion:  ver,
		Tag:            tag,
		ArchiveURL:     archiveURL,
		HasUpdate:      hasUpdate,
		CheckedAt:      now,
	}, nil
}

// TriggerBuiltinDuanjuUpdateAsync 异步触发一次红果内核热更新（防止并发重入）。
func (b *Bridge) TriggerBuiltinDuanjuUpdateAsync() (bool, string) {
	if b == nil || b.builtinDuanju == nil {
		return false, "引擎未初始化"
	}
	m := b.builtinDuanju
	m.updateMu.Lock()
	if m.updating {
		phase := m.updatePhase
		m.updateMu.Unlock()
		return false, "内核正在更新中（" + phase + "）"
	}
	m.updating = true
	m.updatePhase = "正在检查上游版本…"
	m.lastUpdateError = ""
	m.updateMu.Unlock()

	go func() {
		ctx, cancel := context.WithTimeout(context.Background(), 6*time.Minute)
		defer cancel()
		if err := b.runBuiltinDuanjuUpdateLocked(ctx); err != nil {
			m.appendLog("[updater] 更新失败: " + err.Error())
			m.updateMu.Lock()
			m.lastUpdateError = err.Error()
			m.updating = false
			m.updatePhase = ""
			b.saveDuanjuKernelStateLocked("", "")
			m.updateMu.Unlock()
			return
		}
		m.updateMu.Lock()
		m.updating = false
		m.updatePhase = ""
		m.updateMu.Unlock()
	}()

	return true, "已在后台开始检查并热更新红果内核"
}

func (b *Bridge) setDuanjuUpdatePhase(phase string) {
	m := b.builtinDuanju
	m.updateMu.Lock()
	m.updatePhase = phase
	m.updateMu.Unlock()
	m.appendLog("[updater] " + phase)
}

func (b *Bridge) runBuiltinDuanjuUpdateLocked(ctx context.Context) error {
	b.loadDuanjuKernelStateOnce()
	_, _, curVer, _, _ := b.resolveActiveDuanjuRoot()
	b.setDuanjuUpdatePhase("检查上游最新版本…")

	ver, tag, archiveURL, err := b.fetchLatestHongguoRelease(ctx)
	if err != nil {
		return fmt.Errorf("检查上游版本失败: %w", err)
	}
	if curVer != "" && compareSemver(ver, curVer) <= 0 {
		b.builtinDuanju.updateMu.Lock()
		b.builtinDuanju.latestVersion = ver
		b.builtinDuanju.latestTag = tag
		b.builtinDuanju.lastCheckAt = time.Now().UnixMilli()
		b.builtinDuanju.lastUpdateError = ""
		b.saveDuanjuKernelStateLocked(curVer, curVer)
		b.builtinDuanju.updateMu.Unlock()
		b.builtinDuanju.appendLog(fmt.Sprintf("[updater] 当前已是最新内核 v%s，无需更新", curVer))
		return nil
	}

	b.builtinDuanju.mu.Lock()
	b.builtinDanmu.mu.Lock()
	nodePath, _ := b.builtinDanmu.detectNodeLocked()
	b.builtinDanmu.mu.Unlock()
	b.builtinDuanju.mu.Unlock()
	if nodePath == "" {
		return fmt.Errorf("未检测到 Node.js 运行时，无法执行冒烟测试与更新")
	}

	workDir := filepath.Join(b.builtinDuanjuRuntimeDir(), ".staging-"+strconv.FormatInt(time.Now().UnixNano(), 10))
	if err := os.MkdirAll(workDir, 0o755); err != nil {
		return fmt.Errorf("创建临时目录失败: %w", err)
	}
	defer os.RemoveAll(workDir)

	zipPath := filepath.Join(workDir, "hongguo.zip")
	b.setDuanjuUpdatePhase(fmt.Sprintf("正在下载上游 v%s 源码包…", ver))
	if err := b.downloadHongguoArchive(ctx, archiveURL, zipPath); err != nil {
		return fmt.Errorf("下载上游包失败: %w", err)
	}

	b.setDuanjuUpdatePhase("正在解压并注入持久化配置…")
	stageKernelDir := filepath.Join(workDir, "kernel")
	if err := extractAndPrepareHongguoArchive(zipPath, stageKernelDir); err != nil {
		return fmt.Errorf("解压/准备内核失败: %w", err)
	}
	newVer := readHongguoPackageVersion(stageKernelDir)
	if newVer == "" {
		newVer = ver
	}

	b.setDuanjuUpdatePhase(fmt.Sprintf("正在独立端口冒烟实测 v%s（搜索/选集/解密取流）…", newVer))
	if err := b.smokeTestDuanjuKernel(ctx, nodePath, stageKernelDir, workDir); err != nil {
		return fmt.Errorf("新内核 v%s 冒烟未通过，已放弃替换: %w", newVer, err)
	}

	b.setDuanjuUpdatePhase(fmt.Sprintf("冒烟通过，正在热切换至 v%s 并验证启动…", newVer))
	currentDir := filepath.Join(b.builtinDuanjuRuntimeDir(), "current")
	backupsDir := filepath.Join(b.builtinDuanjuRuntimeDir(), "backups")
	_ = os.MkdirAll(backupsDir, 0o755)

	wasRunning := b.isBuiltinDuanjuEnabled()
	b.StopBuiltinDuanju()
	time.Sleep(350 * time.Millisecond)

	backupDir := ""
	if _, statErr := os.Stat(currentDir); statErr == nil {
		bkName := fmt.Sprintf("v%s-%d", nonEmptyOr(curVer, "old"), time.Now().Unix())
		backupDir = filepath.Join(backupsDir, bkName)
		if err := os.Rename(currentDir, backupDir); err != nil {
			if wasRunning {
				_ = b.StartBuiltinDuanju()
			}
			return fmt.Errorf("备份当前内核失败: %w", err)
		}
	}

	// 将通过冒烟的 stageKernelDir 移到 runtimeDir/current
	if err := moveDirCrossSafe(stageKernelDir, currentDir); err != nil {
		if backupDir != "" {
			_ = os.Rename(backupDir, currentDir)
		}
		if wasRunning {
			_ = b.StartBuiltinDuanju()
		}
		return fmt.Errorf("切换新内核目录失败: %w", err)
	}

	if wasRunning {
		if err := b.StartBuiltinDuanju(); err != nil || !b.waitDuanjuHealthy(25*time.Second) {
			b.builtinDuanju.appendLog("[updater] 新内核启动健康检查未通过，自动回滚到上一版本…")
			b.StopBuiltinDuanju()
			_ = os.RemoveAll(currentDir)
			if backupDir != "" {
				_ = os.Rename(backupDir, currentDir)
			}
			_ = b.StartBuiltinDuanju()
			return fmt.Errorf("新内核 v%s 启动健康检查失败，已自动回滚至 v%s", newVer, curVer)
		}
	}

	b.pruneDuanjuBackups(hongguoKeepBackups)
	now := time.Now().UnixMilli()
	b.builtinDuanju.updateMu.Lock()
	b.builtinDuanju.latestVersion = newVer
	b.builtinDuanju.latestTag = tag
	b.builtinDuanju.lastCheckAt = now
	b.builtinDuanju.lastUpdateAt = now
	b.builtinDuanju.lastUpdateError = ""
	b.saveDuanjuKernelStateLocked(curVer, newVer)
	b.builtinDuanju.updateMu.Unlock()
	b.builtinDuanju.appendLog(fmt.Sprintf("[updater] 热更新成功：v%s -> v%s", nonEmptyOr(curVer, "?"), newVer))
	return nil
}

func (b *Bridge) downloadHongguoArchive(ctx context.Context, archiveURL, destPath string) error {
	var lastErr error
	clients := b.duanjuHTTPClients()
	for _, mirrorPrefix := range hongguoDownloadMirrors {
		target := mirrorPrefix + archiveURL
		for _, cli := range clients {
			dlCli := *cli
			dlCli.Timeout = 90 * time.Second
			req, err := http.NewRequestWithContext(ctx, http.MethodGet, target, nil)
			if err != nil {
				lastErr = err
				continue
			}
			req.Header.Set("User-Agent", hongguoUpdaterUA)
			resp, err := dlCli.Do(req)
			if err != nil {
				lastErr = err
				continue
			}
			if resp.StatusCode != http.StatusOK {
				_ = resp.Body.Close()
				lastErr = fmt.Errorf("HTTP %d (%s)", resp.StatusCode, target)
				continue
			}
			f, ferr := os.Create(destPath)
			if ferr != nil {
				_ = resp.Body.Close()
				return ferr
			}
			n, cerr := io.Copy(f, io.LimitReader(resp.Body, hongguoMaxArchiveBytes+1))
			_ = resp.Body.Close()
			_ = f.Close()
			if cerr != nil || n > hongguoMaxArchiveBytes || n < 32*1024 {
				_ = os.Remove(destPath)
				lastErr = fmt.Errorf("归档大小异常 (%d B)", n)
				continue
			}
			zr, zerr := zip.OpenReader(destPath)
			if zerr != nil {
				_ = os.Remove(destPath)
				lastErr = fmt.Errorf("无效 zip: %w", zerr)
				continue
			}
			_ = zr.Close()
			b.builtinDuanju.appendLog(fmt.Sprintf("[updater] 下载完成 %.1f KB (%s)", float64(n)/1024.0, target))
			return nil
		}
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("所有线路均下载失败")
	}
	return lastErr
}

// extractAndPrepareHongguoArchive 解压上游归档，仅提取运行期必需的 server/ 与 package.json/LICENSE 并注入持久化钩子。
func extractAndPrepareHongguoArchive(zipPath, dstRoot string) error {
	zr, err := zip.OpenReader(zipPath)
	if err != nil {
		return err
	}
	defer zr.Close()

	// 找到 server/src/main.js 所在的前缀根
	prefix := ""
	for _, f := range zr.File {
		name := filepath.ToSlash(f.Name)
		if strings.HasSuffix(name, "/server/src/main.js") {
			prefix = strings.TrimSuffix(name, "server/src/main.js")
			break
		}
		if name == "server/src/main.js" {
			prefix = ""
			break
		}
	}
	if prefix == "" {
		foundDirect := false
		for _, f := range zr.File {
			if filepath.ToSlash(f.Name) == "server/src/main.js" {
				foundDirect = true
				break
			}
		}
		if !foundDirect {
			return fmt.Errorf("发行包内未找到 server/src/main.js")
		}
	}

	if err := os.MkdirAll(dstRoot, 0o755); err != nil {
		return err
	}
	cleanDst := filepath.Clean(dstRoot) + string(os.PathSeparator)

	for _, f := range zr.File {
		name := filepath.ToSlash(f.Name)
		if prefix != "" && !strings.HasPrefix(name, prefix) {
			continue
		}
		rel := strings.TrimPrefix(name, prefix)
		if rel == "" || strings.HasSuffix(rel, "/") {
			continue
		}
		// 仅保留运行所需文件，剔除 web/、screenshot/、selftest.js、mp4-fixture.js
		keep := rel == "package.json" ||
			rel == "LICENSE" ||
			rel == "README.md" ||
			(strings.HasPrefix(rel, "server/config/") && !strings.HasSuffix(rel, "/apikeys.json")) ||
			(strings.HasPrefix(rel, "server/src/") &&
				!strings.HasSuffix(rel, "/selftest.js") &&
				!strings.HasSuffix(rel, "/mp4-fixture.js"))
		if !keep {
			continue
		}
		target := filepath.Join(dstRoot, filepath.FromSlash(rel))
		if !strings.HasPrefix(filepath.Clean(target), cleanDst) {
			return fmt.Errorf("检测到非法 zip 路径: %s", rel)
		}
		if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
			return err
		}
		rc, err := f.Open()
		if err != nil {
			return err
		}
		out, err := os.OpenFile(target, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0o644)
		if err != nil {
			_ = rc.Close()
			return err
		}
		_, cerr := io.Copy(out, io.LimitReader(rc, 20*1024*1024))
		_ = rc.Close()
		_ = out.Close()
		if cerr != nil {
			return cerr
		}
	}

	if _, err := os.Stat(filepath.Join(dstRoot, "server", "src", "main.js")); err != nil {
		return fmt.Errorf("解压后缺少 server/src/main.js")
	}
	return patchHongguoKeystoreFile(dstRoot)
}

// patchHongguoKeystoreFile 幂等为 server/src/core/keystore.js 打入 HONGGUO_KEYS_FILE / HONGGUO_DATA_DIR 持久化钩子。
func patchHongguoKeystoreFile(rootDir string) error {
	ksPath := filepath.Join(rootDir, "server", "src", "core", "keystore.js")
	raw, err := os.ReadFile(ksPath)
	if err != nil {
		return err
	}
	src := string(raw)
	const marker = "/* anibox-keystore-path-hook */"
	if strings.Contains(src, marker) {
		return nil
	}
	const anchor = "const KEYS_FILE = path.join('server', 'config', 'apikeys.json');"
	const replacement = marker + `
const KEYS_FILE = (() => {
  const direct = (process.env.HONGGUO_KEYS_FILE || '').trim();
  if (direct) return path.resolve(direct);
  const dataDir = (process.env.HONGGUO_DATA_DIR || '').trim();
  if (dataDir) return path.resolve(dataDir, 'apikeys.json');
  return path.join('server', 'config', 'apikeys.json');
})();`
	if !strings.Contains(src, anchor) {
		return nil
	}
	next := strings.Replace(src, anchor, replacement, 1)
	return os.WriteFile(ksPath, []byte(next), 0o644)
}

// smokeTestDuanjuKernel 在独立空闲端口拉起新内核实测：/health → /api-key → /browse → /episodes → /stream MP4 魔数。
func (b *Bridge) smokeTestDuanjuKernel(ctx context.Context, nodePath, kernelDir, workDir string) error {
	smokePort := pickFreeIptvLocalPort(22453, b.selfPort)
	smokeData := filepath.Join(workDir, "smoke-data")
	smokeCache := filepath.Join(smokeData, "stream-cache")
	smokeDl := filepath.Join(smokeData, "download")
	_ = os.MkdirAll(smokeCache, 0o755)
	_ = os.MkdirAll(smokeDl, 0o755)

	entry := filepath.Join(kernelDir, "server", "src", "main.js")
	cmd := exec.CommandContext(ctx, nodePath, entry)
	cmd.Dir = kernelDir
	cmd.Env = append(os.Environ(),
		"PORT="+strconv.Itoa(smokePort),
		"BIND_HOST=127.0.0.1",
		"HG_OPEN_BROWSER=0",
		"RATE_PER_MIN=600",
		"HONGGUO_DATA_DIR="+smokeData,
		"HONGGUO_KEYS_FILE="+filepath.Join(smokeData, "apikeys.json"),
		"HONGGUO_STREAM_CACHE="+smokeCache,
		"HONGGUO_DOWNLOAD_DIR="+smokeDl,
		"TZ=Asia/Shanghai",
		"NO_COLOR=1",
	)
	var outBuf bytes.Buffer
	cmd.Stdout = &outBuf
	cmd.Stderr = &outBuf
	if err := cmd.Start(); err != nil {
		return fmt.Errorf("冒烟进程启动失败: %w", err)
	}
	defer func() {
		if cmd.Process != nil {
			_ = cmd.Process.Kill()
			_, _ = cmd.Process.Wait()
		}
	}()

	base := fmt.Sprintf("http://127.0.0.1:%d", smokePort)
	cli := &http.Client{Timeout: 30 * time.Second, Transport: builtinDuanjuLoopbackTransport}

	// 1) 等待 /health 就绪
	healthy := false
	deadline := time.Now().Add(30 * time.Second)
	for time.Now().Before(deadline) {
		resp, err := cli.Get(base + "/health")
		if err == nil {
			_ = resp.Body.Close()
			if resp.StatusCode == http.StatusOK {
				healthy = true
				break
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
	if !healthy {
		return fmt.Errorf("测试实例 /health 超时（输出: %s）", strings.TrimSpace(truncateStr(outBuf.String(), 240)))
	}

	// 2) 获取测试 api_key
	apiKey := b.fetchBuiltinDuanjuAPIKey(smokePort)
	if apiKey == "" {
		return fmt.Errorf("测试实例 /api-key 返回空")
	}

	doJSON := func(u string) (map[string]any, error) {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
		if err != nil {
			return nil, err
		}
		req.Header.Set("x-api-key", apiKey)
		resp, err := cli.Do(req)
		if err != nil {
			return nil, err
		}
		defer resp.Body.Close()
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 2*1024*1024))
		if resp.StatusCode != http.StatusOK {
			return nil, fmt.Errorf("HTTP %d: %s", resp.StatusCode, truncateStr(string(body), 160))
		}
		var doc map[string]any
		if err := json.Unmarshal(body, &doc); err != nil {
			return nil, err
		}
		return doc, nil
	}

	// 3) 实测目录 /browse（回退 /rank）
	browseDoc, err := doJSON(base + "/browse?genre=short_play&limit=3")
	if err != nil {
		browseDoc, err = doJSON(base + "/rank?board=recommend&limit=3")
		if err != nil {
			return fmt.Errorf("目录接口失败: %w", err)
		}
	}
	rawItems, _ := browseDoc["items"].([]any)
	if len(rawItems) == 0 {
		return fmt.Errorf("目录接口返回空列表")
	}
	firstItem, _ := rawItems[0].(map[string]any)
	sid := strings.TrimSpace(fmt.Sprintf("%v", firstItem["series_id"]))
	if sid == "" || sid == "<nil>" {
		return fmt.Errorf("目录条目缺少 series_id")
	}

	// 4) 实测分集 /episodes
	epDoc, err := doJSON(base + "/episodes?series_id=" + url.QueryEscape(sid))
	if err != nil {
		return fmt.Errorf("选集接口失败: %w", err)
	}
	rawEps, _ := epDoc["episodes"].([]any)
	if len(rawEps) == 0 {
		return fmt.Errorf("选集列表为空")
	}

	// 5) 实测解密取流 /stream（Range 0-1023 验证 ftyp MP4 头）
	streamCli := &http.Client{Timeout: 75 * time.Second, Transport: builtinDuanjuLoopbackTransport}
	streamOK := false
	bvc2Count := 0
	maxTry := 3
	if len(rawEps) < maxTry {
		maxTry = len(rawEps)
	}
	var lastStreamErr error
	for i := 0; i < maxTry; i++ {
		epObj, _ := rawEps[i].(map[string]any)
		vid := strings.TrimSpace(fmt.Sprintf("%v", epObj["vid"]))
		if vid == "" || vid == "<nil>" {
			continue
		}
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, base+"/stream?vid="+url.QueryEscape(vid), nil)
		req.Header.Set("x-api-key", apiKey)
		req.Header.Set("Range", "bytes=0-1023")
		resp, serr := streamCli.Do(req)
		if serr != nil {
			lastStreamErr = serr
			continue
		}
		head, _ := io.ReadAll(io.LimitReader(resp.Body, 1024))
		_ = resp.Body.Close()
		if resp.StatusCode == http.StatusUnsupportedMediaType {
			bvc2Count++
			continue
		}
		if resp.StatusCode != http.StatusOK && resp.StatusCode != http.StatusPartialContent {
			lastStreamErr = fmt.Errorf("取流 HTTP %d", resp.StatusCode)
			continue
		}
		checkLen := len(head)
		if checkLen > 64 {
			checkLen = 64
		}
		if bytes.Contains(head[:checkLen], []byte("ftyp")) {
			streamOK = true
			break
		}
		lastStreamErr = fmt.Errorf("取流头部未命中 ftyp MP4 魔数")
	}
	if !streamOK && bvc2Count == 0 {
		if lastStreamErr == nil {
			lastStreamErr = fmt.Errorf("取流冒烟未通过")
		}
		return lastStreamErr
	}
	return nil
}

func (b *Bridge) waitDuanjuHealthy(timeout time.Duration) bool {
	deadline := time.Now().Add(timeout)
	cli := &http.Client{Timeout: 3 * time.Second, Transport: builtinDuanjuLoopbackTransport}
	for time.Now().Before(deadline) {
		base := b.BuiltinDuanjuLocalBase()
		if base != "" {
			resp, err := cli.Get(base + "/health")
			if err == nil {
				_ = resp.Body.Close()
				if resp.StatusCode == http.StatusOK {
					return true
				}
			}
		}
		time.Sleep(500 * time.Millisecond)
	}
	return false
}

func (b *Bridge) listDuanjuBackups() []string {
	dir := filepath.Join(b.builtinDuanjuRuntimeDir(), "backups")
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil
	}
	type item struct {
		path  string
		mtime int64
	}
	var list []item
	for _, e := range entries {
		if !e.IsDir() {
			continue
		}
		p := filepath.Join(dir, e.Name())
		if info, err := e.Info(); err == nil {
			list = append(list, item{path: p, mtime: info.ModTime().UnixNano()})
		}
	}
	sort.Slice(list, func(i, j int) bool { return list[i].mtime > list[j].mtime })
	out := make([]string, 0, len(list))
	for _, it := range list {
		out = append(out, it.path)
	}
	return out
}

func (b *Bridge) pruneDuanjuBackups(keep int) {
	bks := b.listDuanjuBackups()
	for i := keep; i < len(bks); i++ {
		_ = os.RemoveAll(bks[i])
	}
}

// RollbackBuiltinDuanjuKernel 将热更新内核回退到上一备份版本或随包内置版本。
func (b *Bridge) RollbackBuiltinDuanjuKernel() (string, error) {
	m := b.builtinDuanju
	m.updateMu.Lock()
	if m.updating {
		m.updateMu.Unlock()
		return "", fmt.Errorf("内核正在更新中，请稍后再回滚")
	}
	m.updating = true
	m.updatePhase = "正在回滚内核版本…"
	m.updateMu.Unlock()
	defer func() {
		m.updateMu.Lock()
		m.updating = false
		m.updatePhase = ""
		m.updateMu.Unlock()
	}()

	currentDir := filepath.Join(b.builtinDuanjuRuntimeDir(), "current")
	bks := b.listDuanjuBackups()
	wasEnabled := b.isBuiltinDuanjuEnabled()

	b.StopBuiltinDuanju()
	time.Sleep(300 * time.Millisecond)

	msg := ""
	if len(bks) > 0 {
		prev := bks[0]
		_ = os.RemoveAll(currentDir)
		if err := os.Rename(prev, currentDir); err != nil {
			return "", fmt.Errorf("恢复备份失败: %w", err)
		}
		v := readHongguoPackageVersion(currentDir)
		msg = fmt.Sprintf("已回滚至上一热更新版本 v%s", nonEmptyOr(v, "?"))
	} else if b.resolveBundledDuanjuRoot() != "" {
		_ = os.RemoveAll(currentDir)
		v := readHongguoPackageVersion(b.resolveBundledDuanjuRoot())
		msg = fmt.Sprintf("已恢复为 FPK 随包内置版本 v%s", nonEmptyOr(v, "?"))
	} else {
		return "", fmt.Errorf("没有可回滚的历史版本或内置版本")
	}

	if wasEnabled {
		_ = b.StartBuiltinDuanju()
	}
	m.appendLog("[updater] " + msg)
	return msg, nil
}

// startDuanjuAutoUpdateLoop 启动后台定期自动检查与热更新协程（只启一次）。
func (b *Bridge) startDuanjuAutoUpdateLoop() {
	if b == nil || b.builtinDuanju == nil {
		return
	}
	m := b.builtinDuanju
	m.mu.Lock()
	if m.autoStarted {
		m.mu.Unlock()
		return
	}
	m.autoStarted = true
	stopCh := make(chan struct{})
	m.autoStopCh = stopCh
	m.mu.Unlock()

	go func() {
		// 首次延迟 3 分钟，避免开机同时拥挤
		initialTimer := time.NewTimer(3 * time.Minute)
		defer initialTimer.Stop()
		select {
		case <-initialTimer.C:
			b.maybeRunScheduledDuanjuUpdate()
		case <-stopCh:
			return
		}

		ticker := time.NewTicker(24 * time.Hour)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				b.maybeRunScheduledDuanjuUpdate()
			case <-stopCh:
				return
			}
		}
	}()
}

func (b *Bridge) maybeRunScheduledDuanjuUpdate() {
	if !b.isBuiltinDuanjuEnabled() || !b.isBuiltinDuanjuAutoUpdate() {
		return
	}
	ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
	res, err := b.CheckBuiltinDuanjuUpdate(ctx)
	cancel()
	if err != nil {
		b.builtinDuanju.appendLog("[updater] 定时检查失败（稍后重试）: " + err.Error())
		return
	}
	if res != nil && res.HasUpdate {
		b.builtinDuanju.appendLog(fmt.Sprintf("[updater] 检测到上游新版本 v%s（当前 v%s），自动触发热更新…", res.LatestVersion, res.CurrentVersion))
		b.TriggerBuiltinDuanjuUpdateAsync()
	}
}

func moveDirCrossSafe(src, dst string) error {
	if err := os.Rename(src, dst); err == nil {
		return nil
	}
	// 跨文件系统兜底递归复制
	err := filepath.Walk(src, func(path string, info os.FileInfo, werr error) error {
		if werr != nil {
			return werr
		}
		rel, err := filepath.Rel(src, path)
		if err != nil {
			return err
		}
		target := filepath.Join(dst, rel)
		if info.IsDir() {
			return os.MkdirAll(target, 0o755)
		}
		in, err := os.Open(path)
		if err != nil {
			return err
		}
		defer in.Close()
		out, err := os.OpenFile(target, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, info.Mode().Perm())
		if err != nil {
			return err
		}
		defer out.Close()
		_, err = io.Copy(out, in)
		return err
	})
	if err != nil {
		return err
	}
	_ = os.RemoveAll(src)
	return nil
}

func nonEmptyOr(s, fallback string) string {
	if strings.TrimSpace(s) != "" {
		return strings.TrimSpace(s)
	}
	return fallback
}

func truncateStr(s string, maxLen int) string {
	r := []rune(s)
	if len(r) <= maxLen {
		return s
	}
	return string(r[:maxLen]) + "…"
}
