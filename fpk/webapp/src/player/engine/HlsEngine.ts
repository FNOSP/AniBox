// player/engine/HlsEngine.ts —— 原生 HTML5 Video + hls.js 主播放引擎。
//
// 取代旧版 ArtPlayer 封装：直接控制 <video> 元素与 hls.js 实例，
// 零第三方 DOM/CSS 劫持，与 React Emby 风格 OSD、弹幕、双轨字幕无缝协同。
//
// 关键约束：
//   · 飞牛转码 playlist 分片较少 → maxBufferLength=15s、分片 410 由 Go 侧退避重试；
//   · 持久化音量（fntv:player-volume），绝不持久化静音态（避免每次起播静音）。

import Hls from "hls.js";
import type { MediaEngine, MediaEngineEvents, EngineKind } from "./MediaEngine";

const LS_VOLUME_KEY = "fntv:player-volume";

function readSavedVolume(): number {
  try {
    const raw = localStorage.getItem(LS_VOLUME_KEY);
    if (raw == null) return 1;
    const v = Number(raw);
    if (Number.isFinite(v) && v >= 0 && v <= 1) return v;
  } catch {
    /* ignore */
  }
  return 1;
}

function saveVolume(v: number): void {
  try {
    localStorage.setItem(LS_VOLUME_KEY, String(Math.max(0, Math.min(1, v))));
  } catch {
    /* ignore */
  }
}

export class HlsEngine implements MediaEngine {
  readonly kind: EngineKind = "hls";
  private video: HTMLVideoElement | null = null;
  private hls: Hls | null = null;
  private ev: MediaEngineEvents = {};
  private currentUrl = "";
  private pendingMetaCleanup: (() => void) | null = null;

  constructor(events: MediaEngineEvents = {}) {
    this.ev = events;
  }

  async mount(container: HTMLElement): Promise<void> {
    if (this.video) return;
    const v = document.createElement("video");
    v.className = "ep-video";
    v.playsInline = true;
    v.preload = "auto";
    v.controls = false;
    v.disableRemotePlayback = false;
    v.volume = readSavedVolume();
    v.muted = false;
    container.appendChild(v);
    this.video = v;

    const emitBuffered = () => {
      this.ev.onProgress?.(this.bufferedEnd);
    };
    v.addEventListener("timeupdate", () => {
      this.ev.onTimeUpdate?.(v.currentTime, Number.isFinite(v.duration) ? v.duration : 0);
      emitBuffered();
    });
    v.addEventListener("progress", emitBuffered);
    v.addEventListener("playing", () => this.ev.onPlaying?.());
    v.addEventListener("pause", () => this.ev.onPause?.());
    v.addEventListener("ended", () => this.ev.onEnded?.());
    v.addEventListener("waiting", () => this.ev.onWaiting?.());
    v.addEventListener("canplay", () => this.ev.onCanPlay?.());
    v.addEventListener("durationchange", () =>
      this.ev.onDurationChange?.(Number.isFinite(v.duration) ? v.duration : 0),
    );
    v.addEventListener("volumechange", () => {
      if (!v.muted && v.volume > 0) saveVolume(v.volume);
      this.ev.onVolumeChange?.(v.volume, v.muted);
    });
    v.addEventListener("ratechange", () => {
      this.ev.onRateChange?.(v.playbackRate);
    });
    v.addEventListener("error", () => {
      // 未设 src 或已清空时不报假错
      if (!this.currentUrl) return;
      const err = v.error;
      this.ev.onError?.(new Error(`视频播放异常 (code=${err?.code ?? "?"}): ${err?.message || "格式或网络错误"}`));
    });
    // 初始同步音量状态给 UI
    this.ev.onVolumeChange?.(v.volume, v.muted);
  }

  private clearPendingMeta(): void {
    this.pendingMetaCleanup?.();
    this.pendingMetaCleanup = null;
  }

  private scheduleStartSeek(startSec?: number): void {
    this.clearPendingMeta();
    const v = this.video;
    if (!v || !startSec || startSec <= 1) return;
    const seekTo = startSec;
    const apply = () => {
      this.clearPendingMeta();
      try {
        if (!Number.isFinite(v.duration) || seekTo < v.duration - 2) {
          v.currentTime = seekTo;
        }
      } catch {
        /* 起播点超出范围则静默忽略 */
      }
    };
    if (v.readyState >= 1) {
      apply();
      return;
    }
    v.addEventListener("loadedmetadata", apply);
    this.pendingMetaCleanup = () => v.removeEventListener("loadedmetadata", apply);
  }

  async openDirect(url: string, opts?: { startSec?: number }): Promise<void> {
    this.teardownHls();
    this.clearPendingMeta();
    this.currentUrl = url;
    if (!this.video) return;
    this.video.src = url;
    this.scheduleStartSeek(opts?.startSec);
  }

  async openHls(url: string, opts?: { startSec?: number }): Promise<void> {
    if (!this.video) return;
    this.teardownHls();
    this.clearPendingMeta();
    // 清理上一轮直连残留 src（如直连格式报错自动回退 HLS 转码时），防止残留错误态
    this.currentUrl = "";
    if (this.video.getAttribute("src")) {
      this.video.removeAttribute("src");
      this.video.load();
    }
    this.currentUrl = url;
    if (Hls.isSupported()) {
      const hls = new Hls({
        maxBufferLength: 15,
        maxMaxBufferLength: 30,
        maxBufferSize: 60 * 1000 * 1000,
        liveSyncDurationCount: 3,
        startFragPrefetch: true,
        enableWorker: true,
        xhrSetup: (xhr) => {
          xhr.withCredentials = true;
        },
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
            if (
              data.details === Hls.ErrorDetails.MANIFEST_LOAD_ERROR ||
              data.details === Hls.ErrorDetails.MANIFEST_PARSING_ERROR
            ) {
              this.ev.onError?.(new Error(`HLS 播放列表加载失败 (${data.details})`));
            } else {
              hls.startLoad();
            }
            break;
          case Hls.ErrorTypes.MEDIA_ERROR:
            hls.recoverMediaError();
            break;
          default:
            this.ev.onError?.(new Error(`HLS 解码异常 (${data.type}/${data.details})`));
            this.teardownHls();
        }
      });
      this.scheduleStartSeek(opts?.startSec);
    } else if (this.video.canPlayType("application/vnd.apple.mpegurl")) {
      await this.openDirect(url, opts);
    } else {
      this.ev.onError?.(new Error("当前浏览器不支持 MSE 与原生 HLS 播放"));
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
      if (e && (e.name === "NotAllowedError" || String(e).includes("play()"))) {
        v.muted = true;
        this.ev.onAutoplayMuted?.();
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
    if (!this.video) return;
    const dur = this.duration;
    const clamped = dur > 0 ? Math.max(0, Math.min(dur, sec)) : Math.max(0, sec);
    this.video.currentTime = clamped;
  }

  setRate(rate: number): void {
    if (this.video) this.video.playbackRate = rate;
  }

  get rate(): number {
    return this.video?.playbackRate ?? 1;
  }

  setVolume(v: number): void {
    if (!this.video) return;
    const next = Math.max(0, Math.min(1, v));
    this.video.volume = next;
    if (next > 0 && this.video.muted) {
      this.video.muted = false;
    }
    if (next > 0) saveVolume(next);
  }

  get volume(): number {
    return this.video?.volume ?? 1;
  }

  setMuted(muted: boolean): void {
    if (!this.video) return;
    this.video.muted = muted;
    if (!muted && this.video.volume === 0) {
      this.video.volume = Math.max(0.5, readSavedVolume());
    }
  }

  get muted(): boolean {
    return this.video?.muted ?? false;
  }

  get position(): number {
    return this.video?.currentTime ?? 0;
  }

  get duration(): number {
    return this.video?.duration && Number.isFinite(this.video.duration) ? this.video.duration : 0;
  }

  get bufferedEnd(): number {
    const v = this.video;
    if (!v || !v.buffered || v.buffered.length === 0) return 0;
    const cur = v.currentTime;
    for (let i = 0; i < v.buffered.length; i++) {
      const s = v.buffered.start(i);
      const e = v.buffered.end(i);
      if (cur >= s - 0.5 && cur <= e + 0.5) return e;
    }
    return v.buffered.end(v.buffered.length - 1);
  }

  get videoWidth(): number {
    return this.video?.videoWidth ?? 0;
  }

  get videoHeight(): number {
    return this.video?.videoHeight ?? 0;
  }

  getDroppedFrames(): { dropped: number; total: number } {
    const v = this.video as any;
    if (v && typeof v.getVideoPlaybackQuality === "function") {
      const q = v.getVideoPlaybackQuality();
      return { dropped: Number(q?.droppedVideoFrames) || 0, total: Number(q?.totalVideoFrames) || 0 };
    }
    return { dropped: 0, total: 0 };
  }

  get videoElement(): HTMLVideoElement | null {
    return this.video;
  }

  destroy(): void {
    this.clearPendingMeta();
    this.teardownHls();
    this.currentUrl = "";
    if (this.video) {
      this.video.pause();
      this.video.removeAttribute("src");
      this.video.load();
      this.video.remove();
      this.video = null;
    }
  }
}
