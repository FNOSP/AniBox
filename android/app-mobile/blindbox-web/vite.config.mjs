import { defineConfig } from "vite";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));

export default defineConfig({
  root: __dirname,
  base: "./",
  build: {
    outDir: path.resolve(__dirname, "../src/main/assets/blindbox"),
    emptyOutDir: true,
    assetsDir: "assets",
    cssCodeSplit: false,
    rollupOptions: {
      input: {
        tile: path.resolve(__dirname, "tile.html"),
        stage: path.resolve(__dirname, "stage.html"),
      },
    },
  },
});
