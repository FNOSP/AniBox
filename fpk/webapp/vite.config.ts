import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { resolve } from "node:path";

// fpk 网页端自建 SPA。
//   base = /app/anibox/web/ —— 生产态由 Go 后端 go:embed 托管在该前缀下（计划书 §4）；
//   dev 态通过 vite proxy 把 fnOS 反代路径与 bridge 端点转发到真机 fpk 服务
//   （FPK_DEV_TARGET，默认 http://192.168.1.10:22350，桌面记忆里的 NAS 真机地址）。
const fpkTarget = process.env.FPK_DEV_TARGET || "http://192.168.1.10:22350";

// dev 与 prod 的 base 分离（真机验收实测：dev 下 base=/app/anibox/web/ 会让
// HTML fallback 与 proxy 互相打架——SPA 入口被 Go 后端 embed dist 抢掉/404 白屏）。
// dev：base=/ （访问 http://localhost:5273/ 直接进 SPA）；platform 层的 API 调用
// 全是绝对路径 /app/anibox/... 与 /v/...，照常命中 proxy 转发，不受 base 影响。
// prod：vite build 固定产出 /app/anibox/web/ 前缀（Go embed 托管，见 internal/webapp）。
const isDev = !!process.env.FPK_DEV;
const fpkBuildTime = (process.env.FPK_BUILD_TIME || new Date().toISOString()).trim();

export default defineConfig({
  base: isDev ? "/" : "/app/anibox/web/",
  root: ".",
  define: {
    __FPK_BUILD_TIME__: JSON.stringify(fpkBuildTime),
  },
  plugins: [react()],
  resolve: {
    alias: {
      "@": resolve(__dirname, "src"),
      // 永久防呆：即使有组件直接引用桌面 Tauri SDK 路径，网页端也强制收口到自建 platform 适配层
      "@tauri-apps/api/core": resolve(__dirname, "src/platform/index.ts"),
      "@tauri-apps/api/app": resolve(__dirname, "src/platform/api-app.ts"),
      "@tauri-apps/plugin-opener": resolve(__dirname, "src/platform/plugin-opener.ts"),
    },
  },
  build: {
    outDir: "dist",
    // 产物按内容哈希长缓存；index.html 由 Go 侧 no-cache 直出
    assetsDir: "assets",
    sourcemap: false,
    chunkSizeWarningLimit: 1600,
    // 计划书 §7：encode 侧 wasm 是 GPL 传染源，严禁进包（buildfpk 校验产物无 dist/encode）
    rollupOptions: {
      output: {
        // 仅将首屏公共运行时独立缓存；hls.js / jassub 等随 PlayerPage 异步分包，不再污染首屏加载
        manualChunks: {
          vendor: ["react", "react-dom"],
          motion: ["motion"],
          icons: ["lucide-react"],
        },
      },
    },
  },
  server: {
    port: 5273,
    strictPort: false,
    proxy: {
      // fnOS 反代（图片/视频流/API 直连）与 bridge 端点全部走真机 fpk
      "/app/anibox": { target: fpkTarget, changeOrigin: true },
      "/v": { target: fpkTarget, changeOrigin: true },
      "/websocket": { target: fpkTarget, ws: true, changeOrigin: true },
    },
  },
});
