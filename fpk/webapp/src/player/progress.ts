// player/progress.ts —— 三端点上报协议（计划书 §6.3，学 Emby 语义映射到飞牛）。
//
//   · 10s 自动上报（playing 期间）；
//   · 暂停/恢复/seek/切轨即时补发；
//   · **停止必须显式上报**（否则转码进程等空闲超时才被杀，§6.3）。
//
// PlaySessionId 对应飞牛会话（play/play 建；stop 走 webapp/stream/stop → media/p）。

import { reportProgressToFnos, stopStream } from "../api/detailData";
import { emitLocal } from "../platform/events";

const AUTO_INTERVAL_MS = 10_000;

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

  private send(positionSec: number, durationSec: number): void {
    const s = this.session;
    if (!s) return;
    if (positionSec <= 0 || durationSec <= 0) return;
    this.lastSentSec = positionSec;
    // 飞牛 play/record（ts/duration 秒）；body 形状照 fnos_progress.rs report：
    // play_link = **主机名**（host_of(server) 剥 scheme/端口后的部分，实测传转码链接
    // 会 Invalid Params）；media/video/audio/subtitle guid 必须全量（play/info 的 meta）。
    reportProgressToFnos({
      item_guid: s.itemGuid,
      media_guid: s.mediaGuid,
      video_guid: s.videoGuid,
      audio_guid: s.audioGuid,
      subtitle_guid: s.subtitleGuid,
      play_link: location.hostname,
      ts: Math.floor(positionSec),
      duration: Math.floor(durationSec),
    })
      .then(() => {
        // 「继续观看」刷新信号（壳与 HomePage 监听）
        emitLocal("watch-progress", {
          guid: this.localKey,
          itemGuid: s.itemGuid,
          positionMs: Math.floor(positionSec * 1000),
          durationMs: Math.floor(durationSec * 1000),
          speed: this.speed,
        });
      })
      .catch((e) => console.warn("[progress] 飞牛 play/record 失败:", e));
    // 本机台账（网页端 localStorage 版 history）
    void import("../lib/watchHistoryLocal").then((m) => {
      m.updateLocalProgress(this.localKey, {
        positionMs: Math.floor(positionSec * 1000),
        durationMs: Math.floor(durationSec * 1000),
      });
    });
  }

  /** 停止：显式上报 + 释放转码会话（§6.3：停止必须显式上报）。 */
  async stop(positionSec: number, durationSec: number): Promise<void> {
    this.stopAuto();
    if (this.session) {
      this.send(positionSec, durationSec);
      if (this.session.playLink) {
        await stopStream(this.session.playLink);
      }
      // 播放结束兜底刷新信号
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
