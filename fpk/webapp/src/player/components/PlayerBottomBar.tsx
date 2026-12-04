// player/components/PlayerBottomBar.tsx —— Emby 风格底部 OSD 控制台。
//
// 结构（严格对齐 Emby Web OSD 经典布局）：
//   1. 时间行：左当前时间、右总时长 + Emby 招牌「预计 HH:mm 结束」（随倍速实时更新）；
//   2. 进度条行：横贯全宽的 PlayerSeekBar（缓冲段 / 跳过区间标记 / 悬停预览）；
//   3. 按钮行：
//      · 左侧：上一集 / 快退 10s / 播放暂停 / 快进 30s / 下一集
//      · 右侧：音量静音与滑块 / 弹幕 / 音轨 / 字幕 CC / 设置（画质·倍速·比例）/ 选集 / 画中画 / 全屏

import {
  AudioLines,
  Captions,
  ListVideo,
  Maximize,
  MessageSquareText,
  Minimize,
  Pause,
  PictureInPicture2,
  Play,
  RotateCcw,
  RotateCw,
  Settings,
  SkipBack,
  SkipForward,
  Volume1,
  Volume2,
  VolumeX,
} from "lucide-react";
import { formatEndTime, formatTime } from "../formatTime";
import { PlayerSeekBar, type SkipMarkerRange } from "./PlayerSeekBar";

export type ActiveMenu = null | "audio" | "subtitle" | "settings" | "danmaku";

export function PlayerBottomBar({
  visible,
  playing,
  position,
  duration,
  bufferedEnd,
  volume,
  muted,
  rate,
  isLive,
  fullscreen,
  canPip,
  hasPrev,
  hasNext,
  hasAudioMenu,
  hasSubtitles,
  subtitleActive,
  danmakuOn,
  hasEpisodes,
  episodesOpen,
  activeMenu,
  skipRange,
  onTogglePlay,
  onSeek,
  onSeekRelative,
  onPrevEpisode,
  onNextEpisode,
  onVolumeChange,
  onToggleMute,
  onToggleMenu,
  onToggleEpisodes,
  onTogglePip,
  onToggleFullscreen,
  onScrubbingChange,
  onHoverChange,
}: {
  visible: boolean;
  playing: boolean;
  position: number;
  duration: number;
  bufferedEnd: number;
  volume: number;
  muted: boolean;
  rate: number;
  isLive: boolean;
  fullscreen: boolean;
  canPip: boolean;
  hasPrev: boolean;
  hasNext: boolean;
  hasAudioMenu: boolean;
  hasSubtitles: boolean;
  subtitleActive: boolean;
  danmakuOn: boolean;
  hasEpisodes: boolean;
  episodesOpen: boolean;
  activeMenu: ActiveMenu;
  skipRange?: SkipMarkerRange | null;
  onTogglePlay: () => void;
  onSeek: (sec: number) => void;
  onSeekRelative: (delta: number) => void;
  onPrevEpisode?: () => void;
  onNextEpisode?: () => void;
  onVolumeChange: (v: number) => void;
  onToggleMute: () => void;
  onToggleMenu: (menu: Exclude<ActiveMenu, null>) => void;
  onToggleEpisodes: () => void;
  onTogglePip: () => void;
  onToggleFullscreen: () => void;
  onScrubbingChange?: (scrubbing: boolean) => void;
  onHoverChange?: (hovering: boolean) => void;
}) {
  const effectiveVol = muted ? 0 : volume;
  const endTimeText = !isLive && duration > 0 ? formatEndTime(Math.max(0, duration - position), rate) : "";

  const VolumeIcon = effectiveVol <= 0.001 ? VolumeX : effectiveVol < 0.5 ? Volume1 : Volume2;

  return (
    <footer
      className={`emby-bottom-bar${visible ? " visible" : ""}`}
      onMouseEnter={() => onHoverChange?.(true)}
      onMouseLeave={() => onHoverChange?.(false)}
      onClick={(e) => e.stopPropagation()}
    >
      {/* 时间与预计结束时刻行 */}
      <div className="emby-time-row">
        <span className="emby-time-cur">
          {isLive ? "直播中" : formatTime(position)}
        </span>
        <div className="emby-time-right">
          {endTimeText ? <span className="emby-ends-at">预计 {endTimeText} 结束</span> : null}
          {!isLive && duration > 0 ? <span className="emby-time-dur">{formatTime(duration)}</span> : null}
        </div>
      </div>

      {/* 进度条行 */}
      {!isLive && (
        <PlayerSeekBar
          position={position}
          duration={duration}
          bufferedEnd={bufferedEnd}
          skipRange={skipRange}
          onSeek={onSeek}
          onScrubbingChange={onScrubbingChange}
        />
      )}

      {/* 三区控制按钮行 */}
      <div className="emby-ctl-row">
        {/* 左区：主播控 */}
        <div className="emby-ctl-left">
          {hasPrev && onPrevEpisode && (
            <button
              type="button"
              className="emby-icon-btn"
              onClick={onPrevEpisode}
              title="上一集 (P)"
              aria-label="上一集"
            >
              <SkipBack size={19} strokeWidth={2} />
            </button>
          )}
          {!isLive && (
            <button
              type="button"
              className="emby-icon-btn emby-jump-btn"
              onClick={() => onSeekRelative(-10)}
              title="快退 10 秒 (←)"
              aria-label="快退 10 秒"
            >
              <RotateCcw size={19} strokeWidth={2} />
              <span className="emby-jump-num">10</span>
            </button>
          )}
          <button
            type="button"
            className="emby-play-btn"
            onClick={onTogglePlay}
            title={playing ? "暂停 (Space)" : "播放 (Space)"}
            aria-label={playing ? "暂停" : "播放"}
          >
            {playing ? (
              <Pause size={22} strokeWidth={2.2} fill="currentColor" />
            ) : (
              <Play size={22} strokeWidth={2.2} fill="currentColor" style={{ marginLeft: 2 }} />
            )}
          </button>
          {!isLive && (
            <button
              type="button"
              className="emby-icon-btn emby-jump-btn"
              onClick={() => onSeekRelative(30)}
              title="快进 30 秒 (→)"
              aria-label="快进 30 秒"
            >
              <RotateCw size={19} strokeWidth={2} />
              <span className="emby-jump-num">30</span>
            </button>
          )}
          {hasNext && onNextEpisode && (
            <button
              type="button"
              className="emby-icon-btn"
              onClick={onNextEpisode}
              title="下一集 (N)"
              aria-label="下一集"
            >
              <SkipForward size={19} strokeWidth={2} />
            </button>
          )}
        </div>

        {/* 右区：音量 + 媒体轨 + 设置 + 全屏 */}
        <div className="emby-ctl-right">
          <div className="emby-vol-wrap">
            <button
              type="button"
              className="emby-icon-btn"
              onClick={onToggleMute}
              title={muted ? "取消静音 (M)" : "静音 (M)"}
              aria-label={muted ? "取消静音" : "静音"}
            >
              <VolumeIcon size={20} strokeWidth={2} />
            </button>
            <div className="emby-vol-slider-wrap">
              <input
                type="range"
                className="emby-vol-slider"
                aria-label="音量"
                min={0}
                max={100}
                step={1}
                value={Math.round(effectiveVol * 100)}
                style={{ "--vol-pct": `${Math.round(effectiveVol * 100)}%` } as React.CSSProperties}
                onChange={(e) => onVolumeChange(Number(e.target.value) / 100)}
              />
            </div>
          </div>

          {!isLive && (
            <button
              type="button"
              className={`emby-icon-btn${activeMenu === "danmaku" ? " active" : ""}${danmakuOn ? " has-dot" : ""}`}
              onClick={() => onToggleMenu("danmaku")}
              title="弹幕设置 (D 开关)"
              aria-label="弹幕设置"
            >
              <MessageSquareText size={19} strokeWidth={2} />
            </button>
          )}

          {hasAudioMenu && (
            <button
              type="button"
              className={`emby-icon-btn${activeMenu === "audio" ? " active" : ""}`}
              onClick={() => onToggleMenu("audio")}
              title="音轨选择"
              aria-label="音轨选择"
            >
              <AudioLines size={19} strokeWidth={2} />
            </button>
          )}

          {hasSubtitles && (
            <button
              type="button"
              className={`emby-icon-btn${activeMenu === "subtitle" ? " active" : ""}${subtitleActive ? " has-dot" : ""}`}
              onClick={() => onToggleMenu("subtitle")}
              title="字幕选择 (C)"
              aria-label="字幕选择"
            >
              <Captions size={20} strokeWidth={2} />
            </button>
          )}

          <button
            type="button"
            className={`emby-icon-btn${activeMenu === "settings" ? " active" : ""}`}
            onClick={() => onToggleMenu("settings")}
            title="画质与播放设置"
            aria-label="画质与播放设置"
          >
            <Settings size={19} strokeWidth={2} />
            {rate !== 1 && <span className="emby-rate-tag">{rate}x</span>}
          </button>

          {hasEpisodes && (
            <button
              type="button"
              className={`emby-icon-btn${episodesOpen ? " active" : ""}`}
              onClick={onToggleEpisodes}
              title="选集"
              aria-label="选集"
            >
              <ListVideo size={20} strokeWidth={2} />
            </button>
          )}

          {canPip && (
            <button
              type="button"
              className="emby-icon-btn"
              onClick={onTogglePip}
              title="画中画"
              aria-label="画中画"
            >
              <PictureInPicture2 size={19} strokeWidth={2} />
            </button>
          )}

          <button
            type="button"
            className="emby-icon-btn"
            onClick={onToggleFullscreen}
            title={fullscreen ? "退出全屏 (F)" : "全屏 (F)"}
            aria-label={fullscreen ? "退出全屏" : "全屏"}
          >
            {fullscreen ? <Minimize size={20} strokeWidth={2} /> : <Maximize size={20} strokeWidth={2} />}
          </button>
        </div>
      </div>
    </footer>
  );
}
