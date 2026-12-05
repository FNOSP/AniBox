// lib/localCacheStats.ts —— 网页端浏览器本地缓存统计与清理（仅清理缓存，不触碰登录/设置/观影记录）。
import { invalidatePersistPrefix } from "./discoverCache";
import { clearCarouselVisualCache } from "./homeCarouselCache";

export type LocalCacheSummary = {
  discoverCount: number;
  discoverBytes: number;
  visualCount: number;
  visualBytes: number;
};

const DISCOVER_PREFIX = "anibox.p3d.";
const VISUAL_KEYS = [
  "anibox-carousel-visual-v1",
  "anibox-artwork-picks-v1",
  "anibox-artwork-rev-v1",
  "anibox-artwork-src-map",
];

function utf8Bytes(s: string): number {
  return s.length * 2;
}

export function formatCacheBytes(bytes: number): string {
  if (bytes <= 0) return "0 KB";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export function inspectLocalCaches(): LocalCacheSummary {
  let discoverCount = 0;
  let discoverBytes = 0;
  let visualCount = 0;
  let visualBytes = 0;
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i);
      if (!k) continue;
      const v = localStorage.getItem(k) ?? "";
      if (k.startsWith(DISCOVER_PREFIX)) {
        discoverCount++;
        discoverBytes += utf8Bytes(k) + utf8Bytes(v);
      } else if (VISUAL_KEYS.includes(k)) {
        visualCount++;
        visualBytes += utf8Bytes(k) + utf8Bytes(v);
      }
    }
  } catch {
    /* ignore */
  }
  return { discoverCount, discoverBytes, visualCount, visualBytes };
}

export function clearDiscoverLocalCache(): void {
  invalidatePersistPrefix("");
}

export function clearVisualLocalCache(): void {
  clearCarouselVisualCache();
  try {
    for (const k of VISUAL_KEYS) localStorage.removeItem(k);
  } catch {
    /* ignore */
  }
}
