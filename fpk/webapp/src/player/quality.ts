// player/quality.ts —— 清晰度决策与三分支换档（照桌面 lc-2305~2311 逆向结论）。
//
// 三分支（§6.3）：
//   ① 已在直链 + 目标是原画 → 只更新状态不重开流；
//   ② 转码中换档 → transcode 端点带 oldPlayLink → media.resetQuality 原地换档（同一
//      m3u8 不 reload）——这是主路径；
//   ③ 直链 → 转码（或原地失败退化）→ play/play 新建会话 + reload。
//
// 原画判定（FlyNarwhal supportsDirectLink 口径）：height=0（菜单原画项）或该档就是最高档
// → 原始文件直读；直链只对原画可用，其它档必须转码。

import { requestTranscode } from "../api/detailData";

export interface QualityTier {
  resolution: string;
  bitrate: number;
  height: number;
}

/** 原画判定：height<=0 或该档 == 最高档。 */
export function isOriginalQuality(height: number, tiers: QualityTier[]): boolean {
  if (height <= 0) return true;
  const tier = tiers.find((t) => t.height === height);
  const max = tiers.reduce((m, t) => Math.max(m, t.height), 0);
  return !!tier && tier.height >= max;
}

/** video_encoder 按源编码选（lc-2309：hevc/av1/vp8/vp9 → hevc，其余 → h264）。 */
export function pickVideoEncoder(codecName: string): "hevc" | "h264" {
  const c = (codecName || "").toLowerCase().trim();
  if (["hevc", "h265", "av1", "vp8", "vp9"].includes(c)) return "hevc";
  return "h264";
}

/** 换档执行（供 PlaybackManager 调）。返回 {playLink, needReload, inPlace}。
 *  直链 → 原画：needReload=false（已经在直链上，只更新状态）。
 */
export async function switchQuality(opts: {
  itemGuid: string;
  height: number;
  tiers: QualityTier[];
  mediaGuid?: string;
  fileGuid: string;
  videoGuid?: string;
  audioGuid?: string;
  subtitleGuid?: string;
  codecName?: string;
  /** 当前正在播的转码会话地址（空 = 当前是直链）。 */
  currentTranscodeLink: string;
  /** 当前是否直链。 */
  isDirect: boolean;
  startSeconds: number;
}): Promise<{ playLink: string | null; needReload: boolean; inPlace: boolean; mode: "direct" | "transcode" }> {
  const original = isOriginalQuality(opts.height, opts.tiers);

  // ① 已在直链 + 目标原画 → 只更新状态，不重开（lc-2305 分支①）
  if (original && opts.isDirect) {
    return { playLink: null, needReload: false, inPlace: false, mode: "direct" };
  }
  // ② 直链 → 原画但当前是转码：回直链（必须换流：m3u8 → range）
  if (original && !opts.isDirect) {
    return { playLink: null, needReload: true, inPlace: false, mode: "direct" };
  }

  // ③ 转码档位：走 transcode 端点（原地换档主路径在 Go 侧）
  const tier = opts.tiers.find((t) => t.height === opts.height);
  if (!tier) throw new Error(`没有 ${opts.height}p 这个档位`);
  // [lc-2311] 请求前后都要打点（超时 12s 由 fetch 层控制）
  console.info(
    `[quality] → 请求转码会话: ${tier.resolution} @ ${Math.round(tier.bitrate / 1000)}kbps（oldPlayLink=${opts.currentTranscodeLink ? "有" : "无"}）`,
  );
  const r = await requestTranscode({
    itemGuid: opts.itemGuid,
    mediaGuid: opts.mediaGuid,
    fileGuid: opts.fileGuid, // [lc-2307] play/play 的 media_guid 必须是 FileStream.guid
    videoGuid: opts.videoGuid,
    audioGuid: opts.audioGuid,
    subtitleGuid: opts.subtitleGuid,
    videoEncoder: pickVideoEncoder(opts.codecName ?? ""),
    resolution: tier.resolution,
    bitrate: tier.bitrate,
    startSeconds: Math.floor(opts.startSeconds),
    oldPlayLink: opts.currentTranscodeLink || undefined,
  });
  console.info(`[quality] ← 转码会话: ${r.playLink} inPlace=${r.inPlace}`);
  // 原地换档（同一 m3u8）不需要 reload；新建会话需要
  return { playLink: r.playLink, needReload: !r.inPlace, inPlace: r.inPlace, mode: "transcode" };
}

/** 档位去重与排序（照桌面 lc-2305：按高度降序、同高度保留最高码率——Go 侧已做，前端防御性重复）。 */
export function normalizeTiers(raw: any[]): QualityTier[] {
  const tiers = (raw ?? [])
    .map((q) => ({
      resolution: String(q?.resolution ?? "").trim(),
      bitrate: Number(q?.bitrate) || 0,
      height: Number(q?.height) || 0,
    }))
    .filter((t) => t.height > 0);
  tiers.sort((a, b) => b.height - a.height || b.bitrate - a.bitrate);
  return tiers;
}
