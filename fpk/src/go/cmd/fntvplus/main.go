// Command fntvplus —— AniBox 影视网页端增强后端（FPK 常驻服务）。
//
// 唯一正式入口：监听 TCP 端口（默认 22350，全部网卡），浏览器/电视/平板直接访问
// http://<NAS地址>:<端口>/v/ 即可打开增强版影视页，回环反代影视网页并注入增强脚本。
// 端口直连模式与 NAS 登录态无关（官方「端口服务」形态，ui/config 以 protocol+port 声明）。
//
// 启动（本地调试）：
//
//	fntvplus --port 22350 --upstream http://127.0.0.1:5666
//
// 在 fnOS 上由 cmd/main 经环境变量拉起：
//
//	fntvplus --port $TRIM_SERVICE_PORT --etc $TRIM_PKGETC --var $TRIM_PKGVAR --dest $TRIM_APPDEST
//
// 上游地址优先级：--upstream > 环境变量 FNTV_UPSTREAM > TRIM_SYS_WEB_PORT（fnOS 注入的
// 系统 Web 端口，新版影视=系统 Web 的 /v/ 路径，lc-2517）> 127.0.0.1:17777 > 5666 兜底。
// 多候选间做 TCP 活性探测，第一个可连的胜出；全死时按优先级取第一个可解析的
// （影视服务可能晚于本应用启动，不能因上游暂不可达而拒绝启动）。
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"regexp"
	"runtime/debug"
	"strconv"
	"strings"
	"syscall"
	"time"

	"fntvplus/internal/config"
	"fntvplus/internal/fnos"
	"fntvplus/internal/gateway"
	"fntvplus/internal/inject"
	"fntvplus/internal/proxy"
	"fntvplus/internal/security"
	"fntvplus/internal/stats"
)

func main() {
	// 独立端口直连模式：默认监听 TCP 22350（或 TRIM_SERVICE_PORT），不再强制接入飞牛统一网关。
	port := flag.String("port", envOr("TRIM_SERVICE_PORT", "22350"), "服务监听 TCP 端口（默认 22350）")
	sock := flag.String("socket", "", "可选 Unix socket 文件名（默认留空，不启用统一网关）")
	etcDir := flag.String("etc", envOr("TRIM_PKGETC", "."), "配置目录（config.json 所在）")
	varDir := flag.String("var", envOr("TRIM_PKGVAR", "."), "运行时数据目录")
	destDir := flag.String("dest", envOr("TRIM_APPDEST", "."), "应用安装目录（payload 来源）")
	upstreamFlag := flag.String("upstream", "", "回环上游地址覆盖（如 http://127.0.0.1:5666）")
	versionFlag := flag.String("version", "", "应用版本号（缺省时按 TRIM_APPVER → manifest → 编译期注入 依次兜底）")
	defaultAccountModeFlag := flag.String("default-account-mode", envOr("FNTV_ACCOUNT_MODE", ""), "首次安装默认账号模式（single / multi，仅当 config.json 未配置时生效）")
	flag.Parse()

	// [v1.8.0] 版本号不再写常量，运行时解析（打包器自动维护 manifest）。
	// [lc-167] 旧实现只读 <TRIM_APPDEST>/manifest —— FPK 安装后 manifest 落在「应用根目录」，
	//   解到 TRIM_APPDEST 的只有包内 app.tgz 的内容，故恒读不到 → 一律 fallback "dev"，
	//   侧栏左下角与设置面板「关于」显示 "vdev"（用户报障）。改为多路兜底，见 resolveAppVersion。
	appVersion := resolveAppVersion(*versionFlag, *destDir)
	appVersionNotes := resolveAppVersionNotes(*destDir, appVersion)
	appBuildTime := resolveBuildTime(buildTime)

	cfgPath := filepath.Join(*etcDir, "config.json")
	cfg, err := config.Load(cfgPath)
	if err != nil {
		log.Fatalf("load config %s: %v", cfgPath, err)
	}
	// 安装/升级向导显式选择的账号模式（一次性覆写标记优先于旧 config.json）
	pendingModePath := filepath.Join(*etcDir, ".wizard_account_mode_pending")
	if rawMode, err := os.ReadFile(pendingModePath); err == nil {
		if pm := strings.ToLower(strings.TrimSpace(string(rawMode))); pm == "single" || pm == "multi" {
			_ = cfg.SetSetting("account_mode", pm)
			if pm == "multi" {
				_ = cfg.DeleteSetting("webapp_fn_token")
				_ = cfg.DeleteSettingsByPrefix("webapp_fn_token:")
			}
			log.Printf("[fntvplus] 已应用安装向导账号模式: %s", pm)
		}
		_ = os.Remove(pendingModePath)
	} else if dm := strings.ToLower(strings.TrimSpace(*defaultAccountModeFlag)); dm == "single" || dm == "multi" {
		if cur, ok := cfg.GetSetting("account_mode"); !ok || strings.TrimSpace(cur) == "" {
			_ = cfg.SetSetting("account_mode", dm)
			if dm == "multi" {
				_ = cfg.DeleteSetting("webapp_fn_token")
				_ = cfg.DeleteSettingsByPrefix("webapp_fn_token:")
			}
		}
	}

	// [v0.19.0] 前端诊断日志（client.log）按次清零：日志只保留本次运行的会话，
	// 避免旧版本残留条目跨启动累积、在实时日志里"阴魂不散"。
	_ = os.Remove(filepath.Join(*varDir, "client.log"))

	inj, err := inject.New()
	if err != nil {
		log.Fatalf("init injector: %v", err)
	}
	log.Printf("[fntvplus] payload ready: %d bytes, hash=%s", inj.Len(), inj.Hash())

	tcpPortNum, _ := strconv.Atoi(strings.TrimSpace(*port))
	upstream, upstreamVerified, err := resolveStartupUpstream(*upstreamFlag, cfg, tcpPortNum)
	if err != nil {
		log.Fatalf("resolve upstream: %v", err)
	}
	log.Printf("[fntvplus] upstream = %s (verified=%v)", upstream.String(), upstreamVerified)

	// [v1.12.0] 匿名使用统计：以「今天确实有人打开了增强页面」（反代注入成功）为触发，
	// 每天最多一次心跳；未配置服务端地址 / 用户关闭开关 / 开发版号（dev）都不会往外发。
	// 细节见 internal/stats 包注释与 docs/匿名统计说明.md。
	stat := stats.New(cfg, appVersion)
	stat.Start()

	// [lc-2033] 访问密码门禁（设置面板「账号与网络」开启）：端口直连无 NAS 登录门禁，
	// 需要时可用密码把整站锁起来；未开启时 Gate 存在但直接放行。
	gate := security.New(cfg, *varDir)

	srv := proxy.NewServer(proxy.Deps{
		Upstream:     upstream,
		Config:       cfg,
		Injector:     inj,
		Stats:        stat,
		Gate:         gate,
		VarDir:       *varDir,
		DestDir:      *destDir,
		Version:      appVersion,
		VersionNotes: appVersionNotes,
		BuildTime:    appBuildTime,
		SelfPort:     tcpPortNum,
	})
	defer srv.Close()

	// 纯统一网关主模式（fnOS 上架合规口径）：
	//   ① 飞牛统一网关 Unix socket（主入口）：fnOS 校验 NAS 登录态并注入 X-Trim-Userid /
	//      X-Trim-Isadmin / X-Trim-Username 后转发到 ${TRIM_APPDEST}/fntvplus.sock。
	//      由 gateway.EntryMiddleware 通过私有 context key 绑定可信身份，豁免 TCP 访问密码门禁。
	//   ② 可选 TCP 端口（仅在显式传入非空 --port 且非 "0" 时启用，供本地开发调试）：
	//      强制经 gateway.StripMiddleware 剥除任何伪造 X-Trim-* 头，再经 tcpAuthGate 强制鉴权。
	tcpPort := strings.TrimSpace(*port)
	if tcpPort == "0" {
		tcpPort = ""
	}
	sockName := strings.TrimSpace(*sock)
	if sockName == "" && tcpPort == "" {
		// 两者都未指定时兜底回退本地调试端口（如 Windows 本地裸跑无 ui/config）
		tcpPort = "22350"
	}

	var (
		sockPath string
		sockSrv  *http.Server
		sockLn   net.Listener
	)
	if sockName != "" {
		sockPath = filepath.Join(*destDir, filepath.Base(sockName))
		ln, s, err := listenSocket(sockPath, gateway.EntryMiddleware(srv))
		if err != nil {
			if tcpPort == "" {
				log.Fatalf("[fntvplus] 统一网关 socket %s 启动失败: %v", sockPath, err)
			}
			log.Printf("[fntvplus] WARN: gateway socket %s 不可用: %v（回落调试 TCP 端口）", sockPath, err)
		} else {
			sockLn = ln
			sockSrv = s
			log.Printf("[fntvplus] gateway socket ready: %s (mode=0660)", sockPath)
		}
	}

	// 优雅退出信号（SIGTERM / SIGINT）：关闭服务并清理 Unix Socket 文件，防止死 inode 残留。
	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGTERM, syscall.SIGINT)

	if tcpPort == "" {
		// 纯统一网关模式：不监听任何 TCP 端口，仅通过 Unix Socket 对飞牛网关提供服务。
		log.Printf("[fntvplus] v%s running in pure unified-gateway mode (socket=%s etc=%s var=%s dest=%s)", appVersion, sockPath, *etcDir, *varDir, *destDir)
		serveErr := make(chan error, 1)
		go func() {
			err := sockSrv.Serve(sockLn)
			if err != nil && err != http.ErrServerClosed {
				serveErr <- err
			}
			close(serveErr)
		}()
		select {
		case err := <-serveErr:
			_ = os.Remove(sockPath)
			if err != nil {
				log.Fatalf("[fntvplus] gateway socket server exited: %v", err)
			}
		case sig := <-sigCh:
			log.Printf("[fntvplus] 收到退出信号 %v，优雅关闭统一网关服务…", sig)
			srv.Close()
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			_ = sockSrv.Shutdown(ctx)
			cancel()
			_ = os.Remove(sockPath)
		}
		return
	}

	// 兼容/本地调试模式：启用 TCP 端口（若同时有 socket 则后台并发服务）。
	if sockSrv != nil && sockLn != nil {
		go func() {
			if err := sockSrv.Serve(sockLn); err != nil && err != http.ErrServerClosed {
				log.Printf("[fntvplus] gateway socket server exited: %v", err)
			}
		}()
	}

	addr := ":" + tcpPort
	tcpSrv := &http.Server{
		Addr:    addr,
		// 独立端口直连模式：剥离伪造的 X-Trim-* 头，不再强加首次强制设访问密码门禁；
		// 若用户在设置/管理页自行开启了访问密码，由 srv 内部的 security.Gate 自动把关。
		Handler: gateway.StripMiddleware(srv),
	}
	go func() {
		sig := <-sigCh
		log.Printf("[fntvplus] 收到退出信号 %v，优雅关闭服务…", sig)
		srv.Close()
		ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
		_ = tcpSrv.Shutdown(ctx)
		if sockSrv != nil {
			_ = sockSrv.Shutdown(ctx)
		}
		cancel()
		if sockPath != "" {
			_ = os.Remove(sockPath)
		}
	}()
	log.Printf("[fntvplus] v%s listening on %s (etc=%s var=%s dest=%s)", appVersion, addr, *etcDir, *varDir, *destDir)
	if gate.Enabled() {
		log.Printf("[fntvplus] TCP 访问密码门禁已开启（未验证的端口直连请求将看到密码页；统一网关入口免输）")
	}
	if err := tcpSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("listen %s: %v", addr, err)
	}
}

// resolveGatewaySocketName 从应用目录的 ui/config 里读取网关 socket 文件名。
//
// 官方接入方式（developer.fnnas.com/docs/core-concepts/gateway-registration/）：
// app/ui/config 中每个入口可声明 "gatewaySocket": "<文件名>"，fnOS 网关把
// /app/<appname>/* 转发到 ${TRIM_APPDEST}/<文件名>。该字段只写文件名、不含路径。
//
// 这里解析出文件名后由调用方与 TRIM_APPDEST 拼成绝对路径。解析失败返回空串，
// 由调用方决定兜底（不猜路径——猜错会导致 socket 落在错误位置、网关连不上）。
func resolveGatewaySocketName(destDir string) string {
	if destDir == "" {
		return ""
	}
	// ui 目录名取自 manifest 的 desktop_uidir（默认 "ui"），不硬编码。
	uiDir := readManifestField(destDir, "desktop_uidir")
	if uiDir == "" {
		uiDir = "ui"
	}
	b, err := os.ReadFile(filepath.Join(destDir, uiDir, "config"))
	if err != nil {
		return ""
	}
	var doc struct {
		URL map[string]struct {
			GatewaySocket string `json:"gatewaySocket"`
		} `json:".url"`
	}
	if err := json.Unmarshal(b, &doc); err != nil {
		return ""
	}
	// 多个入口时取第一个非空值（本应用只有一个入口）。
	for _, entry := range doc.URL {
		if name := strings.TrimSpace(entry.GatewaySocket); name != "" {
			return filepath.Base(name) // 只取文件名，防御配置里被塞入 ../ 的情况
		}
	}
	return ""
}

// readManifestField 从 <dir>/manifest 读某个 key=value 的值（打包器自动维护的字段）。
func readManifestField(destDir, key string) string {
	if destDir == "" || key == "" {
		return ""
	}
	data, err := os.ReadFile(filepath.Join(destDir, "manifest"))
	if err != nil {
		return ""
	}
	re := regexp.MustCompile(`(?m)^\s*` + regexp.QuoteMeta(key) + `\s*=\s*(\S+)`)
	m := re.FindStringSubmatch(string(data))
	if len(m) < 2 {
		return ""
	}
	return strings.TrimSpace(m[1])
}

// listenSocket 在 sockPath 创建并监听 Unix socket，权限收敛为 0660（禁止 0666 全局可写，符合最小权限红线）。
func listenSocket(sockPath string, h http.Handler) (net.Listener, *http.Server, error) {
	if err := os.Remove(sockPath); err != nil && !os.IsNotExist(err) {
		return nil, nil, fmt.Errorf("remove stale socket: %w", err)
	}
	ln, err := net.Listen("unix", sockPath)
	if err != nil {
		return nil, nil, err
	}
	if err := os.Chmod(sockPath, 0o660); err != nil {
		log.Printf("[fntvplus] WARN: chmod 0660 %s: %v", sockPath, err)
	}
	return ln, &http.Server{Handler: h}, nil
}

// resolveStartupUpstream 启动期智能解析飞牛影视上游，并自动解除旧版写死死端口（如 127.0.0.1:17777）的死锁：
//  1. 若 config.json 已有 upstream 且当前可达 → 直接采用；
//  2. 若 config.json 中的回环地址不可达（如旧版自动落盘的 127.0.0.1:17777 或用户修改了飞牛 Web 端口）→
//     重新全量发现真实飞牛端口，一旦命中则清除死配置并切换到真实地址；
//  3. 若 config.json 未配置 upstream → 自动发现（5666/5667/环境变量/本机监听端口），不再把推导值写死进 config.json，
//     避免日后用户改端口或开机竞态再次锁死。
func resolveStartupUpstream(flagVal string, cfg *config.Config, selfPort int) (*url.URL, bool, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
	defer cancel()

	var exclude []int
	if selfPort > 0 {
		exclude = append(exclude, selfPort)
	}
	opts := fnos.DiscoverOptions{
		Explicit:     strings.TrimSpace(flagVal),
		EnvUpstream:  strings.TrimSpace(os.Getenv("FNTV_UPSTREAM")),
		ExcludePorts: exclude,
		ScanProcNet:  true,
	}

	if cfg != nil && opts.Explicit == "" && opts.EnvUpstream == "" {
		if saved := strings.TrimRight(strings.TrimSpace(cfg.Get().Upstream), "/"); saved != "" {
			if resolved, ok := fnos.ProbeUpstream(ctx, saved); ok {
				if resolved != saved && fnos.IsLoopbackURL(saved) {
					log.Printf("[fntvplus] config upstream %s 重定向指向 %s，已自动优化直达地址", saved, resolved)
					_ = cfg.Update(map[string]any{"upstream": resolved})
				} else {
					log.Printf("[fntvplus] using verified config upstream: %s", resolved)
				}
				u, err := url.Parse(resolved)
				return u, true, err
			}
			// 仅对本机回环死地址自动重新探测解死锁；跨机自定义局域网地址尊重用户配置
			if fnos.IsLoopbackURL(saved) {
				discovered, verified := fnos.DiscoverUpstream(ctx, opts)
				if verified && discovered != "" && discovered != saved {
					log.Printf("[fntvplus] 检测到历史配置上游 %s 不可达，已自动切换为真实飞牛服务 %s", saved, discovered)
					// 清除死掉的历史自动落盘值，改为自动推导，避免日后改端口再次锁死
					_ = cfg.Update(map[string]any{"upstream": ""})
					u, err := url.Parse(discovered)
					return u, true, err
				}
				log.Printf("[fntvplus] WARN: config upstream %s 当前不可达，且自动探测暂未命中（运行期将继续按需自愈）", saved)
			} else {
				log.Printf("[fntvplus] using custom non-loopback config upstream: %s", saved)
			}
			if u, err := url.Parse(saved); err == nil && u.Scheme != "" && u.Host != "" {
				return u, false, nil
			}
		}
	}

	discovered, verified := fnos.DiscoverUpstream(ctx, opts)
	u, err := url.Parse(discovered)
	if err != nil {
		return nil, false, err
	}
	return u, verified, nil
}

// resolveUpstream 保持简洁导出封装，供单元测试与简单调用复用（优先级：--upstream > FNTV_UPSTREAM > TRIM_SYS_WEB_PORT > 自动发现/默认 5666）。
func resolveUpstream(flagVal string) (*url.URL, error) {
	u, _, err := resolveStartupUpstream(flagVal, nil, 0)
	return u, err
}

// buildVersion / buildTime 由打包器编译时注入（-ldflags "-X main.buildVersion=<manifest version> -X main.buildTime=<RFC3339>"）。
var (
	buildVersion = ""
	buildTime    = ""
)

// resolveBuildTime 解析 FPK 构建时间（RFC3339）：
//  1. 编译期注入的 buildTime（FPK 打包精确时间戳）
//  2. Go 二进制内嵌 vcs.time（本地源码直编兜底）
//  3. 当前可执行文件修改时间 ModTime（最后兜底）
func resolveBuildTime(injected string) string {
	if s := strings.TrimSpace(injected); s != "" {
		return s
	}
	if bi, ok := debug.ReadBuildInfo(); ok {
		for _, kv := range bi.Settings {
			if kv.Key == "vcs.time" && strings.TrimSpace(kv.Value) != "" {
				return strings.TrimSpace(kv.Value)
			}
		}
	}
	if exe, err := os.Executable(); err == nil {
		if st, err := os.Stat(exe); err == nil && !st.ModTime().IsZero() {
			return st.ModTime().Format(time.RFC3339)
		}
	}
	return ""
}

// resolveAppVersion 解析应用版本号（侧栏 / 设置面板「关于」 / 管理页展示用）。
//
// 取值优先级（逐级兜底，任一命中即返回）：
//  1. --version 参数（cmd/main 由 fnOS 注入的 TRIM_APPVER 透传而来）
//  2. TRIM_APPVER 环境变量（fnOS 生命周期的信息变量，取自 manifest 的 version=）
//  3. manifest 文件：先 <dest>/manifest，再向上最多 3 级目录找
//     （FPK 安装后布局为 /var/apps/<app>/manifest + target/→TRIM_APPDEST，故需上溯）
//  4. 编译期注入的 buildVersion（打包时写进二进制）
//  5. "dev"（本地源码直跑等无法取版号的场景）
func resolveAppVersion(flagVal, destDir string) string {
	if v := strings.TrimSpace(flagVal); v != "" {
		return v
	}
	if v := strings.TrimSpace(os.Getenv("TRIM_APPVER")); v != "" {
		return v
	}
	dir := destDir
	for i := 0; i < 4 && dir != ""; i++ {
		if v := readManifestVersion(dir); v != "" {
			return v
		}
		parent := filepath.Dir(dir)
		if parent == dir { // 已到根
			break
		}
		dir = parent
	}
	if strings.TrimSpace(buildVersion) != "" {
		return strings.TrimSpace(buildVersion)
	}
	return "dev"
}

// readManifestVersion 从 <dir>/manifest 读 version= 值（打包器自动维护）。
func readManifestVersion(destDir string) string {
	data, err := os.ReadFile(filepath.Join(destDir, "manifest"))
	if err != nil {
		return ""
	}
	m := regexp.MustCompile(`(?m)^\s*version\s*=\s*(\S+)`).FindStringSubmatch(string(data))
	if len(m) < 2 {
		return ""
	}
	return strings.TrimSpace(m[1])
}

// resolveAppVersionNotes 从安装目录向上查找 manifest 的 changelog=，截取当前版本对应的更新介绍。
func resolveAppVersionNotes(destDir, version string) string {
	dir := destDir
	for i := 0; i < 4 && dir != ""; i++ {
		if raw := readManifestChangelog(dir); raw != "" {
			if notes := extractVersionChangelog(raw, version); notes != "" {
				return notes
			}
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			break
		}
		dir = parent
	}
	return ""
}

func readManifestChangelog(destDir string) string {
	data, err := os.ReadFile(filepath.Join(destDir, "manifest"))
	if err != nil {
		return ""
	}
	m := regexp.MustCompile(`(?m)^\s*changelog\s*=\s*(.+)$`).FindStringSubmatch(string(data))
	if len(m) < 2 {
		return ""
	}
	return strings.TrimSpace(m[1])
}

var reChangelogSeg = regexp.MustCompile(`(?:^|\s)(\d+\.\d+\.\d+)\s+`)

// extractVersionChangelog 从单行累积的 manifest changelog 中提取目标版本（或最新首条）的更新介绍。
func extractVersionChangelog(changelog, version string) string {
	text := strings.TrimSpace(changelog)
	if text == "" {
		return ""
	}
	locs := reChangelogSeg.FindAllStringSubmatchIndex(text, -1)
	if len(locs) == 0 {
		return text
	}
	target := strings.TrimSpace(strings.TrimPrefix(strings.TrimPrefix(version, "v"), "V"))
	pickIdx := 0
	if target != "" {
		for i, loc := range locs {
			segVer := text[loc[2]:loc[3]]
			if segVer == target {
				pickIdx = i
				break
			}
		}
	}
	start := locs[pickIdx][1]
	end := len(text)
	if pickIdx+1 < len(locs) {
		end = locs[pickIdx+1][0]
	}
	return strings.TrimSpace(text[start:end])
}

func envOr(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}
