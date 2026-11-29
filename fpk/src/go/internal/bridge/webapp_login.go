// webapp_login.go —— [lc-2509] 网页端账号密码登录桥（SPA 内建登录，不再跳出命名空间）。
//
// 背景：旧登录链「SPA 未登录 → 跳 /v/index.html（旧页登录视图）→ 登录后回 SPA」在两处
// 断裂：① 1.5.5 起旧页 HTML 302 回 SPA（刷新循环，1.5.5.1 已改引导屏）；② fnOS 微应用
// 窗口把命名空间外的导航弹回应用首页（真机「去登录一点就跳回来」）。结论：网页端的
// 登录必须**同源内化**——SPA 直接 POST 账号密码到本桥，由服务端转发飞牛登录端点并把
// 会话 Cookie 落到浏览器（同源 Cookie → 之后 fnapi 自动附带 → probe_session 通过）。
//
// 上游协议（照桌面 lib.rs:454 request_login_token 逐字段一致）：
//   POST /v/api/v1/login
//   body {app_name:"trimemedia-web", username, password 明文}
//   [lc-1876] 官方客户端至今仍是 v1 明文；v2+SHA256 一律 -15（实测血案，勿改）。
//
// 响应：上游 JSON 原样透传（code/data/错误码 -15 等由前端展示）；**上游 Set-Cookie
// 剥 Secure/Domain 后回写浏览器**（lc-2055 同语义：http 源上浏览器不存不发 Secure Cookie）。
//
// 节流（桌面 lc-2121 同款语义）：同一 服务器+账号 在密码失败后 30 秒内不放行第二次
// 尝试（同凭据），避免把飞牛「按账号失败计数」打满触发临时封禁；改密码立即放行。
package bridge

import (
	"encoding/json"
	"io"
	"log"
	"net/http"
	"strings"
	"sync"
	"time"
)

const loginCooldownSecs = 30

// serverFnTokenSetting 服务端 fnapi token 的 config 存储键（v1 login 的 data.token；
// 单用户场景，重启不丢；失效由前端 auth-expired → 重新登录覆盖）。
const serverFnTokenSetting = "webapp_fn_token"

// serverFnToken 当前服务端持有的 fnapi token（空=未登录）。
func (b *Bridge) serverFnToken() string {
	return getSetting(b.cfg, serverFnTokenSetting)
}

type loginFailEntry struct {
	until  time.Time
	fp     string // 密码指纹（md5hex）：改密码立即放行
}

var (
	loginFailMu    sync.Mutex
	loginFailUntil = map[string]loginFailEntry{}
)

// handleWebappLogin POST {username, password} → 透传上游 JSON + 会话 Cookie 落浏览器。
func (b *Bridge) handleWebappLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var body struct {
		Username string `json:"username"`
		Password string `json:"password"`
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 64<<10))
	if err != nil || json.Unmarshal(raw, &body) != nil {
		writeErr(w, http.StatusBadRequest, "bad body")
		return
	}
	username := strings.TrimSpace(body.Username)
	if username == "" || body.Password == "" {
		writeErr(w, http.StatusBadRequest, "请填写账号与密码")
		return
	}

	// 节流闸门（内存态；重启清零无害——封禁计数在飞牛侧，我们只负责劝阻连点）
	fp := md5hex(body.Password)
	key := b.effectiveUpstream() + "|" + username
	loginFailMu.Lock()
	if e, ok := loginFailUntil[key]; ok && time.Now().Before(e.until) {
		wait := int(time.Until(e.until).Seconds() + 0.9)
		loginFailMu.Unlock()
		if e.fp == fp {
			writeErr(w, http.StatusTooManyRequests, "刚才用同一份密码登录失败过，请先核对密码再试；为避免触发飞牛账号临时封禁，请等待 "+itoa(wait)+" 秒后再试一次（不要连续点击）。")
			return
		}
		// 改了密码：立即放行并清掉记录（桌面 lc-2121 同语义）
		loginFailMu.Lock()
		delete(loginFailUntil, key)
		loginFailMu.Unlock()
	} else {
		loginFailMu.Unlock()
	}

	payload, _ := json.Marshal(map[string]any{
		"app_name": "trimemedia-web",
		"username": username,
		"password": body.Password,
	})
	req, err := http.NewRequest(http.MethodPost, b.effectiveUpstream()+"/v/api/v1/login", strings.NewReader(string(payload)))
	if err != nil {
		writeErr(w, http.StatusBadGateway, "build request: "+err.Error())
		return
	}
	req.Header.Set("Authx", genAuthx("/v/api/v1/login", string(payload)))
	req.Header.Set("Content-Type", "application/json")
	// [访问码] 保留浏览器原始 Host（上游按 Web 主机校验解锁 Cookie，同 makeProxy / callFnOSJSON）
	req.Host = r.Host

	resp, err := b.client.Do(req)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接飞牛服务："+err.Error())
		return
	}
	defer resp.Body.Close()

	data, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var out map[string]any
	_ = json.Unmarshal(data, &out)

	// 密码失败（code=-15/-1 等）记冷却；成功清零 + 服务端收下 token
	if code, ok := out["code"].(float64); ok && code != 0 {
		loginFailMu.Lock()
		loginFailUntil[key] = loginFailEntry{until: time.Now().Add(loginCooldownSecs * time.Second), fp: fp}
		loginFailMu.Unlock()
	} else if c, ok := out["code"].(float64); ok && c == 0 {
		loginFailMu.Lock()
		delete(loginFailUntil, key)
		loginFailMu.Unlock()
		// [lc-2513] token 存服务端（config 持久化）：之后所有 fnapi 调用由 Go 桥以
		// 桌面同款头（Authorization+Cookie 双带）代发，浏览器无需任何 Cookie。
		if dataObj, ok := out["data"].(map[string]any); ok {
			if tok, ok := dataObj["token"].(string); ok && tok != "" {
				_ = b.cfg.SetSetting(serverFnTokenSetting, tok)
				log.Printf("[webapp-login] fnapi token 已存服务端（len=%d）", len(tok))
			}
		}
	}

	// 会话 Cookie 剥 Secure/Domain 落浏览器（host-only，http 源可存；lc-2055 同语义）
	for _, sc := range resp.Cookies() {
		sc.Secure = false
		sc.Domain = ""
		http.SetCookie(w, sc)
		log.Printf("[webapp-login] cookie %s 落浏览器（session=%v）", sc.Name, sc.Value != "")
	}

	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}

func itoa(n int) string {
	if n == 0 {
		return "0"
	}
	var buf [20]byte
	i := len(buf)
	for n > 0 {
		i--
		buf[i] = byte('0' + n%10)
		n /= 10
	}
	return string(buf[i:])
}
