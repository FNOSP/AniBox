// player/engine/MediaEngine.ts —— 播放引擎统一接口（计划书 §6.1 分层）。
// 引擎无关：播放页 React UI（清晰度菜单/弹幕开关/skip/下一集）只面对本接口。
//
//   HlsEngine：video 元素 + hls.js + ArtPlayer 壳（主路线）
//   WasmEngine：libmedia AVPlayer + 简版自研控件条（兜底车道 §7）

export type EngineKind = "native" | "hls" | "wasm";

/** 引擎事件（onTimeUpdate 驱动弹幕/上报；onEnded 驱动连播）。 */
export interface MediaEngineEvents {
  onTimeUpdate?(positionSec: number, durationSec: number): void;
  onPlaying?(): void;
  onPause?(): void;
  onEnded?(): void;
  onWaiting?(): void;
  onError?(err: Error): void;
  onDurationChange?(durationSec: number): void;
}

/** 音轨/字幕轨描述（来自 mediainfo 全量字段）。 */
export interface TrackDesc {
  guid: string;
  title: string;
  language: string;
  codec: string;
  isDefault: boolean;
}

export interface MediaEngine {
  readonly kind: EngineKind;
  /** 挂载容器（video 元素或 canvas 宿主）。 */
  mount(container: HTMLElement): Promise<void>;
  /** 打开直链地址（mp4/H.264/AAC 原生直连）。 */
  openDirect(url: string, opts?: { startSec?: number; headers?: Record<string, string> }): Promise<void>;
  /** 打开 HLS（m3u8 地址，走 hls.js）。 */
  openHls(url: string, opts?: { startSec?: number }): Promise<void>;
  /** libmedia 打开（mkv/HEVC 等特殊容器，路线 B）。 */
  openWasm?(url: string, opts?: { startSec?: number }): Promise<void>;
  play(): void;
  pause(): void;
  get paused(): boolean;
  seek(sec: number): void;
  /** 转码 seek = 一律带新位置重开会话（§6.3：不做流内 seek），由 PlaybackManager 决策后调 open*。 */
  setRate(rate: number): void;
  get rate(): number;
  setVolume(v: number): void;
  get position(): number;
  get duration(): number;
  /** 选音轨（WasmEngine/内嵌多音轨场景；HLS 转码流由会话决定）。 */
  selectAudioTrack?(guid: string): void;
  /** 选字幕轨（JASSUB 外挂渲染或内嵌轨切换）。 */
  selectSubtitleTrack?(guid: string): void;
  destroy(): void;
  /** video 元素（弹幕遮脸采样/封面截图用；WasmEngine 返回 null）。 */
  get videoElement(): HTMLVideoElement | null;
}

/** 引擎工厂选择（§6.2 四态决策的执行端；决策本身在 PlaybackManager）。 */
export function isHlsUrl(url: string): boolean {
  return /\.m3u8(\?|$)/i.test(url) || url.includes("preset.m3u8");
}

/** 浏览器原生解码能力探测（§6.2：MediaSource.isTypeSupported + canPlayType 双保险）。 */
export function canNativePlay(container: string, videoCodec: string, audioCodec: string): boolean {
  const v = document.createElement("video");
  const mime = (c: string, a: string) =>
    `video/mp4; codecs="${c}, ${a}"`;
  const vc = videoCodec.toLowerCase();
  const ac = audioCodec.toLowerCase();
  // 容器判断：mp4/mov 原生可试；mkv/avi/wmv 等一律不原生
  const c = container.toLowerCase();
  if (!(c.includes("mp4") || c.includes("mov") || c.includes("m4v"))) return false;
  if (!(vc.includes("avc") || vc.includes("h264") || vc.includes("h.264"))) return false;
  if (!(ac.includes("aac") || ac.includes("mp3"))) return false;
  return v.canPlayType(mime("avc1.640028", "mp4a.40.2")) !== "";
}

/** WebCodecs 硬解探测（路线 B ③ 直连硬解的门槛）。 */
export function hasWebCodecsHevc(): boolean {
  const w = window as any;
  if (!w.VideoDecoder) return false;
  try {
    return w.VideoDecoder.isConfigSupported({
      codec: "hev1.1.6.L93.B0",
    }).then?.((r: any) => !!r?.supported) ?? false;
  } catch {
    return false;
  }
}
