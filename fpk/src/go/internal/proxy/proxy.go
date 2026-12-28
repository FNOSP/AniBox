// Package proxy —— AniBox 影视增强的「反代 + 响应注入」核心。
//
// 链路（真实 fnOS 环境）：
//
//	用户点桌面图标「影视 Plus」
//	  → 官方网关把 /app/anibox/* 路由到本后端（127.0.0.1:22350）
//	  → 本处理器剥离 /app/anibox 前缀，回环请求影视网页服务 127.0.0.1:<webport>/v/...
//	  → text/html 响应注入 payload 引用块后返回；非 HTML（js/css/图片/视频 206）原样透传
//
// 设计取舍（对比 httputil.ReverseProxy）：
//   - 自己用 http.Transport.RoundTrip，精确控制「剥离哪个前缀」，不依赖 SingleHostReverseProxy 的路径拼接。
//   - Transport.DisableCompression=true + 请求去掉 Accept-Encoding，确保上游返回未压缩 HTML，
//     注入前无需先解 gzip，避免分块/gzip 导致的注入错位。
//   - 仅对 text/html 读体注入；视频 206 等非 HTML 直接流式透传（保留 Content-Range / Accept-Ranges）。
//   - 零系统文件改动：只读回环 + 响应注入，影视升级不失效、与 fndesk 不冲突、卸载零残留。
package proxy

import (
	"crypto/tls"
	"fmt"
	"html"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"fntvplus/internal/admin"
	"fntvplus/internal/bridge"
	"fntvplus/internal/config"
	"fntvplus/internal/gateway"
	"fntvplus/internal/imgproxy"
	"fntvplus/internal/inject"
	"fntvplus/internal/security"
	"fntvplus/internal/stats"
	"fntvplus/internal/webapp"
)

// Deps 是构造 Server 所需的依赖。
type Deps struct {
	Upstream *url.URL // 回环上游（影视网页服务），如 http://127.0.0.1:5666
	Config   *config.Config
	Injector *inject.Injector
	Stats    *stats.Stats   // 匿名使用统计（nil = 不挂统计路由）
	Gate     *security.Gate // 访问密码门禁（nil = 不启用，端口直连默认开放）
	VarDir       string // TRIM_PKGVAR（日志所在目录，供管理页日志查看）
	DestDir      string // TRIM_APPDEST（应用安装目录，用于定位内置 danmu_api）
	Version      string // 应用版本（展示用）
	VersionNotes string // 当前版本更新说明（关于页展示）
	BuildTime    string // FPK 构建时间（RFC3339，设置弹窗左下角展示）
	SelfPort     int    // 本服务监听 TCP 端口（上游自动发现时排除自身）
}

// Server 持有全部路由。
type Server struct {
	root        http.Handler // 门禁（可选）+ mux
	externalAPI http.Handler // /api/v1/** 对外授权码接口（自带 ABK1_ 签名校验，不受 HTML 门禁阻断）
	iptvPublic  http.Handler // /iptv/** 标准外部订阅出口（受内置可选 token 保护，不受 HTML 门禁阻断）
	bridge      *bridge.Bridge
}

// NewServer 组装路由与处理器。
func NewServer(d Deps) *Server {
	s := &Server{}
	mux := http.NewServeMux()

	// 1) payload 端点：返回嵌入的前端脚本（带哈希版本，长缓存）。
	mux.Handle("/app/anibox/__payload__/", d.Injector.Handler())
	// 1b) 反馈弹窗二维码（桌面版由主进程读本地文件，网页端由后端内嵌直出）。
	mux.Handle("/app/anibox/qrcode.png", inject.QRHandler())
	// 1c) 服务桥：账号同步/外部 API 的后端网络层（fnOS 签名桥/白名单代理/Trakt/TMDB/Bangumi/豆瓣）。
	//     这些接口由增强页面调用；端口直连模式下与页面同源，不再单独做身份校验。
	br := bridge.New(d.Config, d.Upstream.String())
	br.SetRuntimeInfo(d.VarDir, d.Version)
	br.SetDestDir(d.DestDir)
	br.SetSelfPort(d.SelfPort)
	br.StartBuiltinDanmuIfEnabled()
	br.StartBuiltinIptvIfEnabled()
	br.StartBuiltinDuanjuIfEnabled()
	s.bridge = br
	s.externalAPI = br.ExternalAPIHandler()
	s.iptvPublic = br.BuiltinIptvProxyHandler("/iptv")
	mux.Handle("/app/anibox/api/bridge/", br.MuxHandler())
	// 内置 huangxd-/danmu_api 反代入口（供 Web 端与局域网客户端直接调用）
	mux.HandleFunc("/app/anibox/danmu-api/", br.BuiltinDanmuProxyHandler("/app/anibox/danmu-api"))
	mux.HandleFunc("/danmu-api/", br.BuiltinDanmuProxyHandler("/danmu-api"))
	// 内置 akiralereal/iptv 统一订阅与播放反代入口（M3U / TXT / EPG / Relay / Proxy / 央视频 ysp-cast）
	mux.HandleFunc("/app/anibox/iptv/", br.BuiltinIptvProxyHandler("/app/anibox/iptv"))
	mux.HandleFunc("/iptv/", br.BuiltinIptvProxyHandler("/iptv"))
	mux.HandleFunc("/app/anibox/ysp-cast/", br.BuiltinIptvProxyHandler("/app/anibox"))
	mux.HandleFunc("/ysp-cast/", br.BuiltinIptvProxyHandler(""))
	// 内置 sunnysky123/hongguo-web 红果短剧反代入口（供 Web 端直接调用，内部自动注入 x-api-key）
	mux.HandleFunc("/app/anibox/duanju-api/", br.BuiltinDuanjuProxyHandler("/app/anibox/duanju-api"))
	mux.HandleFunc("/duanju-api/", br.BuiltinDuanjuProxyHandler("/duanju-api"))

	// 2) 管理页 + 设置/状态/日志 API（管理页 GET 只读；设置/日志可写入）。
	info := admin.Info{
		Version:      d.Version,
		VersionNotes: d.VersionNotes,
		BuildTime:    d.BuildTime,
		VarDir:       d.VarDir,
		Upstream:     d.Upstream.String(),
		Injector:     d.Injector,
		StartTime:    time.Now(), // 日志 API 只显示本次启动之后的行
	}
	// 管理页与系统日志接口：统一网关模式下强制校验 X-Trim-Isadmin == true（普通用户返回 403）。
	adminPage := gateway.RequireAdmin(admin.Page(d.Config))
	mux.Handle("/admin", adminPage)
	mux.Handle("/admin/", adminPage)
	mux.Handle("/app/anibox/admin", adminPage)
	mux.Handle("/app/anibox/admin/", adminPage)
	mux.Handle("/app/anibox/api/settings", admin.SettingsAPI(d.Config))
	mux.Handle("/app/anibox/api/status", admin.StatusAPI(d.Config, info))
	mux.Handle("/app/anibox/api/logs", gateway.RequireAdmin(admin.LogsAPI(info)))
	// 前端日志回传：只收文本，写入 var 目录的诊断日志文件。
	mux.Handle("/app/anibox/api/client-log", admin.ClientLogAPI(info))
	// 统一网关 WebSocket 通道：复用 /app/anibox 前缀与 Unix Socket，连接建立即绑定 X-Trim-Userid。
	mux.Handle("/app/anibox/ws", gateway.WSHandler())

	// 2b) 匿名使用统计（设置面板「关于」页）：读状态 / 开关 / 立即上报 / 重置匿名 ID。
	if d.Stats != nil {
		// [lc-1250] Bug 反馈/日志一键上传（反馈弹窗）：用户显式触发，转发统计服务端。
		mux.Handle("/app/anibox/api/feedback", d.Stats.FeedbackHandler(info.VarDir, info.StartTime))
		mux.Handle("/app/anibox/api/stats", d.Stats.InfoHandler())
		mux.Handle("/app/anibox/api/stats/enabled", d.Stats.EnabledHandler())
		mux.Handle("/app/anibox/api/stats/ping", d.Stats.PingHandler())
		mux.Handle("/app/anibox/api/stats/reset", d.Stats.ResetHandler())
	}

	// 2c) [fpk-webapp] 自建 SPA 静态托管：/app/anibox/web/。
	//      [1.5.5] 用户拍板「旧的全部不要」：SPA 成为唯一页面，webappEnabled 开关删除
	//      （恒开）；旧注入增强页 /v/ 的 HTML 一律 302 进 SPA（见 makeProxy）。
	mux.HandleFunc("/app/anibox/web/", webapp.Handler())
	// 裸 /app/anibox/web（无尾斜杠）归一到带斜杠形态
	mux.HandleFunc("/app/anibox/web", func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
	})

	// 2e) 飞牛 OAuth 授权回调（同时兼容 /v/oauth/result 与 /app/anibox/oauth/result）：
	//      服务端直接用 code 换取 Trim-MC-token 并按当前账号模式绑定存储 + 写同源 Cookie，
	//      然后干净 302 回 /app/anibox/web/（授权码不暴露给浏览器历史）。
	mux.HandleFunc("/app/anibox/oauth/result", br.HandleWebappOAuthCallback)
	mux.HandleFunc("/v/oauth/result", br.HandleWebappOAuthCallback)
	mux.HandleFunc("/app/anibox/v/oauth/result", br.HandleWebappOAuthCallback)

	// 2d) [fpk-webapp] 网页端图片代理：/app/anibox/img/（按当前用户隔离取 NAS token）。
	imgCache := filepath.Join(d.VarDir, "imgcache")
	mux.Handle("/app/anibox/img/", imgproxy.Handler(imgproxy.Deps{
		CacheDir: imgCache,
		Upstream: func() string { return effectiveUpstream(d).String() },
		FnToken:  br.TokenForRequest,
	}))

	// 3) 白名单代理（M3 落地，M1 先占位返回 501，避免误开代理面）。
	mux.HandleFunc("/app/anibox/api/proxy", proxyAPIStub)

	// 4) 影视反代：优先 /app/anibox/v/**（桌面入口走这里），
	//    同时兼容裸 /v/**；反代访问 /v/api/ 强制校验当前用户已完成飞牛授权，绝不透传浏览器原 Trim-MC-token。
	//    复用同一 proxy 实例（及其内部 http.Transport 连接池），严禁在请求回调内重复 new Transport。
	appAniboxProxy := makeProxy(d, "/app/anibox", br.TokenForRequest)
	directProxy := makeProxy(d, "", br.TokenForRequest)
	mux.HandleFunc("/app/anibox/v/", appAniboxProxy)
	mux.HandleFunc("/v/", directProxy)
	mux.HandleFunc("/app/anibox/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/app/anibox/" {
			http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
			return
		}
		appAniboxProxy(w, r)
	})

	spaEntry := func(w http.ResponseWriter, r *http.Request) {
		http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
	}
	mux.HandleFunc("/app/anibox", spaEntry)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/" {
			http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
			return
		}
		directProxy(w, r)
	})

	// 6) 访问密码门禁（可选）：包裹整棵路由树——开启后除验证接口
	//    /app/anibox/api/auth 外，所有请求都要求持有效会话（见 internal/security）。
	s.root = mux
	if d.Gate != nil {
		mux.Handle(security.AuthPath, d.Gate.API())
		s.root = d.Gate.Wrap(mux)
	}

	return s
}

// ServeHTTP 实现 http.Handler。
func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	// 对外授权码 API（/api/v1/**）自带 ABK1_ 签名/令牌鉴权，独立于 Web 访问密码门禁
	if s.externalAPI != nil && strings.HasPrefix(r.URL.Path, "/api/v1/") {
		s.externalAPI.ServeHTTP(w, r)
		return
	}
	// 标准外部 IPTV 订阅出口（/iptv/** 与央视频 /ysp-cast/**）由引擎内置可选 token 保护，确保电视/手机播放器免受 Web 登录门禁阻断
	if s.iptvPublic != nil && (strings.HasPrefix(r.URL.Path, "/iptv/") || r.URL.Path == "/iptv") {
		s.iptvPublic.ServeHTTP(w, r)
		return
	}
	if s.bridge != nil && strings.HasPrefix(r.URL.Path, "/ysp-cast/") {
		s.bridge.BuiltinIptvProxyHandler("").ServeHTTP(w, r)
		return
	}
	s.root.ServeHTTP(w, r)
}

// Close 优雅停止后台托管子进程（如内置 danmu_api）。
func (s *Server) Close() {
	if s != nil && s.bridge != nil {
		s.bridge.Close()
	}
}

// makeProxy 返回一个反代处理器：
//   - strip 为要从请求路径中剥离的前缀（"/app/anibox" 或 ""）。
//   - 对 /v/api/ 路径强制校验 fnToken 非空（未授权返回 401），并剥离浏览器原生 Trim-MC-token Cookie。
func makeProxy(d Deps, strip string, fnToken func(*http.Request) string) http.HandlerFunc {
	transport := &http.Transport{
		DisableCompression: true, // 上游不压缩，注入更稳
		// [lc-2051] 端口直连后上游是同机影视服务，允许复用连接。此前 DisableKeepAlives
		// 是为了规避「嵌套服务 keep-alive 死锁」，但每次新建连接受 SPA 并发请求冲击时
		// 更容易撞上连接窗口，实测日志里成片 "context canceled"。
		DisableKeepAlives:   false,
		MaxIdleConns:        200,
		MaxIdleConnsPerHost: 100,
		IdleConnTimeout:     90 * time.Second,
		// 直连回环，不使用系统 HTTP 代理，容忍飞牛内网自签/无 IP SAN 证书：
		Proxy:           nil,
		TLSClientConfig: &tls.Config{InsecureSkipVerify: true},
	}

	return func(w http.ResponseWriter, r *http.Request) {
		// 上游支持运行时热更新（管理页可改），每个请求取当前生效值。
		upstream := effectiveUpstream(d)

		// 剥离前缀，得到上游路径（如 /v/index.html）。
		rest := strings.TrimPrefix(r.URL.Path, strip)
		if rest == "" {
			rest = "/"
		}

		isFnAPI := strings.HasPrefix(rest, "/v/api/")
		tok := ""
		if fnToken != nil {
			tok = strings.TrimSpace(fnToken(r))
		}
		if isFnAPI && tok == "" {
			w.Header().Set("Content-Type", "application/json; charset=utf-8")
			w.WriteHeader(http.StatusUnauthorized)
			_, _ = w.Write([]byte(`{"ok":false,"error":"尚未登录飞牛影视，请先登录"}`))
			return
		}

		target := *upstream
		target.Path = singleJoiningSlash(upstream.Path, rest)
		target.RawQuery = r.URL.RawQuery

		// 克隆请求并改写目标。
		outReq := r.Clone(r.Context())
		outReq.URL = &target
		// 始终剥离浏览器原始 Cookie 中的 Trim-MC-token，仅当用户完成 AniBox 正规授权后才注入专属 token。
		if cleanC := stripFnSessionCookieProxy(outReq.Header.Get("Cookie")); cleanC != "" {
			if tok != "" {
				outReq.Header.Set("Cookie", cleanC+"; Trim-MC-token="+tok)
			} else {
				outReq.Header.Set("Cookie", cleanC)
			}
		} else if tok != "" {
			outReq.Header.Set("Cookie", "Trim-MC-token="+tok)
		} else {
			outReq.Header.Del("Cookie")
		}
		if isFnAPI && tok != "" {
			outReq.Header.Set("Authorization", tok)
		}
		// [访问码] Host 头策略：fnOS 的访问码门禁把解锁 Cookie（os-access-code）绑定到
		// Web 主机校验——实测同一 Cookie，Host=NAS地址 时放行、Host=127.0.0.1:端口 时
		// 重新拦截。因此回环上游沿用浏览器原始 Host（连接目标仍是回环 upstream，仅改 Host）。
		//
		// [lc-2051] 端口直连必须**剥掉端口**：网关模式下浏览器地址形如
		// https://<域名>/app/anibox/v/，Host 不带端口；端口直连是 http://NAS:22350/v/，
		// Host 带 :22350。上游影视服务按主机名校验会话与访问码，带端口的 Host 与它自己
		// 记录的主机名不匹配 → 鉴权/会话校验失败，SPA 停在「加载中…」。
		// 故：保留主机名、去掉端口。
		if isLoopbackHost(upstream.Host) {
			outReq.Host = stripPort(r.Host)
		} else {
			outReq.Host = upstream.Host
		}
		outReq.RequestURI = "" // 必须清空，否则 RoundTrip 报错

		// [lc-2051] WebSocket 透传：SPA 会连 /websocket?type=main（日志里实测到）。
		// 之前把 Upgrade/Connection 当逐跳头一律删掉，握手必然失败 → 前端某些视图
		// 一直转圈。这里对升级请求走原始 TCP 隧道。
		if isWebSocketUpgrade(r) {
			proxyWebSocket(w, r, &target, outReq.Host)
			return
		}

		outReq.Header.Del("Accept-Encoding")
		outReq.Header.Del("Connection")
		// 去掉逐跳头，避免透传到上游。
		for _, h := range hopHeaders {
			outReq.Header.Del(h)
		}

		resp, err := transport.RoundTrip(outReq)
		if err != nil {
			log.Printf("[fntv-proxy] upstream error for %s: %v", target.String(), err)
			// 出错页直接内置上游设置框：填对端口当场保存当场生效，不用去设置页找。
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.Header().Set("Cache-Control", "no-store")
			w.WriteHeader(http.StatusBadGateway)
			cur := d.Config.Get().Upstream
			if cur == "" {
				cur = d.Upstream.String()
			}
			fmt.Fprintf(w, upstreamErrorHTML,
				html.EscapeString(err.Error()),
				html.EscapeString(cur))
			return
		}
		defer resp.Body.Close()

		// [lc-1296] 网关模式下改写上游 3xx 的 Location：上游的重定向是原生命名空间
		// （实测 /v/index.html → 301 绝对地址 http://<host>:<port>/v/），浏览器照单全收
		// 就会跳出 /app/anibox → 落到原生页面、增强失效（强制刷新触发路径漂移的来源之一）。
		// [访问码] 访问码/登录链（上游 302 → /login?redirect=/v/ 等）同样会跳出命名空间，
		// 登录完成后按 redirect 参数落在裸 /v/（用户报障「输完访问码登录后变成原始网页」）。
		// 因此同源目标全部拉回命名空间并同步改写回跳参数。
		//
		// [lc-2055] 端口直连模式**并非**「同端口自洽，无需处理」：上游一旦发绝对地址
		// （http://<上游host>:<上游port>/v/，历史版本实测发过），浏览器照单全收就会跳出
		// 本端口 → 落到无增强的原生影视页，用户表现为「登录完跳出去了/还是原始网页」。
		// 故同源目标一律拉回**相对路径**，把浏览器留在本端口。
		if strip != "" {
			switch resp.StatusCode {
			case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther, http.StatusTemporaryRedirect, http.StatusPermanentRedirect:
				if loc := resp.Header.Get("Location"); loc != "" {
					if rewritten := gatewayLocation(loc, strip, upstream.Host, r.Host); rewritten != loc {
						resp.Header.Set("Location", rewritten)
						log.Printf("[fntv-proxy] rewrite redirect: %s -> %s", loc, rewritten)
					}
				}
			}
		} else {
			switch resp.StatusCode {
			case http.StatusMovedPermanently, http.StatusFound, http.StatusSeeOther, http.StatusTemporaryRedirect, http.StatusPermanentRedirect:
				if loc := resp.Header.Get("Location"); loc != "" {
					if rewritten := directLocation(loc, upstream.Host, r.Host); rewritten != loc {
						resp.Header.Set("Location", rewritten)
						log.Printf("[fntv-proxy] rewrite redirect (direct): %s -> %s", loc, rewritten)
					}
				}
			}
			// [lc-2055] Cookie 放宽：上游若按 https 习惯下发 Secure / 带 Domain 的 Cookie，
			// 浏览器在 http 的 IP:端口 源上**不存也不发** → 登录后仍无会话、反复要求登录。
			// 剥掉 Secure 与 Domain（落成 host-only），保证「登录一次后浏览器记住」。
			relaxSetCookieForDirect(resp.Header)
		}

		ct := resp.Header.Get("Content-Type")

		// [fpk-webapp] 1.5.5 旧页下线（用户拍板「旧的全部不要」）：/v/ 路径来的
		// text/html（旧注入增强壳 = fnOS 影视原网页）一律 302 进自建 SPA。
		// API/静态资源/视频流（非 HTML）照旧透传——SPA 的 fnapi 与 NAS 图片
		// （/v/api/v1/sys/img）不受影响。旧注入链路从此不可达（payload 端点保留无害）。
		//
		// [lc-2507] 登录链放行闸：SPA 未登录引导屏的「去登录」跳 /v/index.html?redirect=<SPA>
		// ——redirect 参数是穿过本 302 的通行证（上游未登录态返回 200 登录视图 HTML，
		// 若拦掉会把用户弹回 SPA 的未登录引导屏形成刷新循环——1.5.5.1 之前的真机血案）。
		// 带此参数的请求照常透传上游 HTML（登录视图 + 注入 payload），登录完成后用户
		// 点「重试」probe 通过即可进 SPA。
		if isVPath(rest) && resp.StatusCode >= 200 && resp.StatusCode < 300 &&
			strings.Contains(strings.ToLower(ct), "text/html") && r.URL.Query().Get("redirect") == "" {
			// 保会话：上游 HTML 页可能同时下发会话 Cookie（lc-2055 的放宽语义仍适用），
			// 直接 302 会把 Set-Cookie 一起丢掉 → 登录态建立失败。先按模式放宽再带回。
			if strip == "" {
				relaxSetCookieForDirect(resp.Header)
			}
			for _, sc := range resp.Header.Values("Set-Cookie") {
				w.Header().Add("Set-Cookie", sc)
			}
			http.Redirect(w, r, "/app/anibox/web/", http.StatusFound)
			return
		}

		enhance := d.Config.Get().EnhancementEnabled

		// [访问码] 注入只针对影视页路径（/v*）的正常响应；fnOS 登录页等其它 HTML 原样透传，
		// 避免 payload 与网关路径 shim 干扰原生登录流程。访问码门禁页（网关以
		// X-Trim-Safe-Code-Challenge 头标记）即使落在 /v 路径下也保持原样——门禁页
		// 自带「验证成功后回跳当前路径」逻辑，被改写反而会破坏回跳。
		// 3xx 的 HTML stub（http.Redirect 自带小页面）与 4xx/5xx 错误页同样不注入。
		gatePage := resp.Header.Get("X-Trim-Safe-Code-Challenge") != ""
		injectable := isVPath(rest) && !gatePage && resp.StatusCode >= 200 && resp.StatusCode < 300

		// 非 HTML，或增强关闭 → 原样透传（含视频 206 / Range / 分块）。
		if !enhance || !strings.Contains(strings.ToLower(ct), "text/html") || !injectable {
			copyHeader(w.Header(), resp.Header)
			w.WriteHeader(resp.StatusCode)
			io.Copy(w, resp.Body)
			return
		}

		// HTML：读体（DisableCompression 保证未压缩）。
		body, err := io.ReadAll(resp.Body)
		if err != nil {
			http.Error(w, "read upstream body: "+err.Error(), http.StatusBadGateway)
			return
		}
		html := string(body)
		if d.Injector.AlreadyInjected(html) {
			copyHeader(w.Header(), resp.Header)
			w.WriteHeader(resp.StatusCode)
			io.Copy(w, strings.NewReader(html))
			return
		}
		newHTML, ok := d.Injector.Inject(html, strip != "")
		if !ok {
			copyHeader(w.Header(), resp.Header)
			w.WriteHeader(resp.StatusCode)
			io.Copy(w, strings.NewReader(html))
			return
		}

		// 写回注入后的 HTML。
		copyHeader(w.Header(), resp.Header)
		w.Header().Del("Content-Encoding")
		w.Header().Del("Transfer-Encoding")
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store") // 防浏览器缓存旧 HTML
		w.Header().Set("Content-Length", strconv.Itoa(len(newHTML)))
		w.Header().Set("X-Fntv-Plus", "injected/"+d.Injector.Hash())
		log.Printf("[fntv-proxy] injected %s (payload %s)", rest, d.Injector.Hash())
		// 匿名统计的「真实使用」触发点：增强页面今天第一次被真正打开（而不是进程启动）。
		// 异步、静默：只写一条本地使用记录，不在这里发网络请求。
		if d.Stats != nil {
			go d.Stats.MarkUsed()
		}
		w.WriteHeader(resp.StatusCode)
		w.Write([]byte(newHTML))
	}
}

// effectiveUpstream 返回当前生效的上游：配置里的 upstream 优先（管理页可热改），为空/非法时回退启动推导值。
func effectiveUpstream(d Deps) *url.URL {
	if raw := strings.TrimSpace(d.Config.Get().Upstream); raw != "" {
		if u, err := url.Parse(raw); err == nil && u.Host != "" {
			return u
		}
	}
	return d.Upstream
}

// upstreamErrorHTML 是上游不可用时的自助修复页：内置上游地址输入框，保存后立即重试。
// 两个 %s 占位依次为：错误信息、当前生效上游（用于预填输入框）。
const upstreamErrorHTML = `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>影视 Plus · 上游不可用</title>
<style>
  :root { color-scheme: light dark; }
  body { font-family: system-ui, -apple-system, "PingFang SC", sans-serif; max-width: 560px; margin: 60px auto; padding: 0 16px; }
  .card { border: 1px solid #8884; border-radius: 12px; padding: 20px 24px; }
  h1 { font-size: 18px; margin: 0 0 8px; }
  .err { color: #c44; font-size: 13px; word-break: break-all; }
  .row { display: flex; gap: 8px; margin-top: 14px; }
  input { flex: 1; padding: 8px 10px; border-radius: 8px; border: 1px solid #8886; background: transparent; color: inherit; }
  button { padding: 8px 16px; border-radius: 8px; border: 1px solid #2a8; color: #2a8; background: transparent; cursor: pointer; }
  .hint { color: #888; font-size: 13px; margin-top: 10px; }
</style>
</head>
<body>
  <div class="card">
    <h1>连不上飞牛影视网页服务</h1>
    <div class="err">%s</div>
    <div class="row">
      <input id="up" value="%s" placeholder="http://127.0.0.1:端口">
      <button onclick="save()">保存并重试</button>
    </div>
    <div class="hint">填飞牛影视网页的真实回环地址（常见：浏览器平时打开飞牛的地址）。保存后本页自动刷新；更多设置见 <a href="/app/anibox/admin/">管理页</a>。</div>
  </div>
  <script>
    async function save() {
      const v = document.getElementById('up').value.trim();
      await fetch('/app/anibox/api/settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ upstream: v })
      });
      location.reload();
    }
  </script>
</body>
</html>`

// proxyAPIStub 是白名单代理的占位（M3 落地）。M1 阶段返回 501，避免误开代理面。
func proxyAPIStub(w http.ResponseWriter, r *http.Request) {
	http.Error(w, "proxy API not implemented yet (planned M3)", http.StatusNotImplemented)
}

// singleJoiningSlash 拼接两段路径，保证恰好一个斜杠。
func singleJoiningSlash(a, b string) string {
	aslash := strings.HasSuffix(a, "/")
	bslash := strings.HasPrefix(b, "/")
	switch {
	case aslash && bslash:
		return a + b[1:]
	case !aslash && !bslash:
		return a + "/" + b
	}
	return a + b
}

// isVPath 是否影视页命名空间路径（/v 或 /v/*）。
func isVPath(p string) bool {
	return p == "/v" || strings.HasPrefix(p, "/v/")
}

// directLocation 端口直连模式的重定向改写：同源（上游主机 / 请求主机）的绝对地址
// 拉回相对路径，把浏览器留在本端口；跨主机目标（外部 OAuth 等）原样返回。
// 已是相对路径的 Location 不动（u.Host == ""）。
func directLocation(loc, upstreamHost, requestHost string) string {
	u, err := url.Parse(loc)
	if err != nil || u.Host == "" {
		return loc
	}
	if !sameHostname(u.Host, upstreamHost) && !sameHostname(u.Host, requestHost) {
		return loc // 跨主机目标不动
	}
	out := u.Path
	if out == "" {
		out = "/"
	}
	if u.RawQuery != "" {
		out += "?" + u.RawQuery
	}
	if u.Fragment != "" {
		out += "#" + u.Fragment
	}
	return out
}

// relaxSetCookieForDirect 端口直连模式下放宽并隔离上游 Cookie 属性（就地修改 header）：
//   - 剥 Secure：上游可能按 https 习惯下发 Secure Cookie，而端口直连是 http 源，
//     浏览器对 http 源不存也不发 Secure Cookie → 用户登录后仍无会话、反复要求登录；
//   - 剥 Domain：落成 host-only，确保 Cookie 严格落在用户当前访问的主机上
//     （Domain 指向别的域时浏览器会直接拒收）；
//   - 隔离 Trim-MC-token：改名为 anibox_fn_token 并限定 Path=/app/anibox/，
//     避免同 IP 跨端口污染原生飞牛影视的登录 Cookie。
func relaxSetCookieForDirect(h http.Header) {
	vals := h.Values("Set-Cookie")
	for i, raw := range vals {
		sc, err := http.ParseSetCookie(raw)
		if err != nil || sc == nil {
			continue
		}
		changed := false
		if sc.Secure {
			sc.Secure = false
			changed = true
		}
		if sc.Domain != "" {
			sc.Domain = ""
			changed = true
		}
		if strings.EqualFold(sc.Name, "Trim-MC-token") {
			sc.Name = "anibox_fn_token"
			sc.Path = "/app/anibox/"
			changed = true
		}
		if changed {
			vals[i] = sc.String()
		}
	}
}

// sameHostname 判断两个 host[:port] 是否同一主机（忽略端口差异，做小写归一）。
func sameHostname(a, b string) bool {
	ha, _, ea := net.SplitHostPort(a)
	if ea != nil {
		ha = a
	}
	hb, _, eb := net.SplitHostPort(b)
	if eb != nil {
		hb = b
	}
	ha = strings.Trim(strings.ToLower(ha), "[]")
	hb = strings.Trim(strings.ToLower(hb), "[]")
	return ha != "" && ha == hb
}

// stripPort 去掉 Host 里的端口，只保留主机名（带 IPv6 方括号）。
// 端口直连时 Host 是 "NAS:22350"，而上游影视服务记录的主机名不带端口，
// 原样透传会让它的会话/访问码校验对不上（lc-2051）。
func stripPort(hostPort string) string {
	if host, _, err := net.SplitHostPort(hostPort); err == nil {
		// IPv6 重新加回方括号，保持 Host 头合法形态
		if strings.Contains(host, ":") {
			return "[" + host + "]"
		}
		return host
	}
	return hostPort // 本来就没端口（或形态特殊），原样返回
}

// isWebSocketUpgrade 判断请求是不是 WebSocket 升级握手。
func isWebSocketUpgrade(r *http.Request) bool {
	if !strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
		return false
	}
	for _, v := range r.Header.Values("Connection") {
		for _, tok := range strings.Split(v, ",") {
			if strings.EqualFold(strings.TrimSpace(tok), "upgrade") {
				return true
			}
		}
	}
	return false
}

// proxyWebSocket 把 WebSocket 握手与后续双向流量原样转给上游。
//
// 影视 SPA 会连 /websocket?type=main（实测日志里有），这条通道断了前端部分视图
// 会一直「加载中」。net/http 的 RoundTrip 不支持 101 升级，必须自己接管连接：
// 向上游发一次带升级头的请求，拿到 101 后 Hijack 浏览器侧连接，双向 io.Copy。
func proxyWebSocket(w http.ResponseWriter, r *http.Request, target *url.URL, hostHeader string) {
	// 上游是回环 HTTP；WS 握手仍走 http:// + Upgrade 头（不是 ws:// scheme）。
	upConn, err := net.DialTimeout("tcp", target.Host, 10*time.Second)
	if err != nil {
		log.Printf("[fntv-proxy] ws dial upstream %s: %v", target.Host, err)
		http.Error(w, "upstream unavailable", http.StatusBadGateway)
		return
	}
	defer upConn.Close()

	// 把浏览器这条请求按原样（除 Host 与 URL 目标）写给上游。
	outReq := r.Clone(r.Context())
	outReq.URL = target
	outReq.Host = hostHeader
	outReq.RequestURI = ""
	// 升级请求必须保留 Connection/Upgrade，不能当逐跳头删掉。
	if err := outReq.Write(upConn); err != nil {
		log.Printf("[fntv-proxy] ws write handshake: %v", err)
		http.Error(w, "upstream write failed", http.StatusBadGateway)
		return
	}

	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "hijack unsupported", http.StatusInternalServerError)
		return
	}
	clientConn, clientBuf, err := hj.Hijack()
	if err != nil {
		log.Printf("[fntv-proxy] ws hijack: %v", err)
		return
	}
	defer clientConn.Close()

	// 上游回的 101（或错误响应）原样转发给浏览器。
	errc := make(chan error, 2)
	go func() {
		// 上游 → 浏览器
		_, e := io.Copy(clientConn, upConn)
		errc <- e
	}()
	go func() {
		// 浏览器 → 上游（clientBuf 里可能已有读缓冲的字节，先刷出去）
		if n := clientBuf.Reader.Buffered(); n > 0 {
			buf := make([]byte, n)
			if _, e := clientBuf.Reader.Read(buf); e == nil {
				if _, e2 := upConn.Write(buf); e2 != nil {
					errc <- e2
					return
				}
			}
		}
		_, e := io.Copy(upConn, clientConn)
		errc <- e
	}()
	<-errc
	log.Printf("[fntv-proxy] ws closed: %s", target.String())
}

// isLoopbackHost 判断 upstream.Host（host:port）是否指向本机回环地址。
// 用于 Host 头策略：回环上游保留浏览器原始 Host（访问码 Cookie 绑定 Web 主机校验）。
func isLoopbackHost(hostPort string) bool {
	h := hostPort
	if hh, _, err := net.SplitHostPort(h); err == nil {
		h = hh // host:port / [::1]:port 形态取 host；裸 "::1" 解析失败则保留原值
	}
	h = strings.Trim(h, "[]")
	switch strings.ToLower(h) {
	case "127.0.0.1", "::1", "localhost":
		return true
	}
	return false
}

// returnParamNames 是重定向 Location 里「回跳目标」查询参数名（fnOS 网关/登录页约定）。
// 注意不含 redirect_uri（OAuth 专用，值多为跨主机绝对地址，改写会破坏外链）。
var returnParamNames = map[string]bool{
	"redirect":   true,
	"back":       true,
	"next":       true,
	"return_to":  true,
	"returnurl":  true,
	"return_url": true,
	"target":     true,
}

// prefixReturnTarget 把回跳参数值拉回网关命名空间。仅处理根相对路径（/ 开头）：
// 拒绝协议相对（//host，跨主机）、外链、已带前缀的值；"/" 拉回应用根（应用根自身会再跳 /v/）。
func prefixReturnTarget(v, prefix string) (string, bool) {
	if v == "" || !strings.HasPrefix(v, "/") {
		return v, false
	}
	if strings.HasPrefix(v, "//") {
		return v, false
	}
	if v == prefix || strings.HasPrefix(v, prefix+"/") {
		return v, false
	}
	return prefix + v, true
}

// rewriteReturnParams 把 Location 查询串里回跳参数的根相对值拉回命名空间。
// 没有任何改动时原样返回 rawQuery（保持上游的原始编码形态，不做无谓重编码）。
func rewriteReturnParams(rawQuery, prefix string) (string, bool) {
	if rawQuery == "" {
		return rawQuery, false
	}
	vals, err := url.ParseQuery(rawQuery)
	if err != nil {
		return rawQuery, false
	}
	changed := false
	for name, vs := range vals {
		if !returnParamNames[name] {
			continue
		}
		for i, v := range vs {
			if nv, ok := prefixReturnTarget(v, prefix); ok {
				vs[i] = nv
				changed = true
			}
		}
	}
	if !changed {
		return rawQuery, false
	}
	return vals.Encode(), true
}

// gatewayLocation 把上游 3xx 的 Location 拉回网关命名空间（仅网关前缀模式调用）。
// [访问码] 覆盖同源全部路径：上游登录链（如 302 /login?redirect=/v/）会把用户甩出
// /app/anibox，登录完成后按 redirect 参数落在裸 /v/ —— 增强永久失效。
// 规则：
//   - 根相对路径，或绝对地址指向上游主机 / 原始请求主机（同源）→ 改写为 prefix + path；
//   - 跨主机目标（外部 OAuth 等）原样返回；
//   - 回跳参数（redirect/back/next 等）的根相对值同步拉回，保证登录后落回增强入口；
//   - 已带前缀的目标原样返回。
func gatewayLocation(loc, prefix, upstreamHost, requestHost string) string {
	u, err := url.Parse(loc)
	if err != nil || u.Path == "" {
		return loc
	}
	if u.Path == prefix || strings.HasPrefix(u.Path, prefix+"/") {
		return loc // 已带网关前缀
	}
	// [lc-2051] 同源比较按**主机名**而非 host:port：上游发回的绝对地址带它自己的端口，
	// 而我们现在透传给上游的 Host 已剥掉端口，逐字比较会把同源误判成跨主机、改写失效。
	if u.Host != "" && !sameHostname(u.Host, upstreamHost) && !sameHostname(u.Host, requestHost) {
		return loc // 跨主机目标不动
	}
	out := prefix + u.Path
	if q, changed := rewriteReturnParams(u.RawQuery, prefix); changed {
		out += "?" + q
	} else if u.RawQuery != "" {
		out += "?" + u.RawQuery
	}
	if u.Fragment != "" {
		out += "#" + u.Fragment
	}
	return out
}

// copyHeader 浅拷贝所有响应头（逐跳头由调用方按需删除）。
func copyHeader(dst, src http.Header) {
	for k, vs := range src {
		for _, v := range vs {
			dst.Add(k, v)
		}
	}
}

// stripFnSessionCookieProxy 剥离浏览器原生 Trim-MC-token 与 AniBox 专属 anibox_fn_token，
// 严禁反代未授权透传飞牛影视会话或向飞牛上游泄露 AniBox 私有 Cookie。
func stripFnSessionCookieProxy(cookieHeader string) string {
	if strings.TrimSpace(cookieHeader) == "" {
		return ""
	}
	var kept []string
	for _, part := range strings.Split(cookieHeader, ";") {
		p := strings.TrimSpace(part)
		if p == "" {
			continue
		}
		kv := strings.SplitN(p, "=", 2)
		if len(kv) == 2 {
			name := strings.TrimSpace(kv[0])
			if strings.EqualFold(name, "Trim-MC-token") || strings.EqualFold(name, "anibox_fn_token") {
				continue
			}
		}
		kept = append(kept, p)
	}
	return strings.Join(kept, "; ")
}

// hopHeaders 是必须去除的逐跳头。
var hopHeaders = []string{
	"Connection",
	"Proxy-Connection",
	"Keep-Alive",
	"Proxy-Authenticate",
	"Proxy-Authorization",
	"Te",
	"Trailer",
	"Transfer-Encoding",
	"Upgrade",
}
