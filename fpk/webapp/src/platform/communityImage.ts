// platform/communityImage.ts —— [lc-2535] 社区图片管线网页端（桌面 community_images.rs 的浏览器等价）。
//
// 分工与桌面版不同：压缩在浏览器（canvas 十档阶梯），Go 后端只做「收压缩结果 → multipart
// 转发 Worker」（fpk bridge/community_images.go）。语义对齐桌面 prepare_bytes：
//   · 压缩后 ≤1MB 硬上限，十档阶梯先降质量再降尺寸，全不中 → 拒收；
//   · GIF ≤1MB 原样保留（不重编码保住动画），>1MB 拒收；
//   · 透明通道合成到白底（黑底在深色 UI 上像破图）；
//   · 浏览器解码自动应用 EXIF orientation（createImageBitmap imageOrientation）；
//   · HEIC/AVIF 浏览器不解码 → 明确报错（桌面有随包 libde265，网页端没有）。
// 暂存：内存 Map<preparedId, …>（页面刷新丢失可接受——上传是紧接着的下一步）。

export type PreparedUpload = {
  full: Uint8Array;
  thumb: Uint8Array | null;
  w: number;
  h: number;
  fmt: string;
};

const MAX_ORIGINAL = 50 * 1024 * 1024; // 原文件 50MB
const MAX_FULL_OUT = 1024 * 1024; // 压缩后 1MB 硬上限
const MAX_THUMB_OUT = 120 * 1024; // 缩略图 120KB
const PREVIEW_EDGE = 400; // 前端预览缩略图

/** 压缩阶梯（design §6.5，与桌面 community_images.rs LADDER 一致）：先降质量，再降尺寸。 */
const LADDER: [number, number][] = [
  [1600, 88],
  [1600, 84],
  [1600, 80],
  [1600, 76],
  [1600, 72],
  [1400, 80],
  [1400, 76],
  [1200, 80],
  [1200, 76],
  [1080, 76],
];

const store = new Map<string, PreparedUpload>();

/** img_ + 26 位 base32（与桌面 new_img_id / worker.js newId 同形状）。 */
function newImgId(): string {
  const B32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  const bytes = new Uint8Array(16);
  crypto.getRandomValues(bytes);
  let val = 0;
  let bits = 0;
  let out = "img_";
  for (const b of bytes) {
    val = ((val << 8) | b) >>> 0;
    bits += 8;
    while (bits >= 5) {
      out += B32[(val >>> (bits - 5)) & 31];
      bits -= 5;
    }
  }
  return out;
}

function sniffKind(bytes: Uint8Array): string {
  if (bytes.length < 12) return "";
  const b = bytes;
  if (b[0] === 0xff && b[1] === 0xd8 && b[2] === 0xff) return "jpeg";
  if (b[0] === 0x47 && b[1] === 0x49 && b[2] === 0x46) return "gif";
  if (b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47) return "png";
  if (b[0] === 0x52 && b[1] === 0x49 && b[8] === 0x57 && b[9] === 0x45) return "webp";
  if (b[0] === 0x42 && b[1] === 0x4d) return "bmp";
  if (b[0] === 0x49 && b[1] === 0x49 && b[2] === 0x2a) return "tiff";
  if (b[0] === 0x4d && b[1] === 0x4d && b[2] === 0x00) return "tiff";
  return "";
}

function gifDimensions(b: Uint8Array): [number, number] {
  if (b.length < 10) return [0, 0];
  return [b[6] | (b[7] << 8), b[8] | (b[9] << 8)];
}

/** 位图 → 离屏 canvas（白底合成 + EXIF 已由 createImageBitmap 应用）。 */
async function toCanvas(bitmap: ImageBitmap): Promise<HTMLCanvasElement> {
  const c = document.createElement("canvas");
  c.width = bitmap.width;
  c.height = bitmap.height;
  const ctx = c.getContext("2d");
  if (!ctx) throw new Error("画布初始化失败");
  ctx.fillStyle = "#ffffff";
  ctx.fillRect(0, 0, c.width, c.height);
  ctx.drawImage(bitmap, 0, 0);
  return c;
}

function canvasToJpeg(c: HTMLCanvasElement, q: number): Promise<Blob> {
  return new Promise((resolve, reject) =>
    c.toBlob((b) => (b ? resolve(b) : reject(new Error("JPEG 编码失败"))), "image/jpeg", q),
  );
}

function resizeCanvas(src: HTMLCanvasElement, edge: number): HTMLCanvasElement {
  const w = src.width;
  const h = src.height;
  const long = Math.max(w, h);
  if (long <= edge) return src;
  const ratio = edge / long;
  const nw = Math.max(1, Math.round(w * ratio));
  const nh = Math.max(1, Math.round(h * ratio));
  const c = document.createElement("canvas");
  c.width = nw;
  c.height = nh;
  const ctx = c.getContext("2d");
  if (!ctx) throw new Error("画布初始化失败");
  ctx.imageSmoothingQuality = "high";
  ctx.drawImage(src, 0, 0, nw, nh);
  return c;
}

async function blobBytes(b: Blob): Promise<Uint8Array> {
  return new Uint8Array(await b.arrayBuffer());
}

/** 上传缩略 / 前端预览共用：400px q80 → 超 120KB 降 q72 → 320px q72（桌面 make_preview 同阶梯）。 */
async function makeThumb(canvas: HTMLCanvasElement): Promise<Uint8Array | null> {
  let small = resizeCanvas(canvas, PREVIEW_EDGE);
  let bytes = await blobBytes(await canvasToJpeg(small, 0.8));
  if (bytes.length > MAX_THUMB_OUT) {
    bytes = await blobBytes(await canvasToJpeg(small, 0.72));
  }
  if (bytes.length > MAX_THUMB_OUT) {
    small = resizeCanvas(small, 320);
    bytes = await blobBytes(await canvasToJpeg(small, 0.72));
  }
  return bytes;
}

/** 核心压缩：任何浏览器可解格式 → PreparedUpload（GIF 特殊分支原样；照桌面 prepare_bytes）。 */
export async function communityPrepareUpload(file: File): Promise<PreparedUpload & { preview: string }> {
  if (file.size > MAX_ORIGINAL) {
    throw new Error(`图片过大（最大 ${MAX_ORIGINAL / (1024 * 1024)}MB）`);
  }
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.length === 0) throw new Error("文件为空");
  const kind = sniffKind(bytes);
  if (!kind) throw new Error("不支持的文件类型");
  if (kind === "tiff") throw new Error("不支持 TIFF，请转成 JPG 或 PNG 再上传");

  // GIF：≤1MB 原样保留（不重编码保住动画）；>1MB 拒收
  if (kind === "gif") {
    if (bytes.length > MAX_FULL_OUT) {
      throw new Error("动图（GIF）需不超过 1MB，请压缩后再上传");
    }
    const [w, h] = gifDimensions(bytes);
    if (w === 0 || h === 0) throw new Error("GIF 文件损坏");
    let preview = "";
    try {
      const bitmap = await createImageBitmap(new Blob([bytes.slice().buffer], { type: "image/gif" }));
      const c = await toCanvas(bitmap);
      const t = await makeThumb(c);
      if (t) preview = `data:image/jpeg;base64,${toBase64(t)}`;
      bitmap.close();
    } catch {
      /* 预览失败不挡上传 */
    }
    return { full: bytes, thumb: null, w, h, fmt: "gif", preview };
  }

  const bitmap = await createImageBitmap(new Blob([bytes.slice().buffer], { type: file.type || "image/png" }), {
    imageOrientation: "from-image",
  }).catch(() => {
    throw new Error("图片解码失败（请转成 JPG 或 PNG 再试）");
  });
  const canvas = await toCanvas(bitmap);
  bitmap.close();
  const w0 = canvas.width;
  const h0 = canvas.height;

  // 十档阶梯：同尺寸只 resize 一次；命中 ≤1MB 即返回（桌面 prepare_bytes 同口径）
  let lastEdge = 0;
  let resized: HTMLCanvasElement | null = null;
  for (const [edge, q] of LADDER) {
    let view: HTMLCanvasElement;
    if (Math.max(w0, h0) > edge) {
      if (lastEdge !== edge) {
        resized = resizeCanvas(canvas, edge);
        lastEdge = edge;
      }
      view = resized!;
    } else {
      view = canvas; // 长边已 ≤ 档位：用原图（绝不放大）
    }
    const out = await blobBytes(await canvasToJpeg(view, q / 100));
    if (out.length <= MAX_FULL_OUT) {
      const thumb = await makeThumb(view);
      const previewB = await makeThumb(view);
      return {
        full: out,
        thumb,
        w: view.width,
        h: view.height,
        fmt: kind === "jpeg" ? "jpeg" : kind,
        preview: previewB ? `data:image/jpeg;base64,${toBase64(previewB)}` : "",
      };
    }
  }
  throw new Error("图片细节过多，压缩后仍超过 1MB，请换一张");
}

export function toBase64(bytes: Uint8Array): string {
  let s = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    s += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(s);
}

/** 暂存一张压缩结果，返回 preparedId。 */
export function communityStageUpload(p: PreparedUpload): string {
  const id = newImgId();
  store.set(id, p);
  // 顺手清 24h 前的残留（桌面 cleanup_stale 同语义；内存 Map 只记时间）
  const cutoff = Date.now() - 24 * 3600 * 1000;
  for (const [k, v] of store) {
    const meta = (v as PreparedUpload & { _at?: number })._at ?? 0;
    if (meta && meta < cutoff) store.delete(k);
  }
  (p as PreparedUpload & { _at?: number })._at = Date.now();
  return id;
}

export function communityTakeUpload(id: string): PreparedUpload | null {
  const v = store.get(id);
  if (!v) return null;
  store.delete(id); // 桌面 drop_prepare：上传即取走
  return v;
}

export function communityDiscardUpload(id: string): void {
  store.delete(id);
}

/** 压缩结果 → 上传端点（fpk bridge community/image：multipart 转发 Worker）。 */
export async function communitySendUpload(
  mode: "post" | "feedback" | "avatar",
  p: PreparedUpload,
): Promise<unknown> {
  const body: Record<string, unknown> = {
    mode,
    full: toBase64(p.full),
    w: p.w,
    h: p.h,
    fmt: p.fmt,
  };
  if (p.thumb) body.thumb = toBase64(p.thumb);
  const r = await fetch("/app/fntvplus/api/bridge/webapp/community/image", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
    credentials: "include",
  });
  const j = await r.json().catch(() => null);
  if (j && j.ok === false && j.error) throw new Error(String(j.error));
  if (!r.ok && !j) throw new Error(`HTTP ${r.status}`);
  return j;
}
