// player/engine/HlsEngine.ts —— 主路线引擎（计划书 §6.1）：
// video 元素 + hls.js（转码 m3u8 / IPTV HLS）+ ArtPlayer 控件壳。
//
// 关键参数（§11 风险 4）：飞牛转码 playlist 仅 3–5 段 → maxBufferLength 收紧、
// 分片 410 由 Go 侧退避重试兜底（webapp_stream.go serveHlsSegmentWithRetry）。

import Hls from "hls.js";
import type { MediaEngine, MediaEngineEvents, EngineKind } from "./MediaEngine";

export class HlsEngine implements MediaEngine {
  readonly kind: EngineKind = "hls";
  private video: HTMLVideoElement | null = null;
  private hls: Hls | null = null;
  private ev: MediaEngineEvents = {};
  private currentUrl = "";

  constructor(events: MediaEngineEvents = {}) {
    this.ev = events;
  }

  async mount(container: HTMLElement): Promise<void> {
    const v = document.createElement("video");
    v.className = "wp-video";
    v.playsInline = true;
    v.preload = "auto";
    container.appendChild(v);
    this.video = v;
    v.addEventListener("timeupdate", () => this.ev.onTimeUpdate?.(v.currentTime, v.duration || 0));
    v.addEventListener("playing", () => this.ev.onPlaying?.());
    v.addEventListener("pause", () => this.ev.onPause?.());
    v.addEventListener("ended", () => this.ev.onEnded?.());
    v.addEventListener("waiting", () => this.ev.onWaiting?.());
    v.addEventListener("durationchange", () => this.ev.onDurationChange?.(v.duration || 0));
    v.addEventListener("error", () => {
      const err = v.error;
      this.ev.onError?.(new Error(`video error ${err?.code ?? ""}: ${err?.message ?? "unknown"}`));
    });
  }

  async openDirect(url: string, opts?: { startSec?: number }): Promise<void> {
    this.teardownHls();
    this.currentUrl = url;
    if (this.video) {
      this.video.src = url;
      if (opts?.startSec && opts.startSec > 1) {
        const seekTo = opts.startSec;
        const onMeta = () => {
          this.video?.removeEventListener("loadedmetadata", onMeta);
          try {
            this.video!.currentTime = seekTo;
          } catch {
            /* seek 失败静默（起播点在流外） */
          }
        };
        this.video.addEventListener("loadedmetadata", onMeta);
      }
    }
  }

  async openHls(url: string, opts?: { startSec?: number }): Promise<void> {
    if (!this.video) return;
    this.teardownHls();
    this.currentUrl = url;
    if (Hls.isSupported()) {
      const hls = new Hls({
        // §11 风险 4：飞牛 playlist 分片少（3–5 段），缓冲参数收紧避免一次性拉满
        maxBufferLength: 15,
        maxMaxBufferLength: 30,
        maxBufferSize: 60 * 1000 * 1000,
        liveSyncDurationCount: 3,
        // 预读 15s（§6.3 会话活性）
        startFragPrefetch: true,
        enableWorker: true,
      });
      this.hls = hls;
      hls.attachMedia(this.video);
      hls.on(Hls.Events.MEDIA_ATTACHED, () => {
        hls.loadSource(url);
      });
      hls.on(Hls.Events.ERROR, (_e, data) => {
        if (!data.fatal) return;
        switch (data.type) {
          case Hls.ErrorTypes.NETWORK_ERROR:
            // 分片 404/410 已由 Go 侧退避；这里只对网络类做一次恢复
            if (data.details === Hls.ErrorDetails.MANIFEST_LOAD_ERROR || data.details === Hls.ErrorDetails.MANIFEST_PARSING_ERROR) {
              this.ev.onError?.(new Error(`HLS manifest 加载失败: ${data.details}`));
            } else {
              hls.startLoad();
            }
            break;
          case Hls.ErrorTypes.MEDIA_ERROR:
            hls.recoverMediaError();
            break;
          default:
            this.ev.onError?.(new Error(`HLS fatal: ${data.type}/${data.details}`));
            hls.destroy();
            this.hls = null;
        }
      });
      if (opts?.startSec && opts.startSec > 1) {
        const v = this.video;
        const onMeta = () => {
          v.removeEventListener("loadedmetadata", onMeta);
          try {
            v.currentTime = opts.startSec!;
          } catch {
            /* ignore */
          }
        };
        v.addEventListener("loadedmetadata", onMeta);
      }
    } else if (this.video.canPlayType("application/vnd.apple.mpegurl")) {
      // Safari 原生 HLS
      await this.openDirect(url, opts);
    } else {
      this.ev.onError?.(new Error("当前浏览器不支持 MSE 与原生 HLS"));
    }
  }

  private teardownHls(): void {
    if (this.hls) {
      this.hls.destroy();
      this.hls = null;
    }
  }

  play(): void {
    const v = this.video;
    if (!v) return;
    v.play().catch((e) => {
      // 自动播放策略拦截（NotAllowedError）：无 user activation 的起播（自动连播
      // 的下一集等）按 Chrome 允许路径走 muted 起播，播起来后由控件条手动恢复声音
      if (e && (e.name === "NotAllowedError" || String(e).includes("play()"))) {
        v.muted = true;
        v.play().catch(() => {});
      }
    });
  }
  pause(): void {
    this.video?.pause();
  }
  get paused(): boolean {
    return this.video?.paused ?? true;
  }
  seek(sec: number): void {
    if (this.video) this.video.currentTime = sec;
  }
  setRate(rate: number): void {
    if (this.video) this.video.playbackRate = rate;
  }
  get rate(): number {
    return this.video?.playbackRate ?? 1;
  }
  setVolume(v: number): void {
    if (this.video) this.video.volume = Math.max(0, Math.min(1, v));
  }
  get position(): number {
    return this.video?.currentTime ?? 0;
  }
  get duration(): number {
    return this.video?.duration && isFinite(this.video.duration) ? this.video.duration : 0;
  }
  get videoElement(): HTMLVideoElement | null {
    return this.video;
  }

  destroy(): void {
    this.teardownHls();
    if (this.video) {
      this.video.pause();
      this.video.removeAttribute("src");
      this.video.load();
      this.video.remove();
      this.video = null;
    }
    this.currentUrl = "";
  }
}
