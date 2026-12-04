// player/engine/ArtPlayerEngine.ts —— 主路线引擎（1.5.4 用户要求「播放器换掉」）：
// ArtPlayer 专业控件壳（全屏/mini 进度条/画中画/快进/设置/倍速）+ hls.js 引擎托管。
// 替换 1.5.4 内测版的自研精简控件条；MediaEngine 接口不变（PlaybackManager 零改动接入）。
//
// 集成方式：ArtPlayer 构造时 customType.m3u8 走 hls.js（MSE），直链走原生 src。
// 清晰度/弹幕/下一集等业务按钮由 PlayerPage 经 controls.add 挂到 ArtPlayer 工具栏。
// 弹幕 canvas 由 DanmakuLayer 渲染在 ArtPlayer 容器内（$video 同源定位，z 夹在视频与控件之间）。

import Artplayer from "artplayer";
import Hls from "hls.js";
import type { MediaEngine, MediaEngineEvents, EngineKind } from "./MediaEngine";

/** 飞牛转码 playlist 分片少（3–5 段）的 hls.js 缓冲收紧参数（§11 风险 4）。 */
const HLS_OPTS = {
  maxBufferLength: 15,
  maxMaxBufferLength: 30,
  maxBufferSize: 60 * 1000 * 1000,
  liveSyncDurationCount: 3,
  startFragPrefetch: true,
  enableWorker: true,
};

export class ArtPlayerEngine implements MediaEngine {
  readonly kind: EngineKind = "hls";
  private art: Artplayer | null = null;
  private hls: Hls | null = null;
  private ev: MediaEngineEvents = {};
  private container: HTMLDivElement | null = null;
  private pendingStart = 0;
  private currentIsHls = false;
  private currentUrl = "";

  constructor(events: MediaEngineEvents = {}) {
    this.ev = events;
  }

  async mount(container: HTMLDivElement): Promise<void> {
    this.container = container;
  }

  /* [lc-2605] **先建播放器壳，再谈视频**。
     用户要求：就算视频没就位，控件也必须全部可用、能调试。
     原实现把 ArtPlayer 的创建推迟到 openDirect/openHls（因为构造要求 url），
     于是起播链路（play_info → qualities → 转码会话）任何一步慢或卡住，
     整个控件条就根本不存在 —— 界面只剩黑底，连播放/进度/音量都摸不到。

     现在 mount() 用一个空 URL 先把 ArtPlayer 实例 + 全部控件建出来
     （ArtPlayer 允许 url 为空，此时只有 poster/loading，不报错），
     后续 open*() 只要 switchUrl 换源即可。
     mount 是 PlaybackManager.start 的**第一件事**，早于所有网络请求。 */
  async mountShell(container: HTMLElement): Promise<void> {
    this.container = container as HTMLDivElement;
    if (this.art) return;
    await this.ensureArt("", false);
  }

  private async ensureArt(url: string, isHls: boolean): Promise<Artplayer> {
    if (this.art) return this.art;
    if (!this.container) throw new Error("ArtPlayer 容器未挂载");
    const events = this.ev;
    const art = new Artplayer({
      container: this.container,
      url,
      type: isHls ? "m3u8" : "",
      customType: {
        m3u8: (video: HTMLVideoElement, url: string) => {
          this.teardownHls();
          if (Hls.isSupported()) {
            const hls = new Hls(HLS_OPTS);
            this.hls = hls;
            hls.attachMedia(video);
            /* [lc-2579] loadSource 只调一次。
               原代码在 MEDIA_ATTACHED 回调里调一次、紧接着外面又调一次 —— hls.js
               第二次 loadSource 会丢掉第一次的 manifest 解析结果重新拉取，
               表现为起播慢半拍、偶发首帧黑屏。挂到 MEDIA_ATTACHED 上就够
               （attachMedia 是异步的，同步调用 loadSource 前的附加还没完成）。 */
            hls.on(Hls.Events.MEDIA_ATTACHED, () => hls.loadSource(url));
            hls.on(Hls.Events.ERROR, (_e, data) => {
              if (!data.fatal) return;
              if (data.type === Hls.ErrorTypes.NETWORK_ERROR) {
                if (
                  data.details === Hls.ErrorDetails.MANIFEST_LOAD_ERROR ||
                  data.details === Hls.ErrorDetails.MANIFEST_PARSING_ERROR
                ) {
                  events.onError?.(new Error(`HLS manifest 加载失败: ${data.details}`));
                } else {
                  hls.startLoad();
                }
              } else if (data.type === Hls.ErrorTypes.MEDIA_ERROR) {
                hls.recoverMediaError();
              } else {
                events.onError?.(new Error(`HLS fatal: ${data.type}/${data.details}`));
              }
            });
          } else if (video.canPlayType("application/vnd.apple.mpegurl")) {
            video.src = url; // Safari 原生 HLS
          } else {
            events.onError?.(new Error("当前浏览器不支持 MSE 与原生 HLS"));
          }
        },
      },
      // 起播位置（ArtPlayer 无原生 startSec 选项 → loadedmetadata 后 seek）
      autoplay: true,
      /* [lc-2580] autoSize 必须关掉。
         它会按视频宽高比反算播放器尺寸（1357 宽 → 763 高），而外框有 884，
         于是画面被压在顶部、底下留 121px 黑边 —— 用户截图里那块「黑屏」有
         一半是这个（另一半是续播位置已在片尾，见 PlayerPage 的 resume 钳制）。
         关掉后容器撑满，视频用 object-fit: contain 居中，上下不出黑边空档。 */
      autoSize: false,
      autoMini: true,
      /* [lc-2583] 控件按飞牛原生播放器（xgplayer）精简。
         实测飞牛播放页控件条只有：播放/暂停、音量、时间、进度、清晰度、全屏。
         原来默认还开着 setting/aspectRatio/flip/pip/fullscreenWeb，右侧堆到 6 个
         按钮（弹幕/清晰度/显示设置/画中画/网页全屏/全屏），用户反馈「按钮都不知道
         飞到哪里去了」—— 不是消失，是挤成一排看不清。这里只留必需的；
         倍速/字幕等收进 setting 面板（飞牛也是这个组织方式）。 */
      setting: true,
      /* [lc-2609] 齿轮里必须有东西。
         上一轮精简按钮时只留了 `setting: true` 却没给 `settings` 数组 ——
         ArtPlayer 的齿轮只是「开关面板」，面板内容完全由 settings 决定，
         于是点开是空的（用户：「那个齿轮你里面的设置呢，啥也没有在这做摆设是吧」）。

         ⚠ 不要自己手写 settings 项：ArtPlayer 内置了 playbackRate / aspectRatio /
         flip 三个插件，它们自带 name、selector、选中态同步（`setting.check`
         需要传 **SettingOption 对象** 而非字符串 name，且内部靠
         `find('playback-rate-'+rate)` 定位），手写极易漏掉 `name` 导致
         选中态落不到任何一项。直接开这三个开关即可。
         这三个都是「进设置面板、不占底栏按钮」的形态，正好符合精简后的布局。 */
      playbackRate: true,  // 倍速 0.5~2.0（进设置面板）
      aspectRatio: true,   // 画面比例（进设置面板）
      flip: true,          // 画面镜像（进设置面板）
      fullscreen: true,
      fullscreenWeb: false, // 网页全屏在 fpk 内嵌场景行为不稳，去掉
      miniProgressBar: false, // 迷你进度条会和主进度条打架
      /* [lc-2586] airplay 关掉：桌面端 modernz 底栏没有投屏键（见 modernz.lua
         的 left/center/right 三张按钮表），web 端也不该凭空多一颗。 */
      airplay: false,
      mutex: true,
      backdrop: true,
      hotkey: true,
      pip: false, // 画中画飞牛没有
      screenshot: false, // 直链跨域 canvas 污染，关闭截屏避免报错
      moreVideoAttr: {
        playsInline: true,
        preload: "auto",
      },
    });
    this.art = art;
    // 事件桥
    art.on("video:timeupdate", () => this.ev.onTimeUpdate?.(art.currentTime, art.duration || 0));
    art.on("video:playing", () => this.ev.onPlaying?.());
    art.on("video:pause", () => this.ev.onPause?.());
    art.on("video:ended", () => this.ev.onEnded?.());
    art.on("video:waiting", () => this.ev.onWaiting?.());
    art.on("video:durationchange", () => this.ev.onDurationChange?.(art.duration || 0));
    art.on("error", () => this.ev.onError?.(new Error("ArtPlayer error")));
    // 起播点
    if (this.pendingStart > 1) {
      const sec = this.pendingStart;
      art.on("video:loadedmetadata", () => {
        try {
          art.currentTime = sec;
        } catch {
          /* ignore */
        }
      }, { once: true } as any);
    }
    return art;
  }

  private teardownHls(): void {
    if (this.hls) {
      this.hls.destroy();
      this.hls = null;
    }
  }

  async openDirect(url: string, opts?: { startSec?: number }): Promise<void> {
    this.currentIsHls = false;
    this.currentUrl = url;
    this.pendingStart = opts?.startSec ?? 0;
    if (this.art) {
      this.art.switchUrl(url);
      this.art.type = "";
      if (this.pendingStart > 1) {
        const sec = this.pendingStart;
        this.art.once("video:loadedmetadata", () => {
          try {
            this.art!.currentTime = sec;
          } catch {
            /* ignore */
          }
        });
      }
    } else {
      await this.ensureArt(url, false);
    }
  }

  async openHls(url: string, opts?: { startSec?: number }): Promise<void> {
    this.currentIsHls = true;
    this.currentUrl = url;
    this.pendingStart = opts?.startSec ?? 0;
    if (this.art) {
      this.art.type = "m3u8";
      this.art.switchUrl(url);
      if (this.pendingStart > 1) {
        const sec = this.pendingStart;
        this.art.once("video:loadedmetadata", () => {
          try {
            this.art!.currentTime = sec;
          } catch {
            /* ignore */
          }
        });
      }
    } else {
      await this.ensureArt(url, true);
    }
  }

  play(): void {
    const v = this.art?.video as HTMLVideoElement | undefined;
    if (!v) return;
    v.play().catch((e) => {
      // 自动播放策略拦截：muted 起播兜底（自动连播的下一集等无手势场景）
      if (e && (e.name === "NotAllowedError" || String(e).includes("play()"))) {
        v.muted = true;
        v.play().catch(() => {});
      }
    });
  }
  pause(): void {
    this.art?.pause();
  }
  get paused(): boolean {
    return this.art ? (this.art.video as HTMLVideoElement).paused : true;
  }
  seek(sec: number): void {
    if (this.art) this.art.currentTime = sec;
  }
  setRate(rate: number): void {
    if (this.art) this.art.playbackRate = rate;
  }
  get rate(): number {
    return this.art?.playbackRate ?? 1;
  }
  setVolume(v: number): void {
    if (this.art) this.art.volume = Math.max(0, Math.min(1, v));
  }
  get volume(): number {
    return this.art?.volume ?? 1;
  }
  get muted(): boolean {
    return this.art?.muted ?? false;
  }
  get bufferedEnd(): number {
    return this.position;
  }
  get videoWidth(): number {
    return (this.art?.video as HTMLVideoElement | undefined)?.videoWidth ?? 0;
  }
  get videoHeight(): number {
    return (this.art?.video as HTMLVideoElement | undefined)?.videoHeight ?? 0;
  }
  get position(): number {
    return this.art?.currentTime ?? 0;
  }
  get duration(): number {
    return this.art?.duration && isFinite(this.art.duration) ? this.art.duration : 0;
  }
  get videoElement(): HTMLVideoElement | null {
    return (this.art?.video as HTMLVideoElement) ?? null;
  }

  /** ArtPlayer 容器（PlayerPage 挂业务控件/弹幕层用）。 */
  get containerEl(): HTMLElement | null {
    return ((this.art as any)?.template?.$player as HTMLElement) ?? null;
  }

  /** ArtPlayer 实例（PlayerPage 挂 controls.add 业务按钮用）。 */
  get artRef(): Artplayer | null {
    return this.art;
  }

  destroy(): void {
    this.teardownHls();
    if (this.art) {
      this.art.destroy(false);
      this.art = null;
    }
    this.container = null;
  }
}
