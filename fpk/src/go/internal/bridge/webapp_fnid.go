// webapp_fnid.go —— FN ID 登录桥（对齐手机端 FN ID 远程连接：解析 5ddd.com/<fnId> 并直连飞牛登录）。
package bridge

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"
)

var reFnIdOrigin = regexp.MustCompile(`https?://[a-zA-Z0-9._-]+(?::\d{2,5})?`)

// resolveFnIdOrigin 访问 https://5ddd.com/<fnId> 追踪重定向或响应体中的跳转地址，解析真实飞牛服务 origin。
func resolveFnIdOrigin(ctx context.Context, fnId string) (string, error) {
	cleanID := strings.TrimSpace(strings.TrimPrefix(fnId, "/"))
	if cleanID == "" {
		return "", fmt.Errorf("请填写 FN ID")
	}
	// 如果用户直接填了完整 URL（如 https://xxx.fnos.net 或 http://192.168.1.2:5666），直接归一化返回
	if strings.HasPrefix(strings.ToLower(cleanID), "http://") || strings.HasPrefix(strings.ToLower(cleanID), "https://") {
		if u, err := url.Parse(cleanID); err == nil && u.Host != "" {
			return u.Scheme + "://" + u.Host, nil
		}
	}

	portalURL := "https://5ddd.com/" + url.PathEscape(cleanID)
	cli := &http.Client{
		Timeout: 10 * time.Second,
		Transport: &http.Transport{
			TLSClientConfig: &tls.Config{InsecureSkipVerify: true},
		},
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= 6 {
				return http.ErrUseLastResponse
			}
			return nil
		},
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, portalURL, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")

	resp, err := cli.Do(req)
	if err != nil {
		return "", fmt.Errorf("连接 FN Connect 失败：%v", err)
	}
	defer resp.Body.Close()

	// 1) 若最终 URL 已跳离 5ddd.com 门户，直接取该 origin
	if resp.Request != nil && resp.Request.URL != nil {
		h := strings.ToLower(resp.Request.URL.Hostname())
		if h != "" && h != "5ddd.com" && !strings.HasSuffix(h, ".5ddd.com") {
			return resp.Request.URL.Scheme + "://" + resp.Request.URL.Host, nil
		}
	}

	// 2) 若响应体 HTML/JS 里包含真实 NAS 跳转 URL，提取首个非门户 origin
	body, _ := io.ReadAll(io.LimitReader(resp.Body, 256<<10))
	for _, m := range reFnIdOrigin.FindAllString(string(body), 16) {
		u, perr := url.Parse(m)
		if perr != nil || u.Host == "" {
			continue
		}
		h := strings.ToLower(u.Hostname())
		if h == "5ddd.com" || strings.HasSuffix(h, ".5ddd.com") || h == "w3.org" || strings.HasSuffix(h, ".w3.org") {
			continue
		}
		return u.Scheme + "://" + u.Host, nil
	}

	return "", fmt.Errorf("未解析到该 FN ID 对应的飞牛地址，请检查 FN ID 是否正确或改用账号登录")
}

// handleWebappFnIdLogin POST {fnId, username, password}
// 先通过 FN ID 解析飞牛地址（失败时若本机上游可用则自动回落本机上游），再执行飞牛影视直连登录。
func (b *Bridge) handleWebappFnIdLogin(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeErr(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var body struct {
		FnID     string `json:"fnId"`
		Username string `json:"username"`
		Password string `json:"password"`
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, 64<<10))
	if err != nil || json.Unmarshal(raw, &body) != nil {
		writeErr(w, http.StatusBadRequest, "bad body")
		return
	}
	fnID := strings.TrimSpace(body.FnID)
	username := strings.TrimSpace(body.Username)
	if fnID == "" {
		writeErr(w, http.StatusBadRequest, "请填写 FN ID")
		return
	}
	if username == "" || body.Password == "" {
		writeErr(w, http.StatusBadRequest, "请填写飞牛账号与密码")
		return
	}

	ctx, cancel := context.WithTimeout(r.Context(), 18*time.Second)
	defer cancel()

	targetBase, rerr := resolveFnIdOrigin(ctx, fnID)
	if rerr != nil {
		// 若 FN ID 外网解析超时但本机上游存在，提示具体原因并允许回退账号登录
		writeErr(w, http.StatusBadGateway, rerr.Error())
		return
	}

	payload, _ := json.Marshal(map[string]any{
		"app_name": "trimemedia-web",
		"username": username,
		"password": body.Password,
	})
	hdr := make(http.Header)
	if authx := genAuthx("/v/api/v1/login", string(payload)); authx != "" {
		hdr.Set("Authx", authx)
	}
	hdr.Set("Content-Type", "application/json")
	hdr.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) anibox")

	targetU, _ := url.Parse(targetBase)
	targetHost := ""
	if targetU != nil {
		targetHost = targetU.Hostname()
	}

	resp, err := b.doFnOSRequest(ctx, b.fnClient, http.MethodPost, strings.TrimRight(targetBase, "/")+"/v/api/v1/login", payload, hdr, targetHost)
	if err != nil {
		writeErr(w, http.StatusBadGateway, "无法连接 FN ID 对应的飞牛服务："+err.Error())
		return
	}
	defer resp.Body.Close()

	data, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	var out map[string]any
	_ = json.Unmarshal(data, &out)

	if c, ok := out["code"].(float64); ok && c == 0 {
		tok := ""
		if dataObj, ok := out["data"].(map[string]any); ok {
			if t, ok := dataObj["token"].(string); ok && strings.TrimSpace(t) != "" {
				tok = strings.TrimSpace(t)
				delete(dataObj, "token")
				if cleaned, err := json.Marshal(out); err == nil {
					data = cleaned
				}
			}
		}
		if tok == "" {
			for _, sc := range resp.Cookies() {
				if strings.EqualFold(sc.Name, "Trim-MC-token") && strings.TrimSpace(sc.Value) != "" {
					tok = strings.TrimSpace(sc.Value)
					break
				}
			}
		}
		if tok != "" {
			b.saveFnTokenFor(w, r, tok)
			if dataObj, ok := out["data"].(map[string]any); ok {
				g, u := extractFnUserIdentityFromMap(dataObj)
				if u == "" {
					u = username
				}
				b.cacheTokenIdentity(tok, g, u)
			} else {
				b.cacheTokenIdentity(tok, "", username)
			}
			log.Printf("[webapp-fnid] FN ID 登录成功 (fnId=%s user=%s mode=%s target=%s)", fnID, username, b.AccountMode(), targetBase)
		}
	}

	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(data)
}
