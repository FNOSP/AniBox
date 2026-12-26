/* [ambient-tint] 动态海报环境光取色模块（纯工具层，无 React 依赖）。
 *
 * 生效条件由上层控制（设置中 detailStyle === "polaris" 且非性能模式）。
 * 设计原则（Apple Music / Apple TV+ 风格）：
 *   · 绝不把高饱和霓虹色或脏灰泥色直接泼到背景上；
 *   · 采样小画布（32×18）按「饱和度 × 适中亮度」加权求平均主色；
 *   · 转 HSL 后将饱和度钳制在 [0.28, 0.54]、亮度钳制在 [0.44, 0.60]，
 *     保证浅色和深色主题下都温柔通透、不抢海报主体。
 *   · 通过 `R G B` 三元组写入 `--ambient-rgb`，CSS 侧用 `rgb(var(--ambient-rgb) / alpha)`
 *     消费（兼容 WebView2 109，不使用 color-mix()）。
 */

export type RgbTriplet = readonly [number, number, number];

const SAMPLE_W = 32;
const SAMPLE_H = 18;
const MAX_CACHE = 120;

const ambientCache = new Map<string, RgbTriplet | null>();
const ambientInflight = new Map<string, Promise<RgbTriplet | null>>();
let sharedCanvas: HTMLCanvasElement | null = null;
let sharedCtx: CanvasRenderingContext2D | null = null;

function getSampleCtx(): CanvasRenderingContext2D | null {
  if (sharedCtx) return sharedCtx;
  if (typeof document === "undefined") return null;
  sharedCanvas = document.createElement("canvas");
  sharedCanvas.width = SAMPLE_W;
  sharedCanvas.height = SAMPLE_H;
  sharedCtx = sharedCanvas.getContext("2d", { willReadFrequently: true });
  return sharedCtx;
}

/** 对 TMDB 剧照/海报自动降档为 w185 再取色（32×18 采样无需重复下载 4K/w1280 原图）。 */
function downgradeSampleUrl(src: string): string {
  return src
    .replace(/(\/t\/p\/)(?:original|w1280|w780|w500)\//i, "$1w185/")
    .replace(/(\/__tmdb\/)(?:original|w1280|w780|w500)\//i, "$1w185/");
}

function setAmbientCache(key: string, val: RgbTriplet | null): void {
  if (ambientCache.size >= MAX_CACHE) {
    const oldest = ambientCache.keys().next().value;
    if (oldest !== undefined) ambientCache.delete(oldest);
  }
  ambientCache.set(key, val);
}

function rgbToHsl(r: number, g: number, b: number): [number, number, number] {
  const rn = r / 255;
  const gn = g / 255;
  const bn = b / 255;
  const max = Math.max(rn, gn, bn);
  const min = Math.min(rn, gn, bn);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h = 0;
  if (max === rn) h = (gn - bn) / d + (gn < bn ? 6 : 0);
  else if (max === gn) h = (bn - rn) / d + 2;
  else h = (rn - gn) / d + 4;
  return [h / 6, s, l];
}

function hslToRgb(h: number, s: number, l: number): RgbTriplet {
  if (s === 0) {
    const v = Math.round(l * 255);
    return [v, v, v];
  }
  const hue2rgb = (p: number, q: number, t: number) => {
    let tt = t;
    if (tt < 0) tt += 1;
    if (tt > 1) tt -= 1;
    if (tt < 1 / 6) return p + (q - p) * 6 * tt;
    if (tt < 1 / 2) return q;
    if (tt < 2 / 3) return p + (q - p) * (2 / 3 - tt) * 6;
    return p;
  };
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  return [
    Math.round(hue2rgb(p, q, h + 1 / 3) * 255),
    Math.round(hue2rgb(p, q, h) * 255),
    Math.round(hue2rgb(p, q, h - 1 / 3) * 255),
  ];
}

/** 纯算法：从 RGBA 像素数组提取苹果风克制氛围 RGB（便于离线单测）。 */
export function extractAmbientRgbFromPixels(data: Uint8ClampedArray): RgbTriplet | null {
  let wr = 0;
  let wg = 0;
  let wb = 0;
  let totalW = 0;

  for (let i = 0; i < data.length; i += 4) {
    const a = data[i + 3];
    if (a < 128) continue;
    const r = data[i];
    const g = data[i + 1];
    const b = data[i + 2];
    const luma = 0.2126 * r + 0.7152 * g + 0.0722 * b;
    // 跳过极暗黑边与极亮纯白高光
    if (luma < 26 || luma > 236) continue;
    const [, s, l] = rgbToHsl(r, g, b);
    if (s < 0.12) continue;
    // 偏好适中亮度与有明确彩度的像素
    const midWeight = 1 - Math.abs(l - 0.5) * 1.4;
    const w = s * s * Math.max(0.15, midWeight);
    wr += r * w;
    wg += g * w;
    wb += b * w;
    totalW += w;
  }

  if (totalW <= 0.001) return null;

  const avgR = wr / totalW;
  const avgG = wg / totalW;
  const avgB = wb / totalW;
  const [h, s, l] = rgbToHsl(avgR, avgG, avgB);
  const clampedS = Math.min(0.54, Math.max(0.28, s));
  const clampedL = Math.min(0.6, Math.max(0.44, l));
  return hslToRgb(h, clampedS, clampedL);
}

/** 从图片 URL 异步采样克制氛围主色；跨域/解码失败或纯黑白图返回 null。 */
export async function sampleAmbientRgb(src: string): Promise<RgbTriplet | null> {
  if (!src) return null;
  if (ambientCache.has(src)) return ambientCache.get(src) ?? null;

  try {
    const img = new Image();
    img.crossOrigin = "anonymous";
    img.decoding = "async";
    img.src = src;
    await img.decode();
    const sw = img.naturalWidth;
    const sh = img.naturalHeight;
    if (!sw || !sh) return null;

    const cv = document.createElement("canvas");
    cv.width = SAMPLE_W;
    cv.height = SAMPLE_H;
    const ctx = cv.getContext("2d", { willReadFrequently: true });
    if (!ctx) return null;

    ctx.drawImage(img, 0, 0, sw, sh, 0, 0, SAMPLE_W, SAMPLE_H);
    const { data } = ctx.getImageData(0, 0, SAMPLE_W, SAMPLE_H);
    const rgb = extractAmbientRgbFromPixels(data);

    if (ambientCache.size >= MAX_CACHE) {
      const oldest = ambientCache.keys().next().value;
      if (oldest !== undefined) ambientCache.delete(oldest);
    }
    ambientCache.set(src, rgb);
    return rgb;
  } catch {
    return null;
  }
}

/** 将动态氛围色写入文档根元素（null 表示平滑关闭氛围晕染，回落苹果风默认天光）。 */
export function applyAmbientTintToDocument(rgb: RgbTriplet | null): void {
  const el = document.documentElement;
  if (!rgb) {
    el.setAttribute("data-ambient", "off");
    return;
  }
  el.style.setProperty("--ambient-rgb", `${rgb[0]} ${rgb[1]} ${rgb[2]}`);
  el.setAttribute("data-ambient", "on");
}
