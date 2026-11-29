// tcpauth.go —— [lc-2519] TCP 入口强制鉴权（飞牛上架安全合规）。
//
// 合规口径：鉴权优先接入飞牛统一网关（socket 入口，fnOS 网关已校验 NAS 登录态）；
// 端口直连（TCP 全网卡监听）**必须有自己的鉴权，不可免鉴权访问**。
//
// 实现：TCP 入口在 srv 之外再包一层强制闸——
//   · 访问密码门禁已启用（securityEnabled=1 且密码非空）→ 交给 srv 内部的
//     security.Gate（密码页/验证 30 天免输，既有实现）；
//   · 未启用（用户从没设过密码）→ **不再放行**（旧行为=免鉴权裸奔），改为
//     返回「设置访问密码」引导页：设完立即生效，之后走门禁。
// 网关 socket 入口不包这层（fnOS 网关已鉴权，微应用/浏览器走网关域名零摩擦）。
package main

import (
	"crypto/subtle"
	"encoding/json"
	"fmt"
	"io"
	"html"
	"net/http"
	"strings"

	"fntvplus/internal/config"
)

// initPath 设置密码 API（TCP 未设密码时可免闸访问，否则引导页无法提交）。
const tcpInitPath = "/app/fntvplus/api/security/init"

// gatewayEntry [lc-2534] 统一网关入口标记：fnOS 网关转发 = NAS 登录态已校验
// （gateway-registration 官方协议）。注入内部头供 proxy 层识别「网关模式」；
// X-Trim-* 是 fnOS 转发的可信用户 Header，原样透传（probe 据此零二次登录）。
func gatewayEntry(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Header.Set("X-Anibox-Entry", "gateway")
		next.ServeHTTP(w, r)
	})
}

// stripGatewayMark [lc-2534] TCP 入口剥网关标记与 X-Trim-* 头（客户端不可伪造
// 网关可信身份；fnOS 网关只在 socket 入口注入）。
func stripGatewayMark(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Header.Del("X-Anibox-Entry")
		r.Header.Del("X-Trim-Userid")
		r.Header.Del("X-Trim-Isadmin")
		r.Header.Del("X-Trim-Username")
		next.ServeHTTP(w, r)
	})
}

// tcpAuthGate TCP 入口的强制鉴权闸。
func tcpAuthGate(next http.Handler, cfg *config.Config) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// 设置密码 API：未设密码时唯一放行路径（防引导页死循环）
		if r.URL.Path == tcpInitPath {
			handleSecurityInit(w, r, cfg)
			return
		}
		// 门禁已就绪（启用+密码非空）→ srv 内部 Gate.Wrap 已处理密码页/会话
		if gateReady(cfg) {
			next.ServeHTTP(w, r)
			return
		}
		// 未设密码：HTML 请求给引导页；API 请求给结构化错误
		if wantsHTMLReq(r) {
			_, _ = w.Write([]byte(tcpInitPage))
			return
		}
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.WriteHeader(http.StatusUnauthorized)
		_, _ = w.Write([]byte(`{"ok":false,"error":"需要先设置访问密码（局域网直连强制鉴权）"}`))
	})
}

// gateReady 门禁就绪：securityEnabled=1 且 securityPassword 非空（与 security.Gate 同口径）。
func gateReady(cfg *config.Config) bool {
	if on, _ := cfg.GetSetting("securityEnabled"); on != "1" {
		return false
	}
	pw, _ := cfg.GetSetting("securityPassword")
	return pw != ""
}

func wantsHTMLReq(r *http.Request) bool {
	return !isAPIPath(r.URL.Path)
}

func isAPIPath(p string) bool {
	return len(p) >= 4 && p[:4] == "/api" ||
		len(p) >= 17 && p[:17] == "/app/fntvplus/api"
}

// handleSecurityInit 设置访问密码（一次写入 securityEnabled=1 + 密码）。
func handleSecurityInit(w http.ResponseWriter, r *http.Request, cfg *config.Config) {
	if r.Method != http.MethodPost {
		writeInitErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var pw, pw2 string
	if ct := r.Header.Get("Content-Type"); strings.Contains(ct, "application/json") {
		// [lc-2519b] 引导页 JS 用 JSON 提交（FormData+fetch 在部分 WebView 有兼容性问题，
		// 用户实测「输 6 位密码报至少 4 位」= 表单字段丢失 → pw 为空被长度校验拦截）
		var j struct{ Password, Password2 string }
		_ = json.NewDecoder(io.LimitReader(r.Body, 64<<10)).Decode(&j)
		pw, pw2 = j.Password, j.Password2
	} else {
		if err := r.ParseForm(); err != nil {
			writeInitErr(w, http.StatusBadRequest, "bad form")
			return
		}
		pw = r.FormValue("password")
		pw2 = r.FormValue("password2")
	}
	if len(pw) < 4 {
		// 诊断化文案：带上实际收到的长度（0=字段丢失，一眼区分「没收到」与「太短」）
		writeInitErr(w, http.StatusBadRequest, fmt.Sprintf("密码至少 4 位（当前收到 %d 个字符）", len(pw)))
		return
	}
	if pw2 != "" && subtle.ConstantTimeCompare([]byte(pw), []byte(pw2)) != 1 {
		writeInitErr(w, http.StatusBadRequest, "两次输入不一致")
		return
	}
	if err := cfg.Update(map[string]any{"securityEnabled": "1", "securityPassword": pw}); err != nil {
		writeInitErr(w, http.StatusInternalServerError, "保存失败: "+err.Error())
		return
	}
	// 响应形态与请求解析一致：JSON 提交 → JSON 响应（前端 fetch 判 ok）；
	// form 原生提交（no-JS 兜底）→ HTML 成功页。
	// [lc-2519b] 旧判断用 Accept/X-Requested-With 头——前端 JSON fetch 没设这两个头，
	// 成功时误回 HTML 成功页 → 前端解析不出 ok → 显示「设置失败」（密码实际已写盘）。
	if strings.Contains(r.Header.Get("Content-Type"), "application/json") {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_, _ = w.Write([]byte(`{"ok":true}`))
		return
	}
	_, _ = w.Write([]byte(`<!doctype html><meta charset="utf-8"><meta http-equiv="refresh" content="2;url=/"><body style="font-family:system-ui;text-align:center;padding-top:18vh"><h2>访问密码已设置 ✓</h2><p style="color:#888">2 秒后回到首页…</p></body>`))
}

func writeInitErr(w http.ResponseWriter, status int, msg string) {
	// 简单起见统一 JSON（引导页 JS 负责展示）；无 JS 的表单提交也会看到 JSON 文本
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_, _ = fmt.Fprintf(w, `{"ok":false,"error":"%s"}`, html.EscapeString(msg))
}

// tcpInitPage 首访设置密码引导页（无 JS 依赖的纯表单，fetch 亦可提交）。
const tcpInitPage = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>AniBox · 设置访问密码</title><style>
body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#101014;color:#eee;margin:0;display:flex;align-items:center;justify-content:center;height:100vh}
.card{width:340px;padding:32px 36px;border-radius:16px;background:#17171c;border:1px solid rgba(255,255,255,.08)}
h2{margin:0 0 6px;font-size:17px}p{margin:0 0 18px;font-size:12.5px;line-height:1.7;color:rgba(255,255,255,.62)}
input{width:100%;box-sizing:border-box;margin-bottom:10px;padding:10px 14px;border-radius:10px;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.05);color:#eee;font-size:13.5px;outline:none}
button{width:100%;padding:10px 0;border:none;border-radius:999px;background:#4c7dff;color:#fff;font-size:13.5px;font-weight:600;cursor:pointer}
.err{color:#ff7a7a;font-size:12.5px;min-height:18px;margin:0 0 8px}
</style></head><body><div class="card"><h2>设置访问密码</h2><p>局域网直连入口需要访问密码（安全要求，所有设备共用）。设置后所有入口密码相同；不使用直连入口可忽略本页，通过飞牛桌面图标（统一网关）访问无需密码。</p><div class="err" id="e"></div><form action="/app/fntvplus/api/security/init" method="post" onsubmit="return doInit(event)"><input id="p1" name="password" type="password" placeholder="设置密码（至少 4 位，建议 6 位以上）"><input id="p2" name="password2" type="password" placeholder="确认密码"><button type="submit">保存并进入</button></form></div><script>
async function doInit(ev){ev.preventDefault();var p1=document.getElementById('p1').value,p2=document.getElementById('p2').value;if(!p1||p1.length<4){document.getElementById('e').textContent='密码至少 4 位（当前 '+p1.length+' 位）';return false}if(p2&&p1!==p2){document.getElementById('e').textContent='两次输入不一致';return false}var r=await fetch('/app/fntvplus/api/security/init',{method:'POST',headers:{'Content-Type':'application/json','Accept':'application/json'},body:JSON.stringify({password:p1,password2:p2})});var j=await r.json().catch(function(){return{}});if(j.ok){location.href='/';return false}document.getElementById('e').textContent=(j.error||'设置失败');return false}
</script></body></html>`
