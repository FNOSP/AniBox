// Package webapp —— [fpk-webapp] 自建 SPA 的静态托管（计划书 §4/§5 阶段 5）。
//
// 挂载点 /app/anibox/web/（网关与端口直连两种模式 mux 都按 path 命中）：
//   · index.html：no-store 直出（防浏览器缓存旧壳）；
//   · /assets/*：内容哈希文件名 → immutable 长缓存 + gzip 内存缓存；
//   · SPA fallback：未命中的路径回 index.html（前端 hash 路由 + 直达刷新兜底）；
//   · COOP/COEP：§7 路线 B 前提（SharedArrayBuffer）—— 对 SPA 响应加
//     Cross-Origin-Opener-Policy: same-origin + Cross-Origin-Embedder-Policy:
//     credentialless。跨域海报/图片已走代理同源化（现状 /v/ 反代），不受 COEP 影响。
//
// embed 的 dist 由构建链同步（tools/buildfpk 的 syncWebapp：npm run build → 拷贝
// fpk/webapp/dist → 本目录）。仓库里提交的 dist 是上次构建产物，保证 go build
// 离线可编译（与 payload 同策略）。
package webapp

import (
	"bytes"
	"compress/gzip"
	"embed"
	"io/fs"
	"mime"
	"net/http"
	"path"
	"strconv"
	"strings"

	"fntvplus/internal/gateway"
	"fntvplus/internal/platform/cache"
)

//go:embed all:dist
var distFS embed.FS

// gzipCache 缓存不可变静态资源（/assets/*）的 gzip 字节，避免高频重复压缩占用 NAS CPU。
var gzipCache = cache.New[string, []byte](128, 0)

// Handler 返回 SPA 静态资源处理器。
func Handler() http.HandlerFunc {
	return HandlerWithHook(nil)
}

// HandlerWithHook 返回 SPA 静态资源处理器，onVisit 在真正渲染 SPA 壳（index.html）时触发。
func HandlerWithHook(onVisit func()) http.HandlerFunc {
	sub, err := fs.Sub(distFS, "dist")
	if err != nil {
		// embed 声明在编译期，运行期 fs.Sub 失败只有 dist 目录缺失这一种可能
		return func(w http.ResponseWriter, r *http.Request) {
			http.Error(w, "SPA assets unavailable", http.StatusInternalServerError)
		}
	}
	fileServer := http.FileServer(http.FS(sub))

	return func(w http.ResponseWriter, r *http.Request) {
		// §7 路线 B：多线程 wasm 的前提（SharedArrayBuffer 需要 COOP/COEP）
		h := w.Header()
		h.Set("Cross-Origin-Opener-Policy", "same-origin")
		h.Set("Cross-Origin-Embedder-Policy", "credentialless")

		// 标准化路径并拒绝目录穿越（统一网关安全规则）
		rawSub := strings.TrimPrefix(r.URL.Path, "/app/anibox/web")
		upath, ok := gateway.SafeCleanPath(rawSub)
		if !ok {
			http.Error(w, "invalid path", http.StatusBadRequest)
			return
		}
		if upath == "/" || upath == "" {
			serveIndex(w, r, sub, onVisit)
			return
		}
		rel := strings.TrimPrefix(upath, "/")
		// 必须校验 !info.IsDir()，禁止暴露子目录文件列表 HTML
		if info, err := fs.Stat(sub, rel); err == nil && !info.IsDir() {
			isAsset := strings.HasPrefix(upath, "/assets/")
			if isAsset {
				h.Set("Cache-Control", "public, max-age=31536000, immutable")
			} else {
				h.Set("Cache-Control", "no-store")
			}
			// 对可压缩静态资源（JS/CSS/WASM/SVG/JSON/HTML）且非 Range 请求启用 Gzip
			if shouldGzip(r, rel, info.Size()) {
				if serveCompressedFile(w, r, sub, rel, isAsset) {
					return
				}
			}
			// http.FileServer 直接用 r.URL.Path 在 FS 里找文件——必须改写为
			// 剥掉挂载前缀后的路径（sub FS 的根 = dist/），否则必 404（真机联调实测）。
			r2 := r.Clone(r.Context())
			r2.URL.Path = upath
			fileServer.ServeHTTP(w, r2)
			return
		}
		// SPA fallback：前端路由直达刷新（如 /web/detail）回壳
		serveIndex(w, r, sub, onVisit)
	}
}

func shouldGzip(r *http.Request, rel string, size int64) bool {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		return false
	}
	if size < 1024 || r.Header.Get("Range") != "" {
		return false
	}
	if !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		return false
	}
	switch strings.ToLower(path.Ext(rel)) {
	case ".js", ".mjs", ".css", ".html", ".svg", ".json", ".wasm", ".xml", ".txt", ".map":
		return true
	default:
		return false
	}
}

func serveCompressedFile(w http.ResponseWriter, r *http.Request, sub fs.FS, rel string, cacheable bool) bool {
	var gz []byte
	if cacheable {
		if cached, ok := gzipCache.Get(rel); ok {
			gz = cached
		}
	}
	if gz == nil {
		raw, err := fs.ReadFile(sub, rel)
		if err != nil {
			return false
		}
		var buf bytes.Buffer
		gw, err := gzip.NewWriterLevel(&buf, gzip.DefaultCompression)
		if err != nil {
			return false
		}
		if _, err := gw.Write(raw); err != nil {
			_ = gw.Close()
			return false
		}
		if err := gw.Close(); err != nil {
			return false
		}
		gz = buf.Bytes()
		if cacheable {
			gzipCache.Set(rel, gz)
		}
	}
	h := w.Header()
	if ct := contentTypeForFile(rel); ct != "" {
		h.Set("Content-Type", ct)
	}
	h.Set("Content-Encoding", "gzip")
	h.Add("Vary", "Accept-Encoding")
	h.Set("Content-Length", strconv.Itoa(len(gz)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(gz)
	}
	return true
}

func contentTypeForFile(rel string) string {
	switch strings.ToLower(path.Ext(rel)) {
	case ".js", ".mjs":
		return "application/javascript; charset=utf-8"
	case ".css":
		return "text/css; charset=utf-8"
	case ".wasm":
		return "application/wasm"
	case ".svg":
		return "image/svg+xml"
	case ".json", ".map":
		return "application/json; charset=utf-8"
	case ".html":
		return "text/html; charset=utf-8"
	default:
		return mime.TypeByExtension(path.Ext(rel))
	}
}

func serveIndex(w http.ResponseWriter, r *http.Request, sub fs.FS, onVisit func()) {
	data, err := fs.ReadFile(sub, "index.html")
	if err != nil {
		http.Error(w, "SPA index missing（构建链未同步 dist/）", http.StatusNotFound)
		return
	}
	if onVisit != nil && r.Method == http.MethodGet {
		onVisit()
	}
	h := w.Header()
	h.Set("Content-Type", "text/html; charset=utf-8")
	h.Set("Cache-Control", "no-store")
	if shouldGzip(r, "index.html", int64(len(data))) {
		var buf bytes.Buffer
		if gw, err := gzip.NewWriterLevel(&buf, gzip.DefaultCompression); err == nil {
			if _, werr := gw.Write(data); werr == nil && gw.Close() == nil {
				gz := buf.Bytes()
				h.Set("Content-Encoding", "gzip")
				h.Add("Vary", "Accept-Encoding")
				h.Set("Content-Length", strconv.Itoa(len(gz)))
				w.WriteHeader(http.StatusOK)
				_, _ = w.Write(gz)
				return
			}
			_ = gw.Close()
		}
	}
	h.Set("Content-Length", strconv.Itoa(len(data)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write(data)
	}
}

// Version 供管理页展示（构建链可注入；占位=仓库 dist 的最近一次构建时间由 go:embed 不可取，留空）。
const Version = ""
