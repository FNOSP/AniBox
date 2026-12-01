// player/PlaybackManager.ts —— 播放编排（计划书 §6.1：决策/队列/上报，学 jellyfin
// playbackmanager 语义）。
//
// 起播链路：
//   ① play/info（itemGuid → 真实集 guid + media_guid + ts 续播点 + 流 guid 群）
//   ② qualities（FileStream/VideoStream/Audio/字幕全量 + 档位表）
//   ③ §6.2 四态决策 → 直链（webapp/stream/direct）或 HLS（转码会话 / IPTV）
//   ④ ProgressReporter 起表（10s 自动 + 事件即时 + 停止显式）
//
// §6.2 四态决策：
//   ① mp4 + H.264/AAC → 原生直连（video.src）
//   ② 转码需求（浏览器解不动 / 烧录字幕）→ 飞牛转码 m3u8（hls.js）
//   ③④ 直链特殊容器（mkv/HEVC）+ 用户开「原盘直连」→ WasmEngine（失败自动回退 ②）
//   直播 IPTV → hls.js

import { ArtPlayerEngine } from "./engine/ArtPlayerEngine";
import { WasmEngine, probeWasmDecoder, hasSharedArrayBuffer } from "./engine/WasmEngine";
import { canNativePlay, hasWebCodecsHevc, isHlsUrl, type MediaEngine, type MediaEngineEvents, type TrackDesc } from "./engine/MediaEngine";
import { withTimeout } from "./withTimeout";
import { fetchPlayInfo, fetchQualities } from "../api/detailData";
import { switchQuality, normalizeTiers, type QualityTier } from "./quality";
import { ProgressReporter } from "./progress";
import type { PlayTarget } from "../types";

export type PlayBadge =
  | { state: "native"; reason: "" }
  | { state: "transcode"; reason: string }
  | { state: "wasm"; reason: string }
  | { state: "direct-proxy"; reason: "" };

export interface PlaybackSnapshot {
  badge: PlayBadge;
  tiers: QualityTier[];
  currentHeight: number;
  audioTracks: TrackDesc[];
  subtitleTracks: TrackDesc[];
  positionSec: number;
  durationSec: number;
}

export interface PlaybackManagerEvents {
  onSnapshot?(s: PlaybackSnapshot): void;
  onEngineReady?(engine: MediaEngine): void;
  onError?(e: Error): void;
}

export class PlaybackManager {
  private engine: MediaEngine | null = null;
  private reporter: ProgressReporter;
  private ev: PlaybackManagerEvents = {};
  private target: PlayTarget | null = null;
  private playInfo: any = null;
  private qualities: any = null;
  private tiers: QualityTier[] = [];
  private currentHeight = 0;
  private currentLink = ""; // 当前正在播的地址（direct URL 或 m3u8）
  private isTranscode = false;
  private badge: PlayBadge = { state: "native", reason: "" };
  private audioTracks: TrackDesc[] = [];
  private subtitleTracks: TrackDesc[] = [];
  private destroyed = false;
  private localKey: string;
  /** 「原盘直连（软解）」三态：smart/force/off，默认 smart（§7）。 */
  directMode: "smart" | "force" | "off" = "smart";

  constructor(localKey: string, events: PlaybackManagerEvents = {}) {
    this.localKey = localKey;
    this.ev = events;
    this.reporter = new ProgressReporter(localKey);
  }

  /** 起播。engineHost = 引擎挂载容器；events = 转给引擎的事件。 */
  async start(target: PlayTarget, engineHost: HTMLElement, events: MediaEngineEvents): Promise<void> {
    this.target = target;
    /* [lc-2605] **先建播放器壳，再走网络**（用户明确要求：
       「就算视频没就位，控件全部正常调试的」）。
       原顺序是先 play_info → qualities → 转码会话，全部成功后才 new ArtPlayerEngine
       并创建 ArtPlayer —— 而 ArtPlayer 就是控件条本身。于是任何一个请求慢/卡，
       用户看到的就是纯黑 + 没有任何控件，连播放键都摸不到。
       现在第一步就把带全套控件的播放器建出来，后续起播只负责换源；
       即使起播失败，控件依然在，可以调音量/拖进度/看时间。 */
    const shell = new ArtPlayerEngine(events);
    await shell.mountShell(engineHost);
    this.engine = shell;
    this.badge = { state: "transcode", reason: "正在起播" };
    this.emitSnapshot();

    /* [lc-2603] 起播的每个网络步骤都加显式上限。
       原实现从 fetchPlayInfo 到 requestTranscodeSession 全是裸 await，
       一旦某一步挂住（DNS/连接池/代理握手/浏览器层挂起），这里就永远不返回：
       底栏（由 ArtPlayer 提供）根本不会被创建，徽标停在「加载中」，
       用户看到的就是一片纯黑、一个控件都没有。给上限至少能把原因显示出来。 */
    // ① play/info
    const info = await withTimeout(fetchPlayInfo(target.guid), "播放信息");
    this.playInfo = info;
    const item = info?.item ?? {};
    const itemGuid = String(item.guid ?? target.guid);
    let resumeSec = Number(info?.ts ?? item.ts ?? 0) || 0;
    /* [lc-2580] 续播位置钳制：上一集看到片尾（ts ≈ duration）时，直接带着这个
       位置起播会停在最后一帧 = 全黑画面，用户看到的就是「没报错但黑屏」。
       判断依据 play/info 的 duration；末尾 30s 以内一律从头播，超过时长也从头。 */
    const knownDuration = Number(item.duration ?? info?.duration ?? 0) || 0;
    if (knownDuration > 0 && (resumeSec >= knownDuration - 30 || resumeSec >= knownDuration)) {
      resumeSec = 0;
    }

    // 直播（无 media_guid/duration）：直接 HLS
    const liveUrl = (info as any)?.live_url ?? (info as any)?.liveUrl;
    if (liveUrl) {
      await this.startHls(liveUrl, engineHost, events, itemGuid, 0, "直播");
      return;
    }

    // ② qualities（mediainfo 全量）
    let qs: any = null;
    let qualitiesErr = "";
    try {
      qs = await withTimeout(fetchQualities(itemGuid), "媒体信息");
      this.qualities = qs;
      this.tiers = normalizeTiers(qs?.qualities ?? []);
      this.audioTracks = toTrackDescs(qs?.mediainfo?.audio_streams);
      this.subtitleTracks = toSubtitleDescs(qs?.mediainfo?.subtitle_streams);
    } catch (e: any) {
      qualitiesErr = String(e?.message ?? e);
      console.warn("[playback] qualities 获取失败（继续按转码走）:", e);
    }

    const fileGuid = String(qs?.fileGuid ?? "");
    const videoGuid = String(qs?.videoGuid ?? "");
    const audioGuid = String(qs?.audioGuid ?? "");
    /* [lc-2579] qualities 拿不到时**不要**继续往转码分支冲：
       下面 requestTranscodeSession 需要 fileGuid（FileStream.guid）等硬参数，
       缺了服务端只会回「缺少必填参数 fileGuid="" ...」—— 用户看到的就是这条
       天书般的错误，而真正原因是 qualities 请求本身失败了。这里提前把真实
       原因曝出来，并让上层显示可读文案。 */
    if (!fileGuid) {
      const detail = qualitiesErr ? `（qualities: ${qualitiesErr}）` : "";
      throw new Error(
        `无法获取媒体信息${detail}。该条目可能没有可用视频流，或会话已过期——请刷新后重试。`,
      );
    }
    const codecName = String(qs?.codecName ?? "");
    const container = String((qs?.mediainfo?.file_stream as any)?.file_name ?? "").split(".").pop() ?? "";
    const vCodec = codecName || String((qs?.mediainfo?.video_stream as any)?.codec_name ?? "");
    const aCodec = String((qs?.mediainfo?.audio_streams as any)?.[0]?.codec_name ?? "aac");

    // ③ 四态决策
    const decision = this.decide(container, vCodec, aCodec, this.subtitleTracks.length);
    this.badge = decision.badge;

    if (decision.mode === "native") {
      // ① 原生直连：video.src = webapp/stream/direct（Range 透传）
      // [lc-2605] 壳已建好，直接换源，不要再 new 一个引擎（那会销毁控件条）
      const url = directUrl(itemGuid);
      await this.engine!.openDirect(url, { startSec: resumeSec });
      this.currentLink = url;
      this.isTranscode = false;
      this.currentHeight = 0;
    } else if (decision.mode === "wasm") {
      // ③④ libmedia 直连软解（§7 兜底车道；失败自动回退转码）
      try {
        const probe = await probeWasmDecoder();
        if (!probe || !hasSharedArrayBuffer()) {
          throw new Error(`wasm 环境不可用（decoder=${probe} sab=${hasSharedArrayBuffer()}）`);
        }
        await this.startEngine(new WasmEngine(events), engineHost);
        await (this.engine as WasmEngine).openDirect(directUrl(itemGuid), { startSec: resumeSec });
        this.currentLink = directUrl(itemGuid);
        this.isTranscode = false;
        this.currentHeight = 0;
        this.emitSnapshot();
        return;
      } catch (e) {
        console.warn("[playback] wasm 直连失败 → 回退转码:", e);
        /* [lc-2579] **必须销毁已挂载的 WasmEngine**。
           原实现只改了 badge，this.engine 仍停在 WasmEngine 上；随后走转码分支时
           startHls() 的判断是 `if (!this.engine) await startEngine(...)` —— 引擎非空
           所以不会再建，直接把 m3u8 交给 WasmEngine.openHls()，它无条件抛
           「WasmEngine 不承载 HLS」⇒ 整条播放链路失败（用户报「点击播放不了」）。
           destroy() 后 this.engine 置 null（见 startEngine/destroy），转码分支
           会正常新建 ArtPlayerEngine。
           [lc-2605] 回退时**立刻把控件壳建回来** —— 否则从「销毁 WasmEngine」
           到「startHls 建新引擎」之间有一段没有控件条的窗口，若期间再失败，
           用户就只剩黑屏。 */
        this.engine?.destroy();
        this.engine = null;
        this.badge = { state: "transcode", reason: "直连软解不可用，已回退转码" };
        const shell = new ArtPlayerEngine(events);
        await shell.mountShell(engineHost);
        this.engine = shell;
        this.emitSnapshot();
      }
    }

    // ② 转码会话（默认路径）
    try {
      /* [lc-2579] mediaGuid 同样是「顶层优先」：play/info 顶层才有 media_guid，
         item 里没有；qualities 的 mediaGuid 就是 FileStream.guid（最可靠）。 */
      const mediaGuidFallback =
        String(this.playInfo?.media_guid ?? item.media_guid ?? qs?.mediaGuid ?? "").trim();
      /* [lc-2579] 档位表可能为空（实测有条目 qualities:[]，但源分辨率/码率都在
         mediainfo 里）。硬写 "1080p"/0 码率会被服务端按最低档处理甚至拒掉，
         所以按源实际高度推一个合理档位。 */
      const srcH = Number(qs?.height ?? 0) || Number((qs?.mediainfo?.video_stream as any)?.height ?? 0);
      const fallbackRes = srcH >= 2160 ? "4K" : srcH >= 1440 ? "1440p" : srcH >= 1080 ? "1080p" : srcH >= 720 ? "720p" : "480p";
      const fallbackBitrate = Number(this.tiers[0]?.bitrate ?? 0) || Math.round(Number((qs?.mediainfo?.video_stream as any)?.bps ?? 0) / 1000) || 8000;
      const r = await withTimeout(
        requestTranscodeSession({
          itemGuid,
          mediaGuid: mediaGuidFallback,
          fileGuid,
          videoGuid,
          audioGuid,
          subtitleGuid: String(item.subtitle_guid ?? ""),
          codecName,
          resolution: this.tiers[0]?.resolution ?? fallbackRes,
          bitrate: Math.round(this.tiers[0]?.bitrate ?? fallbackBitrate),
          startSeconds: Math.floor(resumeSec),
          oldPlayLink: "", // 首建
        }),
        "创建转码会话",
      );
      await this.startHls(r.playLink, engineHost, events, itemGuid, resumeSec, this.badge.reason || "转码");
      this.currentHeight = 0; // 首建按档位表最高档（服务端默认）
      /* [lc-2579] 转码已接管：清掉之前 WasmEngine 探测阶段发出的错误。
         WasmEngine.openDirect 在未实现时会先 ev.onError 再抛异常，PlayerPage 把这个
         错误渲染成常驻的 .player-error；回退转码成功后画面明明在播，底下却挂着
         「NOT IMPLEMENTED：libmedia 直连软解待 dist/decode wasm 资产就位后启用」。
         onEngineReady 由 PlayerPage 用来清 error 状态。 */
      this.ev.onEngineReady?.(this.engine!);
    } catch (e: any) {
      this.ev.onError?.(new Error(`转码会话创建失败: ${e?.message ?? e}`));
      throw e;
    }
    // 起播自动播放（点「播放」语义即播；无手势场景由 HlsEngine.play 的 muted 回退兜底）
    this.engine?.play();
  }

  /** IPTV / 直播 HLS（不经飞牛会话）。 */
  async startLive(url: string, engineHost: HTMLElement, events: MediaEngineEvents, localKey: string): Promise<void> {
    this.target = { guid: localKey, title: "直播" };
    this.localKey = localKey;
    await this.startHls(url, engineHost, events, localKey, 0, "直播");
  }

  private async startHls(
    url: string,
    engineHost: HTMLElement,
    events: MediaEngineEvents,
    itemGuid: string,
    resumeSec: number,
    reason: string,
  ): Promise<void> {
    this.badge = this.badge.state === "native" && reason !== "直播" ? { state: "transcode", reason } : this.badge;
    if (!this.engine) {
      await this.startEngine(new ArtPlayerEngine(events), engineHost);
    }
    await this.engine.openHls(url, { startSec: resumeSec });
    this.currentLink = url;
    this.isTranscode = true;
    this.startReporting(itemGuid, resumeSec);
    this.emitSnapshot();
    this.ev.onEngineReady?.(this.engine!);
  }

  private async startEngine(engine: MediaEngine, engineHost: HTMLElement): Promise<void> {
    this.engine?.destroy();
    this.engine = engine;
    await engine.mount(engineHost);
  }

  private startReporting(itemGuid: string, resumeSec: number): void {
    /* [lc-2579] play/info 的 guid 字段在**响应顶层**，不在 item 里。
       实测（item/list + play/info 原文）：顶层是
         { audio_guid, guid, item: { ... }, media_guid?, video_guid?, subtitle_guid? }
       而 item 只有 air_date/guid/title/... 这类展示字段 —— media_guid / video_guid /
       audio_guid 一律读 item 会拿到 undefined，进度上报因此回
       {"code":-1,"msg":"Invalid Params"}（飞牛要求三 guid 全量）。 */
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
        audioGuid: pickGuid(root.audio_guid, item.audio_guid, this.qualities?.audioGuid),
        subtitleGuid: pickGuid(root.subtitle_guid, item.subtitle_guid),
        playLink: this.isTranscode ? this.currentLink : undefined,
        durationSec: this.engine?.duration ?? 0,
      },
      resumeSec,
      this.engine?.duration ?? 0,
    );
    this.reporter.current = {
      get position() {
        return 0; // 由 PlayerPage 每次引擎回调时更新（见 setCurrent）
      },
      get duration() {
        return 0;
      },
    };
  }

  /** PlayerPage 在引擎 timeupdate 时同步位置（ProgressReporter 读这里）。 */
  setCurrent(positionSec: number, durationSec: number): void {
    this.reporter.current = { position: positionSec, duration: durationSec };
  }

  /** 切清晰度（三分支）。 */
  async switchTo(height: number): Promise<void> {
    if (!this.target || !this.qualities) return;
    const itemGuid = String(this.playInfo?.item?.guid ?? this.target.guid);
    const r = await switchQuality({
      itemGuid,
      height,
      tiers: this.tiers,
      mediaGuid: String(this.qualities?.mediaGuid ?? ""),
      fileGuid: String(this.qualities?.fileGuid ?? ""),
      videoGuid: String(this.qualities?.videoGuid ?? ""),
      audioGuid: String(this.qualities?.audioGuid ?? ""),
      subtitleGuid: String(this.playInfo?.item?.subtitle_guid ?? ""),
      codecName: String(this.qualities?.codecName ?? ""),
      currentTranscodeLink: this.isTranscode ? this.currentLink : "",
      isDirect: !this.isTranscode,
      startSeconds: this.engine?.position ?? 0,
    });
    if (!r.needReload) {
      // ① 已在直链 + 目标原画：只更新状态
      this.currentHeight = r.mode === "direct" ? 0 : height;
      this.emitSnapshot();
      return;
    }
    // ②③ 需要重开
    this.reporter.immediate(this.engine?.position ?? 0, this.engine?.duration ?? 0);
    if (r.mode === "direct") {
      const url = directUrl(itemGuid);
      await this.engine.openDirect(url, { startSec: this.engine?.position ?? 0 });
      this.currentLink = url;
      this.isTranscode = false;
      this.currentHeight = 0;
      this.badge = { state: "native", reason: "" };
    } else {
      await this.engine.openHls(r.playLink!, { startSec: this.engine?.position ?? 0 });
      this.currentLink = r.playLink!;
      this.isTranscode = true;
      this.currentHeight = height;
    }
    this.emitSnapshot();
  }

  snapshot(): PlaybackSnapshot {
    return {
      badge: this.badge,
      tiers: this.tiers,
      currentHeight: this.currentHeight,
      audioTracks: this.audioTracks,
      subtitleTracks: this.subtitleTracks,
      positionSec: this.engine?.position ?? 0,
      durationSec: this.engine?.duration ?? 0,
    };
  }

  private emitSnapshot(): void {
    this.ev.onSnapshot?.(this.snapshot());
  }

  /** §6.2 四态决策。 */
  private decide(container: string, vCodec: string, aCodec: string, subCount: number): {
    mode: "native" | "transcode" | "wasm";
    badge: PlayBadge;
  } {
    // ① 原生直连
    if (canNativePlay(container, vCodec, aCodec)) {
      // 烧录字幕需求：内嵌 ASS 且浏览器解不动 → 转码兜底开关由用户设置（第一版默认 JASSUB 外挂渲染，不烧录）
      return { mode: "native", badge: { state: "native", reason: "" } };
    }
    // ③④ 直连特殊容器 + 用户开「原盘直连」
    const wantDirect = this.directMode === "force" || (this.directMode === "smart" && this.canSmartDirect());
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
    // ② 转码（默认）
    const reasons: string[] = [];
    if (!canNativePlay(container, vCodec, aCodec)) reasons.push("容器/编码浏览器解不动");
    if (subCount > 0) reasons.push("内嵌字幕");
    return { mode: "transcode", badge: { state: "transcode", reason: reasons.join("、") || "转码" } };
  }

  /** smart 模式的直连意愿：mkv/HEVC 且非 4K（§6.2 决策树）。 */
  private canSmartDirect(): boolean {
    const h = Number(this.qualities?.height ?? 0);
    return h > 0 && h <= 1080;
  }

  async seekAndReport(sec: number): Promise<void> {
    // 本地 seek 优先：飞牛转码 playlist 是 VOD 型（分片全列出、顺序产出），hls.js
    // 拉到未产出分片时 Go 侧 hls 端点带 410 退避重试兜底（webapp_stream.go
    // serveHlsSegmentWithRetry），流内 seek 可用。桌面「转码 seek 必重开」的教训
    // 来自 mpv（410 直接甩给播放器 = EOF 卡死）——网页端有退避层，行为不同。
    this.engine?.seek(sec);
    this.reporter.immediate(sec, this.engine?.duration ?? 0);
    // 兜底：1.5s 后进度没跳到位（分片链路异常）再带新位置重开会话
    const before = this.engine?.position ?? 0;
    await new Promise((r) => setTimeout(r, 1500));
    const after = this.engine?.position ?? 0;
    if (Math.abs(after - sec) > 5 && Math.abs(after - before) < 1 && this.engine && this.isTranscode) {
      const itemGuid = String(this.playInfo?.item?.guid ?? this.target?.guid ?? "");
      const tier = this.tiers.find((t) => t.height === this.currentHeight) ?? this.tiers[0];
      if (tier && this.qualities) {
        try {
          const r = await requestTranscodeSession({
            itemGuid,
            mediaGuid: String(this.qualities.mediaGuid ?? ""),
            fileGuid: String(this.qualities.fileGuid ?? ""),
            videoGuid: String(this.qualities.videoGuid ?? ""),
            audioGuid: String(this.qualities.audioGuid ?? ""),
            subtitleGuid: String(this.playInfo?.item?.subtitle_guid ?? ""),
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

  /** 显式停止（页面卸载/切集/返回）。 */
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
      videoEncoder: body.codecName && ["hevc", "h265", "av1", "vp8", "vp9"].includes(body.codecName.toLowerCase())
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
  return (Array.isArray(list) ? list : []).map((a: any) => ({
    guid: String(a?.guid ?? ""),
    title: String(a?.title ?? a?.language ?? "音轨"),
    language: String(a?.language ?? ""),
    codec: String(a?.codec_name ?? ""),
    isDefault: Number(a?.is_default) === 1,
  }));
}

function toSubtitleDescs(list: any): TrackDesc[] {
  return (Array.isArray(list) ? list : []).map((s: any) => ({
    guid: String(s?.guid ?? ""),
    title: String(s?.title ?? s?.language ?? "字幕"),
    language: String(s?.language ?? ""),
    codec: String(s?.codec_name ?? ""),
    isDefault: Number(s?.is_default) === 1,
  }));
}

function isIOS(): boolean {
  return /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
}
