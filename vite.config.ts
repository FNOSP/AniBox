import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { fileURLToPath, URL } from "node:url";
// @ts-expect-error type error without @types/node package
import process from "node:process";
const host = process.env.TAURI_DEV_HOST;

// https://vite.dev/config/
export default defineConfig(() => ({
  plugins: [react()],
  resolve: {
    alias: {
      "@": fileURLToPath(new URL("./src", import.meta.url)),
    },
  },
  optimizeDeps: {
    // 仅以桌面端根入口扫描依赖，防止 Vite 默认按 **/*.html 扫描 tests/spikes、android、fpk 等无关子项目导致预构建崩溃跳过
    entries: ["index.html"],
  },
  build: {
    // 拆分公共供应商依赖与动态懒加载业务模块，缩减首屏主包解析体积并提升缓存命中率
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            { name: "vendor-react", test: /node_modules[\\/](react|react-dom|scheduler)[\\/]/, priority: 30 },
            { name: "vendor-motion", test: /node_modules[\\/](motion|framer-motion)[\\/]/, priority: 25 },
            { name: "vendor-shaders", test: /node_modules[\\/]@paper-design[\\/]/, priority: 20 },
            { name: "vendor-icons", test: /node_modules[\\/]lucide-react[\\/]/, priority: 15 },
            { name: "vendor-tauri", test: /node_modules[\\/]@tauri-apps[\\/]/, priority: 10 },
          ],
        },
      },
    },
  },

  // Vite options tailored for Tauri development and only applied in `tauri dev` or `tauri build`
  //
  // 1. prevent Vite from obscuring rust errors
  clearScreen: false,
  // 2. tauri expects a fixed port, fail if that port is not available
  server: {
    port: 14200,
    strictPort: true,
    host: host || false,
    hmr: host
      ? {
          protocol: "ws",
          host,
          port: 14201,
        }
      : undefined,
    watch: {
      // 3. tell Vite to ignore watching `src-tauri` and non-desktop/build directories
      ignored: [
        "**/src-tauri/**",
        "**/fpk/**",
        "**/android/**",
        "**/release/**",
        "**/docs/**",
        "**/tests/**",
        "**/secrets/**",
        "**/third_party/**",
        "**/本地commit/**",
      ],
    },
  },
}));
