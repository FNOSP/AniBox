// Package webapp —— [fpk-webapp] 自建 SPA 的静态托管（计划书 §4/§5 阶段 5）。
//
// 挂载点 /app/fntvplus/web/（网关与端口直连两种模式 mux 都按 path 命中）：
//   · index.html：no-store 直出（防浏览器缓存旧壳）；
//   · /assets/*：内容哈希文件名 → immutable 长缓存；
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
	"embed"
	"io/fs"
	"log"
	"net/http"
	"path"
	"strings"
)

//go:embed all:dist
var distFS embed.FS

// Handler 返回 SPA 静态资源处理器。
func Handler() http.HandlerFunc {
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
		if strings.HasSuffix(r.URL.Path, ".js") || strings.HasSuffix(r.URL.Path, ".html") {
			// 诊断：embed FS 实际成员（临时，联调用）
			var names []string
			_ = fs.WalkDir(distFS, "dist", func(p string, d fs.DirEntry, err error) error {
				if err == nil && !d.IsDir() && len(names) < 12 {
					names = append(names, p)
				}
				return nil
			})
			stErr := "nil"
			if _, err := fs.Stat(sub, strings.TrimPrefix(upathOf(r), "/")); err != nil {
				stErr = err.Error()
			}
			log.Printf("[webapp-diag] %s | embed成员样例=%v | upath=%s | statErr=%s", r.URL.Path, names, upathOf(r), stErr)
		}
		h.Set("Cross-Origin-Opener-Policy", "same-origin")
		h.Set("Cross-Origin-Embedder-Policy", "credentialless")

		// 清理路径（防 /../ 穿越；FileServer 自带，但先归一便于 fallback 判断）
		upath := path.Clean("/" + strings.TrimPrefix(r.URL.Path, "/app/fntvplus/web"))
		if upath == "/" || upath == "" {
			serveIndex(w, sub)
			return
		}
		// 资源存在 → 直出；assets/（内容哈希）长缓存，其余 no-cache
		if _, err := fs.Stat(sub, strings.TrimPrefix(upath, "/")); err == nil {
			if strings.HasPrefix(upath, "/assets/") {
				h.Set("Cache-Control", "public, max-age=31536000, immutable")
			} else {
				h.Set("Cache-Control", "no-store")
			}
			// http.FileServer 直接用 r.URL.Path 在 FS 里找文件——必须改写为
			// 剥掉挂载前缀后的路径（sub FS 的根 = dist/），否则必 404（真机联调实测）。
			r2 := r.Clone(r.Context())
			r2.URL.Path = upath
			fileServer.ServeHTTP(w, r2)
			return
		}
		// SPA fallback：前端路由直达刷新（如 /web/detail）回壳
		serveIndex(w, sub)
	}
}

func upathOf(r *http.Request) string {
	return path.Clean("/" + strings.TrimPrefix(r.URL.Path, "/app/fntvplus/web"))
}

func serveIndex(w http.ResponseWriter, sub fs.FS) {
	data, err := fs.ReadFile(sub, "index.html")
	if err != nil {
		http.Error(w, "SPA index missing（构建链未同步 dist/）", http.StatusNotFound)
		return
	}
	h := w.Header()
	h.Set("Content-Type", "text/html; charset=utf-8")
	h.Set("Cache-Control", "no-store")
	_, _ = w.Write(data)
}

// Version 供管理页展示（构建链可注入；占位=仓库 dist 的最近一次构建时间由 go:embed 不可取，留空）。
const Version = ""
