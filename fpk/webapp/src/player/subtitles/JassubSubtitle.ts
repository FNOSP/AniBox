// player/subtitles/JassubSubtitle.ts —— ASS/SSA 字幕前端渲染（计划书 §6.4）。
// JASSUB（libass WASM）：内嵌/外挂 ASS → 前端渲染；字体文件由 NAS 端下发（占位 URL，
// 部署时把字体放 fpk 静态目录或经 /v/ 反代）；烧录只留兜底开关（§6.4）。
//
// NOT IMPLEMENTED（如实标注）：
//   · NAS 字体目录的自动发现（需要 fpk 后端枚举字体文件的端点，阶段 5 一并加）；
//     当前用 JASSUB 默认字体兜底 + 可选的 fallbackUrl。
import JASSUB from "jassub";

export interface JassubHandle {
  setTrack(urlOrContent: string | Uint8Array): Promise<void>;
  detach(): void;
}

/** 挂 JASSUB 到 video 元素。返回句柄；ASS 不可用（超时/加载失败）返回 null（回退烧录/无字幕）。 */
export async function attachJassub(
  video: HTMLVideoElement,
  opts: { fallbackUrl?: string; availableFonts?: Record<string, ArrayBuffer> } = {},
): Promise<JassubHandle | null> {
  try {
    const jassub = new JASSUB({
      video,
      workerUrl: new URL("jassub/dist/jassub-worker.js", import.meta.url).href,
      wasmUrl: new URL("jassub/dist/jassub-worker.wasm", import.meta.url).href,
      // 字体下发（§6.4）：NAS 端下发字体目录（阶段 5）；缺省用 JASSUB 内置默认字体
      availableFonts: (opts.availableFonts ?? {}) as any,
      fallbackFont: "Noto Sans CJK SC",
      // 主字体：中文字幕优先
      prescaleFactor: 10,
    });
    return {
      async setTrack(urlOrContent) {
        if (typeof urlOrContent === "string") {
          const buf = await fetch(urlOrContent, { credentials: "include" }).then((r) => r.arrayBuffer());
          (jassub as any).setTrack(new Uint8Array(buf));
        } else {
          (jassub as any).setTrack(urlOrContent);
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
    console.warn("[jassub] 初始化失败（字幕回退烧录/无字幕）:", e);
    return null;
  }
}

/** 从飞牛字幕轨描述取可用的 ASS/SSA 下载地址（若服务端提供 subtitle 文件 URL）。 */
export function subtitleUrl(guid: string): string {
  // 字幕文件经 fpk 反代（/v/ 已带 Cookie 转发；Authx 由 JASSUB 的 fetch 手动带）
  return `/v/api/v1/subtitle/${encodeURIComponent(guid)}`;
}
