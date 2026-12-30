// trakt_mirror.go —— Trakt API / OAuth 的自建镜像优先与无密钥官方直连封装（对齐桌面端 src-tauri/src/trakt.rs）。
//
// 策略：
//   - 有官方准入密钥（FNTV_BGM_SECRET）：优先走 trakt.690075.xyz → anibox-trakt-mirror.122983191.workers.dev，
//     附带 mirror.ApplyAuth 准入三件套签名；Auth 路由走 /auth/*（对齐 mirrors/trakt-mirror/worker.js）；
//   - 镜像全部不可达 / 5xx / 网关鉴权错，或无密钥（第三方 fork 构建）：跳过自建镜像，直接请求官方
//     https://api.trakt.tv 或 https://auth.trakt.tv。
package bridge

import (
	"io"
	"net/http"
	"strings"
	"time"

	"fntvplus/internal/mirror"
)

func (b *Bridge) traktEndpoints() []string {
	return mirror.ResolveEndpoints("FNTV_TRAKT_ENDPOINT", mirror.DefaultTraktEndpoints)
}

func isTraktMirrorGateError(code int, body []byte) bool {
	s := string(body)
	if code == http.StatusUnauthorized {
		return strings.Contains(s, `"bad_signature"`) ||
			strings.Contains(s, `"bad_app"`) ||
			strings.Contains(s, `"stale_signature"`)
	}
	return code == http.StatusInternalServerError && strings.Contains(s, `"mirror_misconfigured"`)
}

// traktDoRaw 执行一次 Trakt HTTP 请求（镜像优先 + 官方直连降级）。
// isAuth=true 时：镜像路径自动加 /auth 前缀，直连基址走 traktAuth；
// isAuth=false 时：镜像路径保持原样，直连基址走 traktAPI。
func (b *Bridge) traktDoRaw(isAuth bool, method, path, clientID, bearer, bodyStr string) (int, []byte, error) {
	// ① 优先走自建 Trakt 镜像（仅官方构建持有 FNTV_BGM_SECRET 时启用）
	if secret := b.bgmSecret(); secret != "" {
		mirrorPath := path
		if isAuth {
			mirrorPath = "/auth" + path
		}
		hdr := map[string]string{
			"Accept": "application/json",
		}
		if clientID != "" {
			hdr["trakt-api-version"] = "2"
			hdr["trakt-api-key"] = clientID
		}
		if bearer != "" {
			hdr["Authorization"] = "Bearer " + bearer
		}
		resp, err := mirror.Do(mirror.Request{
			Secret:        secret,
			Endpoints:     b.traktEndpoints(),
			Method:        method,
			PathWithQuery: mirrorPath,
			Body:          bodyStr,
			Header:        hdr,
			Client:        b.client,
			Timeout:       20 * time.Second,
		})
		if err == nil && resp != nil {
			return resp.Status, resp.Body, nil
		}
		// 上游 4xx（非镜像门禁错误，如 Trakt 设备码 400 pending / 401 token 过期 / 404）直接原样透传给调用方
		if resp != nil && resp.Status >= 400 && resp.Status < 500 && !isTraktMirrorGateError(resp.Status, resp.Body) {
			return resp.Status, resp.Body, nil
		}
	}

	// ② 降级直连官方域（无密钥的 fork 构建或自建镜像不可用时）
	base := traktAPI
	if isAuth {
		base = traktAuth
	}
	var bodyReader io.Reader
	if bodyStr != "" {
		bodyReader = strings.NewReader(bodyStr)
	}
	req, err := http.NewRequest(method, base+path, bodyReader)
	if err != nil {
		return 0, nil, err
	}
	req.Header.Set("Accept", "application/json")
	req.Header.Set("Content-Type", "application/json")
	if clientID != "" {
		req.Header.Set("trakt-api-version", "2")
		req.Header.Set("trakt-api-key", clientID)
	}
	if bearer != "" {
		req.Header.Set("Authorization", "Bearer "+bearer)
	}
	resp, err := b.client.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	data, err := io.ReadAll(io.LimitReader(resp.Body, 16*1024*1024))
	if err != nil {
		return resp.StatusCode, nil, err
	}
	return resp.StatusCode, data, nil
}
