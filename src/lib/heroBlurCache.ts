/**
 * 放映厅底层柔糊氛围图预计算缓存（参照 izuko-tv TvBackdropBlur.kt 思路）：
 * - 不在全屏 2K/4K 节点上常驻实时 CSS `filter: blur(52px)`（Windows WebView2 下易与
 *   mask-composite / WebGL / backdrop-filter 叠加引发离屏纹理驱逐与频闪抽搐）；
 * - 将剧照一次性绘入 160×90 极小离屏 canvas 做一次软模糊并导出轻量 WebP/JPEG dataURL，
 *   铺满屏幕时完全交由 GPU 双线性硬件放大（等效 ~80px 电影级无色带柔糊，0% 实时滤镜开销）；
 * - 跨域或绘制异常时安全返回 null，由调用方优雅回退至轻量 CSS 模糊。
 */

const MAX_BLUR_CACHE = 24;
const SMALL_W = 160;
const SMALL_H = 90;

const blurCache = new Map<string, string | null>();
const inflightBlur = new Map<string, Promise<string | null>>();

function putCache(url: string, val: string | null) {
  if (blurCache.size >= MAX_BLUR_CACHE) {
    const oldest = blurCache.keys().next().value;
    if (oldest) blurCache.delete(oldest);
  }
  blurCache.set(url, val);
}

/** 同步读取已缓存的预模糊小图地址；未命中返回 undefined，已确认不可跨域绘制返回 null。 */
export function peekBlurredHeroUrl(url: string): string | null | undefined {
  if (!url) return null;
  return blurCache.has(url) ? blurCache.get(url) : undefined;
}

/** 异步生成并缓存单张剧照的预模糊小图 dataURL。 */
export function getBlurredHeroUrl(url: string): Promise<string | null> {
  if (!url || typeof document === "undefined" || typeof Image === "undefined") {
    return Promise.resolve(null);
  }
  if (blurCache.has(url)) {
    return Promise.resolve(blurCache.get(url) ?? null);
  }
  const pending = inflightBlur.get(url);
  if (pending) return pending;

  const task = new Promise<string | null>((resolve) => {
    const img = new Image();
    img.crossOrigin = "anonymous";
    img.decoding = "async";
    const finish = (ok: boolean) => {
      inflightBlur.delete(url);
      if (!ok || img.naturalWidth <= 0 || img.naturalHeight <= 0) {
        putCache(url, null);
        resolve(null);
        return;
      }
      try {
        const canvas = document.createElement("canvas");
        canvas.width = SMALL_W;
        canvas.height = SMALL_H;
        const ctx = canvas.getContext("2d");
        if (!ctx) {
          putCache(url, null);
          resolve(null);
          return;
        }
        // 居中上偏 22% 等比裁剪铺满（与主剧照 background-position: center 22% 严格同源），
        // 外扩 14px 出血避免 blur(7px) 在小图四边卷入透明黑边。
        const pad = 14;
        const drawW = SMALL_W + pad * 2;
        const drawH = SMALL_H + pad * 2;
        const imgAspect = img.naturalWidth / img.naturalHeight;
        const boxAspect = drawW / drawH;
        let sx = 0;
        let sy = 0;
        let sw = img.naturalWidth;
        let sh = img.naturalHeight;
        if (imgAspect > boxAspect) {
          sw = img.naturalHeight * boxAspect;
          sx = (img.naturalWidth - sw) * 0.5;
        } else {
          sh = img.naturalWidth / boxAspect;
          sy = (img.naturalHeight - sh) * 0.22;
        }
        ctx.filter = "blur(7px) saturate(1.22) brightness(0.76)";
        ctx.drawImage(img, sx, sy, sw, sh, -pad, -pad, drawW, drawH);
        const dataUrl = canvas.toDataURL("image/jpeg", 0.82);
        putCache(url, dataUrl);
        resolve(dataUrl);
      } catch {
        putCache(url, null);
        resolve(null);
      }
    };
    img.onload = () => finish(true);
    img.onerror = () => finish(false);
    img.src = url;
    if (img.complete && img.naturalWidth > 0) finish(true);
  });

  inflightBlur.set(url, task);
  return task;
}
