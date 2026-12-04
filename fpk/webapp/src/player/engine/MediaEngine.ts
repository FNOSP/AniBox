// player/engine/MediaEngine.ts —— 播放引擎统一接口。
// 引擎无关：Emby 风格播放页 UI 只面对本接口。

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
  title: string;
  language: string;
  codec: string;
  format?: string;
  channels?: number;
  isDefault: boolean;
  isExternal?: boolean;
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
  destroy(): void;
  get videoElement(): HTMLVideoElement | null;
}

export function isHlsUrl(url: string): boolean {
  return /\.m3u8(\?|$)/i.test(url) || url.includes("preset.m3u8");
}

/** 浏览器原生解码能力探测（容器 + 视频/音频编码校验）。 */
export function canNativePlay(container: string, videoCodec: string, audioCodec: string): boolean {
  const v = document.createElement("video");
  const mime = (c: string, a: string) => `video/mp4; codecs="${c}, ${a}"`;
  const vc = videoCodec.toLowerCase();
  const ac = audioCodec.toLowerCase();
  const c = container.toLowerCase();
  if (!(c.includes("mp4") || c.includes("mov") || c.includes("m4v"))) return false;
  if (!(vc.includes("avc") || vc.includes("h264") || vc.includes("h.264"))) return false;
  if (!(ac.includes("aac") || ac.includes("mp3"))) return false;
  return v.canPlayType(mime("avc1.640028", "mp4a.40.2")) !== "";
}

/** WebCodecs 硬解探测（同步检测 API 存在性）。 */
export function hasWebCodecsHevc(): boolean {
  const w = window as any;
  return typeof w.VideoDecoder === "function";
}
