import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { resolve } from "node:path";

// fpk 网页端自建 SPA。
//   base = /app/fntvplus/web/ —— 生产态由 Go 后端 go:embed 托管在该前缀下（计划书 §4）；
//   dev 态通过 vite proxy 把 fnOS 反代路径与 bridge 端点转发到真机 fpk 服务
//   （FPK_DEV_TARGET，默认 http://192.168.1.10:22350，桌面记忆里的 NAS 真机地址）。
const fpkTarget = process.env.FPK_DEV_TARGET || "http://192.168.1.10:22350";

export default defineConfig({
  base: "/app/fntvplus/web/",
  root: ".",
  plugins: [react()],
  resolve: {
    alias: {
      "@": resolve(__dirname, "src"),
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
        manualChunks: {
          vendor: ["react", "react-dom"],
          player: ["hls.js", "artplayer"],
        },
      },
    },
  },
  server: {
    port: 5273,
    strictPort: false,
    proxy: {
      // fnOS 反代（图片/视频流/API 直连）与 bridge 端点全部走真机 fpk
      "/app/fntvplus": { target: fpkTarget, changeOrigin: true },
      "/v": { target: fpkTarget, changeOrigin: true },
      "/websocket": { target: fpkTarget, ws: true, changeOrigin: true },
    },
  },
});
