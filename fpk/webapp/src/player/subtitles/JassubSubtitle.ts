// player/subtitles/JassubSubtitle.ts —— ASS/SSA 原生特效渲染（JASSUB libass WASM）。
//
// 修复要点：
//   1. 修复 .mpv-stage (display: flex) 下 JASSUB 自动插入的 <div class="JASSUB"> 被水平挤出视口的问题；
//   2. 默认挂载内置 default.woff2 并按需探测 NAS 开源中文字体（/app/anibox/api/bridge/webapp/stream/font），
//      解决无 Local Font 权限或 HTTP 局域网访问时 libass 无可用字体导致完全不显示的问题；
//   3. 监听 video loadedmetadata/playing 同步画布尺寸，并支持透明度与底栏抬升联动。

import JASSUB from "jassub";

const EMPTY_ASS = `[Script Info]
ScriptType: v4.00+
PlayResX: 1920
PlayResY: 1080

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,sans-serif,48,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,0,2,20,20,30,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
`;

const BITMAP_SUB_RE =
  /(^|[\s._/-])(pgs|hdmv_pgs_subtitle|hdmv_pgs|sup|vobsub|dvd_subtitle|dvdsub|dvb_subtitle|dvbsub|xsub)($|[\s._/-])/i;

/** 判断字幕编解码/格式是否为浏览器文本/ASS 引擎无法直接渲染的位图字幕（PGS/VobSub/DVB）。 */
export function isBitmapSubtitleCodec(formatOrCodec?: string): boolean {
  const s = String(formatOrCodec ?? "").trim();
  return s ? BITMAP_SUB_RE.test(s) : false;
}

export interface JassubHandle {
  setContent(assText: string): void;
  setTimeOffset(sec: number): void;
  setOpacity(opacity: number): void;
  isAttachedTo(video: HTMLVideoElement): boolean;
  resize(): void;
  clear(): void;
  detach(): void;
}

export function subtitleProxyUrl(guid: string): string {
  return `/app/anibox/api/bridge/webapp/stream/subtitle/${encodeURIComponent(guid)}`;
}

export function subtitleExtractUrl(
  guid: string,
  opts: { mediaGuid: string; subIndex?: number; subOrder?: number; codec?: string; startSec?: number; localOnly?: boolean },
): string {
  const qs = new URLSearchParams();
  qs.set("mediaGuid", opts.mediaGuid);
  if (typeof opts.subIndex === "number" && opts.subIndex >= 0) {
    qs.set("subIndex", String(opts.subIndex));
  }
  if (typeof opts.subOrder === "number" && opts.subOrder >= 0) {
    qs.set("subOrder", String(opts.subOrder));
  }
  if (opts.codec) {
    qs.set("codec", opts.codec);
  }
  if (typeof opts.startSec === "number" && Number.isFinite(opts.startSec) && opts.startSec > 2) {
    qs.set("startSec", String(Math.floor(opts.startSec)));
  }
  if (opts.localOnly) {
    qs.set("localOnly", "1");
  }
  return `/app/anibox/api/bridge/webapp/stream/subtitle-extract/${encodeURIComponent(guid)}?${qs.toString()}`;
}

const SERVER_FONT_URL = "/app/anibox/api/bridge/webapp/stream/font";
let serverFontProbePromise: Promise<string | null> | null = null;

async function probeServerCjkFont(): Promise<string | null> {
  if (!serverFontProbePromise) {
    serverFontProbePromise = fetch(SERVER_FONT_URL, { method: "HEAD", credentials: "include" })
      .then((r) => (r.ok ? SERVER_FONT_URL : null))
      .catch(() => null);
  }
  return serverFontProbePromise;
}

/** 挂 JASSUB 到 video 元素。不可用返回 null。 */
export async function attachJassub(
  video: HTMLVideoElement,
  opts: { availableFonts?: Record<string, string | Uint8Array> } = {},
): Promise<JassubHandle | null> {
  try {
    const defaultFontUrl = new URL("jassub/dist/default.woff2", import.meta.url).href;
    const serverCjkUrl = await probeServerCjkFont();
    const fallbackUrl = serverCjkUrl ?? defaultFontUrl;
    const fallbackFontName = serverCjkUrl ? "go noto current" : "liberation sans";

    const availableFonts: Record<string, string | Uint8Array> = {
      "liberation sans": defaultFontUrl,
      "go noto current": fallbackUrl,
      "sans-serif": fallbackUrl,
      ...(opts.availableFonts ?? {}),
    };
    const preloadFonts: string[] = serverCjkUrl ? [serverCjkUrl] : [];

    const jassub = new JASSUB({
      video,
      subContent: EMPTY_ASS,
      workerUrl: new URL("jassub/dist/jassub-worker.js", import.meta.url).href,
      wasmUrl: new URL("jassub/dist/jassub-worker.wasm", import.meta.url).href,
      fonts: preloadFonts,
      availableFonts: availableFonts as any,
      useLocalFonts: true,
      fallbackFont: fallbackFontName,
      prescaleFactor: 0.85,
      prescaleHeightLimit: 1080,
      maxRenderHeight: 1080,
    });

    // 等待 JASSUB Worker/WASM 就绪（最多 5 秒）；若超时或失败则销毁并返回 null，自动降级至文本引擎避免静默无字幕
    const readyPromise: Promise<unknown> | undefined = (jassub as any).ready;
    if (readyPromise && typeof readyPromise.then === "function") {
      const ok = await Promise.race([
        readyPromise.then(() => true).catch(() => false),
        new Promise<boolean>((resolve) => window.setTimeout(() => resolve(false), 5000)),
      ]);
      if (!ok) {
        try {
          jassub.destroy();
        } catch {
          /* ignore */
        }
        console.warn("[jassub] Worker/WASM 初始化超时或失败，自动降级至文本渲染");
        return null;
      }
    }

    // 强修正 JASSUB 容器绝对定位，避免在 flex 舞台容器中被挤出屏幕右侧
    const parentEl = (jassub as any)._canvasParent as HTMLElement | undefined;
    if (parentEl) {
      parentEl.style.position = "absolute";
      parentEl.style.inset = "0";
      parentEl.style.width = "100%";
      parentEl.style.height = "100%";
      parentEl.style.pointerEvents = "none";
      parentEl.style.zIndex = "4";
    }

    const syncResize = () => {
      try {
        (jassub as any).resize?.();
      } catch {
        /* ignore */
      }
    };
    video.addEventListener("loadedmetadata", syncResize);
    video.addEventListener("playing", syncResize);
    syncResize();

    return {
      setContent(assText: string) {
        (jassub as any).setTrack(assText || EMPTY_ASS);
        syncResize();
      },
      setTimeOffset(sec: number) {
        try {
          // 统一与 mpv / 文本引擎口径一致：sec > 0 表示字幕延后出现（查询 mediaTime - sec）；
          // JASSUB 内部采用 mediaTime + timeOffset，因此此处必须取反。
          const jassubOffset = Number.isFinite(sec) ? -sec : 0;
          (jassub as any).timeOffset = jassubOffset;
          // 暂停或静止帧下主动触发一次即时重绘，确保微调偏移立即可见
          if (video && Number.isFinite(video.currentTime)) {
            const targetTime = Math.max(0, video.currentTime + jassubOffset);
            if ((jassub as any)._onDemandRender && typeof (jassub as any).sendMessage === "function") {
              (jassub as any).sendMessage("demand", { time: targetTime });
            } else if (typeof (jassub as any).setCurrentTime === "function") {
              (jassub as any).setCurrentTime(video.paused, targetTime);
            }
          }
        } catch {
          /* ignore */
        }
      },
      setOpacity(opacity: number) {
        if (parentEl) {
          parentEl.style.opacity = String(Math.max(0.2, Math.min(1, opacity)));
        }
      },
      isAttachedTo(targetVideo: HTMLVideoElement) {
        return video === targetVideo;
      },
      resize: syncResize,
      clear() {
        try {
          (jassub as any).setTrack(EMPTY_ASS);
        } catch {
          /* ignore */
        }
      },
      detach() {
        video.removeEventListener("loadedmetadata", syncResize);
        video.removeEventListener("playing", syncResize);
        try {
          jassub.destroy();
        } catch {
          /* ignore */
        }
      },
    };
  } catch (e) {
    console.warn("[jassub] 初始化失败:", e);
    return null;
  }
}
