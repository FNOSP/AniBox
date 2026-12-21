// player/engine/MediaEngine.ts —— 播放引擎统一接口。
// 引擎无关：Emby 风格播放页 UI 只面对本接口。

import {
  canDirectPlayNative,
  detectBrowserCapabilities,
  detectHdrKind,
  isHdrDisplayActive,
  pickTranscodeChannels,
  pickTranscodeVideoEncoder,
  readHdrColorMode,
  saveHdrColorMode,
  shouldForceSdr,
  type BrowserMediaCapabilities,
  type DirectPlayProbeInput,
  type HdrColorMode,
  type HdrKind,
  type HdrVideoMeta,
} from "./browserCapabilities";

export {
  canDirectPlayNative,
  detectBrowserCapabilities,
  detectHdrKind,
  isHdrDisplayActive,
  pickTranscodeChannels,
  pickTranscodeVideoEncoder,
  readHdrColorMode,
  saveHdrColorMode,
  shouldForceSdr,
  type BrowserMediaCapabilities,
  type DirectPlayProbeInput,
  type HdrColorMode,
  type HdrKind,
  type HdrVideoMeta,
};

export type EngineKind = "native" | "hls" | "wasm";

/** 引擎事件（驱动 OSD、弹幕、缓冲条、音量/倍速与连播）。 */
export interface MediaEngineEvents {
  onTimeUpdate?(positionSec: number, durationSec: number): void;
  onProgress?(bufferedEndSec: number): void;
  onPlaying?(): void;
  onPause?(): void;
  onEnded?(): void;
  onWaiting?(): void;
  onCanPlay?(): void;
  onVolumeChange?(volume: number, muted: boolean): void;
  onRateChange?(rate: number): void;
  onAutoplayMuted?(): void;
  onError?(err: Error): void;
  onDurationChange?(durationSec: number): void;
}

/** 音轨/字幕轨描述（来自 mediainfo 全量字段）。 */
export interface TrackDesc {
  guid: string;
  /** 飞牛音频/字幕流序号（media.resetAudio 必传 audioIndex） */
  index?: number;
  title: string;
  language: string;
  codec: string;
  format?: string;
  channels?: number;
  isDefault: boolean;
  isExternal?: boolean;
  isBitmap?: boolean;
  mediaGuid?: string;
  /** 云盘/STRM 外挂字幕直链（飞牛 subtitle_streams.url，非空亦视为外挂字幕） */
  url?: string;
}

export interface MediaEngine {
  readonly kind: EngineKind;
  mount(container: HTMLElement): Promise<void>;
  openDirect(url: string, opts?: { startSec?: number; headers?: Record<string, string> }): Promise<void>;
  openHls(url: string, opts?: { startSec?: number }): Promise<void>;
  openWasm?(url: string, opts?: { startSec?: number }): Promise<void>;
  play(): void;
  pause(): void;
  get paused(): boolean;
  seek(sec: number): void;
  setRate(rate: number): void;
  get rate(): number;
  setVolume(v: number): void;
  get volume(): number;
  setMuted?(muted: boolean): void;
  get muted(): boolean;
  get position(): number;
  get duration(): number;
  get bufferedEnd(): number;
  get videoWidth(): number;
  get videoHeight(): number;
  getDroppedFrames?(): { dropped: number; total: number };
  selectAudioTrack?(guid: string): void;
  selectSubtitleTrack?(guid: string): void;
  /** 开启/关闭 HLS 內嵌 WebVTT 分片字幕轨（隐藏原生样式，由上层监听 video.textTracks 渲染） */
  setHlsSubtitleEnabled?(enabled: boolean): void;
  /** media.resetSubtitle 原地切轨后刷新当前 HLS 播放列表与字幕分片缓冲 */
  reloadHlsForSubtitle?(startSec?: number): void;
  /** HLS 字幕会话过期（410）时刷新当前 m3u8 获取新 sid 与字幕分片列表 */
  refreshHlsSubtitleTrack?(): void;
  destroy(): void;
  get videoElement(): HTMLVideoElement | null;
}

export function isHlsUrl(url: string): boolean {
  return /\.m3u8(\?|$)/i.test(url) || url.includes("preset.m3u8");
}

/** 浏览器原生解码能力探测（兼容旧签名，内部走飞牛同源 canDirectPlayNative）。 */
export function canNativePlay(
  container: string,
  videoCodec: string,
  audioCodec: string,
  opts?: { wrapper?: string; videoProfile?: string; isDefaultAudio?: boolean },
): boolean {
  return canDirectPlayNative({
    wrapper: opts?.wrapper,
    container,
    videoCodec,
    videoProfile: opts?.videoProfile,
    audioCodec,
    isDefaultAudio: opts?.isDefaultAudio,
  }).supported;
}

/** WebCodecs 硬解探测（同步检测 API 存在性）。 */
export function hasWebCodecsHevc(): boolean {
  const w = window as any;
  return typeof w.VideoDecoder === "function";
}
