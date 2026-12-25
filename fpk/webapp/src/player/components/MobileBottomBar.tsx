// player/components/MobileBottomBar.tsx —— 手机端专属紧凑底栏（仅 isMobilePlayer=true 挂载，零影响桌面网页）。
//
// 布局参考飞牛官方 APP 手机播放器：
//   · 上行：左上方紧凑时间（当前 / 总时长，点击切换剩余时间） + 放大触控热区进度条 + 右侧独立横竖屏切换按钮；
//   · 下行：左（播放/暂停 + 下一集） / 右（选集、倍速、音频、字幕、弹幕、[横屏时清晰度]、更多）；
//   · 隐藏手机端无需的桌面音量条，消除窄屏按钮裁剪；支持 CSS 90° 伪横屏坐标映射与刘海/底部安全区避让。

import { useState } from "react";
import { Maximize2, Minimize2, MoreHorizontal, RotateCw } from "../../components/icons";
import { MpvIcon, type MpvIconName } from "../icons/mpvIcons";
import { MpvSeekBar, type ChapterMark } from "./MpvSeekBar";
import type { MpvMenuButtonId } from "../hooks/useHoverMenu";
import { formatRemaining, formatTime } from "../formatTime";

export interface MobileBottomBarProps {
  visible: boolean;
  playing: boolean;
  eofReached: boolean;
  isLive: boolean;
  currentSec: number;
  durationSec: number;
  bufferedSec: number;
  rate: number;
  danmakuOn: boolean;
  fullscreen: boolean;
  isLandscapeView: boolean;
  isPseudoLandscape: boolean;
  isPortraitVideo: boolean;
  hasPlaylist: boolean;
  hasNext: boolean;
  hasAudioTracks: boolean;
  hasMultiQuality: boolean;
  currentQualityLabel?: string;
  currentQualityHeight: number;
  chapters: ChapterMark[];
  abLoopA: number | null;
  abLoopB: number | null;
  introRange: { start: number; end: number } | null;
  outroRange: { start: number; end: number } | null;
  activeMenuAnchor: MpvMenuButtonId | null;
  onSeek: (sec: number) => void;
  onSeekRelative: (delta: number) => void;
  onPauseForSeek: () => void;
  onResumeAfterSeek: () => void;
  onScrubChange: (scrubbing: boolean) => void;
  onTogglePlay: () => void;
  onReplay: () => void;
  onNextEp: () => void;
  onToggleLandscape: () => void;
  onMenuButtonClick: (btnId: MpvMenuButtonId, el: HTMLElement | null) => void;
}

export function MobileBottomBar({
  visible,
  playing,
  eofReached,
  isLive,
  currentSec,
  durationSec,
  bufferedSec,
  rate,
  danmakuOn,
  fullscreen,
  isLandscapeView,
  isPseudoLandscape,
  isPortraitVideo,
  hasPlaylist,
  hasNext,
  hasAudioTracks,
  hasMultiQuality,
  currentQualityLabel,
  currentQualityHeight,
  chapters,
  abLoopA,
  abLoopB,
  introRange,
  outroRange,
  activeMenuAnchor,
  onSeek,
  onSeekRelative,
  onPauseForSeek,
  onResumeAfterSeek,
  onScrubChange,
  onTogglePlay,
  onReplay,
  onNextEp,
  onToggleLandscape,
  onMenuButtonClick,
}: MobileBottomBarProps) {
  const [showRemaining, setShowRemaining] = useState(false);

  const safeDur = durationSec > 0 && Number.isFinite(durationSec) ? durationSec : 0;
  const playIcon: MpvIconName = eofReached ? "replay" : playing ? "pause" : "play";
  const speedLabel = Math.abs(rate - 1) < 0.01 ? "1.0×" : `${Number(rate.toFixed(2))}×`;
  const speedModified = Math.abs(rate - 1) >= 0.01;
  const qualityShort = currentQualityLabel
    ? currentQualityLabel.replace(/\s.*$/, "")
    : currentQualityHeight > 0
      ? `${currentQualityHeight}p`
      : "原画";

  const rotateAriaLabel = fullscreen
    ? isPseudoLandscape
      ? "退出横屏"
      : "退出全屏"
    : isPortraitVideo
      ? "全屏播放"
      : "切换横屏全屏";

  return (
    <div
      className={`mpv-mobile-bottom${visible ? " visible" : ""}${isLandscapeView ? " is-landscape" : ""}`}
      onClick={(e) => e.stopPropagation()}
      onPointerDown={(e) => e.stopPropagation()}
    >
      {/* 上行：左上时间 + 全宽大热区进度条 + 右侧独立横竖屏切换按钮 */}
      <div className="mpv-mb-progress-area">
        {!isLive && (
          <button
            type="button"
            className="mpv-mb-time"
            onClick={() => setShowRemaining((v) => !v)}
            aria-label="切换剩余时长显示"
          >
            <span className="mpv-mb-time-cur">{safeDur > 0 ? formatTime(currentSec) : "--:--"}</span>
            <span className="mpv-mb-time-sep">/</span>
            <span className="mpv-mb-time-dur">
              {safeDur > 0
                ? showRemaining
                  ? formatRemaining(safeDur - currentSec)
                  : formatTime(safeDur)
                : "--:--"}
            </span>
          </button>
        )}

        <div className="mpv-mb-seek-line">
          <div className="mpv-mb-seek-wrap">
            <MpvSeekBar
              currentSec={currentSec}
              durationSec={durationSec}
              bufferedSec={bufferedSec}
              isLive={isLive}
              playing={playing}
              abLoopA={abLoopA}
              abLoopB={abLoopB}
              chapters={chapters}
              introRange={introRange}
              outroRange={outroRange}
              rotated={isPseudoLandscape}
              trackOnly
              onSeek={onSeek}
              onSeekRelative={onSeekRelative}
              onPauseForSeek={onPauseForSeek}
              onResumeAfterSeek={onResumeAfterSeek}
              onScrubChange={onScrubChange}
            />
          </div>

          <button
            type="button"
            className={`mpv-mb-rotate-btn${fullscreen ? " is-active" : ""}`}
            aria-label={rotateAriaLabel}
            onClick={onToggleLandscape}
          >
            {fullscreen ? (
              <Minimize2 size={18} />
            ) : isPortraitVideo ? (
              <Maximize2 size={18} />
            ) : (
              <RotateCw size={18} />
            )}
          </button>
        </div>
      </div>

      {/* 下行：左侧播放/下一集 + 右侧高频功能文字入口 */}
      <div className="mpv-mb-actions">
        <div className="mpv-mb-left">
          <button
            type="button"
            className="mpv-mb-icon-btn mpv-mb-play-btn"
            aria-label={eofReached ? "重新播放" : playing ? "暂停" : "播放"}
            onClick={() => (eofReached ? onReplay() : onTogglePlay())}
          >
            <MpvIcon name={playIcon} size={24} />
          </button>

          {hasPlaylist && hasNext && (
            <button
              type="button"
              className="mpv-mb-icon-btn"
              aria-label="下一集"
              onClick={onNextEp}
            >
              <MpvIcon name="next" size={20} />
            </button>
          )}
        </div>

        <div className="mpv-mb-right">
          {hasPlaylist && (
            <button
              type="button"
              data-mpv-btn="playlist"
              className={`mpv-mb-text-btn${activeMenuAnchor === "playlist" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("playlist", e.currentTarget)}
            >
              选集
            </button>
          )}

          {!isLive && (
            <button
              type="button"
              data-mpv-btn="speed"
              className={`mpv-mb-text-btn mpv-mb-num${speedModified || activeMenuAnchor === "speed" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("speed", e.currentTarget)}
            >
              {speedLabel}
            </button>
          )}

          {hasAudioTracks && (
            <button
              type="button"
              data-mpv-btn="audio_track"
              className={`mpv-mb-text-btn${activeMenuAnchor === "audio_track" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("audio_track", e.currentTarget)}
            >
              音频
            </button>
          )}

          {!isLive && (
            <button
              type="button"
              data-mpv-btn="sub_track"
              className={`mpv-mb-text-btn${activeMenuAnchor === "sub_track" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("sub_track", e.currentTarget)}
            >
              字幕
            </button>
          )}

          {!isLive && (
            <button
              type="button"
              data-mpv-btn="danmaku"
              className={`mpv-mb-text-btn${danmakuOn ? " is-on" : " is-off"}${activeMenuAnchor === "danmaku" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("danmaku", e.currentTarget)}
            >
              弹幕
            </button>
          )}

          {isLandscapeView && hasMultiQuality && (
            <button
              type="button"
              data-mpv-btn="quality"
              className={`mpv-mb-text-btn${activeMenuAnchor === "quality" ? " is-active" : ""}`}
              onClick={(e) => onMenuButtonClick("quality", e.currentTarget)}
            >
              {qualityShort}
            </button>
          )}

          <button
            type="button"
            data-mpv-btn="mobile_more"
            className={`mpv-mb-icon-btn mpv-mb-more-btn${activeMenuAnchor === "mobile_more" ? " is-active" : ""}`}
            aria-label="更多选项"
            onClick={(e) => onMenuButtonClick("mobile_more", e.currentTarget)}
          >
            <MoreHorizontal size={18} />
          </button>
        </div>
      </div>
    </div>
  );
}
