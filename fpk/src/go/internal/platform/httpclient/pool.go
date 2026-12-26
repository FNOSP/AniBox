// Package httpclient 提供统一的 HTTP Transport 连接池与防 SSRF 的公网客户端工厂。
//
// 设计目标：
//  1. 复用底层 *http.Transport，彻底消除业务热路径每次请求现场构造 Transport 导致的
//     TCP 连接池失效、TIME_WAIT 堆积与连接/协程泄漏。
//  2. 提供按代理地址隔离且有容量上限的 ProxyTransport 池（默认上限 16 个不同代理）。
//  3. 提供在 DialContext 与 CheckRedirect 双层校验全部解析 IP 的公网安全客户端，
//     阻断 SSRF、私网 302 跳转以及 DNS Rebinding 绕过。
package httpclient

import (
	"context"
	"crypto/tls"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync"
	"time"
)

const (
	maxProxyTransports = 16
	defaultDialTimeout = 10 * time.Second
)

var (
	defaultTransport = &http.Transport{
		Proxy:                 http.ProxyFromEnvironment,
		DialContext:           (&net.Dialer{Timeout: defaultDialTimeout, KeepAlive: 30 * time.Second}).DialContext,
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          100,
		MaxIdleConnsPerHost:   24,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}

	directTransport = &http.Transport{
		Proxy:                 nil,
		DialContext:           (&net.Dialer{Timeout: defaultDialTimeout, KeepAlive: 30 * time.Second}).DialContext,
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          100,
		MaxIdleConnsPerHost:   32,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}

	directInsecureTransport = &http.Transport{
		Proxy:                 nil,
		DialContext:           (&net.Dialer{Timeout: defaultDialTimeout, KeepAlive: 30 * time.Second}).DialContext,
		TLSClientConfig:       &tls.Config{InsecureSkipVerify: true},
		MaxIdleConns:          100,
		MaxIdleConnsPerHost:   32,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}

	proxyMu         sync.Mutex
	proxyTransports = map[string]*http.Transport{}
	proxyOrder      []string
)

// DefaultTransport 返回遵循系统代理环境变量的共享 Transport。
func DefaultTransport() *http.Transport {
	return defaultTransport
}

// DefaultClient 返回复用 DefaultTransport 的 http.Client。
func DefaultClient(timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout:   timeout,
		Transport: defaultTransport,
	}
}

// DirectTransport 返回禁用代理的共享直连 Transport（供本机回环 / 内网服务复用）。
func DirectTransport(insecureSkipVerify bool) *http.Transport {
	if insecureSkipVerify {
		return directInsecureTransport
	}
	return directTransport
}

// DirectClient 返回复用直连 Transport 的 http.Client。
func DirectClient(timeout time.Duration, insecureSkipVerify bool) *http.Client {
	return &http.Client{
		Timeout:   timeout,
		Transport: DirectTransport(insecureSkipVerify),
	}
}

// ProxyTransport 按代理 URL 返回可复用的 *http.Transport。
// proxyURL 为空或非法时回退 DefaultTransport。
func ProxyTransport(proxyURL string) *http.Transport {
	key := strings.TrimSpace(proxyURL)
	if key == "" {
		return defaultTransport
	}
	pu, err := url.Parse(key)
	if err != nil || pu.Scheme == "" || pu.Host == "" {
		return defaultTransport
	}

	proxyMu.Lock()
	defer proxyMu.Unlock()
	if tr, ok := proxyTransports[key]; ok {
		return tr
	}
	// 容量封顶：淘汰最早创建的代理池并关闭空闲连接
	if len(proxyOrder) >= maxProxyTransports {
		oldest := proxyOrder[0]
		proxyOrder = proxyOrder[1:]
		if oldTr, ok := proxyTransports[oldest]; ok {
			oldTr.CloseIdleConnections()
			delete(proxyTransports, oldest)
		}
	}
	tr := &http.Transport{
		Proxy:                 http.ProxyURL(pu),
		DialContext:           (&net.Dialer{Timeout: defaultDialTimeout, KeepAlive: 30 * time.Second}).DialContext,
		MaxIdleConns:          64,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
	}
	proxyTransports[key] = tr
	proxyOrder = append(proxyOrder, key)
	return tr
}

// ProxyClient 返回复用指定代理 Transport 的 http.Client。
func ProxyClient(proxyURL string, timeout time.Duration) *http.Client {
	return &http.Client{
		Timeout:   timeout,
		Transport: ProxyTransport(proxyURL),
	}
}

var (
	cgnatCIDR    = mustParseCIDR("100.64.0.0/10")
	zeroNetCIDR  = mustParseCIDR("0.0.0.0/8")
	benchCIDR    = mustParseCIDR("198.18.0.0/15")
	docV4CIDRs   = []*net.IPNet{mustParseCIDR("192.0.2.0/24"), mustParseCIDR("198.51.100.0/24"), mustParseCIDR("203.0.113.0/24")}
	uniqueLocal6 = mustParseCIDR("fc00::/7")
)

func mustParseCIDR(s string) *net.IPNet {
	_, n, err := net.ParseCIDR(s)
	if err != nil {
		panic(err)
	}
	return n
}

// IsPrivateIP 判断单个 IP 是否属于私网、回环、链路本地、CGNAT、未指定或组播等禁止 SSRF 访问的地址。
func IsPrivateIP(ip net.IP) bool {
	if ip == nil {
		return true
	}
	if v4 := ip.To4(); v4 != nil {
		ip = v4
		if zeroNetCIDR.Contains(ip) || cgnatCIDR.Contains(ip) || benchCIDR.Contains(ip) {
			return true
		}
		for _, n := range docV4CIDRs {
			if n.Contains(ip) {
				return true
			}
		}
	} else if uniqueLocal6.Contains(ip) {
		return true
	}
	return ip.IsLoopback() ||
		ip.IsPrivate() ||
		ip.IsLinkLocalUnicast() ||
		ip.IsLinkLocalMulticast() ||
		ip.IsMulticast() ||
		ip.IsUnspecified()
}

// IsPrivateHost 严格判断主机名或 IP 字面量是否为内网/回环/不可达地址。
// 若为域名，会解析并校验全部 DNS 返回记录：只要存在任意一条私网 IP 即判为内网（防多记录绕过）。
func IsPrivateHost(host string) bool {
	h := strings.ToLower(strings.Trim(strings.TrimSpace(host), "[]"))
	if h == "" || h == "localhost" || strings.HasSuffix(h, ".localhost") ||
		strings.HasSuffix(h, ".local") || strings.HasSuffix(h, ".internal") {
		return true
	}
	if ip := net.ParseIP(h); ip != nil {
		return IsPrivateIP(ip)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	addrs, err := net.DefaultResolver.LookupIPAddr(ctx, h)
	if err != nil || len(addrs) == 0 {
		return true
	}
	for _, a := range addrs {
		if IsPrivateIP(a.IP) {
			return true
		}
	}
	return false
}

// ValidatePublicURL 校验目标 URL 必须为公网 http(s) 地址。
func ValidatePublicURL(rawURL string) (*url.URL, error) {
	u, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil {
		return nil, fmt.Errorf("invalid url: %w", err)
	}
	if u.Scheme != "http" && u.Scheme != "https" {
		return nil, fmt.Errorf("unsupported scheme %q", u.Scheme)
	}
	if u.Hostname() == "" {
		return nil, fmt.Errorf("empty host")
	}
	if IsPrivateHost(u.Hostname()) {
		return nil, fmt.Errorf("internal host not allowed: %s", u.Hostname())
	}
	return u, nil
}

// safePublicTransport 在实际 TCP 建连阶段同步解析并校验全部 IP，阻断 DNS Rebinding 与私网访问。
var safePublicTransport = &http.Transport{
	Proxy: nil, // 安全公网拉取直接建连并验 IP，避免经本机代理绕过内网隔离
	DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
		host, port, err := net.SplitHostPort(addr)
		if err != nil {
			return nil, err
		}
		h := strings.ToLower(strings.Trim(host, "[]"))
		if h == "" || h == "localhost" || strings.HasSuffix(h, ".localhost") ||
			strings.HasSuffix(h, ".local") || strings.HasSuffix(h, ".internal") {
			return nil, fmt.Errorf("blocked private host: %s", host)
		}
		dialer := &net.Dialer{Timeout: defaultDialTimeout, KeepAlive: 30 * time.Second}
		if ip := net.ParseIP(h); ip != nil {
			if IsPrivateIP(ip) {
				return nil, fmt.Errorf("blocked private ip: %s", ip.String())
			}
			return dialer.DialContext(ctx, network, net.JoinHostPort(ip.String(), port))
		}
		addrs, err := net.DefaultResolver.LookupIPAddr(ctx, h)
		if err != nil || len(addrs) == 0 {
			return nil, fmt.Errorf("dns lookup failed for %s: %w", host, err)
		}
		for _, a := range addrs {
			if IsPrivateIP(a.IP) {
				return nil, fmt.Errorf("blocked private resolved ip %s for %s", a.IP.String(), host)
			}
		}
		var lastErr error
		for _, a := range addrs {
			conn, derr := dialer.DialContext(ctx, network, net.JoinHostPort(a.IP.String(), port))
			if derr == nil {
				return conn, nil
			}
			lastErr = derr
		}
		return nil, lastErr
	},
	ForceAttemptHTTP2:     true,
	MaxIdleConns:          64,
	MaxIdleConnsPerHost:   16,
	IdleConnTimeout:       90 * time.Second,
	TLSHandshakeTimeout:   10 * time.Second,
	ExpectContinueTimeout: 1 * time.Second,
}

// NewSafePublicClient 创建防 SSRF / 防 DNS Rebinding / 防私网 302 重定向的公网客户端。
// 重定向若跨越主机名，会自动剥离 Cookie 与 Authorization 头，防止凭据泄露。
func NewSafePublicClient(timeout time.Duration, maxRedirects int) *http.Client {
	if maxRedirects <= 0 {
		maxRedirects = 5
	}
	return &http.Client{
		Timeout:   timeout,
		Transport: safePublicTransport,
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			if len(via) >= maxRedirects {
				return fmt.Errorf("stopped after %d redirects", maxRedirects)
			}
			if req.URL == nil || (req.URL.Scheme != "http" && req.URL.Scheme != "https") {
				return fmt.Errorf("blocked redirect to unsupported scheme")
			}
			if IsPrivateHost(req.URL.Hostname()) {
				return fmt.Errorf("blocked redirect to private host: %s", req.URL.Hostname())
			}
			if len(via) > 0 && !SameSiteDomain(via[len(via)-1].URL.Hostname(), req.URL.Hostname()) {
				req.Header.Del("Cookie")
				req.Header.Del("Authorization")
			}
			return nil
		},
	}
}

// SameSiteDomain 判断两个主机名是否同主机或同注册根域（用于判断重定向是否可保留 Cookie）。
func SameSiteDomain(a, b string) bool {
	ha := strings.ToLower(strings.Trim(strings.TrimSpace(a), "[]"))
	hb := strings.ToLower(strings.Trim(strings.TrimSpace(b), "[]"))
	if ha == "" || hb == "" {
		return false
	}
	if ha == hb {
		return true
	}
	// IP 字面量必须精确相等
	if net.ParseIP(ha) != nil || net.ParseIP(hb) != nil {
		return false
	}
	pa := strings.Split(ha, ".")
	pb := strings.Split(hb, ".")
	if len(pa) < 2 || len(pb) < 2 {
		return false
	}
	return pa[len(pa)-1] == pb[len(pb)-1] && pa[len(pa)-2] == pb[len(pb)-2]
}
