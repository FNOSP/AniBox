// Package gateway —— 飞牛 fnOS 统一网关身份上下文与业务鉴权。
//
// 依据飞牛官方《统一网关》规范（developer.fnnas.com/docs/core-concepts/gateway-registration）：
//   1. 应用通过 gatewayPrefix (/app/anibox) 与 gatewaySocket (fntvplus.sock) 接入统一网关；
//   2. fnOS 网关在转发到 Unix Socket 前校验 NAS 登录会话，并注入可信 Header：
//        - X-Trim-Userid    当前用户 UID（如 1000）
//        - X-Trim-Isadmin   是否为管理员（true / false）
//        - X-Trim-Username  当前用户名（如 admin）
//   3. 应用侧**不可信任客户端传入的用户 ID**：
//        - Unix Socket 入口挂载 EntryMiddleware，通过私有 context key 绑定可信身份；
//        - TCP 端口直连入口挂载 StripMiddleware，强制剥离客户端伪造的 X-Trim-* 头；
//   4. 网关只校验 NAS 登录态，业务鉴权（多用户数据隔离、管理员接口校验、路径安全）由应用负责。
package gateway

import (
	"context"
	"encoding/json"
	"log"
	"net/http"
	"path"
	"strings"
)

const (
	HeaderUserID   = "X-Trim-Userid"
	HeaderIsAdmin  = "X-Trim-Isadmin"
	HeaderUsername = "X-Trim-Username"
)

// User 是经过入口中间件确认的可信请求身份上下文。
type User struct {
	UID        string `json:"uid"`
	Username   string `json:"username"`
	IsAdmin    bool   `json:"isAdmin"`
	ViaGateway bool   `json:"viaGateway"`
}

// Authenticated 判断统一网关是否提供了有效的 NAS 用户身份。
func (u User) Authenticated() bool {
	return u.ViaGateway && (u.UID != "" || u.Username != "")
}

// ScopeKey 返回用于按用户隔离存储（token / 个人偏好）的稳定键名。
// 统一网关模式下优先使用不可变的 X-Trim-Userid，确保不同 NAS 用户严格隔离。
func (u User) ScopeKey() string {
	if u.ViaGateway {
		if u.UID != "" {
			return "uid:" + sanitizeScopeToken(u.UID)
		}
		if u.Username != "" {
			return "user:" + sanitizeScopeToken(u.Username)
		}
		return "gw-anon"
	}
	return "tcp"
}

type ctxKey struct{}

// FromContext 从请求上下文读取网关身份（未经过中间件时返回零值 User{ViaGateway: false}）。
func FromContext(ctx context.Context) User {
	if ctx == nil {
		return User{}
	}
	if u, ok := ctx.Value(ctxKey{}).(User); ok {
		return u
	}
	return User{}
}

// WithUser 返回绑定指定 User 的 context（主要用于单元测试与内部构造）。
func WithUser(ctx context.Context, u User) context.Context {
	return context.WithValue(ctx, ctxKey{}, u)
}

// IsGatewayRequest 判断当前请求是否来自 fnOS 统一网关 Unix Socket。
func IsGatewayRequest(r *http.Request) bool {
	if r == nil {
		return false
	}
	return FromContext(r.Context()).ViaGateway
}

// EntryMiddleware 包裹 Unix Socket 入口：提取 fnOS 统一网关注入的 X-Trim-* 头并绑定到私有 context。
// 外部无法通过 HTTP Header 伪造 context 中的 ViaGateway 标记。
func EntryMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// 清理历史内部头，统一走 context 传递
		r.Header.Del("X-Anibox-Entry")

		uid := strings.TrimSpace(r.Header.Get(HeaderUserID))
		username := strings.TrimSpace(r.Header.Get(HeaderUsername))
		isAdmin := strings.EqualFold(strings.TrimSpace(r.Header.Get(HeaderIsAdmin)), "true")

		u := User{
			UID:        uid,
			Username:   username,
			IsAdmin:    isAdmin,
			ViaGateway: true,
		}

		// 安全闸：通过统一网关访问业务 API 时，必须持有 fnOS 转发的有效用户身份。
		// 若缺失身份头（例如异常配置或非网关直连 socket），明确拒绝 API 写入/敏感访问。
		if !u.Authenticated() && isProtectedGatewayAPI(r.URL.Path) {
			log.Printf("[gateway] 拒绝缺少 X-Trim-* 身份头的网关请求: %s %s", r.Method, r.URL.Path)
			writeJSON(w, http.StatusUnauthorized, map[string]any{
				"ok":    false,
				"error": "未通过飞牛统一网关会话校验（缺少 X-Trim-Userid / X-Trim-Username）",
			})
			return
		}

		next.ServeHTTP(w, r.WithContext(WithUser(r.Context(), u)))
	})
}

// StripMiddleware 包裹 TCP 端口入口：强制剥离任何客户端伪造的网关身份头。
func StripMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Header.Del("X-Anibox-Entry")
		r.Header.Del(HeaderUserID)
		r.Header.Del(HeaderIsAdmin)
		r.Header.Del(HeaderUsername)
		next.ServeHTTP(w, r.WithContext(WithUser(r.Context(), User{ViaGateway: false})))
	})
}

// RequireAdmin 保护管理页、日志与高风险运维接口：
//   - 统一网关模式：必须 X-Trim-Isadmin == "true"，否则返回 403 Forbidden；
//   - TCP 端口直连模式：由外层访问密码门禁把关，此处放行。
func RequireAdmin(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u := FromContext(r.Context())
		if u.ViaGateway && !u.IsAdmin {
			log.Printf("[gateway] 拒绝非管理员访问管理资源: uid=%q user=%q path=%s", u.UID, u.Username, r.URL.Path)
			if strings.Contains(r.Header.Get("Accept"), "text/html") && !strings.Contains(r.URL.Path, "/api/") {
				w.Header().Set("Content-Type", "text/html; charset=utf-8")
				w.WriteHeader(http.StatusForbidden)
				_, _ = w.Write([]byte(`<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>无访问权限</title><style>body{font-family:system-ui,sans-serif;background:#101014;color:#eee;display:flex;align-items:center;justify-content:center;height:100vh;margin:0}.card{max-width:380px;padding:28px 32px;border-radius:14px;background:#18181f;border:1px solid rgba(255,255,255,.1)}h2{margin:0 0 8px;font-size:17px}p{margin:0;font-size:13px;line-height:1.6;color:rgba(255,255,255,.68)}</style></head><body><div class="card"><h2>需要管理员权限</h2><p>当前飞牛账号不是 NAS 管理员，无法访问管理台与系统日志。请使用管理员账号登录，或返回 <a href="/app/anibox/web/" style="color:#4c7dff">AniBox 主页</a>。</p></div></body></html>`))
				return
			}
			writeJSON(w, http.StatusForbidden, map[string]any{
				"ok":    false,
				"error": "需要 NAS 管理员权限（X-Trim-Isadmin=true）",
			})
			return
		}
		next.ServeHTTP(w, r)
	})
}

// SafeCleanPath 标准化请求子路径并拒绝目录穿越（..、反斜杠、控制字符）。
func SafeCleanPath(raw string) (string, bool) {
	if raw == "" {
		return "/", true
	}
	if strings.ContainsAny(raw, "\\\x00") {
		return "", false
	}
	for _, seg := range strings.Split(raw, "/") {
		if seg == ".." {
			return "", false
		}
	}
	cleaned := path.Clean("/" + raw)
	if strings.Contains(cleaned, "..") {
		return "", false
	}
	return cleaned, true
}

// SafePathToken 校验单个路径参数（如 guid、uid 等）不含路径分隔符、查询/片段注入符与穿越字符。
func SafePathToken(s string) bool {
	s = strings.TrimSpace(s)
	if s == "" || len(s) > 256 {
		return false
	}
	if strings.Contains(s, "..") || strings.ContainsAny(s, "/\\?#\x00\r\n") {
		return false
	}
	return true
}

func isProtectedGatewayAPI(p string) bool {
	return strings.HasPrefix(p, "/app/anibox/api/") ||
		strings.HasPrefix(p, "/app/anibox/admin") ||
		p == "/admin" || strings.HasPrefix(p, "/admin/")
}

func sanitizeScopeToken(s string) string {
	var b strings.Builder
	b.Grow(len(s))
	for _, r := range s {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '-' || r == '_' {
			b.WriteRune(r)
		} else {
			b.WriteByte('_')
		}
	}
	out := b.String()
	if out == "" {
		return "unknown"
	}
	return out
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
