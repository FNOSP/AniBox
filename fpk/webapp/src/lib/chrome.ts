/* [lc-1535] 从 App.tsx 拆出；补齐 LRU 上限、负缓存、并发去重、单例 Canvas 与 TMDB 降档采样。 */
import { ChromeTone } from "../types";

export const CHROME_LUMA_THRESHOLD = 150;
/** 只取图片顶部这一条（顶栏 40px 在满幅 hero 上覆盖的大致比例） */
export const CHROME_STRIP_RATIO = 0.08;
/** 采样画布的目标宽度（按比例缩，够算均值且省时间） */
export const CHROME_SAMPLE_WIDTH = 64;

const MAX_CHROME_CACHE = 120;
export const chromeToneCache = new Map<string, ChromeTone | null>();
const chromeInflight = new Map<string, Promise<ChromeTone | null>>();
let sharedChromeCanvas: HTMLCanvasElement | null = null;
let sharedChromeCtx: CanvasRenderingContext2D | null = null;

function downgradeChromeUrl(src: string): string {
  return src
    .replace(/(\/t\/p\/)(?:original|w1280|w780|w500)\//i, "$1w300/")
    .replace(/(\/__tmdb\/)(?:original|w1280|w780|w500)\//i, "$1w300/");
}

function cacheChromeTone(key: string, val: ChromeTone | null): void {
  if (chromeToneCache.size >= MAX_CHROME_CACHE) {
    const oldest = chromeToneCache.keys().next().value;
    if (oldest !== undefined) chromeToneCache.delete(oldest);
  }
  chromeToneCache.set(key, val);
}

/** 采样一张图的顶部条带 → "dark"（亮底）/ "light"（暗底）；任何失败（跨域/解码/404）→ null（走兜底） */
export async function sampleChromeTone(src: string): Promise<ChromeTone | null> {
  if (!src) return null;
  const key = downgradeChromeUrl(src);
  if (chromeToneCache.has(key)) return chromeToneCache.get(key) ?? null;
  const pending = chromeInflight.get(key);
  if (pending) return pending;

  const task = (async (): Promise<ChromeTone | null> => {
    try {
      const img = new Image();
      img.crossOrigin = "anonymous";
      img.decoding = "async";
      img.src = key;
      await img.decode();
      const sw = img.naturalWidth;
      const sh = Math.max(1, Math.round(img.naturalHeight * CHROME_STRIP_RATIO));
      if (!sw || !sh) {
        cacheChromeTone(key, null);
        return null;
      }
      const dw = Math.max(1, Math.min(CHROME_SAMPLE_WIDTH, sw));
      const dh = Math.max(1, Math.round(sh * (dw / sw)));
      if (!sharedChromeCanvas) {
        sharedChromeCanvas = document.createElement("canvas");
        sharedChromeCtx = sharedChromeCanvas.getContext("2d", { willReadFrequently: true });
      }
      if (!sharedChromeCanvas || !sharedChromeCtx) return null;
      if (sharedChromeCanvas.width !== dw) sharedChromeCanvas.width = dw;
      if (sharedChromeCanvas.height !== dh) sharedChromeCanvas.height = dh;
      sharedChromeCtx.clearRect(0, 0, dw, dh);
      sharedChromeCtx.drawImage(img, 0, 0, sw, sh, 0, 0, dw, dh);
      const { data } = sharedChromeCtx.getImageData(0, 0, dw, dh);
      let sum = 0;
      let n = 0;
      for (let i = 0; i < data.length; i += 4) {
        sum += 0.2126 * data[i] + 0.7152 * data[i + 1] + 0.0722 * data[i + 2];
        n++;
      }
      if (!n) {
        cacheChromeTone(key, null);
        return null;
      }
      const tone: ChromeTone = sum / n > CHROME_LUMA_THRESHOLD ? "dark" : "light";
      cacheChromeTone(key, tone);
      return tone;
    } catch {
      cacheChromeTone(key, null);
      return null;
    } finally {
      chromeInflight.delete(key);
    }
  })();

  chromeInflight.set(key, task);
  return task;
}
