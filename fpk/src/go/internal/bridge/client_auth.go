// Package bridge —— client_auth.go：AniBox NAS 增强服务授权码体系（借鉴飞鲸 FNK2 协议）。
//
// 定位：
//   AniBox FPK 运行在用户飞牛 NAS 上，对外暴露 `/api/v1/**` 增强能力（NAS 本地智能片头片尾分析、
//   内置多平台弹幕引擎等）给 AniBox 桌面端 / 手机端连接使用。
//
// 协议设计（纯 Go 标准库，零外部依赖）：
//   1. 授权码格式：`ABK1_<base64url_no_pad(32字节随机密钥)>`
//   2. 派生密钥：
//        keyIdHex = hex(sha256(fullCode))
//        signKey  = HKDF-SHA256(secret, salt="anibox", info="anibox_sign_v1", len=32)
//   3. 请求签名头：
//        X-Anibox-Auth: keyid=<keyIdHex>&ts=<unixMs>&nonce=<hex>&sig=<hmacSha256Hex>
//        X-Anibox-Instance-Id: <instanceId>
//      签名原文：
//        ABK1_<METHOD>_<PATH>_<ts>_<nonce>_<dataMd5>_<instanceId>
//      其中 dataMd5：有请求体时为 md5(rawBody)；否则为排序后的 query "k1=v1&k2=v2" 的 md5（无 query 为 md5("")）。
//   4. 防重放：时间戳允许 ±5 分钟漂移，nonce 10 分钟内禁止复用。
//   5. 兼容模式：对于只支持简单鉴权的客户端（如直接配置 danmu_api 地址），允许通过
//      `Authorization: Bearer <ABK1_...>` 或 query `?token=<ABK1_...>` 校验通过。
package bridge

import (
	"bytes"
	"crypto/hmac"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

const (
	abkPrefix       = "ABK1_"
	abkHKDFSalt     = "anibox"
	abkSignKeyInfo  = "anibox_sign_v1"
	abkSkewWindow   = 5 * time.Minute
	abkNonceTTL     = 10 * time.Minute
	abkSettingCode  = "client_auth_code"
	abkSettingOn    = "client_auth_enabled"
	abkInstancesFn  = "client_instances.json"
	abkMaxInstances = 64
)

// ClientInstance 记录一个已通过授权码激活的外部客户端（桌面端/手机端）。
type ClientInstance struct {
	InstanceID    string `json:"instanceId"`
	InstanceLabel string `json:"instanceLabel"`
	ClientVersion string `json:"clientVersion"`
	Platform      string `json:"platform"`
	FirstSeenAt   int64  `json:"firstSeenAt"`
	LastSeenAt    int64  `json:"lastSeenAt"`
	LastIP        string `json:"lastIp"`
	Revoked       bool   `json:"revoked"`
}

// clientAuthManager 维护授权码防重放缓存与已激活设备列表。
type clientAuthManager struct {
	mu        sync.Mutex
	nonces    map[string]time.Time
	instances map[string]*ClientInstance
	loaded    bool
}

func newClientAuthManager() *clientAuthManager {
	return &clientAuthManager{
		nonces:    make(map[string]time.Time),
		instances: make(map[string]*ClientInstance),
	}
}

// ParseABK1 解析 ABK1_ 授权码，返回原始 32 字节 secret、keyIdHex 与派生 signKey。
func ParseABK1(code string) (secret []byte, keyIDHex string, signKey []byte, err error) {
	code = strings.TrimSpace(code)
	if !strings.HasPrefix(code, abkPrefix) {
		return nil, "", nil, errors.New("授权码格式无效（应以 ABK1_ 开头）")
	}
	raw, decErr := base64.RawURLEncoding.DecodeString(strings.TrimPrefix(code, abkPrefix))
	if decErr != nil || len(raw) != 32 {
		return nil, "", nil, errors.New("授权码载荷无效")
	}
	sum := sha256.Sum256([]byte(code))
	keyIDHex = hex.EncodeToString(sum[:])
	signKey = hkdfSHA256(raw, []byte(abkHKDFSalt), []byte(abkSignKeyInfo), 32)
	return raw, keyIDHex, signKey, nil
}

// GenerateABK1 生成一个新的 32 字节随机 ABK1_ 授权码。
func GenerateABK1() (string, error) {
	buf := make([]byte, 32)
	if _, err := rand.Read(buf); err != nil {
		return "", err
	}
	return abkPrefix + base64.RawURLEncoding.EncodeToString(buf), nil
}

// hkdfSHA256 标准 RFC 5869 HKDF-SHA256（纯标准库，支持 length <= 32*255）。
func hkdfSHA256(ikm, salt, info []byte, length int) []byte {
	if len(salt) == 0 {
		salt = make([]byte, sha256.Size)
	}
	prkMac := hmac.New(sha256.New, salt)
	prkMac.Write(ikm)
	prk := prkMac.Sum(nil)

	out := make([]byte, 0, length)
	var prev []byte
	for counter := byte(1); len(out) < length; counter++ {
		m := hmac.New(sha256.New, prk)
		m.Write(prev)
		m.Write(info)
		m.Write([]byte{counter})
		prev = m.Sum(nil)
		out = append(out, prev...)
	}
	return out[:length]
}

// BuildABK1DataMD5 计算请求体或排序后 query 的 MD5（与飞鲸 Fnauth 语义一致）。
func BuildABK1DataMD5(query url.Values, body []byte) string {
	if len(body) > 0 {
		sum := md5.Sum(body)
		return hex.EncodeToString(sum[:])
	}
	if len(query) > 0 {
		keys := make([]string, 0, len(query))
		for k := range query {
			keys = append(keys, k)
		}
		sort.Strings(keys)
		parts := make([]string, 0, len(keys))
		for _, k := range keys {
			parts = append(parts, k+"="+query.Get(k))
		}
		sum := md5.Sum([]byte(strings.Join(parts, "&")))
		return hex.EncodeToString(sum[:])
	}
	sum := md5.Sum(nil)
	return hex.EncodeToString(sum[:])
}

// SignABK1 计算客户端请求签名头 X-Anibox-Auth（供服务端校验与单测/SDK 复用）。
func SignABK1(fullCode, method, reqPath, instanceID, ts, nonce string, query url.Values, body []byte) (header string, sig string, err error) {
	_, keyIDHex, signKey, err := ParseABK1(fullCode)
	if err != nil {
		return "", "", err
	}
	dataMD5 := BuildABK1DataMD5(query, body)
	msg := strings.Join([]string{
		"ABK1",
		strings.ToUpper(strings.TrimSpace(method)),
		reqPath,
		ts,
		nonce,
		dataMD5,
		instanceID,
	}, "_")
	m := hmac.New(sha256.New, signKey)
	m.Write([]byte(msg))
	sig = hex.EncodeToString(m.Sum(nil))
	header = fmt.Sprintf("keyid=%s&ts=%s&nonce=%s&sig=%s", keyIDHex, ts, nonce, sig)
	return header, sig, nil
}

// ensureClientAuthCode 确保 config.json 中存在有效授权码；首次自动生成并落盘。
func (b *Bridge) ensureClientAuthCode() string {
	if b == nil || b.cfg == nil {
		return ""
	}
	if cur, ok := b.cfg.GetSetting(abkSettingCode); ok && strings.HasPrefix(strings.TrimSpace(cur), abkPrefix) {
		return strings.TrimSpace(cur)
	}
	code, err := GenerateABK1()
	if err != nil {
		return ""
	}
	_ = b.cfg.SetSetting(abkSettingCode, code)
	if _, ok := b.cfg.GetSetting(abkSettingOn); !ok {
		_ = b.cfg.SetSetting(abkSettingOn, "1")
	}
	return code
}

func (b *Bridge) clientAuthEnabled() bool {
	if b == nil || b.cfg == nil {
		return false
	}
	v, ok := b.cfg.GetSetting(abkSettingOn)
	if !ok {
		return true // 默认开启，方便桌面端/手机端拿到授权码直接连接
	}
	s := strings.ToLower(strings.TrimSpace(v))
	return s == "1" || s == "true" || s == "yes"
}

func (b *Bridge) clientInstancesPath() string {
	if strings.TrimSpace(b.varDir) == "" {
		return ""
	}
	return filepath.Join(b.varDir, abkInstancesFn)
}

func (b *Bridge) loadInstancesLocked() {
	if b.clientAuth.loaded {
		return
	}
	b.clientAuth.loaded = true
	p := b.clientInstancesPath()
	if p == "" {
		return
	}
	raw, err := os.ReadFile(p)
	if err != nil || len(raw) == 0 {
		return
	}
	var list []*ClientInstance
	if err := json.Unmarshal(raw, &list); err != nil {
		return
	}
	for _, it := range list {
		if it != nil && strings.TrimSpace(it.InstanceID) != "" {
			b.clientAuth.instances[it.InstanceID] = it
		}
	}
}

func (b *Bridge) saveInstancesLocked() {
	p := b.clientInstancesPath()
	if p == "" {
		return
	}
	list := make([]*ClientInstance, 0, len(b.clientAuth.instances))
	for _, it := range b.clientAuth.instances {
		list = append(list, it)
	}
	sort.Slice(list, func(i, j int) bool {
		return list[i].LastSeenAt > list[j].LastSeenAt
	})
	if len(list) > abkMaxInstances {
		list = list[:abkMaxInstances]
	}
	if data, err := json.MarshalIndent(list, "", "  "); err == nil {
		_ = os.WriteFile(p, data, 0o600)
	}
}

// verifyExternalClientAuth 校验外部客户端（桌面端/手机端）对 /api/v1/** 的授权码请求。
// 返回校验通过后的 instanceId；失败时直接写入标准 JSON 错误并返回 ok=false。
func (b *Bridge) verifyExternalClientAuth(w http.ResponseWriter, r *http.Request, allowBearer bool) (string, []byte, bool) {
	if !b.clientAuthEnabled() {
		writeClientAPIError(w, http.StatusForbidden, 4109, "NAS 外部授权服务未开启，请在 AniBox Web 设置页启用")
		return "", nil, false
	}
	code := b.ensureClientAuthCode()
	_, expectKeyID, signKey, err := ParseABK1(code)
	if err != nil {
		writeClientAPIError(w, http.StatusInternalServerError, 5000, "服务端授权码异常")
		return "", nil, false
	}

	// 预先读取请求体（上限 4MB），并在校验通过后回填给下游 handler
	var bodyBytes []byte
	if r.Body != nil {
		bodyBytes, err = io.ReadAll(io.LimitReader(r.Body, 4*1024*1024))
		if err != nil {
			writeClientAPIError(w, http.StatusBadRequest, 4000, "读取请求体失败")
			return "", nil, false
		}
		r.Body = io.NopCloser(bytes.NewReader(bodyBytes))
	}

	instanceID := strings.TrimSpace(r.Header.Get("X-Anibox-Instance-Id"))

	// 1) 优先校验标准 HMAC-SHA256 签名头 X-Anibox-Auth
	authHeader := strings.TrimSpace(r.Header.Get("X-Anibox-Auth"))
	if authHeader != "" {
		if instanceID == "" {
			writeClientAPIError(w, http.StatusUnauthorized, 4101, "缺少 X-Anibox-Instance-Id 请求头")
			return "", nil, false
		}
		vals, parseErr := url.ParseQuery(authHeader)
		if parseErr != nil {
			writeClientAPIError(w, http.StatusUnauthorized, 4102, "X-Anibox-Auth 格式无效")
			return "", nil, false
		}
		keyID := strings.TrimSpace(vals.Get("keyid"))
		tsStr := strings.TrimSpace(vals.Get("ts"))
		nonce := strings.TrimSpace(vals.Get("nonce"))
		sig := strings.ToLower(strings.TrimSpace(vals.Get("sig")))
		if keyID == "" || tsStr == "" || nonce == "" || sig == "" {
			writeClientAPIError(w, http.StatusUnauthorized, 4102, "X-Anibox-Auth 缺少必要字段")
			return "", nil, false
		}
		if subtle.ConstantTimeCompare([]byte(keyID), []byte(expectKeyID)) != 1 {
			writeClientAPIError(w, http.StatusUnauthorized, 4103, "授权码无效或已重置")
			return "", nil, false
		}
		tsMs, tsErr := strconv.ParseInt(tsStr, 10, 64)
		if tsErr != nil {
			writeClientAPIError(w, http.StatusUnauthorized, 4104, "时间戳格式无效")
			return "", nil, false
		}
		nowMs := time.Now().UnixMilli()
		if math.Abs(float64(nowMs-tsMs)) > float64(abkSkewWindow.Milliseconds()) {
			writeClientAPIError(w, http.StatusUnauthorized, 4104, "请求时间偏差过大，请检查设备时间")
			return "", nil, false
		}

		// 计算期望签名
		dataMD5 := BuildABK1DataMD5(r.URL.Query(), bodyBytes)
		msg := strings.Join([]string{
			"ABK1",
			strings.ToUpper(r.Method),
			r.URL.Path,
			tsStr,
			nonce,
			dataMD5,
			instanceID,
		}, "_")
		m := hmac.New(sha256.New, signKey)
		m.Write([]byte(msg))
		expectSig := hex.EncodeToString(m.Sum(nil))
		if subtle.ConstantTimeCompare([]byte(sig), []byte(expectSig)) != 1 {
			writeClientAPIError(w, http.StatusUnauthorized, 4105, "请求签名校验失败")
			return "", nil, false
		}

		// 防重放 + 吊销校验
		b.clientAuth.mu.Lock()
		b.loadInstancesLocked()
		now := time.Now()
		for k, exp := range b.clientAuth.nonces {
			if now.After(exp) {
				delete(b.clientAuth.nonces, k)
			}
		}
		nonceKey := instanceID + ":" + nonce
		if _, dup := b.clientAuth.nonces[nonceKey]; dup {
			b.clientAuth.mu.Unlock()
			writeClientAPIError(w, http.StatusUnauthorized, 4106, "检测到重放请求")
			return "", nil, false
		}
		b.clientAuth.nonces[nonceKey] = now.Add(abkNonceTTL)
		if inst, exists := b.clientAuth.instances[instanceID]; exists {
			if inst.Revoked {
				b.clientAuth.mu.Unlock()
				writeClientAPIError(w, http.StatusForbidden, 4107, "该设备授权已被吊销")
				return "", nil, false
			}
			inst.LastSeenAt = now.UnixMilli()
			inst.LastIP = clientRemoteIP(r)
		}
		b.clientAuth.mu.Unlock()
		return instanceID, bodyBytes, true
	}

	// 2) 可选兼容：Bearer / query token（供仅支持静态 URL 的客户端访问弹幕接口）
	if allowBearer {
		bearer := ""
		if h := strings.TrimSpace(r.Header.Get("Authorization")); strings.HasPrefix(strings.ToLower(h), "bearer ") {
			bearer = strings.TrimSpace(h[7:])
		} else if q := strings.TrimSpace(r.URL.Query().Get("token")); q != "" {
			bearer = q
		}
		if bearer != "" && subtle.ConstantTimeCompare([]byte(bearer), []byte(code)) == 1 {
			if instanceID == "" {
				instanceID = "bearer-" + clientRemoteIP(r)
			}
			return instanceID, bodyBytes, true
		}
	}

	writeClientAPIError(w, http.StatusUnauthorized, 4101, "未提供有效授权码或签名")
	return "", nil, false
}

func clientRemoteIP(r *http.Request) string {
	if xff := strings.TrimSpace(r.Header.Get("X-Forwarded-For")); xff != "" {
		if idx := strings.IndexByte(xff, ','); idx > 0 {
			return strings.TrimSpace(xff[:idx])
		}
		return xff
	}
	host := strings.TrimSpace(r.RemoteAddr)
	if idx := strings.LastIndexByte(host, ':'); idx > 0 {
		return host[:idx]
	}
	return host
}

func writeClientAPIJSON(w http.ResponseWriter, data any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(http.StatusOK)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"code": 0,
		"msg":  "ok",
		"data": data,
	})
}

func writeClientAPIError(w http.ResponseWriter, status int, code int, msg string) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]any{
		"code": code,
		"msg":  msg,
	})
}

// ───────────────────────── 对外 /api/v1/** 服务端接口 ─────────────────────────

// ExternalAPIHandler 处理外部客户端（桌面端/手机端）通过授权码访问的 /api/v1/** 路由。
func (b *Bridge) ExternalAPIHandler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/api/v1/server/version", b.handleV1ServerVersion)
	mux.HandleFunc("/api/v1/client/activate", b.handleV1ClientActivate)
	mux.HandleFunc("/api/v1/client/me", b.handleV1ClientMe)
	// 智能片头片尾分析（由 smart_skip_nas.go / smart_skip_local.go 实现）
	mux.HandleFunc("/api/v1/analysis/analyze", b.handleV1Analyze)
	mux.HandleFunc("/api/v1/analysis/status", b.handleV1AnalysisStatus)
	mux.HandleFunc("/api/v1/analysis/segments", b.handleV1AnalysisSegments)
	mux.HandleFunc("/api/v1/analysis/smart-skip-config", b.handleV1SmartSkipConfig)
	mux.HandleFunc("/api/v1/analysis/list", b.handleV1AnalysisList)
	mux.HandleFunc("/api/v1/analysis/scan-local", b.handleV1AnalysisScanLocal)
	mux.HandleFunc("/api/v1/analysis/analyze-season", b.handleV1AnalysisAnalyzeSeason)
	mux.HandleFunc("/api/v1/analysis/segment/update", b.handleV1AnalysisUpdateSegment)
	mux.HandleFunc("/api/v1/analysis/delete", b.handleV1AnalysisDelete)
	mux.HandleFunc("/api/v1/analysis/clear", b.handleV1AnalysisClear)
	// 内置 danmu_api 代理（由 danmu_builtin.go 实现）
	mux.HandleFunc("/api/v1/danmu/", b.handleV1DanmuProxy)
	// 内置 IPTV 直播源引擎跨端接口（由 iptv_engine_http.go 实现）
	mux.HandleFunc("/api/v1/iptv/", b.handleV1IptvProxy)
	// 内置红果短剧引擎跨端接口（由 duanju_builtin.go 实现）
	mux.HandleFunc("/api/v1/duanju/", b.handleV1DuanjuProxy)
	mux.HandleFunc("/api/v1/duanju", b.handleV1DuanjuProxy)
	// 在线音乐源跨端接口（由 music_online.go 实现）
	mux.HandleFunc("/api/v1/music-online/", b.handleV1MusicOnline)
	mux.HandleFunc("/api/v1/music-online", b.handleV1MusicOnline)
	return mux
}

func (b *Bridge) handleV1ServerVersion(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET")
		return
	}
	if _, _, ok := b.verifyExternalClientAuth(w, r, true); !ok {
		return
	}
	danmuSt := b.BuiltinDanmuStatus()
	iptvSt := b.BuiltinIptvStatusSnapshot()
	duanjuSt := b.BuiltinDuanjuStatusSnapshot()
	musicCfg := b.MusicOnlineConfigSnapshot()
	writeClientAPIJSON(w, map[string]any{
		"server":              "AniBox-NAS",
		"version":             b.version,
		"protocol":            "ABK1",
		"ffmpeg":              findFfmpegBinary() != "",
		"smartSkip":           true,
		"danmuApi":            danmuSt.Running,
		"iptv":                iptvSt.Running,
		"iptvVersion":         iptvSt.Version,
		"iptvEndpoint":        "/iptv/interface.m3u",
		"iptvEpgEndpoint":     "/iptv/playback.xml",
		"duanju":              duanjuSt.Running,
		"duanjuEnabled":       duanjuSt.Enabled,
		"duanjuVersion":       duanjuSt.Version,
		"duanjuEndpoint":      "/api/v1/duanju",
		"musicOnline":         musicCfg.Enabled,
		"musicOnlineProvider": musicCfg.Provider,
		"musicOnlineSource":   musicCfg.Source,
		"musicOnlineEndpoint": "/api/v1/music-online",
		"serverTime":          time.Now().UnixMilli(),
	})
}

func (b *Bridge) handleV1ClientActivate(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 POST")
		return
	}
	instanceID, body, ok := b.verifyExternalClientAuth(w, r, false)
	if !ok {
		return
	}
	var req struct {
		InstanceID    string `json:"instanceId"`
		InstanceLabel string `json:"instanceLabel"`
		ClientVersion string `json:"clientVersion"`
		Platform      string `json:"platform"`
	}
	_ = json.Unmarshal(body, &req)
	if strings.TrimSpace(req.InstanceID) != "" {
		instanceID = strings.TrimSpace(req.InstanceID)
	}
	now := time.Now().UnixMilli()
	ip := clientRemoteIP(r)

	b.clientAuth.mu.Lock()
	b.loadInstancesLocked()
	inst, exists := b.clientAuth.instances[instanceID]
	if !exists {
		inst = &ClientInstance{
			InstanceID:  instanceID,
			FirstSeenAt: now,
		}
		b.clientAuth.instances[instanceID] = inst
	}
	if inst.Revoked {
		b.clientAuth.mu.Unlock()
		writeClientAPIError(w, http.StatusForbidden, 4107, "该设备授权已被吊销")
		return
	}
	if s := strings.TrimSpace(req.InstanceLabel); s != "" {
		inst.InstanceLabel = s
	}
	if s := strings.TrimSpace(req.ClientVersion); s != "" {
		inst.ClientVersion = s
	}
	if s := strings.TrimSpace(req.Platform); s != "" {
		inst.Platform = s
	}
	inst.LastSeenAt = now
	inst.LastIP = ip
	b.saveInstancesLocked()
	cp := *inst
	b.clientAuth.mu.Unlock()

	writeClientAPIJSON(w, map[string]any{
		"activated":     true,
		"serverVersion": b.version,
		"instance":      cp,
	})
}

func (b *Bridge) handleV1ClientMe(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		writeClientAPIError(w, http.StatusMethodNotAllowed, 4005, "仅支持 GET")
		return
	}
	instanceID, _, ok := b.verifyExternalClientAuth(w, r, true)
	if !ok {
		return
	}
	b.clientAuth.mu.Lock()
	b.loadInstancesLocked()
	var inst *ClientInstance
	if cur, exists := b.clientAuth.instances[instanceID]; exists {
		cp := *cur
		inst = &cp
	}
	b.clientAuth.mu.Unlock()

	writeClientAPIJSON(w, map[string]any{
		"instanceId":    instanceID,
		"activated":     inst != nil && !inst.Revoked,
		"instance":      inst,
		"serverVersion": b.version,
	})
}

// ───────────────────────── Web 管理端接口（/app/anibox/api/bridge/client-auth/*） ─────────────────────────

func (b *Bridge) MountClientAuth(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/client-auth/status", b.handleWebClientAuthStatus)
	mux.HandleFunc("/app/anibox/api/bridge/client-auth/regenerate", b.handleWebClientAuthRegenerate)
	mux.HandleFunc("/app/anibox/api/bridge/client-auth/toggle", b.handleWebClientAuthToggle)
	mux.HandleFunc("/app/anibox/api/bridge/client-auth/revoke-instance", b.handleWebClientAuthRevoke)
}

func (b *Bridge) handleWebClientAuthStatus(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	code := b.ensureClientAuthCode()
	b.clientAuth.mu.Lock()
	b.loadInstancesLocked()
	list := make([]ClientInstance, 0, len(b.clientAuth.instances))
	for _, it := range b.clientAuth.instances {
		list = append(list, *it)
	}
	b.clientAuth.mu.Unlock()
	sort.Slice(list, func(i, j int) bool {
		return list[i].LastSeenAt > list[j].LastSeenAt
	})

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"enabled":   b.clientAuthEnabled(),
		"authCode":  code,
		"protocol":  "ABK1",
		"instances": list,
	})
}

func (b *Bridge) handleWebClientAuthRegenerate(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	code, err := GenerateABK1()
	if err != nil {
		writeErr(w, http.StatusInternalServerError, "生成授权码失败: "+err.Error())
		return
	}
	_ = b.cfg.SetSetting(abkSettingCode, code)
	b.clientAuth.mu.Lock()
	b.loadInstancesLocked()
	b.clientAuth.nonces = make(map[string]time.Time)
	// 重置授权码后清空旧设备激活态，需要用新码重新激活
	b.clientAuth.instances = make(map[string]*ClientInstance)
	b.saveInstancesLocked()
	b.clientAuth.mu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"authCode": code,
	})
}

func (b *Bridge) handleWebClientAuthToggle(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		Enabled bool `json:"enabled"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	val := "0"
	if body.Enabled {
		val = "1"
	}
	_ = b.cfg.SetSetting(abkSettingOn, val)
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"enabled": body.Enabled,
	})
}

func (b *Bridge) handleWebClientAuthRevoke(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body struct {
		InstanceID string `json:"instanceId"`
		Delete     bool   `json:"delete"`
	}
	if err := json.NewDecoder(io.LimitReader(r.Body, 4096)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json")
		return
	}
	id := strings.TrimSpace(body.InstanceID)
	if id == "" {
		writeErr(w, http.StatusBadRequest, "缺少 instanceId")
		return
	}
	b.clientAuth.mu.Lock()
	b.loadInstancesLocked()
	if body.Delete {
		delete(b.clientAuth.instances, id)
	} else if inst, ok := b.clientAuth.instances[id]; ok {
		inst.Revoked = true
	}
	b.saveInstancesLocked()
	b.clientAuth.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true})
}
