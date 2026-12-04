// player/progress.ts —— 三端点上报协议（计划书 §6.3，学 Emby 语义映射到飞牛）。
//
//   · 10s 自动上报（playing 期间）；
//   · 暂停/恢复/seek/切轨即时补发；
//   · **停止必须显式上报**（否则转码进程等空闲超时才被杀，§6.3）；
//   · 同步附带作品元数据（片名/海报/类型/季剧 guid）写入本机镜像与 Go 服务端多用户观影台账。

import { reportProgressToFnos, stopStream } from "../api/detailData";
import { emitLocal } from "../platform/events";

const AUTO_INTERVAL_MS = 10_000;
const FINISHED_RATIO = 0.92;

export interface ProgressWatchMeta {
  title?: string;
  tvTitle?: string;
  episode?: string;
  poster?: string;
  type?: string;
  parentGuid?: string;
  seriesGuid?: string;
  seasonNumber?: number;
  episodeNumber?: number;
  trimId?: string;
}

export interface ProgressSession {
  /** 正在播的集 guid（play/info 解析出的实际条目）。 */
  itemGuid: string;
  /** 飞牛会话元信息（play/info data）：进度上报 body 需要。 */
  mediaGuid?: string;
  videoGuid?: string;
  audioGuid?: string;
  subtitleGuid?: string;
  playLink?: string;
  durationSec: number;
  /** 观影记录台账所需的作品元数据（不会发往飞牛 play/record）。 */
  meta?: ProgressWatchMeta;
}

function buildEpisodeLabel(season?: number, ep?: number, fallback?: string): string | undefined {
  if (fallback) return fallback;
  if (season && season > 0 && ep && ep > 0) return `S${season}E${ep}`;
  if (ep && ep > 0) return `第${ep}集`;
  return undefined;
}

export class ProgressReporter {
  private timer: number | null = null;
  private lastSentSec = -1;
  private session: ProgressSession | null = null;
  private localKey: string;
  private speed = 1;

  constructor(localKey: string) {
    this.localKey = localKey; // 本地历史键（整季自动切集保持不变）
  }

  start(session: ProgressSession, positionSec: number, durationSec: number): void {
    this.session = { ...session, durationSec: durationSec || session.durationSec };
    this.lastSentSec = positionSec;
    this.send(positionSec, durationSec);
    this.startAuto();
  }

  /** 播放中：10s 自动上报。 */
  startAuto(): void {
    this.stopAuto();
    this.timer = window.setInterval(() => {
      this.onTick();
    }, AUTO_INTERVAL_MS);
  }

  private onTick(): void {
    const { position, duration } = this.current;
    if (position > 0 && position !== this.lastSentSec) {
      this.send(position, duration);
    }
  }

  /** 当前位置提供方由 PlayerPage 挂（引擎无关）。 */
  current: { position: number; duration: number } = { position: 0, duration: 0 };

  /** 暂停/恢复/seek/切轨即时补发（§6.3）。 */
  immediate(positionSec: number, durationSec: number): void {
    this.send(positionSec, durationSec);
  }

  setSpeed(speed: number): void {
    this.speed = speed;
  }

  private buildMetaPayload(s: ProgressSession): Record<string, unknown> | undefined {
    const m = s.meta;
    if (!m) return undefined;
    const ep = buildEpisodeLabel(m.seasonNumber, m.episodeNumber, m.episode);
    return {
      guid: s.itemGuid,
      title: m.title || "",
      tvTitle: m.tvTitle || "",
      episode: ep || "",
      poster: m.poster || "",
      type: m.type || "",
      parentGuid: m.parentGuid || "",
      seriesGuid: m.seriesGuid || "",
      seasonNumber: m.seasonNumber || 0,
      episodeNumber: m.episodeNumber || 0,
      trimId: m.trimId || "",
    };
  }

  private send(positionSec: number, durationSec: number): void {
    const s = this.session;
    if (!s) return;
    const effectiveDur = durationSec > 0 ? durationSec : s.durationSec;
    if (positionSec <= 0 || effectiveDur <= 0) return;
    this.lastSentSec = positionSec;
    const metaPayload = this.buildMetaPayload(s);

    // 飞牛 play/record（ts/duration 秒）；body 形状照 fnos_progress.rs report：
    // play_link = 主机名；media/video/audio/subtitle guid 全量；meta 仅给 Go 侧写服务端台账。
    reportProgressToFnos(
      {
        item_guid: s.itemGuid,
        media_guid: s.mediaGuid,
        video_guid: s.videoGuid,
        audio_guid: s.audioGuid,
        subtitle_guid: s.subtitleGuid,
        play_link: location.hostname,
        ts: Math.floor(positionSec),
        duration: Math.floor(effectiveDur),
      },
      metaPayload,
    )
      .then(() => {
        emitLocal("watch-progress", {
          guid: this.localKey,
          itemGuid: s.itemGuid,
          positionMs: Math.floor(positionSec * 1000),
          durationMs: Math.floor(effectiveDur * 1000),
          speed: this.speed,
        });
      })
      .catch((e) => console.warn("[progress] 飞牛 play/record 失败:", e));

    // 本地镜像台账：写入完整作品元数据（标题/海报/类型/季剧 guid/完成态）
    const key = s.itemGuid || this.localKey;
    const posMs = Math.floor(positionSec * 1000);
    const durMs = Math.floor(effectiveDur * 1000);
    const finished = durMs > 0 && posMs >= durMs * FINISHED_RATIO;
    const m = s.meta;
    const ep = buildEpisodeLabel(m?.seasonNumber, m?.episodeNumber, m?.episode);
    void import("../lib/watchHistoryLocal").then((mod) => {
      mod.updateLocalProgress(key, {
        title: m?.title || undefined,
        tvTitle: m?.tvTitle || undefined,
        episode: ep,
        poster: m?.poster || undefined,
        type: m?.type || undefined,
        parentGuid: m?.parentGuid || undefined,
        seriesGuid: m?.seriesGuid || undefined,
        positionMs: posMs,
        durationMs: durMs,
        finished,
      });
    });
  }

  /** 停止：显式上报 + 落盘本次会话真实时长 + 释放转码会话（§6.3）。 */
  async stop(positionSec: number, durationSec: number): Promise<void> {
    this.stopAuto();
    const s = this.session;
    if (s) {
      const effectiveDur = durationSec > 0 ? durationSec : s.durationSec;
      this.send(positionSec, effectiveDur);
      if (positionSec > 3 && effectiveDur > 0) {
        const posMs = Math.floor(positionSec * 1000);
        const durMs = Math.floor(effectiveDur * 1000);
        const progress = Math.min(1, Math.max(0, posMs / durMs));
        const finished = progress >= FINISHED_RATIO;
        const metaPayload = this.buildMetaPayload(s);
        void import("../platform/watchHistory").then((mod) =>
          mod.recordWatchSessionRemote({
            guid: s.itemGuid || this.localKey,
            watchedMs: posMs,
            durationMs: durMs,
            progress,
            finished,
            meta: metaPayload,
          }),
        );
      }
      if (s.playLink) {
        await stopStream(s.playLink);
      }
      emitLocal("watch-progress", { guid: this.localKey, ended: true });
    }
    this.session = null;
  }

  stopAuto(): void {
    if (this.timer !== null) {
      window.clearInterval(this.timer);
      this.timer = null;
    }
  }

  destroy(): void {
    this.stopAuto();
  }
}
