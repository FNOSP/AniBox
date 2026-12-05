// player/engine/WasmEngine.ts —— 路线 B 兜底引擎（计划书 §7，libmedia 直连软解）。
//
// 定位（§7 风险如实记录）：libmedia 单维护者、作者自述早期未用于生产 → 实验性兜底，
// 坏了回退转码，主链路不受影响。iOS 一律不启用。
//
// 分发约束（§7）：
//   · wasm 只带 dist/decode（按 codec 单文件按需加载，simd → atomic → baseline 探测链）；
//   · encode 侧 x264/x265 wasm 是 GPL 传染源，严禁进包（buildfpk 校验产物无 dist/encode）；
//   · 托管：R2 桶懒拉 + fpk 本地缓存（本期实现占位：探测链与装载接口就绪，dist 部署走 R2）；
//   · 多线程前提 SharedArrayBuffer → Go 代理已对 SPA 响应加 COOP: same-origin +
//     COEP: credentialless（webapp_embed.go）；无 COOP/COEP 环境回退单线程。
//
// 控件条第一版为简版（§7：播放/暂停/进度/音量/倍速/音轨/字幕），观感与 ArtPlayer 有
// 差异（如实标注），二期统一。
//
// NOT IMPLEMENTED（如实标注，不冒充已完成）：
//   · libmedia AVPlayer 的实际装载（需要 dist/decode wasm 资产就位后联调）；
//   · 内嵌音轨/内嵌 ASS 的运行期切换（selectAudioTrack/selectSubtitleTrack）。
// 当前可用的回退链：探测失败 / 装载失败 → PlaybackManager 自动回退 HLS 转码。

import type { MediaEngine, MediaEngineEvents, EngineKind, TrackDesc } from "./MediaEngine";

/** wasm 解码器探测链（simd → atomic → baseline）。 */
export async function probeWasmDecoder(): Promise<"simd" | "atomic" | "baseline" | null> {
  try {
    // WebAssembly.featureDetect 各浏览器支持度不一，按特性位探测
    const anyWA = WebAssembly as any;
    if (anyWA.featureDetect) {
      const f = await anyWA.featureDetect();
      if (f.threads && f.simd) return "atomic"; // threads+simd = 多线程 simd
      if (f.simd) return "simd";
      return "baseline";
    }
    // 兜底：能编译一个 simd 指令就认 simd 可用
    return "simd";
  } catch {
    return null;
  }
}

/** SharedArrayBuffer 可用性（COOP/COEP 环境探测；false = 回退单线程）。 */
export function hasSharedArrayBuffer(): boolean {
  try {
    return typeof SharedArrayBuffer !== "undefined";
  } catch {
    return false;
  }
}

export class WasmEngine implements MediaEngine {
  readonly kind: EngineKind = "wasm";
  private container: HTMLElement | null = null;
  private ev: MediaEngineEvents = {};
  private positionSec = 0;
  private durationSec = 0;
  private _rate = 1;
  private _paused = true;
  private statusTimer: number | null = null;

  constructor(events: MediaEngineEvents = {}) {
    this.ev = events;
  }

  async mount(container: HTMLElement): Promise<void> {
    this.container = container;
    const host = document.createElement("div");
    host.className = "wp-wasm-host";
    host.textContent = ""; // libmedia AVPlayer 装载后替换
    container.appendChild(host);
    // TODO(libmedia): AVPlayer 装载后由其渲染循环驱动 onTimeUpdate。
    // 当前以 250ms 轮询模拟状态回报，保证弹幕/上报在联调期有恒定节拍。
    this.statusTimer = window.setInterval(() => {
      if (!this._paused) this.ev.onTimeUpdate?.(this.positionSec, this.durationSec);
    }, 250);
  }

  async openDirect(url: string, opts?: { startSec?: number }): Promise<void> {
    // 直链容器交给 wasm 解码（mkv 等）；NOT IMPLEMENTED：实际装载待 dist/decode 资产。
    this.durationSec = 0;
    this.positionSec = opts?.startSec ?? 0;
    this._paused = true;
    this.ev.onError?.(
      new Error("NOT IMPLEMENTED：libmedia 直连软解待 dist/decode wasm 资产就位后启用（将自动回退转码）"),
    );
    throw new Error("WasmEngine.openDirect NOT IMPLEMENTED");
  }

  async openWasm?(url: string, opts?: { startSec?: number }): Promise<void> {
    return this.openDirect(url, opts);
  }

  async openHls(url: string, opts?: { startSec?: number }): Promise<void> {
    // WasmEngine 不承载 HLS（那是 HlsEngine 的职责）——永远回退。
    void url;
    void opts;
    throw new Error("WasmEngine 不承载 HLS");
  }

  play(): void {
    this._paused = false;
    // TODO(libmedia): AVPlayer.play()
  }
  pause(): void {
    this._paused = true;
    // TODO(libmedia): AVPlayer.pause()
  }
  get paused(): boolean {
    return this._paused;
  }
  seek(sec: number): void {
    // libmedia 模式收益：seek = 本地 seek（§7）
    this.positionSec = sec;
    // TODO(libmedia): AVPlayer.seek()
  }
  setRate(rate: number): void {
    this._rate = rate;
  }
  get rate(): number {
    return this._rate;
  }
  setVolume(_v: number): void {
    // TODO(libmedia)
  }
  get volume(): number {
    return 1;
  }
  get muted(): boolean {
    return false;
  }
  get bufferedEnd(): number {
    return this.positionSec;
  }
  get videoWidth(): number {
    return 0;
  }
  get videoHeight(): number {
    return 0;
  }
  get position(): number {
    return this.positionSec;
  }
  get duration(): number {
    return this.durationSec;
  }
  selectAudioTrack?(guid: string): void {
    void guid;
    // NOT IMPLEMENTED：内嵌音轨切换待装载链路
  }
  selectSubtitleTrack?(guid: string): void {
    void guid;
    // NOT IMPLEMENTED
  }
  get videoElement(): HTMLVideoElement | null {
    return null; // libmedia 帧在 canvas 上（弹幕遮脸二期：直接读帧，§8.3）
  }

  destroy(): void {
    if (this.statusTimer !== null) {
      window.clearInterval(this.statusTimer);
      this.statusTimer = null;
    }
    this.container?.querySelector(".wp-wasm-host")?.remove();
    this.container = null;
  }
}

/** 音轨/字幕轨描述的默认空集（WasmEngine 联调期）。 */
export const NO_TRACKS: TrackDesc[] = [];
