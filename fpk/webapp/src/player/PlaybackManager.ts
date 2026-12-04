// player/PlaybackManager.ts —— Emby 风格网页播放器编排核心。
//
// 职责：
//   1. 起播链路：play/info → qualities (mediainfo 全量) → 原生直连 / 飞牛转码 HLS / 直播 HLS；
//   2. 音轨切换（switchAudioTrack）：安全停旧会话并按新音轨续播；
//   3. 清晰度三分支切换（switchTo）：直连保活 / resetQuality 原地换档 / 重建转码；
//   4. 进度双向同步（10s 自动 + 事件即时 + 停止显式释放转码会话）；
//   5. Emby 招牌「媒体统计信息 (Stats for Nerds)」实时快照生成。

import { HlsEngine } from "./engine/HlsEngine";
import { WasmEngine, probeWasmDecoder, hasSharedArrayBuffer } from "./engine/WasmEngine";
import {
  canNativePlay,
  hasWebCodecsHevc,
  type MediaEngine,
  type MediaEngineEvents,
  type TrackDesc,
} from "./engine/MediaEngine";
import { withTimeout } from "./withTimeout";
import { fetchPlayInfo, fetchQualities, stopStream } from "../api/detailData";
import { switchQuality, normalizeTiers, type QualityTier } from "./quality";
import { ProgressReporter } from "./progress";
import type { PlayTarget } from "../types";

export type PlayBadge =
  | { state: "native"; reason: "" }
  | { state: "transcode"; reason: string }
  | { state: "wasm"; reason: string }
  | { state: "direct-proxy"; reason: "" };

export interface MediaSourceStats {
  container: string;
  videoCodec: string;
  videoProfile: string;
  sourceWidth: number;
  sourceHeight: number;
  videoBitrate: number;
  videoFps: number;
  colorTransfer: string;
  colorPrimaries: string;
  colorRangeType: string;
  bitDepth: number;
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
  currentAudioGuid: string;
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
  videoCodec: "",
  videoProfile: "",
  sourceWidth: 0,
  sourceHeight: 0,
  videoBitrate: 0,
  videoFps: 0,
  colorTransfer: "",
  colorPrimaries: "",
  colorRangeType: "",
  bitDepth: 0,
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
  private currentAudioGuid = "";
  private currentLink = "";
  private isTranscode = false;
  private isLive = false;
  private badge: PlayBadge = { state: "native", reason: "" };
  private audioTracks: TrackDesc[] = [];
  private subtitleTracks: TrackDesc[] = [];
  private sourceMeta: MediaSourceStats = { ...EMPTY_META };
  private destroyed = false;
  private localKey: string;
  /** 直连软解开关（WasmEngine 待 libmedia 资产就位后开放，默认直接走原生直连或飞牛转码）。 */
  directMode: "smart" | "force" | "off" = "off";

  constructor(localKey: string, events: PlaybackManagerEvents = {}) {
    this.localKey = localKey;
    this.ev = events;
    this.reporter = new ProgressReporter(localKey);
  }

  /** 起播：先挂干净的 HlsEngine <video>，再走网络决策与加载。 */
  async start(target: PlayTarget, engineHost: HTMLElement, events: MediaEngineEvents): Promise<void> {
    this.target = target;
    this.isLive = false;

    const eng = new HlsEngine(events);
    await this.startEngine(eng, engineHost);
    this.badge = { state: "transcode", reason: "正在起播" };
    this.emitSnapshot();

    // ① play/info
    const info = await withTimeout(fetchPlayInfo(target.guid), "播放信息");
    if (this.destroyed) return;
    this.playInfo = info;
    const item = info?.item ?? {};
    const itemGuid = String(item.guid ?? target.guid);
    let resumeSec = Number(info?.ts ?? item.ts ?? 0) || 0;
    const knownDuration = Number(item.duration ?? info?.duration ?? 0) || 0;
    if (knownDuration > 0 && (resumeSec >= knownDuration - 30 || resumeSec >= knownDuration)) {
      resumeSec = 0;
    }

    // 直播流优先直连 HLS
    const liveUrl = (info as any)?.live_url ?? (info as any)?.liveUrl;
    if (liveUrl) {
      this.isLive = true;
      await this.startHls(liveUrl, engineHost, events, itemGuid, 0, "直播");
      this.engine?.play();
      return;
    }

    // ② qualities（mediainfo 全量）
    let qs: any = null;
    let qualitiesErr = "";
    try {
      qs = await withTimeout(fetchQualities(itemGuid), "媒体信息");
      if (this.destroyed) return;
      this.qualities = qs;
      this.tiers = normalizeTiers(qs?.qualities ?? []);
      this.audioTracks = toTrackDescs(qs?.mediainfo?.audio_streams_full ?? qs?.mediainfo?.audio_streams);
      this.subtitleTracks = toSubtitleDescs(qs?.mediainfo?.subtitle_streams);
    } catch (e: any) {
      qualitiesErr = String(e?.message ?? e);
      console.warn("[playback] qualities 获取失败:", e);
    }

    const fileGuid = String(qs?.fileGuid ?? "");
    const videoGuid = String(qs?.videoGuid ?? "");
    const audioGuid = String(qs?.audioGuid ?? this.audioTracks.find((a) => a.isDefault)?.guid ?? this.audioTracks[0]?.guid ?? "");
    this.currentAudioGuid = audioGuid;

    if (!fileGuid) {
      const detail = qualitiesErr ? `（${qualitiesErr}）` : "";
      throw new Error(`无法获取媒体流信息${detail}，该条目可能暂无视频文件或登录已过期。`);
    }

    const fileName = String((qs?.mediainfo?.file_stream as any)?.file_name ?? "");
    const container = fileName.includes(".") ? fileName.split(".").pop() ?? "" : "";
    const vStream = (qs?.mediainfo?.video_stream as any) ?? {};
    const aStream =
      (qs?.mediainfo?.audio_streams_full ?? qs?.mediainfo?.audio_streams ?? [])[0] ?? {};
    const vCodec = String(qs?.codecName ?? vStream.codec_name ?? "");
    const aCodec = String(aStream?.codec_name ?? "aac");

    const rawFps = Number(vStream.avg_frame_rate_num ?? vStream.fps ?? 0) || parseFrameRate(vStream.avg_frame_rate ?? vStream.r_frame_rate);
    this.sourceMeta = {
      container: container.toUpperCase(),
      videoCodec: vCodec.toUpperCase(),
      videoProfile: String(qs?.profile ?? vStream.profile ?? ""),
      sourceWidth: Number(qs?.width ?? vStream.width ?? 0) || 0,
      sourceHeight: Number(qs?.height ?? vStream.height ?? 0) || 0,
      videoBitrate: Number(vStream.bps ?? this.tiers[0]?.bitrate ?? 0) || 0,
      videoFps: rawFps,
      colorTransfer: String(vStream.color_transfer ?? ""),
      colorPrimaries: String(vStream.color_primaries ?? ""),
      colorRangeType: String(vStream.color_range_type ?? vStream.video_range ?? ""),
      bitDepth: Number(vStream.bit_depth ?? vStream.bits_per_raw_sample ?? 0) || 0,
      audioCodec: aCodec.toUpperCase(),
      audioBitrate: Number(aStream?.bps ?? aStream?.bit_rate ?? 0) || 0,
      audioChannels: Number(aStream?.channels ?? 0) || 0,
      audioLanguage: String(aStream?.language ?? aStream?.title ?? ""),
      fileName,
    };

    // ③ 四态决策
    const decision = this.decide(container, vCodec, aCodec, this.subtitleTracks.length);
    this.badge = decision.badge;

    if (decision.mode === "native") {
      // ① 原生直连（修复旧版漏 return 导致重复建转码会话的问题！）
      const url = directUrl(itemGuid);
      await this.engine!.openDirect(url, { startSec: resumeSec });
      this.currentLink = url;
      this.isTranscode = false;
      this.currentHeight = 0;
      this.startReporting(itemGuid, resumeSec);
      this.emitSnapshot();
      this.ev.onEngineReady?.(this.engine!);
      this.engine?.play();
      return;
    }

    if (decision.mode === "wasm") {
      try {
        const probe = await probeWasmDecoder();
        if (!probe || !hasSharedArrayBuffer()) {
          throw new Error(`wasm 环境不可用 (decoder=${probe} sab=${hasSharedArrayBuffer()})`);
        }
        await this.startEngine(new WasmEngine(events), engineHost);
        await (this.engine as WasmEngine).openDirect(directUrl(itemGuid), { startSec: resumeSec });
        this.currentLink = directUrl(itemGuid);
        this.isTranscode = false;
        this.currentHeight = 0;
        this.startReporting(itemGuid, resumeSec);
        this.emitSnapshot();
        this.ev.onEngineReady?.(this.engine!);
        this.engine?.play();
        return;
      } catch (e) {
        console.warn("[playback] wasm 直连不可用，自动回退转码:", e);
        this.badge = { state: "transcode", reason: "浏览器需转码" };
        await this.startEngine(new HlsEngine(events), engineHost);
        this.emitSnapshot();
      }
    }

    // ② 转码会话（主路径）
    try {
      const mediaGuidFallback = String(
        this.playInfo?.media_guid ?? item.media_guid ?? qs?.mediaGuid ?? "",
      ).trim();
      const srcH = this.sourceMeta.sourceHeight;
      const fallbackRes =
        srcH >= 2160 ? "4K" : srcH >= 1440 ? "1440p" : srcH >= 1080 ? "1080p" : srcH >= 720 ? "720p" : "480p";
      const fallbackBitrate =
        Number(this.tiers[0]?.bitrate ?? 0) ||
        Math.round(this.sourceMeta.videoBitrate / 1000) ||
        8000;
      const r = await withTimeout(
        requestTranscodeSession({
          itemGuid,
          mediaGuid: mediaGuidFallback,
          fileGuid,
          videoGuid,
          audioGuid,
          subtitleGuid: "", // 字幕走前端 JASSUB / 文本层独立渲染，不强烧录
          codecName: vCodec,
          resolution: this.tiers[0]?.resolution ?? fallbackRes,
          bitrate: Math.round(this.tiers[0]?.bitrate ?? fallbackBitrate),
          startSeconds: Math.floor(resumeSec),
          oldPlayLink: "",
        }),
        "创建转码会话",
      );
      if (this.destroyed) {
        void stopStream(r.playLink);
        return;
      }
      await this.startHls(r.playLink, engineHost, events, itemGuid, resumeSec, this.badge.reason || "转码");
      this.currentHeight = 0;
      this.emitSnapshot();
      this.ev.onEngineReady?.(this.engine!);
      this.engine?.play();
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
    this.reporter.start(
      {
        itemGuid,
        mediaGuid: pickGuid(root.media_guid, item.media_guid, this.qualities?.mediaGuid),
        videoGuid: pickGuid(root.video_guid, item.video_guid, this.qualities?.videoGuid),
        audioGuid: pickGuid(this.currentAudioGuid, root.audio_guid, item.audio_guid, this.qualities?.audioGuid),
        subtitleGuid: pickGuid(root.subtitle_guid, item.subtitle_guid),
        playLink: this.isTranscode ? this.currentLink : undefined,
        durationSec: this.engine?.duration ?? 0,
      },
      resumeSec,
      this.engine?.duration ?? 0,
    );
  }

  setCurrent(positionSec: number, durationSec: number): void {
    this.reporter.current = { position: positionSec, duration: durationSec };
  }

  /** 切清晰度（原画直连 / resetQuality 原地换档 / 重建转码）。 */
  async switchTo(height: number): Promise<void> {
    if (!this.target || !this.qualities || !this.engine) return;
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const pos = this.engine.position;
    const r = await switchQuality({
      itemGuid,
      height,
      tiers: this.tiers,
      mediaGuid: String(this.qualities?.mediaGuid ?? ""),
      fileGuid: String(this.qualities?.fileGuid ?? ""),
      videoGuid: String(this.qualities?.videoGuid ?? ""),
      audioGuid: this.currentAudioGuid || String(this.qualities?.audioGuid ?? ""),
      subtitleGuid: "",
      codecName: String(this.qualities?.codecName ?? ""),
      currentTranscodeLink: this.isTranscode ? this.currentLink : "",
      isDirect: !this.isTranscode,
      startSeconds: pos,
    });
    if (!r.needReload) {
      this.currentHeight = r.mode === "direct" ? 0 : height;
      this.emitSnapshot();
      return;
    }
    this.reporter.immediate(pos, this.engine.duration);
    const wasPlaying = !this.engine.paused;
    if (r.mode === "direct") {
      if (this.isTranscode && this.currentLink) {
        void stopStream(this.currentLink);
      }
      const url = directUrl(itemGuid);
      await this.engine.openDirect(url, { startSec: pos });
      this.currentLink = url;
      this.isTranscode = false;
      this.currentHeight = 0;
      this.badge = { state: "native", reason: "" };
    } else {
      await this.engine.openHls(r.playLink!, { startSec: pos });
      this.currentLink = r.playLink!;
      this.isTranscode = true;
      this.currentHeight = height;
      this.badge = { state: "transcode", reason: `${height}p` };
    }
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  /** Emby 音轨切换：以新音轨重建转码会话并在当前位置无缝续播。 */
  async switchAudioTrack(audioGuid: string): Promise<void> {
    if (!audioGuid || audioGuid === this.currentAudioGuid || !this.target || !this.qualities || !this.engine) {
      return;
    }
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const pos = this.engine.position;
    const wasPlaying = !this.engine.paused;
    const prevLink = this.isTranscode ? this.currentLink : "";

    const tier =
      this.tiers.find((t) => t.height === this.currentHeight) ?? this.tiers[0];
    const srcH = this.sourceMeta.sourceHeight;
    const fallbackRes =
      srcH >= 2160 ? "4K" : srcH >= 1440 ? "1440p" : srcH >= 1080 ? "1080p" : srcH >= 720 ? "720p" : "480p";
    const r = await withTimeout(
      requestTranscodeSession({
        itemGuid,
        mediaGuid: String(this.qualities?.mediaGuid ?? ""),
        fileGuid: String(this.qualities?.fileGuid ?? ""),
        videoGuid: String(this.qualities?.videoGuid ?? ""),
        audioGuid,
        subtitleGuid: "",
        codecName: String(this.qualities?.codecName ?? ""),
        resolution: tier?.resolution ?? fallbackRes,
        bitrate: Math.round(tier?.bitrate ?? 8000),
        startSeconds: Math.floor(pos),
        oldPlayLink: "", // 切换音轨需新建会话生效
      }),
      "切换音轨",
    );
    if (prevLink) void stopStream(prevLink);

    this.currentAudioGuid = audioGuid;
    const picked = this.audioTracks.find((a) => a.guid === audioGuid);
    if (picked) {
      this.sourceMeta = {
        ...this.sourceMeta,
        audioCodec: picked.codec.toUpperCase() || this.sourceMeta.audioCodec,
        audioChannels: picked.channels ?? this.sourceMeta.audioChannels,
        audioLanguage: picked.language || picked.title,
      };
    }
    await this.engine.openHls(r.playLink, { startSec: pos });
    this.currentLink = r.playLink;
    this.isTranscode = true;
    this.badge = { state: "transcode", reason: "音轨转码" };
    this.reporter.immediate(pos, this.engine.duration);
    if (wasPlaying) this.engine.play();
    this.emitSnapshot();
  }

  snapshot(): PlaybackSnapshot {
    return {
      badge: this.badge,
      tiers: this.tiers,
      currentHeight: this.currentHeight,
      currentAudioGuid: this.currentAudioGuid,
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

  private decide(container: string, vCodec: string, aCodec: string, _subCount: number): {
    mode: "native" | "transcode" | "wasm";
    badge: PlayBadge;
  } {
    if (canNativePlay(container, vCodec, aCodec)) {
      return { mode: "native", badge: { state: "native", reason: "" } };
    }
    const wantDirect =
      this.directMode === "force" || (this.directMode === "smart" && this.canSmartDirect());
    if (wantDirect && !isIOS()) {
      const webcodecs = hasWebCodecsHevc();
      const small = Number(this.qualities?.height ?? 0) <= 1080;
      if (webcodecs || small) {
        return {
          mode: "wasm",
          badge: { state: "wasm", reason: webcodecs ? "WebCodecs 硬解" : "软解 ≤1080p" },
        };
      }
    }
    const reasons: string[] = [];
    if (!canNativePlay(container, vCodec, aCodec)) reasons.push("容器/编码不兼容直连");
    return { mode: "transcode", badge: { state: "transcode", reason: reasons.join(" ") || "转码" } };
  }

  private canSmartDirect(): boolean {
    const h = Number(this.qualities?.height ?? 0);
    return h > 0 && h <= 1080;
  }

  async seekAndReport(sec: number): Promise<void> {
    if (!this.engine) return;
    this.engine.seek(sec);
    this.reporter.immediate(sec, this.engine.duration);
    const before = this.engine.position;
    await new Promise((r) => setTimeout(r, 1500));
    if (this.destroyed || !this.engine) return;
    const after = this.engine.position;
    if (Math.abs(after - sec) > 5 && Math.abs(after - before) < 1 && this.isTranscode) {
      const itemGuid = String(this.playInfo?.item?.guid ?? this.target?.guid ?? "");
      const tier = this.tiers.find((t) => t.height === this.currentHeight) ?? this.tiers[0];
      if (tier && this.qualities) {
        try {
          const r = await requestTranscodeSession({
            itemGuid,
            mediaGuid: String(this.qualities.mediaGuid ?? ""),
            fileGuid: String(this.qualities.fileGuid ?? ""),
            videoGuid: String(this.qualities.videoGuid ?? ""),
            audioGuid: this.currentAudioGuid || String(this.qualities.audioGuid ?? ""),
            subtitleGuid: "",
            codecName: String(this.qualities.codecName ?? ""),
            resolution: tier.resolution,
            bitrate: tier.bitrate,
            startSeconds: Math.floor(sec),
            oldPlayLink: this.currentLink,
          });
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

  async stop(): Promise<void> {
    await this.reporter.stop(this.engine?.position ?? 0, this.engine?.duration ?? 0);
  }

  destroy(): void {
    if (this.destroyed) return;
    this.destroyed = true;
    void this.reporter.stop(this.engine?.position ?? 0, this.engine?.duration ?? 0);
    this.reporter.destroy();
    this.engine?.destroy();
    this.engine = null;
  }

  get engineRef(): MediaEngine | null {
    return this.engine;
  }

  get progressRef(): ProgressReporter {
    return this.reporter;
  }
}

function requestTranscodeSession(body: {
  itemGuid: string;
  mediaGuid: string;
  fileGuid: string;
  videoGuid: string;
  audioGuid: string;
  subtitleGuid: string;
  codecName: string;
  resolution: string;
  bitrate: number;
  startSeconds: number;
  oldPlayLink?: string;
}): Promise<{ playLink: string; inPlace: boolean }> {
  return import("../api/detailData").then((m) =>
    m.requestTranscode({
      itemGuid: body.itemGuid,
      mediaGuid: body.mediaGuid,
      fileGuid: body.fileGuid,
      videoGuid: body.videoGuid,
      audioGuid: body.audioGuid,
      subtitleGuid: body.subtitleGuid,
      videoEncoder:
        body.codecName && ["hevc", "h265", "av1", "vp8", "vp9"].includes(body.codecName.toLowerCase())
          ? "hevc"
          : "h264",
      resolution: body.resolution,
      bitrate: body.bitrate,
      startSeconds: body.startSeconds,
      oldPlayLink: body.oldPlayLink,
    }),
  );
}

function directUrl(guid: string): string {
  return `/app/fntvplus/api/bridge/webapp/stream/direct/${encodeURIComponent(guid)}`;
}

function toTrackDescs(list: any): TrackDesc[] {
  return (Array.isArray(list) ? list : []).map((a: any, idx: number) => ({
    guid: String(a?.guid ?? ""),
    title: String(a?.title || a?.language || `音轨 ${idx + 1}`),
    language: String(a?.language ?? ""),
    codec: String(a?.codec_name ?? ""),
    channels: Number(a?.channels ?? 0) || undefined,
    isDefault: Number(a?.is_default) === 1,
  }));
}

function toSubtitleDescs(list: any): TrackDesc[] {
  return (Array.isArray(list) ? list : []).map((s: any, idx: number) => ({
    guid: String(s?.guid ?? ""),
    title: String(s?.title || s?.language || `字幕 ${idx + 1}`),
    language: String(s?.language ?? ""),
    codec: String(s?.codec_name ?? s?.format ?? ""),
    format: String(s?.format ?? s?.codec_name ?? ""),
    isDefault: Number(s?.is_default) === 1,
    isExternal: Number(s?.extra_file ?? s?.is_external ?? 0) === 1,
  }));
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
