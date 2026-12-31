// player/PlaybackManager.ts —— 网页播放器编排核心（1:1 对齐飞牛官方原生网页播放链路）。
//
// 核心链路：
//   1. 起播：play/info(guid, mediaGuid) → qualities(guid, mediaGuid) 拿完整流信息与原样清晰度档位；
//   2. 流决策（对齐飞牛官方 k2/RawFile）：
//      · 浏览器可原生直连（MP4/MOV/MKV/WebM + H.264/HEVC/AV1/VP9 + AAC/MP3/FLAC/Opus 等）→
//        直接走 /app/anibox/api/bridge/webapp/stream/direct/{guid}?mediaGuid=...&ext=... 无损原画直连；
//      · 原画直连起播阶段若遇浏览器解封装/解码异常 → 自动静默无感回退飞牛原画最高码率 HLS 转码；
//      · 不支持直连时直接走飞牛高码率转码（原样 resolution + 严格 bps bitrate + 按浏览器能力选编码/声道/HDR映射）；
//   3. 清晰度切换：原画直连 / media.resetQuality 原地换档 / 新建转码会话（精确支持同分辨率多码率）；
//   4. 音轨切换：转码态优先 media.resetAudio 原地切轨，切回默认音轨且原画可直连时自动恢复无损直连；
//   5. 进度双向同步（10s 自动 + 事件即时 + 显式 media.quit 释放会话）。

import { invoke } from "@/platform";
import { HlsEngine } from "./engine/HlsEngine";
import { WasmEngine, probeWasmDecoder, hasSharedArrayBuffer } from "./engine/WasmEngine";
import {
  canDirectPlayNative,
  detectHdrKind,
  hasWebCodecsHevc,
  pickTranscodeChannels,
  pickTranscodeVideoEncoder,
  readHdrColorMode,
  saveHdrColorMode,
  shouldForceSdr,
  type HdrColorMode,
  type HdrKind,
  type HdrVideoMeta,
  type MediaEngine,
  type MediaEngineEvents,
  type TrackDesc,
} from "./engine/MediaEngine";
import { withTimeout } from "./withTimeout";
import {
  fetchPlayInfo,
  fetchQualities,
  requestResetAudio,
  requestResetSubtitle,
  requestTranscode,
  stopStream,
} from "../api/detailData";
import {
  ensureBps,
  fnResolutionForHeight,
  formatResolutionLabel,
  normalizeTiers,
  switchQuality,
  tierKey,
  type QualityTier,
} from "./quality";
import { ProgressReporter } from "./progress";
import {
  buildNasProxyDirectUrl,
  buildNasProxyHlsUrl,
  probeWebStreamDiagnose,
} from "./streamFallbackHelper";
import type { PlayTarget } from "../types";

export type PlayBadge =
  | { state: "native"; reason: string }
  | { state: "transcode"; reason: string }
  | { state: "wasm"; reason: string }
  | { state: "direct-proxy"; reason: string };

export interface MediaSourceStats {
  container: string;
  wrapper: string;
  videoCodec: string;
  videoProfile: string;
  sourceWidth: number;
  sourceHeight: number;
  /** 片源原始视频码率（bps） */
  videoBitrate: number;
  /** 当前实际播放通道码率（bps：直连=片源码率，转码=所选档位码率） */
  activeBitrate: number;
  videoFps: number;
  colorTransfer: string;
  colorPrimaries: string;
  colorRangeType: string;
  bitDepth: number;
  dvProfile: number;
  hdrKind: HdrKind;
  audioCodec: string;
  audioBitrate: number;
  audioChannels: number;
  audioLanguage: string;
  fileName: string;
}

export interface PlaybackSnapshot {
  badge: PlayBadge;
  tiers: QualityTier[];
  currentHeight: number;
  currentTierKey: string;
  currentTierLabel: string;
  canDirectOriginal: boolean;
  hdrColorMode: HdrColorMode;
  hdrKind: HdrKind;
  forcedSdrActive: boolean;
  currentAudioGuid: string;
  currentBurnInSubGuid: string;
  /** 当前播放文件的 media_guid（供飞牛原生在线字幕搜索/下载使用） */
  mediaGuid: string;
  /** 服务端内嵌字幕模式：none=无，vtt=HLS WebVTT 分片轨（可自定义样式），burnin=位图硬烧录 */
  currentServerSubMode: "none" | "vtt" | "burnin";
  isStrm: boolean;
  /** 是否为网盘/STRM/云存储媒体（直连网盘大文件不走独立 ffmpeg 抽轨，内嵌字幕直走飞牛 HLS WebVTT） */
  isCloudMedia: boolean;
  audioTracks: TrackDesc[];
  subtitleTracks: TrackDesc[];
  positionSec: number;
  durationSec: number;
  sourceMeta: MediaSourceStats;
  isLive: boolean;
}

export interface PlaybackManagerEvents {
  onSnapshot?(s: PlaybackSnapshot): void;
  onEngineReady?(engine: MediaEngine): void;
  onError?(e: Error): void;
}

const EMPTY_META: MediaSourceStats = {
  container: "",
  wrapper: "",
  videoCodec: "",
  videoProfile: "",
  sourceWidth: 0,
  sourceHeight: 0,
  videoBitrate: 0,
  activeBitrate: 0,
  videoFps: 0,
  colorTransfer: "",
  colorPrimaries: "",
  colorRangeType: "",
  bitDepth: 0,
  dvProfile: 0,
  hdrKind: "none",
  audioCodec: "",
  audioBitrate: 0,
  audioChannels: 0,
  audioLanguage: "",
  fileName: "",
};

export class PlaybackManager {
  private engine: MediaEngine | null = null;
  private reporter: ProgressReporter;
  private ev: PlaybackManagerEvents = {};
  private target: PlayTarget | null = null;
  private playInfo: any = null;
  private qualities: any = null;
  private tiers: QualityTier[] = [];
  private currentHeight = 0;
  private currentTierKey = "original";
  private currentAudioGuid = "";
  private currentBurnInSubGuid = "";
  private currentServerSubMode: "none" | "vtt" | "burnin" = "none";
  private isStrm = false;
  private isCloudMedia = false;
  private hasDirectLink = false;
  private directLinkIsM3u8 = false;
  private directLinkUrl = "";
  private hdrColorMode: HdrColorMode = readHdrColorMode();
  private forcedSdrActive = false;
  private currentLink = "";
  private isTranscode = false;
  private isLive = false;
  private canDirectOriginal = false;
  private directFallbackArmed = false;
  private directFallbackUsed = false;
  private directStable = false;
  /** 仅当视频真正开始出画且已过初始续播点对齐后，才允许将当前位置上报覆盖服务端历史记录 */
  private playbackStableForReport = false;
  private pendingResumeTargetSec = 0;
  private directFallbackFn: ((err: Error) => Promise<void>) | null = null;
  private nasFallbackUsed = false;
  private manualTranscodeFn: (() => Promise<void>) | null = null;
  private activeItemGuid = "";
  private activeMediaGuid = "";
  private activeTransportMode: "direct" | "nas" = "direct";
  private transcodeSafeRetryUsed = false;
  private transcodeSafeRetryFn: ((err: Error) => Promise<void>) | null = null;
  private transcodeNetRetryCount = 0;
  private transcodeNetRetryFn: ((err: Error, dropSub: boolean) => Promise<void>) | null = null;
  private directWatchdogTimer: number | null = null;
  private seekSeq = 0;
  private badge: PlayBadge = { state: "native", reason: "" };
  private audioTracks: TrackDesc[] = [];
  private subtitleTracks: TrackDesc[] = [];
  private sourceMeta: MediaSourceStats = { ...EMPTY_META };
  private destroyed = false;
  private localKey: string;
  /** 直连软解开关（WasmEngine 留作扩展，默认走原生无损直连或飞牛高码率转码）。 */
  directMode: "smart" | "force" | "off" = "off";

  constructor(localKey: string, events: PlaybackManagerEvents = {}) {
    this.localKey = localKey;
    this.ev = events;
    this.reporter = new ProgressReporter(localKey);
  }

  /** 起播：先挂干净的 HlsEngine <video>，再走飞牛官方同源流决策与加载。 */
  async start(target: PlayTarget, engineHost: HTMLElement, events: MediaEngineEvents): Promise<void> {
    this.target = target;
    this.isLive = false;
    this.currentBurnInSubGuid = "";
    this.currentServerSubMode = "none";
    this.isStrm = false;
    this.isCloudMedia = false;
    this.hasDirectLink = false;
    this.directLinkIsM3u8 = false;
    this.directLinkUrl = "";
    this.hdrColorMode = readHdrColorMode();
    this.forcedSdrActive = false;
    this.canDirectOriginal = false;
    this.directFallbackArmed = false;
    this.directFallbackUsed = false;
    this.directStable = false;
    this.playbackStableForReport = false;
    this.pendingResumeTargetSec = 0;
    this.directFallbackFn = null;
    this.nasFallbackUsed = false;
    this.manualTranscodeFn = null;
    this.activeItemGuid = target.guid;
    this.activeMediaGuid = target.mediaGuid || "";
    this.activeTransportMode = "direct";
    this.transcodeSafeRetryUsed = false;
    this.transcodeSafeRetryFn = null;
    this.transcodeNetRetryCount = 0;
    this.transcodeNetRetryFn = null;
    this.clearDirectWatchdog();

    const triggerTranscodeNetRecover = (err: Error) => {
      if (
        this.destroyed ||
        !this.isTranscode ||
        this.isLive ||
        !this.transcodeNetRetryFn
      ) {
        return false;
      }
      const msg = String(err?.message ?? err ?? "");
      if (!/fragLoadError|fragLoadTimeOut|levelLoadError|levelLoadTimeOut|manifestLoadError|网络加载失败/i.test(msg)) {
        return false;
      }
      // 最多自动重建 2 次：第 1 次保留当前字幕重建会话；若仍失败且当前启用了服务端内嵌字幕，第 2 次降级关闭内嵌字幕保活视频
      const maxRecover = this.currentBurnInSubGuid ? 2 : 1;
      if (this.transcodeNetRetryCount >= maxRecover) {
        return false;
      }
      this.transcodeNetRetryCount += 1;
      const dropSub = this.transcodeNetRetryCount >= 2 && !!this.currentBurnInSubGuid;
      console.warn(
        `[playback] HLS 分片网络加载失败，自动重建转码会话 (第 ${this.transcodeNetRetryCount} 次${dropSub ? "，降级关闭内嵌字幕" : ""}):`,
        err,
      );
      void this.transcodeNetRetryFn(err, dropSub).catch((retryErr) => {
        if (!this.destroyed) {
          events.onError?.(retryErr instanceof Error ? retryErr : new Error(String(retryErr)));
        }
      });
      return true;
    };

    const triggerTranscodeSafeFallback = (err: Error) => {
      if (
        this.destroyed ||
        !this.isTranscode ||
        this.isLive ||
        this.transcodeSafeRetryUsed ||
        !this.transcodeSafeRetryFn
      ) {
        return false;
      }
      const msg = String(err?.message ?? err ?? "");
      if (!/fragParsingError|bufferAddCodecError|bufferAppendError|媒体解码失败/i.test(msg)) {
        return false;
      }
      this.transcodeSafeRetryUsed = true;
      console.warn("[playback] HLS 分片解码失败，自动切至安全兼容模式（H.264 + AAC 2ch + SDR）重建转码:", err);
      void this.transcodeSafeRetryFn(err).catch((retryErr) => {
        if (!this.destroyed) {
          events.onError?.(retryErr instanceof Error ? retryErr : new Error(String(retryErr)));
        }
      });
      return true;
    };

    const reportFinalError = (err: Error) => {
      if (this.destroyed) return;
      const baseMsg = String(err?.message ?? err ?? "播放失败");
      if (!this.isLive && this.activeItemGuid && this.activeMediaGuid && !baseMsg.includes("http=")) {
        void probeWebStreamDiagnose(this.activeItemGuid, this.activeMediaGuid, this.activeTransportMode).then(
          (diag) => {
            if (this.destroyed) return;
            const full = diag?.diagnostic ? `${baseMsg}\n${diag.diagnostic}` : baseMsg;
            events.onError?.(new Error(full));
          },
        );
        return;
      }
      events.onError?.(err);
    };

    const triggerDirectFallback = (err: Error) => {
      if (
        this.destroyed ||
        this.isTranscode ||
        !this.directFallbackArmed ||
        this.directFallbackUsed ||
        this.directStable ||
        !this.directFallbackFn
      ) {
        return false;
      }
      this.clearDirectWatchdog();
      this.directFallbackArmed = false;
      this.directFallbackUsed = true;
      console.warn("[playback] 当前直连通道起播受限，执行下一级回退:", err);
      void this.directFallbackFn(err).catch((fallbackErr) => {
        if (!this.destroyed) {
          reportFinalError(fallbackErr instanceof Error ? fallbackErr : new Error(String(fallbackErr)));
        }
      });
      return true;
    };

    // 包装引擎事件：直连起播阶段先回退 NAS media/range(X-Wp-Header) 零转码中转，仍不行再回退 play/play 兜底并输出头诊断
    const wrappedEvents: MediaEngineEvents = {
      ...events,
      onCanPlay: () => {
        if (!this.isTranscode) {
          this.clearDirectWatchdog();
        }
        events.onCanPlay?.();
      },
      onPlaying: () => {
        if (!this.isTranscode) {
          this.clearDirectWatchdog();
          this.directStable = true;
          this.directFallbackArmed = false;
        } else {
          // 转码流稳定出画后归零会话重建计数，确保后续长时间播放仍可自愈
          this.transcodeNetRetryCount = 0;
        }
        this.playbackStableForReport = true;
        events.onPlaying?.();
      },
      onError: (err: Error) => {
        if (triggerDirectFallback(err)) return;
        if (triggerTranscodeNetRecover(err)) return;
        if (triggerTranscodeSafeFallback(err)) return;
        reportFinalError(err);
      },
    };

    const eng = new HlsEngine(wrappedEvents);
    await this.startEngine(eng, engineHost);
    this.badge = { state: "transcode", reason: "正在起播" };
    this.emitSnapshot();

    // ① play/info 与 qualities 并行起播（绝大多数场景 target.guid 即 itemGuid，直接省掉一轮 RTT）
    const prefetchedMediaGuid = String(target.mediaGuid ?? "").trim();
    const prefetchQualitiesP = withTimeout(
      fetchQualities(target.guid, prefetchedMediaGuid ? { mediaGuid: prefetchedMediaGuid } : { sourceIndex: 0 }),
      "媒体信息",
    ).then(
      (data) => ({ ok: true as const, data }),
      (err) => ({ ok: false as const, err }),
    );
    const info = await withTimeout(fetchPlayInfo(target.guid, target.mediaGuid), "播放信息");
    if (this.destroyed) return;
    this.playInfo = info;
    const item = info?.item ?? {};
    const itemGuid = String(item.guid ?? target.guid);
    const preferredMediaGuid = String(target.mediaGuid ?? info?.media_guid ?? item.media_guid ?? "").trim();
    let resumeSec = target.fromStart
      ? 0
      : (Number(info?.ts ?? info?.play_ts ?? item.ts ?? item.play_ts ?? 0) || 0);
    if (!target.fromStart && resumeSec <= 0) {
      // 飞牛 play/info 偶发未同步到刚写入的进度时，兜底读取本地观影台账未看完记录
      try {
        const mod = await import("../lib/watchHistoryLocal");
        const localEntry = mod.getLocalEntry(itemGuid) ?? mod.getLocalEntry(target.guid);
        if (localEntry && !localEntry.finished && localEntry.positionMs > 5000) {
          resumeSec = Math.floor(localEntry.positionMs / 1000);
        }
      } catch {
        /* ignore */
      }
    }
    if (target.fromStart) {
      // 从头开始播放：归零服务端播放进度（不阻塞起播）
      void invoke("report_watch_progress", {
        payload: {
          media_guid: preferredMediaGuid,
          item_guid: itemGuid,
          ts: 0,
        },
      }).catch(() => {});
    }
    const knownDuration = Number(item.duration ?? info?.duration ?? 0) || 0;
    if (knownDuration > 0 && (resumeSec >= knownDuration - 30 || resumeSec >= knownDuration)) {
      resumeSec = 0;
    }
    this.pendingResumeTargetSec = resumeSec;

    // 直播流优先直连 HLS
    const liveUrl = (info as any)?.live_url ?? (info as any)?.liveUrl;
    if (liveUrl) {
      this.isLive = true;
      await this.startHls(liveUrl, engineHost, wrappedEvents, itemGuid, 0, "直播");
      this.engine?.play();
      return;
    }

    // ② 复用并行预取的 qualities；若 itemGuid 或目标 mediaGuid 与预取不一致再精确重拉
    let qs: any = null;
    let qualitiesErr = "";
    try {
      const pre = await prefetchQualitiesP;
      if (this.destroyed) return;
      const preMediaGuid = pre.ok ? String(pre.data?.mediaGuid ?? "").trim() : "";
      const canReuse =
        pre.ok &&
        itemGuid === target.guid &&
        (!preferredMediaGuid || !preMediaGuid || preMediaGuid === preferredMediaGuid);
      if (canReuse) {
        qs = pre.data;
      } else {
        qs = await withTimeout(
          fetchQualities(itemGuid, preferredMediaGuid ? { mediaGuid: preferredMediaGuid } : { sourceIndex: 0 }),
          "媒体信息",
        );
      }
      if (this.destroyed) return;
      this.qualities = qs;
      this.tiers = normalizeTiers(qs?.qualities ?? []);
      this.audioTracks = toTrackDescs(qs?.mediainfo?.audio_streams_full ?? qs?.mediainfo?.audio_streams);
      this.subtitleTracks = toSubtitleDescs(qs?.mediainfo?.subtitle_streams, String(qs?.mediaGuid ?? ""));
    } catch (e: any) {
      qualitiesErr = String(e?.message ?? e);
      console.warn("[playback] qualities 获取失败:", e);
    }

    const fileGuid = String(qs?.fileGuid ?? "");
    const mediaGuid = String(qs?.mediaGuid ?? preferredMediaGuid ?? "").trim();
    const videoGuid = String(qs?.videoGuid ?? "");
    const preferredAudio = String(info?.audio_guid ?? "").trim();
    const audioGuid = String(
      (preferredAudio && this.audioTracks.some((a) => a.guid === preferredAudio) ? preferredAudio : "") ||
        qs?.audioGuid ||
        this.audioTracks.find((a) => a.isDefault)?.guid ||
        this.audioTracks[0]?.guid ||
        "",
    );
    this.currentAudioGuid = audioGuid;

    if (!fileGuid) {
      const detail = qualitiesErr ? `（${qualitiesErr}）` : "";
      throw new Error(`无法获取媒体流信息${detail}，该条目可能暂无视频文件或登录已过期。`);
    }

    const fileName = String((qs?.mediainfo?.file_stream as any)?.file_name ?? "");
    const rawExt = fileName.includes(".") ? (fileName.split(".").pop() ?? "").trim() : "";
    const ext = rawExt.toLowerCase() === "strm" ? "" : rawExt;
    const vStream = (qs?.mediainfo?.video_stream as any) ?? {};
    const wrapper = String(qs?.wrapper ?? vStream.wrapper ?? "").trim();
    const cloudType = Number(qs?.cloudStorageInfo?.cloud_storage_type ?? 0) || 0;
    const dlList = Array.isArray(qs?.directLinkQualities) ? qs.directLinkQualities : [];
    const firstDL =
      dlList.find((q: any) => typeof q?.url === "string" && q.url.trim() !== "") ??
      (Array.isArray(qs?.qualities)
        ? qs.qualities.find(
            (q: any) => typeof q?.url === "string" && /^https?:\/\//i.test(q.url.trim()),
          )
        : null);
    this.isStrm = cloudType === 9001 || rawExt.toLowerCase() === "strm";
    this.hasDirectLink = !!firstDL;
    this.isCloudMedia =
      this.isStrm ||
      this.hasDirectLink ||
      cloudType > 0 ||
      Boolean(
        qs?.cloudStorageInfo?.cloud_storage_name ||
          qs?.cloudStorageInfo?.mount_type ||
          qs?.cloudStorageInfo?.remote,
      );
    this.directLinkUrl = typeof firstDL?.url === "string" ? firstDL.url.trim() : "";
    this.directLinkIsM3u8 = !!firstDL?.is_m3u8 || /\.m3u8(?:$|\?)/i.test(this.directLinkUrl);
    const rawAudioList = qs?.mediainfo?.audio_streams_full ?? qs?.mediainfo?.audio_streams ?? [];
    const selectedAudioRaw =
      (Array.isArray(rawAudioList) ? rawAudioList.find((a: any) => String(a?.guid ?? "") === audioGuid) : null) ??
      (Array.isArray(rawAudioList) ? rawAudioList[0] : null) ??
      {};
    const selectedAudioDesc = this.audioTracks.find((a) => a.guid === audioGuid) ?? this.audioTracks[0];
    const isDefaultAudio =
      this.audioTracks.length <= 1 ? true : selectedAudioDesc ? selectedAudioDesc.isDefault : true;

    const vCodec = String(qs?.codecName ?? vStream.codec_name ?? "");
    const vProfile = String(qs?.profile ?? vStream.profile ?? "");
    const aCodec = String(selectedAudioRaw?.codec_name ?? selectedAudioDesc?.codec ?? "aac");
    const rawFps =
      Number(vStream.avg_frame_rate_num ?? vStream.fps ?? 0) ||
      parseFrameRate(vStream.avg_frame_rate ?? vStream.r_frame_rate);
    const srcBitrate = Number(vStream.bps ?? this.tiers[0]?.bitrate ?? 0) || 0;

    const colorTransfer = String(vStream.color_transfer ?? "");
    const colorPrimaries = String(vStream.color_primaries ?? "");
    const colorRangeType = String(vStream.color_range_type ?? vStream.video_range ?? "");
    const bitDepth = Number(vStream.bit_depth ?? vStream.bits_per_raw_sample ?? 0) || 0;
    const dvProfile = Number(vStream.dv_profile ?? 0) || 0;
    const hdrKind = detectHdrKind({
      colorTransfer,
      colorPrimaries,
      colorRangeType,
      videoProfile: vProfile,
      bitDepth,
      dvProfile,
      fileName,
      directLinkUrl: this.directLinkUrl,
    });

    this.sourceMeta = {
      container: ext.toUpperCase() || wrapper.toUpperCase() || (this.isStrm ? "STRM" : ""),
      wrapper,
      videoCodec: vCodec.toUpperCase(),
      videoProfile: vProfile,
      sourceWidth: Number(qs?.width ?? vStream.width ?? 0) || 0,
      sourceHeight: Number(qs?.height ?? vStream.height ?? 0) || 0,
      videoBitrate: srcBitrate,
      activeBitrate: srcBitrate,
      videoFps: rawFps,
      colorTransfer,
      colorPrimaries,
      colorRangeType,
      bitDepth,
      dvProfile,
      hdrKind,
      audioCodec: aCodec.toUpperCase(),
      audioBitrate: Number(selectedAudioRaw?.bps ?? selectedAudioRaw?.bit_rate ?? 0) || 0,
      audioChannels: Number(selectedAudioRaw?.channels ?? selectedAudioDesc?.channels ?? 0) || 0,
      audioLanguage: String(selectedAudioRaw?.language ?? selectedAudioRaw?.title ?? ""),
      fileName,
    };

    // ③ 飞牛同源流决策：判断当前片源 + 浏览器能否走原画无损直连（含 STRM / 网盘直链零转码与 HDR/DV 映射检查）
    const directProbe = canDirectPlayNative({
      wrapper,
      container: ext,
      videoCodec: vCodec,
      videoProfile: vProfile,
      audioCodec: aCodec,
      isDefaultAudio,
      isStrm: this.isStrm,
      hasDirectLink: this.hasDirectLink,
      hdrMeta: this.buildHdrMeta(),
      hdrMode: this.hdrColorMode,
    });
    const allowDirectLinkM3u8 =
      this.hasDirectLink &&
      this.directLinkIsM3u8 &&
      isDefaultAudio &&
      directProbe.supported;
    this.canDirectOriginal = directProbe.supported;

    const startOriginalTranscode = async (
      reason: string,
      atSec: number,
      opts?: { forceSafeH264?: boolean; dropSub?: boolean },
    ) => {
      const remuxTier = this.tiers[0];
      const srcH = this.sourceMeta.sourceHeight || 1080;
      const safeMode = !!opts?.forceSafeH264;
      const videoEncoder = safeMode ? "h264" : pickTranscodeVideoEncoder(vCodec, vProfile);
      const forcedSdr = safeMode ? 1 : this.computeForcedSdr(videoEncoder);
      // 若本次重建要求降级关闭内嵌字幕，清零字幕状态（正常起播不靠 play/play 假激活内嵌 VTT，
      // 交由 PlayerPage 在流就绪后通过 media.resetSubtitle 真实挂载，避免 UI 显示已启用但画面无字幕）
      if (opts?.dropSub) {
        this.currentBurnInSubGuid = "";
        this.currentServerSubMode = "none";
      }
      // 网盘/STRM 4K/杜比视界高码率片源在 Web 端被迫走服务端实时色调映射/转码时，直接请求 4K 原码率
      // 极易把 NAS 算力与网盘单线程拉流吞吐双双打满导致每几秒卡顿；默认优先选 ≤1080p 流畅转码档（用户仍可在清晰度菜单手动切 4K）。
      const heavyCloudTranscode =
        (this.isStrm || this.hasDirectLink) &&
        (srcH > 1080 || (this.sourceMeta.videoBitrate > 18_000_000 && forcedSdr > 0));
      const preferSmoothTier =
        (safeMode || heavyCloudTranscode) && this.tiers.length > 1
          ? (this.tiers.find((t) => !t.isRemux && t.height > 0 && t.height <= Math.min(srcH, 1080)) ?? remuxTier)
          : remuxTier;
      const targetHeight =
        preferSmoothTier && !preferSmoothTier.isRemux
          ? preferSmoothTier.height
          : safeMode || heavyCloudTranscode
            ? Math.min(srcH, 1080)
            : srcH;
      const resolution = preferSmoothTier?.resolution || fnResolutionForHeight(targetHeight);
      const rawBitrate = ensureBps(preferSmoothTier?.bitrate || this.sourceMeta.videoBitrate, targetHeight);
      const bitrate = heavyCloudTranscode && rawBitrate > 10_000_000 ? 10_000_000 : rawBitrate;
      const channels = safeMode ? 2 : pickTranscodeChannels(this.sourceMeta.audioChannels);

      if ((safeMode || opts?.dropSub || this.isTranscode) && this.currentLink && this.isTranscode) {
        void stopStream(this.currentLink);
      }

      this.forcedSdrActive = forcedSdr > 0;
      this.badge = { state: "transcode", reason };
      this.engine?.setHlsSubtitleEnabled?.(this.currentServerSubMode === "vtt");
      this.emitSnapshot();

      const transcodeBody = {
        itemGuid,
        mediaGuid,
        fileGuid,
        videoGuid,
        audioGuid: this.currentAudioGuid || audioGuid,
        subtitleGuid: this.currentBurnInSubGuid || "",
        videoEncoder,
        resolution,
        bitrate,
        channels,
        forcedSdr,
        startSeconds: Math.floor(atSec),
        oldPlayLink: "",
      };
      // 飞牛首次为网盘/STRM 或高码率片源冷启动 FFmpeg 转码常需 15~25 秒，单次给 45s 上限；
      // 若首次偶发瞬时超时或网关波动，自动静默重试 1 次，避免用户刚进播放就看到「创建转码会话失败」必须手动点重试。
      let r: { playLink: string; inPlace: boolean; encoder?: string; bitrate?: number };
      try {
        r = await withTimeout(requestTranscode(transcodeBody), "创建转码会话", 45000);
      } catch (firstErr) {
        if (this.destroyed) return;
        console.warn("[playback] 首次创建转码会话失败，自动重试一次:", firstErr);
        this.badge = { state: "transcode", reason: "正在重连转码" };
        this.emitSnapshot();
        await new Promise((resolve) => setTimeout(resolve, 600));
        if (this.destroyed) return;
        r = await withTimeout(requestTranscode(transcodeBody), "创建转码会话", 45000);
      }
      if (this.destroyed) {
        void stopStream(r.playLink);
        return;
      }
      this.currentHeight = preferSmoothTier && !preferSmoothTier.isRemux ? preferSmoothTier.height : 0;
      this.currentTierKey = preferSmoothTier ? tierKey(preferSmoothTier) : "original";
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate || bitrate };
      await this.startHls(r.playLink, engineHost, wrappedEvents, itemGuid, atSec, reason);
      this.engine?.play();
    };

    // 注册 HLS 转码解码失败（如 fragParsingError）一次性安全降级回调：强制 H.264 + AAC 2ch + SDR 重建
    this.transcodeSafeRetryFn = async () => {
      const pos = this.engine?.position || resumeSec;
      await startOriginalTranscode("兼容模式转码", pos, { forceSafeH264: true });
    };
    // 注册 HLS 分片网络加载失败（如 fragLoadError / NAS 回收转码会话 / 切字幕冷启动超时）自动重建回调
    this.transcodeNetRetryFn = async (_err, dropSub) => {
      const pos = this.engine?.position || resumeSec;
      await startOriginalTranscode(dropSub ? "已恢复播放" : "正在重连转码", pos, { dropSub });
    };

    this.activeItemGuid = itemGuid;
    this.activeMediaGuid = mediaGuid;
    this.manualTranscodeFn = async () => {
      if (this.destroyed) return;
      this.clearDirectWatchdog();
      this.directFallbackArmed = false;
      this.canDirectOriginal = false;
      const curPos = this.engine?.position || resumeSec;
      await startOriginalTranscode("手动服务端转码", curPos);
    };

    // 统一二阶回退（对齐 Zerk-Play）：直连失败时先尝试飞牛 NAS media/range?direct_link_quality_index + X-Wp-Header
    // （并嗅探是否隐式返回 #EXTM3U 走零转码 HLS），仍不可播才进入第三阶 play/play 极端兜底。
    const startNasProxyThenTranscodeFallback = async (reasonForTranscode: string) => {
      if (this.destroyed) return;
      if (this.hasDirectLink && !this.nasFallbackUsed) {
        this.nasFallbackUsed = true;
        this.activeTransportMode = "nas";
        const probe = await probeWebStreamDiagnose(itemGuid, mediaGuid, "nas", 5000);
        if (this.destroyed) return;
        if (probe?.ok) {
          this.directStable = false;
          this.directFallbackUsed = false;
          this.directFallbackArmed = true;
          this.directFallbackFn = async () => {
            this.canDirectOriginal = false;
            await startOriginalTranscode(reasonForTranscode, resumeSec);
          };
          if (probe.isHls) {
            const nasHls = buildNasProxyHlsUrl(itemGuid, mediaGuid);
            this.badge = { state: "direct-proxy", reason: "飞牛中转 HLS" };
            this.currentLink = nasHls;
            this.isTranscode = false;
            this.emitSnapshot();
            await this.engine!.openHls(nasHls, { startSec: resumeSec });
          } else {
            const nasDirect = buildNasProxyDirectUrl(itemGuid, mediaGuid, ext || wrapper);
            this.badge = { state: "native", reason: "飞牛中转直连" };
            this.currentLink = nasDirect;
            this.isTranscode = false;
            this.emitSnapshot();
            await this.engine!.openDirect(nasDirect, { startSec: resumeSec });
          }
          this.armDirectWatchdog(() => {
            triggerDirectFallback(new Error("飞牛中转起播超时（6s 未就绪）"));
          }, 6000);
          this.engine?.play();
          return;
        }
      }
      this.canDirectOriginal = false;
      this.activeTransportMode = "nas";
      await startOriginalTranscode(reasonForTranscode, resumeSec);
    };

    // 0) 网盘/STRM 直链为 HLS m3u8 且无需 HDR→SDR 服务端映射时直接走同源外部 HLS 代理（115 自动走 wp/m3u8），零转码
    if (allowDirectLinkM3u8) {
      const url = directHlsUrl(itemGuid, mediaGuid);
      this.activeTransportMode = "direct";
      this.badge = { state: "direct-proxy", reason: this.isStrm ? "STRM 直连" : "网盘直连" };
      this.currentLink = url;
      this.isTranscode = false;
      this.forcedSdrActive = false;
      this.currentHeight = 0;
      this.currentTierKey = this.tiers[0] ? tierKey(this.tiers[0]) : "original";
      this.directStable = false;
      this.directFallbackArmed = true;
      this.directFallbackFn = async () => {
        this.directLinkIsM3u8 = false;
        await startNasProxyThenTranscodeFallback("自动兼容转码");
      };
      await this.engine!.openHls(url, { startSec: resumeSec });
      this.armDirectWatchdog(() => {
        triggerDirectFallback(new Error("STRM 直连起播超时（6s 未就绪）"));
      }, 6000);
      this.startReporting(itemGuid, resumeSec);
      this.emitSnapshot();
      this.ev.onEngineReady?.(this.engine!);
      this.engine?.play();
      return;
    }

    if (directProbe.supported) {
      // ① 原画无损直连（所有网盘直链：夸克/115/阿里/STRM 一律默认走网盘直连播放；失败先回退 NAS media/range，再极端兜底 play/play）
      const url = directUrl(itemGuid, mediaGuid, ext || wrapper, this.hasDirectLink);
      this.activeTransportMode = this.hasDirectLink ? "direct" : "nas";
      this.badge = { state: "native", reason: this.isStrm ? "STRM 直连" : this.hasDirectLink ? "网盘直连" : "" };
      this.currentLink = url;
      this.isTranscode = false;
      this.forcedSdrActive = false;
      this.currentHeight = 0;
      this.currentTierKey = this.tiers[0] ? tierKey(this.tiers[0]) : "original";
      this.directStable = false;
      this.directFallbackArmed = true;
      this.directFallbackFn = async () => {
        await startNasProxyThenTranscodeFallback("自动兼容转码");
      };
      await this.engine!.openDirect(url, { startSec: resumeSec });
      // STRM/原画直连超时快速回退（先 NAS 中转再转码兜底），避免死等黑屏
      this.armDirectWatchdog(
        () => {
          triggerDirectFallback(new Error(this.isStrm ? "STRM 直连起播超时（5s 未就绪）" : "原画直连起播超时（6s 未就绪）"));
        },
        this.isStrm ? 5000 : 6000,
      );
      this.startReporting(itemGuid, resumeSec);
      this.emitSnapshot();
      this.ev.onEngineReady?.(this.engine!);
      this.engine?.play();
      return;
    }

    // ①-b 原画因编码/音频/HDR 无法在浏览器直接硬解时，优先检查网盘云端预转码在线直连流（如夸克 SVIP 的 4K/1080P 在线流）：
    //      云端在线流已转为标准 H.264/HEVC + AAC + SDR，浏览器原生秒播、零 NAS 转码、无 1~2s HLS 切片延迟、满速不卡顿！
    if (this.hasDirectLink && isDefaultAudio && dlList.length > 1) {
      const cloudStreamIdx = dlList.findIndex((q: any, idx: number) => {
        if (idx === 0) return false;
        const u = typeof q?.url === "string" ? q.url.trim().toLowerCase() : "";
        if (!u) return false;
        const res = String(q?.resolution ?? "").trim().toLowerCase();
        if (res === "原画" || res === "original") return false;
        return true;
      });
      if (cloudStreamIdx > 0) {
        const pickedCloud = dlList[cloudStreamIdx];
        const pickedUrl = String(pickedCloud?.url ?? "").trim();
        const pickedIsM3u8 = !!pickedCloud?.is_m3u8 || /\.m3u8(?:$|\?)/i.test(pickedUrl);
        const pickedRes = String(pickedCloud?.resolution ?? "").trim();
        const cloudUrl = pickedIsM3u8
          ? directHlsUrl(itemGuid, mediaGuid, cloudStreamIdx)
          : directUrl(itemGuid, mediaGuid, "mp4", true, cloudStreamIdx);
        this.badge = {
          state: pickedIsM3u8 ? "direct-proxy" : "native",
          reason: pickedRes ? `网盘直连 ${pickedRes}` : "网盘在线直连",
        };
        this.currentLink = cloudUrl;
        this.isTranscode = false;
        this.forcedSdrActive = false;
        this.currentHeight = 0;
        this.currentTierKey = this.tiers[0] ? tierKey(this.tiers[0]) : "original";
        this.directStable = false;
        this.directFallbackArmed = true;
        this.directFallbackFn = async () => {
          this.canDirectOriginal = false;
          await startOriginalTranscode(directProbe.reason || "自动兼容转码", resumeSec);
        };
        if (pickedIsM3u8) {
          await this.engine!.openHls(cloudUrl, { startSec: resumeSec });
        } else {
          await this.engine!.openDirect(cloudUrl, { startSec: resumeSec });
        }
        this.armDirectWatchdog(() => {
          triggerDirectFallback(new Error("网盘在线直连起播超时（5s 未就绪）"));
        }, 5000);
        this.startReporting(itemGuid, resumeSec);
        this.emitSnapshot();
        this.ev.onEngineReady?.(this.engine!);
        this.engine?.play();
        return;
      }
    }

    if (this.shouldTryWasm()) {
      try {
        const probe = await probeWasmDecoder();
        if (!probe || !hasSharedArrayBuffer()) {
          throw new Error(`wasm 环境不可用 (decoder=${probe} sab=${hasSharedArrayBuffer()})`);
        }
        const url = directUrl(itemGuid, mediaGuid, ext || wrapper);
        await this.startEngine(new WasmEngine(wrappedEvents), engineHost);
        await (this.engine as WasmEngine).openDirect(url, { startSec: resumeSec });
        this.currentLink = url;
        this.isTranscode = false;
        this.currentHeight = 0;
        this.currentTierKey = this.tiers[0] ? tierKey(this.tiers[0]) : "original";
        this.badge = { state: "wasm", reason: hasWebCodecsHevc() ? "WebCodecs 硬解" : "软解" };
        this.startReporting(itemGuid, resumeSec);
        this.emitSnapshot();
        this.ev.onEngineReady?.(this.engine!);
        this.engine?.play();
        return;
      } catch (e) {
        console.warn("[playback] wasm 直连不可用，自动回退转码:", e);
        await this.startEngine(new HlsEngine(wrappedEvents), engineHost);
      }
    }

    // ② 原画高码率 HLS 转码（使用飞牛原样 resolution + 严格 bps 满码率）
    try {
      await startOriginalTranscode(directProbe.reason || "原画转码", resumeSec);
    } catch (e: any) {
      this.ev.onError?.(new Error(`转码会话创建失败: ${e?.message ?? e}`));
      throw e;
    }
  }

  /** IPTV / 直播 HLS（不经飞牛会话）。 */
  async startLive(url: string, engineHost: HTMLElement, events: MediaEngineEvents, localKey: string): Promise<void> {
    this.target = { guid: localKey, title: "直播" };
    this.localKey = localKey;
    this.isLive = true;
    this.badge = { state: "direct-proxy", reason: "" };
    await this.startHls(url, engineHost, events, localKey, 0, "直播");
    this.engine?.play();
  }

  /** 独立直链/HLS 媒体播放（红果短剧 MP4 Range 流 & 在线源同源代理 HLS/MP4，不经飞牛会话与进度上报）。 */
  async startDirectMedia(
    url: string,
    engineHost: HTMLElement,
    events: MediaEngineEvents,
    localKey: string,
    title = "播放",
    startSec = 0,
    streamKind?: "hls" | "direct",
  ): Promise<void> {
    this.target = { guid: localKey, title };
    this.localKey = localKey;
    this.isLive = false;
    this.isTranscode = false;
    this.badge = { state: "direct-proxy", reason: "" };
    if (!this.engine) {
      await this.startEngine(new HlsEngine(events), engineHost);
    }
    const isHls =
      streamKind === "hls" ||
      (streamKind !== "direct" && url.toLowerCase().includes(".m3u8"));
    if (isHls) {
      await this.engine!.openHls(url, startSec > 2 ? { startSec } : undefined);
    } else {
      await this.engine!.openDirect(url, startSec > 2 ? { startSec } : undefined);
    }
    this.currentLink = url;
    this.emitSnapshot();
    this.ev.onEngineReady?.(this.engine!);
    this.engine?.play();
  }

  private async startHls(
    url: string,
    engineHost: HTMLElement,
    events: MediaEngineEvents,
    itemGuid: string,
    resumeSec: number,
    reason: string,
  ): Promise<void> {
    if (reason === "直播") {
      this.badge = { state: "direct-proxy", reason: "" };
    } else if (this.badge.state === "native") {
      this.badge = { state: "transcode", reason };
    }
    if (!this.engine) {
      await this.startEngine(new HlsEngine(events), engineHost);
    }
    await this.engine!.openHls(url, { startSec: resumeSec });
    this.currentLink = url;
    this.isTranscode = reason !== "直播";
    if (!this.isLive) {
      this.startReporting(itemGuid, resumeSec);
    }
    this.emitSnapshot();
    this.ev.onEngineReady?.(this.engine!);
  }

  private async startEngine(engine: MediaEngine, engineHost: HTMLElement): Promise<void> {
    this.engine?.destroy();
    this.engine = engine;
    await engine.mount(engineHost);
  }

  private startReporting(itemGuid: string, resumeSec: number): void {
    const item = this.playInfo?.item ?? {};
    const root = this.playInfo ?? {};
    const pickGuid = (...vals: any[]): string => {
      for (const v of vals) {
        const s = v == null ? "" : String(v).trim();
        if (s) return s;
      }
      return "";
    };
    const pickImgVal = (v: any): string => {
      if (typeof v === "string") return v.trim();
      if (Array.isArray(v) && v.length > 0) return pickImgVal(v[0]);
      if (v && typeof v === "object") {
        return pickGuid(v.file_path, v.url, v.path, v.image, v.src);
      }
      return "";
    };
    const knownDuration = Number(this.engine?.duration || item.duration || root.duration || 0) || 0;
    const seasonNumber = Number(item.season_number ?? item.seasonNumber ?? 0) || 0;
    const episodeNumber = Number(item.episode_number ?? item.episodeNumber ?? 0) || 0;
    const tvTitle = pickGuid(item.tv_title, item.tvTitle, this.target?.tvTitle);
    const title = pickGuid(item.title, this.target?.title, tvTitle);
    const poster = pickGuid(
      pickImgVal(item.series_poster),
      pickImgVal(item.posters),
      pickImgVal(item.poster),
      pickImgVal(root.poster),
    );
    this.reporter.start(
      {
        itemGuid,
        mediaGuid: pickGuid(root.media_guid, item.media_guid, this.qualities?.mediaGuid),
        videoGuid: pickGuid(root.video_guid, item.video_guid, this.qualities?.videoGuid),
        audioGuid: pickGuid(this.currentAudioGuid, root.audio_guid, item.audio_guid, this.qualities?.audioGuid),
        subtitleGuid: pickGuid(root.subtitle_guid, item.subtitle_guid),
        playLink: this.isTranscode ? this.currentLink : undefined,
        durationSec: knownDuration,
        meta: {
          title,
          tvTitle: tvTitle || undefined,
          poster: poster || undefined,
          type: pickGuid(item.type, root.type),
          parentGuid: pickGuid(item.parent_guid, item.parentGuid, root.parent_guid),
          seriesGuid: pickGuid(item.series_guid, item.seriesGuid, item.tv_guid, root.series_guid),
          seasonNumber: seasonNumber || undefined,
          episodeNumber: episodeNumber || undefined,
          trimId: pickGuid(item.trim_id, item.trimId, root.trim_id),
        },
      },
      resumeSec,
      knownDuration,
    );
  }

  setCurrent(positionSec: number, durationSec: number): void {
    // 防止起播尚未真正出画（或续播点尚未对齐）时把 0~2s 的假位置上报覆盖飞牛服务端历史进度
    if (!this.playbackStableForReport) return;
    if (this.pendingResumeTargetSec > 5 && positionSec < 3) return;
    if (this.pendingResumeTargetSec > 0 && Math.abs(positionSec - this.pendingResumeTargetSec) <= 8) {
      this.pendingResumeTargetSec = 0;
    }
    this.reporter.current = { position: positionSec, duration: durationSec };
  }

  /** 切清晰度（支持传 0 表示原画，或精确传 QualityTier 区分同分辨率不同码率）。 */
  async switchTo(heightOrTier: number | QualityTier): Promise<void> {
    if (!this.target || !this.qualities || !this.engine) return;
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const mediaGuid = String(this.qualities?.mediaGuid ?? "");
    const pos = this.resolveResumeAwarePosition();
    const targetTier = typeof heightOrTier === "object" ? heightOrTier : undefined;
    const height = typeof heightOrTier === "number" ? heightOrTier : heightOrTier.isRemux ? 0 : heightOrTier.height;
    const channels = pickTranscodeChannels(this.sourceMeta.audioChannels);
    const videoEncoder = pickTranscodeVideoEncoder(
      String(this.qualities?.codecName ?? this.sourceMeta.videoCodec),
      this.sourceMeta.videoProfile,
    );
    const forcedSdr = this.computeForcedSdr(videoEncoder);

    const r = await switchQuality({
      itemGuid,
      height,
      targetTier,
      tiers: this.tiers,
      canDirectOriginal: this.canDirectOriginal && !this.currentBurnInSubGuid,
      mediaGuid,
      fileGuid: String(this.qualities?.fileGuid ?? ""),
      videoGuid: String(this.qualities?.videoGuid ?? ""),
      audioGuid: this.currentAudioGuid || String(this.qualities?.audioGuid ?? ""),
      subtitleGuid: this.currentBurnInSubGuid,
      codecName: String(this.qualities?.codecName ?? ""),
      codecProfile: this.sourceMeta.videoProfile,
      channels,
      forcedSdr,
      sourceHeight: this.sourceMeta.sourceHeight,
      sourceBitrate: this.sourceMeta.videoBitrate,
      currentTranscodeLink: this.isTranscode ? this.currentLink : "",
      isDirect: !this.isTranscode,
      startSeconds: pos,
    });

    const nextKey = r.tier ? tierKey(r.tier) : "original";
    const isOrigTarget = height <= 0 || !!targetTier?.isRemux;

    if (!r.needReload) {
      this.currentHeight = isOrigTarget ? 0 : r.tier?.height || height;
      this.currentTierKey = nextKey;
      if (r.bitrate > 0) {
        this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate };
      }
      if (r.mode === "transcode") {
        const lbl = r.tier ? formatResolutionLabel(r.tier.resolution, r.tier.height) : `${height}p`;
        this.badge = { state: "transcode", reason: isOrigTarget ? "原画转码" : lbl };
      }
      this.emitSnapshot();
      return;
    }

    this.reporter.immediate(pos, this.engine.duration);
    const wasPlaying = !this.engine.paused;
    if (r.mode === "direct") {
      if (this.isTranscode && this.currentLink) {
        void stopStream(this.currentLink);
      }
      const rawExt = this.sourceMeta.fileName.includes(".")
        ? this.sourceMeta.fileName.split(".").pop() ?? ""
        : "";
      const ext = rawExt.toLowerCase() === "strm" ? this.sourceMeta.wrapper : rawExt || this.sourceMeta.wrapper;
      const url = this.hasDirectLink && this.directLinkIsM3u8
        ? directHlsUrl(itemGuid, mediaGuid)
        : directUrl(itemGuid, mediaGuid, ext, this.hasDirectLink);
      this.directStable = false;
      this.directFallbackUsed = false;
      this.directFallbackArmed = true;
      this.directFallbackFn = async () => {
        this.canDirectOriginal = false;
        await this.switchTo(0);
      };
      if (this.hasDirectLink && this.directLinkIsM3u8) {
        await this.engine.openHls(url, { startSec: pos });
        this.badge = { state: "direct-proxy", reason: this.isStrm ? "STRM 直连" : "网盘直连" };
      } else {
        await this.engine.openDirect(url, { startSec: pos });
        this.badge = { state: "native", reason: this.hasDirectLink ? "网盘直连" : "" };
      }
      this.currentLink = url;
      this.isTranscode = false;
      this.forcedSdrActive = false;
      this.currentHeight = 0;
      this.currentTierKey = nextKey;
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: this.sourceMeta.videoBitrate };
    } else {
      this.directFallbackArmed = false;
      await this.engine.openHls(r.playLink!, { startSec: pos });
      this.currentLink = r.playLink!;
      this.isTranscode = true;
      this.forcedSdrActive = forcedSdr > 0;
      this.currentHeight = isOrigTarget ? 0 : r.tier?.height || height;
      this.currentTierKey = nextKey;
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate || this.sourceMeta.activeBitrate };
      const lbl = r.tier ? formatResolutionLabel(r.tier.resolution, r.tier.height) : `${height}p`;
      this.badge = { state: "transcode", reason: isOrigTarget ? "原画转码" : lbl };
    }
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  /** 音轨切换：转码态优先飞牛 media.resetAudio 原地切轨；切回默认音轨且原画支持直连时直接恢复无损直连。 */
  async switchAudioTrack(audioGuid: string): Promise<void> {
    if (!audioGuid || audioGuid === this.currentAudioGuid || !this.target || !this.qualities || !this.engine) {
      return;
    }
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const mediaGuid = String(this.qualities?.mediaGuid ?? "");
    const pos = this.resolveResumeAwarePosition();
    const wasPlaying = !this.engine.paused;
    const prevLink = this.isTranscode ? this.currentLink : "";
    const picked = this.audioTracks.find((a) => a.guid === audioGuid);
    const nextAudioCodec = picked?.codec || this.sourceMeta.audioCodec;
    const nextChannels = pickTranscodeChannels(picked?.channels ?? this.sourceMeta.audioChannels);

    const rawExt = this.sourceMeta.fileName.includes(".")
      ? this.sourceMeta.fileName.split(".").pop() ?? ""
      : "";
    const ext = rawExt.toLowerCase() === "strm" ? "" : rawExt;
    const nextDirectProbe = canDirectPlayNative({
      wrapper: this.sourceMeta.wrapper,
      container: ext,
      videoCodec: this.sourceMeta.videoCodec,
      videoProfile: this.sourceMeta.videoProfile,
      audioCodec: nextAudioCodec,
      isDefaultAudio: this.audioTracks.length <= 1 ? true : !!picked?.isDefault,
      isStrm: this.isStrm,
      hasDirectLink: this.hasDirectLink,
      hdrMeta: this.buildHdrMeta(),
      hdrMode: this.hdrColorMode,
    });

    // ① 若切回默认音轨且当前在原画档、无服务端内嵌字幕且浏览器可直连 → 直接无损切回原画直连
    if (nextDirectProbe.supported && this.currentHeight === 0 && !this.directFallbackUsed && !this.currentBurnInSubGuid) {
      if (prevLink) void stopStream(prevLink);
      this.canDirectOriginal = true;
      this.currentAudioGuid = audioGuid;
      this.applyPickedAudioMeta(picked);
      const url = this.hasDirectLink && this.directLinkIsM3u8
        ? directHlsUrl(itemGuid, mediaGuid)
        : directUrl(itemGuid, mediaGuid, ext || this.sourceMeta.wrapper, this.hasDirectLink);
      if (this.hasDirectLink && this.directLinkIsM3u8) {
        await this.engine.openHls(url, { startSec: pos });
        this.badge = { state: "direct-proxy", reason: this.isStrm ? "STRM 直连" : "网盘直连" };
      } else {
        await this.engine.openDirect(url, { startSec: pos });
        this.badge = { state: "native", reason: this.hasDirectLink ? "网盘直连" : "" };
      }
      this.currentLink = url;
      this.isTranscode = false;
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: this.sourceMeta.videoBitrate };
      this.reporter.immediate(pos, this.engine.duration);
      if (wasPlaying) this.engine.play();
      this.emitSnapshot();
      return;
    }

    this.canDirectOriginal = nextDirectProbe.supported;

    // ② 转码中优先调飞牛 media.resetAudio 原地切换音轨（零新建会话开销）
    if (this.isTranscode && prevLink && typeof picked?.index === "number") {
      try {
        await withTimeout(
          requestResetAudio({
            playLink: prevLink,
            audioIndex: picked.index,
            audioEncoder: "aac",
            channels: nextChannels,
            startSeconds: Math.floor(pos),
          }),
          "原地切换音轨",
        );
        this.currentAudioGuid = audioGuid;
        this.applyPickedAudioMeta(picked);
        // 重新拉取当前位置 HLS 刷新音频缓冲
        await this.engine.openHls(prevLink, { startSec: pos });
        this.reporter.immediate(pos, this.engine.duration);
        if (wasPlaying) this.engine.play();
        this.emitSnapshot();
        return;
      } catch (e) {
        console.warn("[playback] media.resetAudio 失败，改用重建转码会话切轨:", e);
      }
    }

    // ③ 重建高码率转码会话（严格使用当前清晰度真实 bps 码率，绝不传 8000）
    const activeTier = this.resolveCurrentTier();
    const srcH = this.sourceMeta.sourceHeight || 1080;
    const resolution = activeTier?.resolution || fnResolutionForHeight(this.currentHeight || srcH);
    const bitrate = ensureBps(
      activeTier?.bitrate || (this.currentHeight === 0 ? this.sourceMeta.videoBitrate : 0),
      activeTier?.height || this.currentHeight || srcH,
    );
    const videoEncoder = pickTranscodeVideoEncoder(
      String(this.qualities?.codecName ?? this.sourceMeta.videoCodec),
      this.sourceMeta.videoProfile,
    );
    const forcedSdr = this.computeForcedSdr(videoEncoder);

    const r = await withTimeout(
      requestTranscode({
        itemGuid,
        mediaGuid,
        fileGuid: String(this.qualities?.fileGuid ?? ""),
        videoGuid: String(this.qualities?.videoGuid ?? ""),
        audioGuid,
        subtitleGuid: this.currentBurnInSubGuid,
        videoEncoder,
        resolution,
        bitrate,
        channels: nextChannels,
        forcedSdr,
        startSeconds: Math.floor(pos),
        oldPlayLink: "",
      }),
      "切换音轨",
    );
    if (prevLink) void stopStream(prevLink);

    this.currentAudioGuid = audioGuid;
    this.applyPickedAudioMeta(picked);
    this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate || bitrate };
    await this.engine.openHls(r.playLink, { startSec: pos });
    this.currentLink = r.playLink;
    this.isTranscode = true;
    this.forcedSdrActive = forcedSdr > 0;
    this.badge = { state: "transcode", reason: "音轨转码" };
    if (pos > 2 || this.playbackStableForReport) {
      this.reporter.immediate(pos, this.engine.duration);
    }
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  /** 切换服务端内嵌字幕（对齐飞牛官方协议）：
   *  - mode="vtt"：内嵌文本字幕（ASS/SSA/SRT/VTT），飞牛通过 HLS preset.m3u8 下发 WebVTT 分片轨；
   *  - mode="burnin"：内嵌位图字幕（PGS/SUP/VobSub），飞牛直接硬烧录进视频帧；
   *  - 已有转码会话时优先调 media.resetSubtitle 原地切轨（零重建转码），关闭且原画可直连时自动恢复无损直连。 */
  async switchBurnInSubtitle(
    subtitleGuid: string | null,
    opts?: { mode?: "vtt" | "burnin"; subtitleIndex?: number },
  ): Promise<void> {
    const nextGuid = (subtitleGuid ?? "").trim();
    const nextMode: "none" | "vtt" | "burnin" = nextGuid ? (opts?.mode ?? "burnin") : "none";
    if (
      nextGuid === this.currentBurnInSubGuid &&
      nextMode === this.currentServerSubMode
    ) {
      return;
    }
    if (!this.target || !this.qualities || !this.engine) {
      return;
    }
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const mediaGuid = String(this.qualities?.mediaGuid ?? "");
    const pos = this.resolveResumeAwarePosition();
    const wasPlaying = !this.engine.paused;
    const prevLink = this.isTranscode ? this.currentLink : "";

    // 切入服务端字幕时解除直连看门狗与回退武装，避免旧看门狗超时反过来重建覆盖当前转码字幕流
    if (nextGuid) {
      this.clearDirectWatchdog();
      this.directFallbackArmed = false;
    }

    // ① 关闭服务端内嵌字幕且原画支持直连时，自动恢复无损直连
    if (!nextGuid && this.canDirectOriginal && this.currentHeight === 0 && !this.directFallbackUsed) {
      if (prevLink) void stopStream(prevLink);
      this.currentBurnInSubGuid = "";
      this.currentServerSubMode = "none";
      this.engine.setHlsSubtitleEnabled?.(false);
      const rawExt = this.sourceMeta.fileName.includes(".")
        ? this.sourceMeta.fileName.split(".").pop() ?? ""
        : "";
      const ext = rawExt.toLowerCase() === "strm" ? this.sourceMeta.wrapper : rawExt || this.sourceMeta.wrapper;
      const url = this.hasDirectLink && this.directLinkIsM3u8
        ? directHlsUrl(itemGuid, mediaGuid)
        : directUrl(itemGuid, mediaGuid, ext, this.hasDirectLink);
      if (this.hasDirectLink && this.directLinkIsM3u8) {
        await this.engine.openHls(url, { startSec: pos });
        this.badge = { state: "direct-proxy", reason: this.isStrm ? "STRM 直连" : "网盘直连" };
      } else {
        await this.engine.openDirect(url, { startSec: pos });
        this.badge = { state: "native", reason: this.hasDirectLink ? "网盘直连" : "" };
      }
      this.currentLink = url;
      this.isTranscode = false;
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: this.sourceMeta.videoBitrate };
      this.reporter.immediate(pos, this.engine.duration);
      if (wasPlaying) this.engine.play();
      this.emitSnapshot();
      return;
    }

    // ② 已在转码会话中：优先调用飞牛官方 media.resetSubtitle 原地切内嵌字幕轨
    const pickedTrack = nextGuid ? this.subtitleTracks.find((t) => t.guid === nextGuid) : undefined;
    const subIdx = nextGuid
      ? typeof opts?.subtitleIndex === "number"
        ? opts.subtitleIndex
        : typeof pickedTrack?.index === "number"
          ? pickedTrack.index
          : -1
      : -1;
    if (this.isTranscode && prevLink && (!nextGuid || subIdx >= 0)) {
      try {
        const resetRes = await withTimeout(
          requestResetSubtitle({
            playLink: prevLink,
            subtitleIndex: subIdx,
            startSeconds: Math.floor(pos),
          }),
          nextGuid ? "原地切换内嵌字幕" : "关闭内嵌字幕",
          30000,
        );
        console.info("[subtitle] resetSubtitle ok:", {
          subtitleIndex: subIdx,
          mode: nextMode,
          updateM3u8: (resetRes as any)?.updateM3u8,
        });
        this.currentBurnInSubGuid = nextGuid;
        this.currentServerSubMode = nextMode;
        this.transcodeNetRetryCount = 0;
        this.engine.setHlsSubtitleEnabled?.(nextMode === "vtt");
        const reloadUrl = `${prevLink}${prevLink.includes("?") ? "&" : "?"}_subr=${Date.now()}`;
        await this.engine.openHls(reloadUrl, { startSec: pos });
        this.badge = {
          state: "transcode",
          reason: nextMode === "burnin" ? "位图字幕烧录" : nextMode === "vtt" ? "内嵌字幕" : "原画转码",
        };
        this.reporter.immediate(pos, this.engine.duration);
        if (wasPlaying) this.engine.play();
        this.emitSnapshot();
        return;
      } catch (e) {
        console.warn("[playback] media.resetSubtitle 失败，改用重建转码会话切字幕:", e);
      }
    }

    // ③ 直连态转内嵌字幕或原地切轨失败 → 通过 play/play 创建携带 subtitle_guid 的转码会话
    const activeTier = this.resolveCurrentTier();
    const srcH = this.sourceMeta.sourceHeight || 1080;
    const videoEncoder = pickTranscodeVideoEncoder(
      String(this.qualities?.codecName ?? this.sourceMeta.videoCodec),
      this.sourceMeta.videoProfile,
    );
    const forcedSdr = this.computeForcedSdr(videoEncoder);
    const heavyCloudSub =
      (this.isStrm || this.hasDirectLink) &&
      (srcH > 1080 || (this.sourceMeta.videoBitrate > 18_000_000 && forcedSdr > 0));
    const smoothTier =
      heavyCloudSub && this.tiers.length > 1
        ? (this.tiers.find((t) => !t.isRemux && t.height > 0 && t.height <= Math.min(srcH, 1080)) ?? activeTier)
        : activeTier;
    const targetH = smoothTier?.height || this.currentHeight || (heavyCloudSub ? Math.min(srcH, 1080) : srcH);
    const resolution = smoothTier?.resolution || fnResolutionForHeight(targetH);
    const rawBitrate = ensureBps(
      smoothTier?.bitrate || (this.currentHeight === 0 ? this.sourceMeta.videoBitrate : 0),
      targetH,
    );
    const bitrate = heavyCloudSub && rawBitrate > 10_000_000 ? 10_000_000 : rawBitrate;
    const channels = pickTranscodeChannels(this.sourceMeta.audioChannels);

    const r = await withTimeout(
      requestTranscode({
        itemGuid,
        mediaGuid,
        fileGuid: String(this.qualities?.fileGuid ?? ""),
        videoGuid: String(this.qualities?.videoGuid ?? ""),
        audioGuid: this.currentAudioGuid || String(this.qualities?.audioGuid ?? ""),
        subtitleGuid: nextGuid,
        videoEncoder,
        resolution,
        bitrate,
        channels,
        forcedSdr,
        startSeconds: Math.floor(pos),
        oldPlayLink: "",
      }),
      nextGuid ? "内嵌字幕转码加载" : "关闭内嵌字幕",
      45000,
    );
    if (prevLink) void stopStream(prevLink);

    // 对齐飞牛官方新建转码协议：play/play 已直接携带 subtitle_guid，不再重复调 media.resetSubtitle
    // 踢坏刚启动的切片器（仅已有转码会话原地切轨走上方分支②）。
    this.currentBurnInSubGuid = nextGuid;
    this.currentServerSubMode = nextMode;
    this.transcodeNetRetryCount = 0;
    if (smoothTier && !smoothTier.isRemux) {
      this.currentHeight = smoothTier.height;
      this.currentTierKey = tierKey(smoothTier);
    }
    this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate || bitrate };
    this.currentLink = r.playLink;
    this.isTranscode = true;
    this.forcedSdrActive = forcedSdr > 0;
    this.badge = {
      state: "transcode",
      reason: nextMode === "burnin" ? "位图字幕烧录" : nextMode === "vtt" ? "内嵌字幕" : "原画转码",
    };
    // 在 openHls 之前先发布快照，确保 SUBTITLE_TRACK_LOADED 到达时前端 hlsVttEnabled 已就绪
    this.emitSnapshot();
    this.engine.setHlsSubtitleEnabled?.(nextMode === "vtt");
    const openUrl = nextGuid && nextMode === "vtt"
      ? `${r.playLink}${r.playLink.includes("?") ? "&" : "?"}_subr=${Date.now()}`
      : r.playLink;
    await this.engine.openHls(openUrl, { startSec: pos });
    if (pos > 2 || this.playbackStableForReport) {
      this.reporter.immediate(pos, this.engine.duration);
    }
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  /** 切换 HDR 色彩模式（auto / force_sdr / direct_hdr），持久化并无感在当前进度重建流。 */
  async setHdrColorMode(mode: HdrColorMode): Promise<void> {
    if (mode === this.hdrColorMode) return;
    this.hdrColorMode = mode;
    saveHdrColorMode(mode);
    if (!this.target || !this.qualities || !this.engine || this.isLive) {
      this.emitSnapshot();
      return;
    }

    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const mediaGuid = String(this.qualities?.mediaGuid ?? "");
    const pos = this.resolveResumeAwarePosition();
    const wasPlaying = !this.engine.paused;
    const prevLink = this.isTranscode ? this.currentLink : "";
    const pickedAudio = this.audioTracks.find((a) => a.guid === this.currentAudioGuid);
    const rawExt = this.sourceMeta.fileName.includes(".")
      ? this.sourceMeta.fileName.split(".").pop() ?? ""
      : "";
    const ext = rawExt.toLowerCase() === "strm" ? "" : rawExt;

    const nextProbe = canDirectPlayNative({
      wrapper: this.sourceMeta.wrapper,
      container: ext,
      videoCodec: this.sourceMeta.videoCodec,
      videoProfile: this.sourceMeta.videoProfile,
      audioCodec: pickedAudio?.codec || this.sourceMeta.audioCodec,
      isDefaultAudio: this.audioTracks.length <= 1 ? true : !!pickedAudio?.isDefault,
      isStrm: this.isStrm,
      hasDirectLink: this.hasDirectLink,
      hdrMeta: this.buildHdrMeta(),
      hdrMode: this.hdrColorMode,
    });
    this.canDirectOriginal = nextProbe.supported;

    // ① 原画档且允许直连（无内嵌字幕）→ 切换至无损直连
    if (nextProbe.supported && this.currentHeight === 0 && !this.currentBurnInSubGuid) {
      if (prevLink) void stopStream(prevLink);
      const url = this.hasDirectLink && this.directLinkIsM3u8
        ? directHlsUrl(itemGuid, mediaGuid)
        : directUrl(itemGuid, mediaGuid, ext || this.sourceMeta.wrapper, this.hasDirectLink);
      this.directStable = false;
      this.directFallbackUsed = false;
      this.directFallbackArmed = true;
      if (this.hasDirectLink && this.directLinkIsM3u8) {
        await this.engine.openHls(url, { startSec: pos });
        this.badge = { state: "direct-proxy", reason: this.isStrm ? "STRM 直连" : "网盘直连" };
      } else {
        await this.engine.openDirect(url, { startSec: pos });
        this.badge = { state: "native", reason: this.hasDirectLink ? "网盘直连" : "" };
      }
      this.currentLink = url;
      this.isTranscode = false;
      this.forcedSdrActive = false;
      this.sourceMeta = { ...this.sourceMeta, activeBitrate: this.sourceMeta.videoBitrate };
      this.reporter.immediate(pos, this.engine.duration);
      if (wasPlaying) this.engine.play();
      this.emitSnapshot();
      return;
    }

    // ② 重建转码会话（不能走 resetQuality 原地换档，因为 forced_sdr 参数只能在 play/play 生效）
    const activeTier = this.resolveCurrentTier();
    const srcH = this.sourceMeta.sourceHeight || 1080;
    const resolution = activeTier?.resolution || fnResolutionForHeight(this.currentHeight || srcH);
    const bitrate = ensureBps(
      activeTier?.bitrate || (this.currentHeight === 0 ? this.sourceMeta.videoBitrate : 0),
      activeTier?.height || this.currentHeight || srcH,
    );
    const videoEncoder = pickTranscodeVideoEncoder(
      String(this.qualities?.codecName ?? this.sourceMeta.videoCodec),
      this.sourceMeta.videoProfile,
    );
    const forcedSdr = this.computeForcedSdr(videoEncoder);

    const r = await withTimeout(
      requestTranscode({
        itemGuid,
        mediaGuid,
        fileGuid: String(this.qualities?.fileGuid ?? ""),
        videoGuid: String(this.qualities?.videoGuid ?? ""),
        audioGuid: this.currentAudioGuid || String(this.qualities?.audioGuid ?? ""),
        subtitleGuid: this.currentBurnInSubGuid,
        videoEncoder,
        resolution,
        bitrate,
        channels: pickTranscodeChannels(this.sourceMeta.audioChannels),
        forcedSdr,
        startSeconds: Math.floor(pos),
        oldPlayLink: "",
      }),
      "切换色彩映射",
    );
    if (prevLink) void stopStream(prevLink);

    this.directFallbackArmed = false;
    await this.engine.openHls(r.playLink, { startSec: pos });
    this.currentLink = r.playLink;
    this.isTranscode = true;
    this.forcedSdrActive = forcedSdr > 0;
    this.sourceMeta = { ...this.sourceMeta, activeBitrate: r.bitrate || bitrate };
    this.badge = {
      state: "transcode",
      reason: forcedSdr > 0 ? "HDR→SDR 映射" : nextProbe.reason || "原画转码",
    };
    if (pos > 2 || this.playbackStableForReport) {
      this.reporter.immediate(pos, this.engine.duration);
    }
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  private buildHdrMeta(): HdrVideoMeta {
    return {
      colorTransfer: this.sourceMeta.colorTransfer,
      colorPrimaries: this.sourceMeta.colorPrimaries,
      colorRangeType: this.sourceMeta.colorRangeType,
      videoProfile: this.sourceMeta.videoProfile,
      bitDepth: this.sourceMeta.bitDepth,
      dvProfile: this.sourceMeta.dvProfile,
      fileName: this.sourceMeta.fileName,
      directLinkUrl: this.directLinkUrl,
    };
  }

  private computeForcedSdr(videoEncoder: "hevc" | "h264"): 0 | 1 {
    return shouldForceSdr(this.buildHdrMeta(), {
      videoEncoder,
      hdrMode: this.hdrColorMode,
    })
      ? 1
      : 0;
  }

  private applyPickedAudioMeta(picked?: TrackDesc): void {
    if (!picked) return;
    this.sourceMeta = {
      ...this.sourceMeta,
      audioCodec: picked.codec.toUpperCase() || this.sourceMeta.audioCodec,
      audioChannels: picked.channels ?? this.sourceMeta.audioChannels,
      audioLanguage: picked.language || picked.title,
    };
  }

  private resolveCurrentTier(): QualityTier | undefined {
    return (
      this.tiers.find((t) => tierKey(t) === this.currentTierKey) ??
      (this.currentHeight > 0 ? this.tiers.find((t) => t.height === this.currentHeight) : undefined) ??
      this.tiers[0]
    );
  }

  private computeCurrentTierLabel(): string {
    if (this.currentHeight === 0) {
      const remux = this.tiers[0];
      if (remux) {
        return `原画 ${formatResolutionLabel(remux.resolution, remux.height)}`;
      }
      if (this.sourceMeta.sourceHeight > 0) {
        return `原画 ${formatResolutionLabel("", this.sourceMeta.sourceHeight)}`;
      }
      return "原画";
    }
    const active = this.resolveCurrentTier();
    if (active) return formatResolutionLabel(active.resolution, active.height);
    return `${this.currentHeight}p`;
  }

  /** 飞牛原生在线字幕下载成功后，将其即时追加到当前字幕轨列表并刷新快照 */
  appendExternalSubtitleTrack(track: TrackDesc): void {
    if (!track.guid) return;
    if (this.subtitleTracks.some((t) => t.guid === track.guid)) return;
    this.subtitleTracks = [...this.subtitleTracks, { ...track, isExternal: true }];
    this.emitSnapshot();
  }

  snapshot(): PlaybackSnapshot {
    return {
      badge: this.badge,
      tiers: this.tiers,
      currentHeight: this.currentHeight,
      currentTierKey: this.currentTierKey,
      currentTierLabel: this.computeCurrentTierLabel(),
      canDirectOriginal: this.canDirectOriginal,
      hdrColorMode: this.hdrColorMode,
      hdrKind: this.sourceMeta.hdrKind,
      forcedSdrActive: this.forcedSdrActive,
      currentAudioGuid: this.currentAudioGuid,
      currentBurnInSubGuid: this.currentBurnInSubGuid,
      mediaGuid: String(this.qualities?.mediaGuid ?? this.target?.mediaGuid ?? this.playInfo?.media_guid ?? ""),
      currentServerSubMode: this.currentServerSubMode,
      isStrm: this.isStrm,
      isCloudMedia: this.isCloudMedia,
      audioTracks: this.audioTracks,
      subtitleTracks: this.subtitleTracks,
      positionSec: this.engine?.position ?? 0,
      durationSec: this.engine?.duration ?? 0,
      sourceMeta: this.sourceMeta,
      isLive: this.isLive,
    };
  }

  private emitSnapshot(): void {
    this.ev.onSnapshot?.(this.snapshot());
  }

  private shouldTryWasm(): boolean {
    const wantDirect =
      this.directMode === "force" || (this.directMode === "smart" && this.canSmartDirect());
    if (!wantDirect || isIOS()) return false;
    return hasWebCodecsHevc() || Number(this.qualities?.height ?? 0) <= 1080;
  }

  private canSmartDirect(): boolean {
    const h = Number(this.qualities?.height ?? 0);
    return h > 0 && h <= 1080;
  }

  /** 起播尚未完成续播点对齐时（video.currentTime 仍为 0），优先回退到 pendingResumeTargetSec，
   *  防止自动挂字幕/切清晰度/切音轨/切色彩模式把续播进度误重置为 0 并覆盖上报服务端历史。 */
  public resolveResumeAwarePosition(): number {
    const cur = this.engine?.position ?? 0;
    if (cur < 2 && this.pendingResumeTargetSec > 2 && !this.playbackStableForReport) {
      return this.pendingResumeTargetSec;
    }
    return cur;
  }

  private clearDirectWatchdog(): void {
    if (this.directWatchdogTimer !== null) {
      window.clearTimeout(this.directWatchdogTimer);
      this.directWatchdogTimer = null;
    }
  }

  private armDirectWatchdog(onTimeout: () => void, ms = 8000): void {
    this.clearDirectWatchdog();
    this.directWatchdogTimer = window.setTimeout(() => {
      this.directWatchdogTimer = null;
      const v = this.engine?.videoElement;
      // 尚未进入可播态（readyState < 2 且无画面宽高）则判为直连阻塞，自动切兼容转码
      if (!this.destroyed && !this.isTranscode && !this.directStable && (!v || v.readyState < 2)) {
        onTimeout();
      }
    }, ms);
  }

  async seekAndReport(sec: number): Promise<void> {
    if (!this.engine) return;
    const seq = ++this.seekSeq;
    // 用户主动拖动进度条或触发跳过片头：立即解除起播防误报保护并同步更新当前位置
    this.pendingResumeTargetSec = 0;
    this.playbackStableForReport = true;
    const dur = this.engine.duration;
    this.reporter.current = { position: sec, duration: dur };
    this.engine.seek(sec);
    this.reporter.immediate(sec, dur);
    const before = this.engine.position;
    await new Promise((r) => setTimeout(r, 1500));
    if (this.destroyed || !this.engine || this.seekSeq !== seq) return;
    const after = this.engine.position;
    if (Math.abs(after - sec) > 5 && Math.abs(after - before) < 1 && this.isTranscode) {
      const itemGuid = String(this.playInfo?.item?.guid ?? this.target?.guid ?? "");
      const tier = this.resolveCurrentTier();
      if (this.qualities) {
        const srcH = this.sourceMeta.sourceHeight || 1080;
        const resolution = tier?.resolution || fnResolutionForHeight(this.currentHeight || srcH);
        const bitrate = ensureBps(
          tier?.bitrate || this.sourceMeta.activeBitrate || this.sourceMeta.videoBitrate,
          tier?.height || srcH,
        );
        try {
            const seekEncoder = pickTranscodeVideoEncoder(
              String(this.qualities.codecName ?? this.sourceMeta.videoCodec),
              this.sourceMeta.videoProfile,
            );
            const seekForcedSdr = this.computeForcedSdr(seekEncoder);
            const r = await requestTranscode({
              itemGuid,
              mediaGuid: String(this.qualities.mediaGuid ?? ""),
              fileGuid: String(this.qualities.fileGuid ?? ""),
              videoGuid: String(this.qualities.videoGuid ?? ""),
              audioGuid: this.currentAudioGuid || String(this.qualities.audioGuid ?? ""),
              subtitleGuid: this.currentBurnInSubGuid,
              videoEncoder: seekEncoder,
              resolution,
              bitrate,
              channels: pickTranscodeChannels(this.sourceMeta.audioChannels),
              forcedSdr: seekForcedSdr,
              startSeconds: Math.floor(sec),
              oldPlayLink: this.currentLink,
            });
            this.forcedSdrActive = seekForcedSdr > 0;
          await this.engine.openHls(r.playLink, { startSec: sec });
          this.currentLink = r.playLink;
        } catch (e) {
          console.warn("[playback] 转码 seek 重开会话失败:", e);
        }
      }
    }
  }

  togglePlay(): void {
    if (!this.engine) return;
    if (this.engine.paused) {
      void this.resume();
    } else {
      void this.pause();
    }
  }

  async pause(): Promise<void> {
    this.engine?.pause();
    this.reporter.immediate(this.engine?.position ?? 0, this.engine?.duration ?? 0);
  }

  async resume(): Promise<void> {
    this.engine?.play();
    this.reporter.immediate(this.engine?.position ?? 0, this.engine?.duration ?? 0);
  }

  async setRate(rate: number): Promise<void> {
    this.engine?.setRate(rate);
    this.reporter.setSpeed(rate);
  }

  setVolume(v: number): void {
    this.engine?.setVolume(v);
  }

  setMuted(m: boolean): void {
    this.engine?.setMuted?.(m);
  }

  /** 页面隐藏/关闭标签页时走 keepalive 抢救上报当前进度。 */
  flushKeepalive(): void {
    const pos = this.playbackStableForReport
      ? (this.engine?.position || this.reporter.current.position || 0)
      : 0;
    const dur = this.engine?.duration || this.reporter.current.duration || 0;
    if (pos > 0 && dur > 0) {
      this.reporter.flushKeepalive(pos, dur);
    }
  }

  async stop(overridePosSec?: number): Promise<void> {
    const dur = this.engine?.duration || this.reporter.current.duration || 0;
    const fallbackPos = this.playbackStableForReport
      ? (this.engine?.position || this.reporter.current.position || 0)
      : 0;
    const pos = typeof overridePosSec === "number" && overridePosSec > 0 ? overridePosSec : fallbackPos;
    await this.reporter.stop(pos, dur);
  }

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    this.clearDirectWatchdog();
    this.seekSeq += 1;
    this.directFallbackArmed = false;
    this.directFallbackFn = null;
    const dur = this.engine?.duration || this.reporter.current.duration || 0;
    const pos = this.playbackStableForReport
      ? (this.engine?.position || this.reporter.current.position || 0)
      : 0;
    void this.reporter.stop(pos, dur);
    this.reporter.destroy();
    this.engine?.destroy();
    this.engine = null;
  }

  /** 极端场景手动触发飞牛服务端转码（play/play）兜底。 */
  async triggerManualTranscode(): Promise<void> {
    if (!this.manualTranscodeFn) {
      throw new Error("当前会话不支持手动切换服务端转码");
    }
    await this.manualTranscodeFn();
  }

  get canManualTranscode(): boolean {
    return !!this.manualTranscodeFn && !this.isLive;
  }

  get engineRef(): MediaEngine | null {
    return this.engine;
  }

  get progressRef(): ProgressReporter {
    return this.reporter;
  }
}

function directUrl(
  guid: string,
  mediaGuid?: string,
  ext?: string,
  useDirectLink = false,
  directLinkQualityIndex?: number,
): string {
  const params = new URLSearchParams();
  if (mediaGuid) params.set("mediaGuid", mediaGuid);
  const cleanExt = (ext || "").toLowerCase().trim();
  if (cleanExt && cleanExt !== "strm") params.set("ext", cleanExt);
  if (useDirectLink) params.set("directLink", "1");
  if (typeof directLinkQualityIndex === "number" && directLinkQualityIndex >= 0) {
    params.set("directLinkQualityIndex", String(directLinkQualityIndex));
  }
  const qs = params.toString();
  return `/app/anibox/api/bridge/webapp/stream/direct/${encodeURIComponent(guid)}${qs ? `?${qs}` : ""}`;
}

function directHlsUrl(guid: string, mediaGuid?: string, directLinkQualityIndex?: number): string {
  const params = new URLSearchParams();
  if (mediaGuid) params.set("mediaGuid", mediaGuid);
  if (typeof directLinkQualityIndex === "number" && directLinkQualityIndex >= 0) {
    params.set("directLinkQualityIndex", String(directLinkQualityIndex));
  }
  const qs = params.toString();
  return `/app/anibox/api/bridge/webapp/stream/direct-hls/${encodeURIComponent(guid)}${qs ? `?${qs}` : ""}`;
}

function toTrackDescs(list: any): TrackDesc[] {
  return (Array.isArray(list) ? list : []).map((a: any, idx: number) => ({
    guid: String(a?.guid ?? ""),
    index: typeof a?.index === "number" ? a.index : idx,
    title: String(a?.title || a?.language || `音轨 ${idx + 1}`),
    language: String(a?.language ?? ""),
    codec: String(a?.codec_name ?? ""),
    channels: Number(a?.channels ?? 0) || undefined,
    isDefault: Number(a?.is_default) === 1,
  }));
}

function toSubtitleDescs(list: any, currentMediaGuid = ""): TrackDesc[] {
  const arr = Array.isArray(list) ? list : [];
  // 若后端未提前过滤，再按当前 mediaGuid 兜底筛选（仅当存在匹配项时收缩）
  const filtered =
    currentMediaGuid && arr.some((s: any) => String(s?.media_guid ?? "").trim() === currentMediaGuid)
      ? arr.filter((s: any) => {
          const mg = String(s?.media_guid ?? "").trim();
          return !mg || mg === currentMediaGuid;
        })
      : arr;
  return filtered
    .filter((s: any) => String(s?.guid ?? "").trim() !== "")
    .map((s: any, idx: number) => {
      const rawIdx = s?.index;
      const parsedIdx =
        typeof rawIdx === "number" && Number.isFinite(rawIdx)
          ? rawIdx
          : typeof rawIdx === "string" && rawIdx.trim() !== "" && Number.isFinite(Number(rawIdx))
            ? Number(rawIdx)
            : idx;
      return {
        guid: String(s?.guid ?? "").trim(),
        index: parsedIdx,
        title: String(s?.title || s?.language || `字幕 ${idx + 1}`),
        language: String(s?.language ?? ""),
        codec: String(s?.codec_name ?? s?.format ?? ""),
        format: String(s?.format ?? s?.codec_name ?? ""),
        isDefault: Number(s?.is_default) === 1,
        isExternal:
          Number(s?.extra_file ?? 0) === 1 ||
          Number(s?.is_external ?? s?.isExternal ?? 0) === 1 ||
          Boolean(String(s?.url ?? "").trim()),
        isBitmap: Number(s?.is_bitmap ?? 0) === 1,
        mediaGuid: String(s?.media_guid ?? "").trim() || undefined,
        url: String(s?.url ?? "").trim() || undefined,
      };
    });
}

function parseFrameRate(raw: unknown): number {
  if (typeof raw === "number" && Number.isFinite(raw) && raw > 0) return raw;
  const s = String(raw ?? "").trim();
  if (!s) return 0;
  if (s.includes("/")) {
    const [a, b] = s.split("/").map(Number);
    if (Number.isFinite(a) && Number.isFinite(b) && b > 0) return a / b;
  }
  const n = Number(s);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

function isIOS(): boolean {
  return (
    /iPad|iPhone|iPod/.test(navigator.userAgent) ||
    (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1)
  );
}
