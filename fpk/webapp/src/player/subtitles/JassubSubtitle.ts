// player/subtitles/JassubSubtitle.ts —— ASS/SSA 字幕前端渲染（JASSUB libass WASM）。
//
// 字幕下载地址已统一迁移至服务端签名代理：
//   /app/fntvplus/api/bridge/webapp/stream/subtitle/{guid}
// （后端按当前 X-Trim-Userid 附带 Trim-MC-token + Authx 签名请求 /v/api/v1/subtitle/dl/{guid}）。

import JASSUB from "jassub";

const EMPTY_ASS = `[Script Info]
ScriptType: v4.00+
PlayResX: 1920
PlayResY: 1080

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,48,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,0,2,20,20,30,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
`;

export interface JassubHandle {
  setContent(assText: string): void;
  setTimeOffset(sec: number): void;
  clear(): void;
  detach(): void;
}

export function subtitleProxyUrl(guid: string): string {
  return `/app/fntvplus/api/bridge/webapp/stream/subtitle/${encodeURIComponent(guid)}`;
}

/** 挂 JASSUB 到 video 元素。不可用返回 null。 */
export async function attachJassub(
  video: HTMLVideoElement,
  opts: { availableFonts?: Record<string, ArrayBuffer> } = {},
): Promise<JassubHandle | null> {
  try {
    const jassub = new JASSUB({
      video,
      subContent: EMPTY_ASS,
      workerUrl: new URL("jassub/dist/jassub-worker.js", import.meta.url).href,
      wasmUrl: new URL("jassub/dist/jassub-worker.wasm", import.meta.url).href,
      availableFonts: (opts.availableFonts ?? {}) as any,
      fallbackFont: "Noto Sans CJK SC",
      prescaleFactor: 1.0,
    });
    return {
      setContent(assText: string) {
        (jassub as any).setTrack(assText || EMPTY_ASS);
      },
      setTimeOffset(sec: number) {
        try {
          (jassub as any).timeOffset = sec;
        } catch {
          /* ignore */
        }
      },
      clear() {
        try {
          (jassub as any).setTrack(EMPTY_ASS);
        } catch {
          /* ignore */
        }
      },
      detach() {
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
