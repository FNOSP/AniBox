// player/quality.ts —— 清晰度决策与三分支换档（1:1 对齐飞牛官方原生网页 /v/ 协议）。
//
// 关键口径（飞牛实测）：
//   1. /v/api/v1/stream 返回的 qualities[] 中：
//      · resolution 为飞牛格式（"8k" / "4k" / "1080" / "720" / "480" / "360"，无 p 后缀）；
//      · bitrate 单位为 bps（例如 1080p 原画约 12,000,000，绝非 kbps！）；
//      · 第 0 项即原画（isRemux=true）。
//   2. 换档三分支：
//      ① 目标为原画且浏览器支持原画直连 → 走 /v/api/v1/media/range/{mediaGuid}（已在直连则不重开流）；
//      ② 目标为原画但浏览器不支持直连 → 用 tiers[0] 原画分辨率与满码率（bps）走飞牛高码率转码；
//      ③ 目标为其他清晰度 → 走 transcode 端点（带 oldPlayLink 优先 media.resetQuality 原地换档）。

import { requestTranscode } from "../api/detailData";
import { pickTranscodeVideoEncoder } from "./engine/MediaEngine";

export interface QualityTier {
  resolution: string;
  /** 码率（严格单位：bps） */
  bitrate: number;
  height: number;
  isRemux?: boolean;
  isM3u8?: boolean;
  url?: string;
}

/** 唯一档位标识（区分同分辨率不同码率，如 1080p 原画 12Mbps vs 1080p 转码 8Mbps）。 */
export function tierKey(t: Pick<QualityTier, "resolution" | "bitrate">): string {
  return `${String(t.resolution || "").trim().toLowerCase()}#${Math.round(Number(t.bitrate) || 0)}`;
}

/** 将飞牛原始 resolution（"1080" / "720" / "4k" / "8k"）格式化为人类易读标签（"1080p" / "4K" / "8K"）。 */
export function formatResolutionLabel(resolution: string, height: number): string {
  const res = String(resolution || "").trim().toLowerCase();
  if (height >= 4320 || res === "8k") return "8K";
  if (height >= 2160 || res === "4k") return "4K";
  if (height > 0) return `${height}p`;
  if (!res) return "原画";
  if (/^\d+$/.test(res)) return `${res}p`;
  if (/^\d+k$/.test(res)) return res.toUpperCase();
  return resolution;
}

/** 根据高度推导飞牛原生 resolution 字符串（无 p 后缀，极端 qualities 为空时兜底）。 */
export function fnResolutionForHeight(height: number): string {
  if (height >= 4320) return "8k";
  if (height >= 2160) return "4k";
  if (height >= 1440) return "1440";
  if (height >= 1080) return "1080";
  if (height >= 720) return "720";
  return "480";
}

/** 极端情况下 qualities 与 videoBitrate 均缺失时的高画质默认码率（严格 bps）。 */
export function defaultBitrateForHeight(height: number): number {
  if (height >= 2160) return 25_000_000;
  if (height >= 1440) return 16_000_000;
  if (height >= 1080) return 10_000_000;
  if (height >= 720) return 5_000_000;
  return 2_500_000;
}

/** 防御性确保码率单位为 bps（避免任何异常路径误传 kbps 如 8000 把画面压糊）。 */
export function ensureBps(bitrate: number, fallbackHeight = 1080): number {
  const n = Math.round(Number(bitrate) || 0);
  if (n <= 0) return defaultBitrateForHeight(fallbackHeight);
  if (n < 100_000) return n * 1000;
  return n;
}

/** 原画判定：height<=0 且未指定具体非原画档位，或该档标记为 isRemux。 */
export function isOriginalQuality(height: number, tiers: QualityTier[], targetTier?: QualityTier): boolean {
  if (targetTier) return !!targetTier.isRemux;
  if (height <= 0) return true;
  const first = tiers[0];
  if (first?.isRemux && first.height === height && tiers.filter((t) => t.height === height).length === 1) {
    return true;
  }
  return false;
}

/** video_encoder 按源编码与浏览器能力选（对齐飞牛官方 xfe）。 */
export function pickVideoEncoder(codecName: string, profile?: string): "hevc" | "h264" {
  return pickTranscodeVideoEncoder(codecName, profile);
}

/** 换档执行（供 PlaybackManager 调）。 */
export async function switchQuality(opts: {
  itemGuid: string;
  height: number;
  targetTier?: QualityTier;
  tiers: QualityTier[];
  /** 当前片源 + 浏览器是否支持原画无损直连 */
  canDirectOriginal: boolean;
  mediaGuid?: string;
  fileGuid: string;
  videoGuid?: string;
  audioGuid?: string;
  subtitleGuid?: string;
  codecName?: string;
  codecProfile?: string;
  channels?: number;
  forcedSdr?: number;
  sourceHeight?: number;
  sourceBitrate?: number;
  /** 当前正在播的转码会话地址（空 = 当前是直链）。 */
  currentTranscodeLink: string;
  /** 当前是否直链。 */
  isDirect: boolean;
  startSeconds: number;
}): Promise<{
  playLink: string | null;
  needReload: boolean;
  inPlace: boolean;
  mode: "direct" | "transcode";
  tier: QualityTier | null;
  bitrate: number;
}> {
  const original = isOriginalQuality(opts.height, opts.tiers, opts.targetTier);

  // ① 原画且浏览器支持无损直连
  if (original && opts.canDirectOriginal) {
    const remuxTier = opts.tiers.find((t) => t.isRemux) ?? opts.tiers[0] ?? null;
    if (opts.isDirect) {
      return {
        playLink: null,
        needReload: false,
        inPlace: false,
        mode: "direct",
        tier: remuxTier,
        bitrate: remuxTier?.bitrate || opts.sourceBitrate || 0,
      };
    }
    return {
      playLink: null,
      needReload: true,
      inPlace: false,
      mode: "direct",
      tier: remuxTier,
      bitrate: remuxTier?.bitrate || opts.sourceBitrate || 0,
    };
  }

  // ② 选定转码档位：原画不可直连时用最高原画档（tiers[0]），其余用指定档位
  let tier: QualityTier | undefined = opts.targetTier;
  if (!tier) {
    if (original) {
      tier = opts.tiers[0];
    } else {
      // 同高度存在原画+转码时，若用户显式选高度优先匹配非 remux 转码档，否则取同高度首项
      tier =
        opts.tiers.find((t) => !t.isRemux && t.height === opts.height) ??
        opts.tiers.find((t) => t.height === opts.height);
    }
  }

  const fallbackH = opts.height > 0 ? opts.height : opts.sourceHeight || 1080;
  const resolution = tier?.resolution || fnResolutionForHeight(fallbackH);
  const bitrate = ensureBps(
    tier?.bitrate || (original ? opts.sourceBitrate || 0 : 0),
    tier?.height || fallbackH,
  );
  const effectiveTier: QualityTier = tier ?? {
    resolution,
    bitrate,
    height: fallbackH,
    isRemux: original,
  };

  console.info(
    `[quality] → 请求转码会话: ${resolution} @ ${(bitrate / 1_000_000).toFixed(2)}Mbps（oldPlayLink=${opts.currentTranscodeLink ? "有" : "无"}）`,
  );
  const r = await requestTranscode({
    itemGuid: opts.itemGuid,
    mediaGuid: opts.mediaGuid,
    fileGuid: opts.fileGuid,
    videoGuid: opts.videoGuid,
    audioGuid: opts.audioGuid,
    subtitleGuid: opts.subtitleGuid,
    videoEncoder: pickVideoEncoder(opts.codecName ?? "", opts.codecProfile),
    resolution,
    bitrate,
    channels: opts.channels,
    forcedSdr: opts.forcedSdr,
    startSeconds: Math.floor(opts.startSeconds),
    oldPlayLink: opts.currentTranscodeLink || undefined,
  });
  console.info(`[quality] ← 转码会话: ${r.playLink} inPlace=${r.inPlace}`);
  return {
    playLink: r.playLink,
    needReload: !r.inPlace,
    inPlace: r.inPlace,
    mode: "transcode",
    tier: effectiveTier,
    bitrate: r.bitrate || bitrate,
  };
}

/** 档位归一与去重排序：原画（isRemux=true）恒排第 0 位，其余按高度降序、码率降序，同分辨率不同码率完整保留。 */
export function normalizeTiers(raw: any[]): QualityTier[] {
  const mapped: QualityTier[] = (raw ?? [])
    .map((q, idx) => {
      const resolution = String(q?.resolution ?? "").trim();
      const height = Number(q?.height) || 0;
      const rawBr = Number(q?.bitrate) || 0;
      const bitrate = rawBr > 0 && rawBr < 100_000 ? rawBr * 1000 : rawBr;
      return {
        resolution,
        bitrate,
        height,
        isRemux: typeof q?.isRemux === "boolean" ? q.isRemux : idx === 0,
        isM3u8: !!q?.isM3u8,
        url: typeof q?.url === "string" && q.url ? q.url : undefined,
      };
    })
    .filter((t) => t.height > 0 && t.resolution !== "");

  mapped.sort((a, b) => {
    if (!!a.isRemux !== !!b.isRemux) return a.isRemux ? -1 : 1;
    return b.height - a.height || b.bitrate - a.bitrate;
  });

  const seen = new Set<string>();
  const out: QualityTier[] = [];
  for (const t of mapped) {
    const k = tierKey(t);
    if (seen.has(k)) continue;
    seen.add(k);
    out.push(t);
  }
  return out;
}
