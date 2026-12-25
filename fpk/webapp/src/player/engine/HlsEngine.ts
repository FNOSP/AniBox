// player/engine/HlsEngine.ts —— 原生 HTML5 Video + hls.js 主播放引擎。
//
// 核心打磨点：
//   · 续播直达：HLS 直接传 startPosition，避免先下载第 0 秒分片再二次 seek；
//   · 内存回收：backBufferLength=30 自动释放 30 秒前历史解码帧，防止 4K/长片 OOM；
//   · 安全退避恢复：NETWORK_ERROR 最多 3 次指数退避（400/1000/2000ms），MEDIA_ERROR 最多 2 次
//     （第二次自动 swapAudioCodec），彻底杜绝断网/坏帧死循环；
//   · 持久化音量（fntv:player-volume），绝不持久化静音态。

import Hls from "hls.js";
import type { MediaEngine, MediaEngineEvents, EngineKind } from "./MediaEngine";
import type { HlsVttFragment } from "../subtitles/useDirectHlsVtt";

const LS_VOLUME_KEY = "fntv:player-volume";
const MAX_NET_RETRIES = 5;
const MAX_MEDIA_RETRIES = 2;
const NET_BACKOFF_MS = [500, 1200, 2000, 3000, 4000];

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
  private retryTimer: number | null = null;
  private netRetries = 0;
  private mediaRetries = 0;
  private audioSwapped = false;
  private hlsSubEnabled = false;
  private hlsSubRetryCount = 0;
  private hlsSubRetryTimer: number | null = null;
  private subFragsHandedOff = false;
  private onSubtitleFrags: ((frags: HlsVttFragment[]) => void) | null = null;

  constructor(events: MediaEngineEvents = {}) {
    this.ev = events;
  }

  async mount(container: HTMLElement): Promise<void> {
    if (this.video) return;
    const v = document.createElement("video");
    v.className = "ep-video";
    v.dataset.ready = "0";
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
    const markVideoReady = () => {
      if (v.videoWidth > 0 && v.videoHeight > 0) {
        v.dataset.ready = "1";
      }
    };
    v.addEventListener("loadeddata", markVideoReady);
    v.addEventListener("resize", markVideoReady);
    v.addEventListener("playing", () => {
      // 恢复稳定播放后归零退避计数
      this.netRetries = 0;
      this.mediaRetries = 0;
      markVideoReady();
      this.ev.onPlaying?.();
    });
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

  private clearRetryTimer(): void {
    if (this.retryTimer !== null) {
      window.clearTimeout(this.retryTimer);
      this.retryTimer = null;
    }
  }

  private resetErrorState(): void {
    this.clearRetryTimer();
    this.netRetries = 0;
    this.mediaRetries = 0;
    this.audioSwapped = false;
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
    this.resetErrorState();
    this.currentUrl = url;
    if (!this.video) return;
    this.video.dataset.ready = "0";
    this.video.src = url;
    this.scheduleStartSeek(opts?.startSec);
  }

  async openHls(url: string, opts?: { startSec?: number }): Promise<void> {
    if (!this.video) return;
    this.teardownHls();
    this.clearPendingMeta();
    this.resetErrorState();
    // 清理上一轮直连残留 src（如直连格式报错自动回退 HLS 转码时），防止残留错误态
    this.currentUrl = "";
    if (this.video.getAttribute("src")) {
      this.video.removeAttribute("src");
      this.video.load();
    }
    this.currentUrl = url;
    const startPos = opts?.startSec && opts.startSec > 1 ? opts.startSec : -1;

    if (Hls.isSupported()) {
      const hls = new Hls({
        startPosition: startPos,
        maxBufferLength: 45,
        maxMaxBufferLength: 90,
        backBufferLength: 30,
        maxBufferSize: 80 * 1000 * 1000,
        liveSyncDurationCount: 3,
        startFragPrefetch: true,
        enableWorker: true,
        enableWebVTT: true,
        renderTextTracksNatively: false,
        manifestLoadingTimeOut: 20000,
        manifestLoadingMaxRetry: 5,
        manifestLoadingRetryDelay: 600,
        fragLoadingTimeOut: 30000,
        fragLoadingMaxRetry: 6,
        fragLoadingRetryDelay: 800,
        nudgeMaxRetry: 6,
        xhrSetup: (xhr) => {
          xhr.withCredentials = true;
        },
      });
      this.clearExistingTextTracks();
      this.subFragsHandedOff = false;
      hls.subtitleDisplay = false;
      this.hls = hls;
      // 记录一次性续播兜底：仅在首次 canplay 时若 hls.js 仍未定位到 startPos（停在 0~2s），再补一次 seek，
      // 绝不在 loadedmetadata 抢先改 currentTime，避免打断 hls.js 内部 startPosition 与 WebVTT 字幕 PTS 对齐。
      let pendingStartResume = startPos > 1 ? startPos : 0;
      const vRef = this.video;
      const verifyStartResume = () => {
        if (!pendingStartResume || this.hls !== hls || !vRef) return;
        const targetSec = pendingStartResume;
        const dur = Number.isFinite(vRef.duration) ? vRef.duration : 0;
        if (dur > 0 && targetSec >= dur - 2) {
          pendingStartResume = 0;
          return;
        }
        if (vRef.currentTime < 0.5 && Math.abs(vRef.currentTime - targetSec) > 5) {
          try {
            vRef.currentTime = targetSec;
          } catch {
            /* ignore */
          }
        }
        pendingStartResume = 0;
      };
      if (pendingStartResume > 0) {
        const onCanPlay = () => verifyStartResume();
        vRef.addEventListener("canplay", onCanPlay, { once: true });
        this.pendingMetaCleanup = () => {
          pendingStartResume = 0;
          vRef.removeEventListener("canplay", onCanPlay);
        };
      }
      hls.attachMedia(this.video);
      hls.on(Hls.Events.MEDIA_ATTACHED, () => {
        if (this.hls === hls) {
          hls.loadSource(url);
        }
      });
      const pickTrackIdx = (): number => {
        const list = hls.subtitleTracks ?? [];
        if (list.length === 0) return -1;
        const defIdx = list.findIndex((t) => t.default);
        return defIdx >= 0 ? defIdx : 0;
      };
      const syncSubtitleTrackActive = (tracksLen: number, fromManifest = false) => {
        hls.subtitleDisplay = false;
        if (this.subFragsHandedOff) return;
        if (this.hlsSubEnabled) {
          console.info("[subtitle][hls]", {
            event: fromManifest ? "MANIFEST_PARSED" : "SUBTITLE_TRACKS_UPDATED",
            tracksLen,
            activeTrack: hls.subtitleTrack,
          });
        }
        if (this.hlsSubEnabled && tracksLen > 0) {
          this.hlsSubRetryCount = 0;
          this.clearSubRetryTimer();
          // 交由 hls.js 自身 toggleTrackModes() 维护对应 TextTrack 的 mode="hidden"，
          // 绝不在此手动改写其他 TextTrack 为 disabled，避免触发 hls.js onTextTracksChanged 将 subtitleTrack 误重置为 -1。
          const targetIdx = pickTrackIdx();
          if (targetIdx >= 0 && hls.subtitleTrack !== targetIdx) {
            hls.subtitleTrack = targetIdx;
          }
        } else {
          hls.subtitleTrack = -1;
          // 飞牛 resetSubtitle 后 m3u8 偶尔延迟写入字幕轨（尤其网盘片源冷启动）：
          // 首份无字幕轨时带防缓存参数退避重拉（最多 5 次，覆盖 ~8s 窗口），并保持播放状态不中断。
          const subRetryDelays = [800, 1200, 1600, 2000, 2500];
          if (fromManifest && this.hlsSubEnabled && tracksLen === 0 && this.hlsSubRetryCount < subRetryDelays.length) {
            const delayMs = subRetryDelays[this.hlsSubRetryCount];
            this.hlsSubRetryCount += 1;
            const baseUrl = this.currentUrl.replace(/([?&])_subr=\d+&?/, "$1").replace(/[?&]$/, "");
            const retryUrl = `${baseUrl}${baseUrl.includes("?") ? "&" : "?"}_subr=${Date.now()}`;
            this.clearSubRetryTimer();
            this.hlsSubRetryTimer = window.setTimeout(() => {
              this.hlsSubRetryTimer = null;
              if (this.hls !== hls || !this.hlsSubEnabled || hls.subtitleTracks.length > 0) return;
              const wasPlaying = !this.paused;
              const resumeAt = this.position;
              void this.openHls(retryUrl, { startSec: resumeAt > 0.5 ? resumeAt : undefined }).then(() => {
                if (wasPlaying) this.play();
              });
            }, delayMs);
          }
        }
      };
      hls.on(Hls.Events.SUBTITLE_TRACK_LOADED, (_e, data) => {
        if (this.hls !== hls || !this.hlsSubEnabled) return;
        const rawFrags = data?.details?.fragments ?? [];
        const mapped: HlsVttFragment[] = rawFrags
          .filter((f: any) => f && typeof f.url === "string" && f.url.length > 0)
          .map((f: any) => {
            const start = Number(f.start) || 0;
            const duration = Number(f.duration) || 0;
            const end = Number(f.end) || start + duration;
            return { url: String(f.url), start, end, duration };
          });
        console.info("[subtitle][hls] SUBTITLE_TRACK_LOADED:", {
          id: data?.id,
          fragments: mapped.length,
        });
        if (mapped.length > 0 && this.onSubtitleFrags) {
          this.onSubtitleFrags(mapped);
          // 拿到全量 VOD .vtt 分片列表后立即停掉 hls.js SubtitleStreamController，
          // 改由 useDirectHlsVtt 按需直拉，避免 hls.js 首个分片 ERR_ABORTED 后停拉 15~40s。
          if (!data?.details?.live) {
            this.subFragsHandedOff = true;
            hls.subtitleTrack = -1;
          }
        } else if (mapped.length === 0) {
          this.subFragsHandedOff = false;
        }
      });
      hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, (_e, data) => {
        if (this.hls !== hls) return;
        const list = data?.subtitleTracks ?? hls.subtitleTracks ?? [];
        syncSubtitleTrackActive(list.length, false);
      });
      hls.on(Hls.Events.MANIFEST_PARSED, () => {
        if (this.hls !== hls) return;
        syncSubtitleTrackActive(hls.subtitleTracks.length, true);
      });
      hls.on(Hls.Events.ERROR, (_e, data) => {
        if (this.hls !== hls) return;
        // 字幕分片加载失败绝不视为致命错误杀掉主视频流（NAS 刚切字幕或冷启动抽取 VTT 时常短暂 404/超时）
        const isSubtitleErr =
          data.details === Hls.ErrorDetails.SUBTITLE_LOAD_ERROR ||
          data.details === Hls.ErrorDetails.SUBTITLE_TRACK_LOAD_TIMEOUT ||
          (data as any)?.frag?.type === "subtitle";
        if (isSubtitleErr) {
          console.warn("[hls] 字幕分片加载异常，忽略以避免中断视频播放:", data.details);
          return;
        }
        if (!data.fatal) return;
        switch (data.type) {
          case Hls.ErrorTypes.NETWORK_ERROR: {
            const isManifestErr =
              data.details === Hls.ErrorDetails.MANIFEST_LOAD_ERROR ||
              data.details === Hls.ErrorDetails.MANIFEST_PARSING_ERROR;
            if (isManifestErr || this.netRetries >= MAX_NET_RETRIES) {
              this.ev.onError?.(new Error(`HLS 网络加载失败 (${data.details})`));
              this.teardownHls();
              return;
            }
            const delay = NET_BACKOFF_MS[Math.min(this.netRetries, NET_BACKOFF_MS.length - 1)];
            this.netRetries += 1;
            this.clearRetryTimer();
            this.retryTimer = window.setTimeout(() => {
              this.retryTimer = null;
              if (this.hls === hls) {
                const resumeAt = this.video && Number.isFinite(this.video.currentTime) && this.video.currentTime > 0
                  ? this.video.currentTime
                  : -1;
                hls.startLoad(resumeAt);
              }
            }, delay);
            break;
          }
          case Hls.ErrorTypes.MEDIA_ERROR: {
            if (this.mediaRetries >= MAX_MEDIA_RETRIES) {
              this.ev.onError?.(new Error(`HLS 媒体解码失败 (${data.details})`));
              this.teardownHls();
              return;
            }
            this.mediaRetries += 1;
            if (this.mediaRetries === 2 && !this.audioSwapped) {
              this.audioSwapped = true;
              hls.swapAudioCodec();
            }
            hls.recoverMediaError();
            break;
          }
          default:
            this.ev.onError?.(new Error(`HLS 解码异常 (${data.type}/${data.details})`));
            this.teardownHls();
        }
      });
    } else if (this.video.canPlayType("application/vnd.apple.mpegurl")) {
      await this.openDirect(url, opts);
    } else {
      this.ev.onError?.(new Error("当前浏览器不支持 MSE 与原生 HLS 播放"));
    }
  }

  private clearSubRetryTimer(): void {
    if (this.hlsSubRetryTimer !== null) {
      window.clearTimeout(this.hlsSubRetryTimer);
      this.hlsSubRetryTimer = null;
    }
  }

  private clearExistingTextTracks(): void {
    const v = this.video;
    if (!v || !v.textTracks) return;
    try {
      for (let i = 0; i < v.textTracks.length; i++) {
        const t = v.textTracks[i];
        if (t.kind !== "subtitles" && t.kind !== "captions") continue;
        try {
          while (t.cues && t.cues.length > 0) t.removeCue(t.cues[0]);
        } catch {
          /* ignore */
        }
        try {
          t.mode = "disabled";
        } catch {
          /* ignore */
        }
      }
    } catch {
      /* ignore */
    }
  }

  setSubtitleFragmentsListener(cb: ((frags: HlsVttFragment[]) => void) | null): void {
    this.onSubtitleFrags = cb;
  }

  setHlsSubtitleEnabled(enabled: boolean): void {
    this.hlsSubEnabled = enabled;
    this.subFragsHandedOff = false;
    if (!enabled) {
      this.hlsSubRetryCount = 0;
      this.clearSubRetryTimer();
      this.onSubtitleFrags?.([]);
    }
    if (!this.hls) return;
    this.hls.subtitleDisplay = false;
    if (enabled && this.hls.subtitleTracks.length > 0) {
      const defIdx = this.hls.subtitleTracks.findIndex((t) => t.default);
      this.hls.subtitleTrack = defIdx >= 0 ? defIdx : 0;
    } else if (!enabled) {
      this.hls.subtitleTrack = -1;
    }
  }

  refreshHlsSubtitleTrack(): void {
    if (!this.hlsSubEnabled || !this.currentUrl || !this.video) return;
    const wasPlaying = !this.paused;
    const resumeAt = this.position;
    const baseUrl = this.currentUrl.replace(/([?&])_subr=\d+&?/, "$1").replace(/[?&]$/, "");
    const retryUrl = `${baseUrl}${baseUrl.includes("?") ? "&" : "?"}_subr=${Date.now()}`;
    void this.openHls(retryUrl, { startSec: resumeAt > 0.5 ? resumeAt : undefined }).then(() => {
      if (wasPlaying) this.play();
    });
  }

  reloadHlsForSubtitle(startSec?: number): void {
    if (!this.currentUrl || !this.video) return;
    const targetSec = typeof startSec === "number" && Number.isFinite(startSec) ? startSec : this.position;
    void this.openHls(this.currentUrl, { startSec: targetSec });
  }

  private teardownHls(): void {
    this.clearRetryTimer();
    this.clearSubRetryTimer();
    this.subFragsHandedOff = false;
    this.onSubtitleFrags?.([]);
    if (this.hls) {
      this.hls.destroy();
      this.hls = null;
    }
  }

  play(): void {
    const v = this.video;
    if (!v) return;
    v.play().catch((e) => {
      // ⚠ 严禁把 AbortError（切源/重加载打断上一次 play()，其消息里也含 "play()" 字样）误判为自动播放限制！
      //   否则每次直连回退转码或切清晰度/字幕都会误把播放器静音。
      if (!e || e.name === "AbortError") return;
      if (e.name === "NotAllowedError") {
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
    this.resetErrorState();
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
