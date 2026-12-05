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
	"strings"
	"syscall"
	"time"

	"fntvplus/internal/config"
	"fntvplus/internal/gateway"
	"fntvplus/internal/inject"
	"fntvplus/internal/proxy"
	"fntvplus/internal/security"
	"fntvplus/internal/stats"
)

func main() {
	// 纯统一网关合规模式：默认不监听独立 TCP 端口（仅在显式传入 --port 或设置 TRIM_SERVICE_PORT 时启用调试/兼容 TCP）。
	port := flag.String("port", envOr("TRIM_SERVICE_PORT", ""), "可选调试 TCP 端口（留空=纯统一网关 Unix Socket 模式，不暴露独立端口）")
	sock := flag.String("socket", "", "飞牛网关 Unix socket 文件名（置于 destDir 下；空则从 ui/config 的 gatewaySocket 读取）")
	etcDir := flag.String("etc", envOr("TRIM_PKGETC", "."), "配置目录（config.json 所在）")
	varDir := flag.String("var", envOr("TRIM_PKGVAR", "."), "运行时数据目录")
	destDir := flag.String("dest", envOr("TRIM_APPDEST", "."), "应用安装目录（payload 来源）")
	upstreamFlag := flag.String("upstream", "", "回环上游地址覆盖（如 http://127.0.0.1:5666）")
	versionFlag := flag.String("version", "", "应用版本号（缺省时按 TRIM_APPVER → manifest → 编译期注入 依次兜底）")
	flag.Parse()

	// socket 文件名兜底：显式 --socket（cmd/main 传）> ui/config 的 gatewaySocket >
	// 环境变量 TRIM_GATEWAY_SOCKET（非官方注入项，仅兼容）。都取不到则不监听 socket，
	// 只留 TCP 端口入口——TCP 永远可用，不会因此整体不可用。
	if *sock == "" {
		*sock = resolveGatewaySocketName(*destDir)
	}
	if *sock == "" {
		*sock = os.Getenv("TRIM_GATEWAY_SOCKET")
	}

	// [v1.8.0] 版本号不再写常量，运行时解析（打包器自动维护 manifest）。
	// [lc-167] 旧实现只读 <TRIM_APPDEST>/manifest —— FPK 安装后 manifest 落在「应用根目录」，
	//   解到 TRIM_APPDEST 的只有包内 app.tgz 的内容，故恒读不到 → 一律 fallback "dev"，
	//   侧栏左下角与设置面板「关于」显示 "vdev"（用户报障）。改为多路兜底，见 resolveAppVersion。
	appVersion := resolveAppVersion(*versionFlag, *destDir)

	cfgPath := filepath.Join(*etcDir, "config.json")
	cfg, err := config.Load(cfgPath)
	if err != nil {
		log.Fatalf("load config %s: %v", cfgPath, err)
	}

	// [v0.19.0] 前端诊断日志（client.log）按次清零：日志只保留本次运行的会话，
	// 避免旧版本残留条目跨启动累积、在实时日志里"阴魂不散"。
	_ = os.Remove(filepath.Join(*varDir, "client.log"))

	inj, err := inject.New()
	if err != nil {
		log.Fatalf("init injector: %v", err)
	}
	log.Printf("[fntvplus] payload ready: %d bytes, hash=%s", inj.Len(), inj.Hash())

	upstream, err := resolveUpstream(*upstreamFlag)
	if err != nil {
		log.Fatalf("resolve upstream: %v", err)
	}
	log.Printf("[fntvplus] upstream = %s", upstream.String())

	// 把解析到的上游写回配置（仅当用户未在管理页自定义时），便于管理页/调试查看。
	if cfg.Get().Upstream == "" {
		_ = cfg.Update(map[string]any{"upstream": upstream.String()})
	} else {
		log.Printf("[fntvplus] using config upstream override: %s", cfg.Get().Upstream)
	}

	// [v1.12.0] 匿名使用统计：以「今天确实有人打开了增强页面」（反代注入成功）为触发，
	// 每天最多一次心跳；未配置服务端地址 / 用户关闭开关 / 开发版号（dev）都不会往外发。
	// 细节见 internal/stats 包注释与 docs/匿名统计说明.md。
	stat := stats.New(cfg, appVersion)
	stat.Start()

	// [lc-2033] 访问密码门禁（设置面板「账号与网络」开启）：端口直连无 NAS 登录门禁，
	// 需要时可用密码把整站锁起来；未开启时 Gate 存在但直接放行。
	gate := security.New(cfg, *varDir)

	srv := proxy.NewServer(proxy.Deps{
		Upstream: upstream,
		Config:   cfg,
		Injector: inj,
		Stats:    stat,
		Gate:     gate,
		VarDir:   *varDir,
		Version:  appVersion,
	})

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
		Handler: gateway.StripMiddleware(tcpAuthGate(srv, cfg)),
	}
	go func() {
		sig := <-sigCh
		log.Printf("[fntvplus] 收到退出信号 %v，优雅关闭服务…", sig)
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

// resolveUpstream 推导回环上游地址：候选按优先级排列，做 TCP 活性探测择优。
//
// [lc-2517] 向导已删除「影视端口」字段（用户实测填错值也不影响——存量配置的 upstream
// 覆盖了它；但全新安装会把错误的 5666 写进 config，是隐藏地雷）。现在上游完全自动推导：
// fnOS 注入的 TRIM_SYS_WEB_PORT 就是真实系统 Web 端口（影视挂其 /v/ 下），17777/5666
// 作为兜底候选；多候选间用 TCP dial 择活（500ms 超时），全死时回退第一个可解析的
// （不因影视服务未起而拒绝启动，启动后管理页可热改）。
func resolveUpstream(flagVal string) (*url.URL, error) {
	candidates := []string{
		flagVal,
		os.Getenv("FNTV_UPSTREAM"),
	}
	if p := strings.TrimSpace(os.Getenv("TRIM_SYS_WEB_PORT")); p != "" {
		candidates = append(candidates, "http://127.0.0.1:"+p)
	}
	candidates = append(candidates,
		"http://127.0.0.1:17777", // fnOS 8.x 系统 Web 实测端口
		"http://127.0.0.1:5666",  // 老 fnOS 影视独立端口兜底
	)

	parsed := make([]*url.URL, 0, len(candidates))
	for _, c := range candidates {
		if strings.TrimSpace(c) == "" {
			continue
		}
		u, err := url.Parse(c)
		if err != nil || u.Scheme == "" || u.Host == "" {
			continue
		}
		parsed = append(parsed, u)
	}
	if len(parsed) == 0 {
		return nil, fmt.Errorf("no valid upstream address")
	}
	// 活性探测：dial 500ms，第一个可连的胜出
	for _, u := range parsed {
		conn, err := net.DialTimeout("tcp", u.Host, 500*time.Millisecond)
		if err == nil {
			_ = conn.Close()
			if u.String() != parsed[0].String() {
				log.Printf("[fntvplus] upstream probe: %s 活性命中（首选 %s 不可达）", u.Host, parsed[0].Host)
			}
			return u, nil
		}
	}
	log.Printf("[fntvplus] upstream probe: 全部候选不可达，按优先级取 %s（影视服务可能未启动）", parsed[0].Host)
	return parsed[0], nil
}

// buildVersion 由打包器编译时注入（-ldflags "-X main.buildVersion=<manifest version>"），
// 是最后一层兜底：正常安装环境优先取 fnOS 注入的 TRIM_APPVER 或磁盘上的 manifest。
var buildVersion = ""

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

func envOr(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}
