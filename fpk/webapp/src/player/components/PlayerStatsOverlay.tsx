// player/components/PlayerStatsOverlay.tsx —— Emby 招牌「媒体统计信息 (Stats for Nerds)」浮窗。
// 左上角半透明磨砂卡片，实时展示播放模式、编码、分辨率、码率、缓冲时长与丢帧统计。

import { X } from "lucide-react";
import type { PlaybackSnapshot } from "../PlaybackManager";
import { formatBitrate } from "../formatTime";

export function PlayerStatsOverlay({
  snapshot,
  renderWidth,
  renderHeight,
  bufferedAheadSec,
  rate,
  droppedFrames,
  totalFrames,
  onClose,
}: {
  snapshot: PlaybackSnapshot | null;
  renderWidth: number;
  renderHeight: number;
  bufferedAheadSec: number;
  rate: number;
  droppedFrames: number;
  totalFrames: number;
  onClose: () => void;
}) {
  const meta = snapshot?.sourceMeta;
  const playMethod = !snapshot
    ? "正在初始化"
    : snapshot.badge.state === "native"
      ? "原画直连"
      : snapshot.badge.state === "transcode"
        ? "实时转码 (HLS)"
        : snapshot.badge.state === "wasm"
          ? "软解直连"
          : "直播流 (HLS)";

  const resText =
    renderWidth > 0 && renderHeight > 0
      ? `${renderWidth}×${renderHeight}`
      : meta && meta.sourceWidth > 0 && meta.sourceHeight > 0
        ? `${meta.sourceWidth}×${meta.sourceHeight}`
        : "—";

  const videoInfo = [meta?.videoCodec, meta?.videoProfile].filter(Boolean).join(" ") || "—";
  const audioInfo = [
    meta?.audioCodec,
    meta?.audioChannels ? `${meta.audioChannels}ch` : "",
    meta?.audioLanguage,
  ]
    .filter(Boolean)
    .join(" ") || "—";

  return (
    <aside className="emby-stats" aria-label="媒体统计信息" onClick={(e) => e.stopPropagation()}>
      <div className="emby-stats-head">
        <span>播放统计信息</span>
        <button type="button" className="emby-pop-close" onClick={onClose} aria-label="关闭统计">
          <X size={14} />
        </button>
      </div>
      <dl className="emby-stats-grid">
        <dt>播放方式</dt>
        <dd>{playMethod}</dd>
        {snapshot?.badge.reason ? (
          <>
            <dt>转码说明</dt>
            <dd>{snapshot.badge.reason}</dd>
          </>
        ) : null}
        {meta?.container ? (
          <>
            <dt>容器格式</dt>
            <dd>{meta.container}</dd>
          </>
        ) : null}
        <dt>视频编码</dt>
        <dd>{videoInfo}</dd>
        <dt>渲染尺寸</dt>
        <dd>{resText}</dd>
        {meta?.videoBitrate ? (
          <>
            <dt>源站码率</dt>
            <dd>{formatBitrate(meta.videoBitrate)}</dd>
          </>
        ) : null}
        <dt>音频流</dt>
        <dd>{audioInfo}</dd>
        <dt>缓冲余量</dt>
        <dd>{bufferedAheadSec > 0 ? `${bufferedAheadSec.toFixed(1)} 秒` : "0.0 秒"}</dd>
        <dt>播放倍速</dt>
        <dd>{rate}x</dd>
        <dt>丢帧统计</dt>
        <dd>{totalFrames > 0 ? `${droppedFrames} / ${totalFrames}` : "0"}</dd>
      </dl>
    </aside>
  );
}
