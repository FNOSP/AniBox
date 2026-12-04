// player/components/MpvBottomBar.tsx —— 1:1 复刻 modernz.lua:5776-6077 (layouts["default"], skin=clear)。
// 严格对齐真源：
//   · 面板几何：panel_margin=20, inset=16, pad_x=24, btn=36, play_pause=44×44, 组内间距 left=4, center=10, right=4
//   · 按钮顺序与淘汰优先级（modernz.lua:5913-6007）：
//       左组：danmaku(82) / sub_track(80) / audio_track(75) / shader(72) / speed(65, w=44) / vol_ctrl(85) + volumebar(25, w=72)
//       中组：playlist_prev(60) / jump_backward(70) / play_pause(100, w=44) / jump_forward(70) / playlist_next(60)
//       右组：chapters(40) / quality(90) / file_loop(50) / skip(58) / detail(60) / playlist(65) / fullscreen(98)
//   · 空间够时中组严格面板水平居中，空间紧张先取消居中再按优先级升序淘汰次要项；
//   · vol_ctrl 与 volumebar 共享统一胶囊 hover_box（L6069-6076）；
//   · 全部菜单型按钮（skin_menu_buttons, L2954-2971）支持悬停即弹 + 单击快捷语义（弹幕开关/着色器开关/倍速重置1.0×）。

import { useEffect, useMemo, useRef, useState } from "react";
import { MpvIcon, type MpvIconName } from "../icons/mpvIcons";
import { MpvSeekBar, type ChapterMark } from "./MpvSeekBar";
import type { MpvMenuButtonId } from "../hooks/useHoverMenu";

export interface MpvBottomBarProps {
  visible: boolean;
  playing: boolean;
  eofReached: boolean;
  isLive: boolean;
  currentSec: number;
  durationSec: number;
  bufferedSec: number;
  volume: number; // 0..1
  muted: boolean;
  rate: number;
  danmakuOn: boolean;
  visualFilterActive: boolean;
  fileLoop: boolean;
  playlistLoop: boolean;
  fullscreen: boolean;
  hasPlaylist: boolean;
  hasPrev: boolean;
  hasNext: boolean;
  hasChapters: boolean;
  chapters: ChapterMark[];
  hasMultiQuality: boolean;
  currentQualityHeight: number;
  currentQualityLabel?: string;
  subLabel: string;
  audioLabel: string;
  playlistPosText: string;
  abLoopA: number | null;
  abLoopB: number | null;
  introRange: { start: number; end: number } | null;
  outroRange: { start: number; end: number } | null;
  menuOpen: boolean;
  activeMenuAnchor: MpvMenuButtonId | null;
  onSeek: (sec: number) => void;
  onSeekRelative: (delta: number) => void;
  onPauseForSeek: () => void;
  onResumeAfterSeek: () => void;
  onScrubChange: (scrubbing: boolean) => void;
  onTogglePlay: () => void;
  onReplay: () => void;
  onPrevEp: () => void;
  onNextEp: () => void;
  onFrameStep: (delta: -1 | 1) => void;
  onToggleMute: () => void;
  onVolumeChange: (v: number) => void;
  onToggleDanmaku: () => void;
  onToggleVisualFilter: () => void;
  onResetSpeed: () => void;
  onStepSpeed: (delta: number) => void;
  onCycleSub: (dir: 1 | -1) => void;
  onCycleAudio: (dir: 1 | -1) => void;
  onToggleFileLoop: () => void;
  onTogglePlaylistLoop: () => void;
  onToggleFullscreen: () => void;
  onMenuButtonEnter: (btnId: MpvMenuButtonId, el: HTMLElement | null) => void;
  onMenuButtonLeave: () => void;
  onMenuButtonClick: (btnId: MpvMenuButtonId, el: HTMLElement | null) => void;
  onHoverChange?: (hovering: boolean) => void;
}

interface LayoutSlot {
  id: string;
  w: number;
  prio: number;
  wanted: boolean;
  gap: number;
  keep: boolean;
}

function computeRowFit(
  panelW: number,
  leftDefs: Array<[string, number, number, boolean, number?]>,
  centerDefs: Array<[string, number, number, boolean, number?]>,
  rightDefs: Array<[string, number, number, boolean, number?]>,
) {
  const gaps = [4, 10, 4];
  const groups: LayoutSlot[][] = [leftDefs, centerDefs, rightDefs].map((list, gi) =>
    list.map(([id, w, prio, wanted, g]) => ({
      id,
      w,
      prio,
      wanted,
      gap: g ?? gaps[gi],
      keep: wanted,
    })),
  );

  const rowW = Math.max(120, panelW - 32); // inset=16 × 2 (modernz.lua:5786, 5973)
  const calcW = (list: LayoutSlot[]) => {
    let sum = 0;
    let any = false;
    for (const it of list) {
      if (it.keep) {
        sum += it.w + (any ? it.gap : 0);
        any = true;
      }
    }
    return sum;
  };
  const fits = (centred: boolean) => {
    const l = calcW(groups[0]);
    const c = calcW(groups[1]);
    const r = calcW(groups[2]);
    if (centred) {
      const c0 = panelW / 2 - c / 2;
      return 16 + l + 16 <= c0 && c0 + c + 16 <= panelW - 16 - r;
    }
    return l + c + r + 32 <= rowW;
  };

  let centred = true;
  while (!fits(centred)) {
    if (centred && fits(false)) {
      centred = false;
    } else {
      let victim: LayoutSlot | null = null;
      for (const list of groups) {
        for (const it of list) {
          if (it.keep && (!victim || it.prio < victim.prio)) {
            victim = it;
          }
        }
      }
      if (!victim) break;
      victim.keep = false;
    }
  }
  // 音量滑块跟随音量图标（modernz.lua:6001-6007）
  const volBtn = groups[0].find((x) => x.id === "vol_ctrl");
  const volBar = groups[0].find((x) => x.id === "volumebar");
  if (volBtn && !volBtn.keep && volBar) volBar.keep = false;

  const kept = new Set<string>();
  for (const list of groups) {
    for (const it of list) {
      if (it.keep) kept.add(it.id);
    }
  }
  return { kept, centred };
}

export function MpvBottomBar(props: MpvBottomBarProps) {
  const {
    visible,
    playing,
    eofReached,
    isLive,
    currentSec,
    durationSec,
    bufferedSec,
    volume,
    muted,
    rate,
    danmakuOn,
    visualFilterActive,
    fileLoop,
    playlistLoop,
    fullscreen,
    hasPlaylist,
    hasPrev,
    hasNext,
    hasChapters,
    chapters,
    hasMultiQuality,
    currentQualityHeight,
    currentQualityLabel,
    subLabel,
    audioLabel,
    playlistPosText,
    abLoopA,
    abLoopB,
    introRange,
    outroRange,
    menuOpen,
    activeMenuAnchor,
    onSeek,
    onSeekRelative,
    onPauseForSeek,
    onResumeAfterSeek,
    onScrubChange,
    onTogglePlay,
    onReplay,
    onPrevEp,
    onNextEp,
    onFrameStep,
    onToggleMute,
    onVolumeChange,
    onToggleDanmaku,
    onToggleVisualFilter,
    onResetSpeed,
    onStepSpeed,
    onCycleSub,
    onCycleAudio,
    onToggleFileLoop,
    onTogglePlaylistLoop,
    onToggleFullscreen,
    onMenuButtonEnter,
    onMenuButtonLeave,
    onMenuButtonClick,
    onHoverChange,
  } = props;

  const panelRef = useRef<HTMLDivElement | null>(null);
  const volTrackRef = useRef<HTMLDivElement | null>(null);
  const [panelW, setPanelW] = useState(1280);
  const [volDragging, setVolDragging] = useState(false);
  const [hoverTip, setHoverTip] = useState<{ id: string; text: string } | null>(null);

  useEffect(() => {
    const el = panelRef.current;
    if (!el) return;
    const update = () => setPanelW(el.clientWidth || 1280);
    update();
    if (typeof ResizeObserver === "undefined") return;
    const ro = new ResizeObserver(update);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const { kept, centred } = useMemo(
    () =>
      computeRowFit(
        panelW,
        [
          ["danmaku", 36, 82, !isLive, 4],
          ["sub_track", 36, 80, !isLive, 4],
          ["audio_track", 36, 75, true, 4],
          ["shader", 36, 72, true, 4],
          ["speed", 44, 65, !isLive, 4],
          ["vol_ctrl", 36, 85, true, 4],
          ["volumebar", 72, 25, true, 4],
        ],
        [
          ["playlist_prev", 36, 60, hasPlaylist],
          ["jump_backward", 36, 70, !isLive],
          ["play_pause", 44, 100, true],
          ["jump_forward", 36, 70, !isLive],
          ["playlist_next", 36, 60, hasPlaylist],
        ],
        [
          ["chapters", 36, 40, hasChapters],
          ["quality", 36, 90, hasMultiQuality],
          ["file_loop", 36, 50, !isLive],
          ["skip", 36, 58, !isLive],
          ["detail", 36, 60, true],
          ["playlist", 36, 65, true],
          ["fullscreen", 36, 98, true],
        ],
      ),
    [panelW, isLive, hasPlaylist, hasChapters, hasMultiQuality],
  );

  // 音量图标四态（modernz.lua:7446-7449）
  const volPct = Math.round((muted ? 0 : volume) * 100);
  const rawVolPct = Math.round(volume * 100);
  const volIcon: MpvIconName = muted
    ? "volume_mute"
    : rawVolPct >= 75
      ? "volume_high"
      : rawVolPct >= 25
        ? "volume_low"
        : "volume_quiet";

  const playIcon: MpvIconName = eofReached ? "replay" : playing ? "pause" : "play";
  const speedText = `倍速 ${rate % 1 === 0 ? rate.toFixed(1) : Number(rate.toFixed(2))}×`;
  const qualityTip = currentQualityLabel
    ? `清晰度 ${currentQualityLabel}`
    : currentQualityHeight > 0
      ? `清晰度 ${currentQualityHeight}p`
      : "清晰度 原画";

  const setVolFromClientX = (clientX: number) => {
    const el = volTrackRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    const ratio = r.width > 0 ? Math.max(0, Math.min(1, (clientX - r.left) / r.width)) : 0;
    onVolumeChange(ratio);
  };

  const handleVolWheel = (e: React.WheelEvent) => {
    e.preventDefault();
    e.stopPropagation();
    // modernz.conf:423-426 ±5%
    onVolumeChange(volume + (e.deltaY < 0 ? 0.05 : -0.05));
  };

  const renderTip = (id: string, text: string) => {
    if (menuOpen || !hoverTip || hoverTip.id !== id) return null;
    return (
      <span className="mpv-tooltip mpv-tooltip-above" role="tooltip">
        {text}
      </span>
    );
  };

  const bindMenuHover = (btnId: MpvMenuButtonId) => ({
    onMouseEnter: (e: React.MouseEvent<HTMLButtonElement>) => {
      setHoverTip(null);
      onMenuButtonEnter(btnId, e.currentTarget);
    },
    onMouseLeave: () => {
      onMenuButtonLeave();
    },
  });

  const bindPlainTip = (id: string, text: string) => ({
    onMouseEnter: () => setHoverTip({ id, text }),
    onMouseLeave: () => setHoverTip((cur) => (cur?.id === id ? null : cur)),
  });

  return (
    <div
      className={`mpv-bottom-wrap${visible ? " visible" : ""}`}
      onMouseEnter={() => onHoverChange?.(true)}
      onMouseLeave={() => {
        setHoverTip(null);
        onHoverChange?.(false);
      }}
      onClick={(e) => e.stopPropagation()}
    >
      <div className="mpv-bottom-panel" ref={panelRef}>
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
          onSeek={onSeek}
          onSeekRelative={onSeekRelative}
          onPauseForSeek={onPauseForSeek}
          onResumeAfterSeek={onResumeAfterSeek}
          onScrubChange={onScrubChange}
        />

        <div className={`mpv-controls-row${centred ? " centred" : ""}`}>
          {/* ── 左组：弹幕 / 字幕 / 音轨 / 着色器 / 倍速 / 音量 + 音量条 ── */}
          <div className="mpv-group mpv-group-left">
            {kept.has("danmaku") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="danmaku"
                  className={`mpv-btn${danmakuOn ? "" : " is-off"}${activeMenuAnchor === "danmaku" ? " menu-active" : ""}`}
                  aria-label={danmakuOn ? "弹幕：开" : "弹幕：关"}
                  {...bindMenuHover("danmaku")}
                  onClick={() => onToggleDanmaku()}
                >
                  <MpvIcon name="danmaku" size={22} />
                </button>
              </div>
            )}

            {kept.has("sub_track") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="sub_track"
                  className={`mpv-btn${activeMenuAnchor === "sub_track" ? " menu-active" : ""}`}
                  aria-label={`字幕 ${subLabel}`}
                  {...bindMenuHover("sub_track")}
                  onClick={(e) => onMenuButtonClick("sub_track", e.currentTarget)}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onCycleSub(1);
                  }}
                  onWheel={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onCycleSub(e.deltaY > 0 ? 1 : -1);
                  }}
                >
                  <MpvIcon name="subtitle" size={22} />
                </button>
              </div>
            )}

            {kept.has("audio_track") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="audio_track"
                  className={`mpv-btn${activeMenuAnchor === "audio_track" ? " menu-active" : ""}`}
                  aria-label={`音频 ${audioLabel}`}
                  {...bindMenuHover("audio_track")}
                  onClick={(e) => onMenuButtonClick("audio_track", e.currentTarget)}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onCycleAudio(1);
                  }}
                  onWheel={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onCycleAudio(e.deltaY > 0 ? 1 : -1);
                  }}
                >
                  <MpvIcon name="audio" size={22} />
                </button>
              </div>
            )}

            {kept.has("shader") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="shader"
                  className={`mpv-btn${visualFilterActive ? " is-active" : ""}${activeMenuAnchor === "shader" ? " menu-active" : ""}`}
                  aria-label="着色器与画面增强"
                  {...bindMenuHover("shader")}
                  onClick={() => onToggleVisualFilter()}
                >
                  <MpvIcon name="palette" size={22} />
                </button>
              </div>
            )}

            {kept.has("speed") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="speed"
                  className={`mpv-btn mpv-btn-speed${activeMenuAnchor === "speed" ? " menu-active" : ""}`}
                  aria-label={speedText}
                  {...bindMenuHover("speed")}
                  onClick={() => onResetSpeed()}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onResetSpeed();
                  }}
                  onWheel={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    // modernz.conf:487-488 speed_wheel ±0.25
                    onStepSpeed(e.deltaY < 0 ? 0.25 : -0.25);
                  }}
                >
                  <MpvIcon name="speed" size={22} />
                </button>
              </div>
            )}

            {kept.has("vol_ctrl") && (
              <div
                className={`mpv-vol-capsule${kept.has("volumebar") ? " with-bar" : ""}`}
                onWheel={handleVolWheel}
                {...bindPlainTip(
                  "vol_ctrl",
                  `音量: ${rawVolPct}${muted ? " (静音)" : ""}`,
                )}
              >
                <button
                  type="button"
                  data-mpv-btn="vol_ctrl"
                  className="mpv-vol-btn"
                  aria-label={muted ? "取消静音" : "静音"}
                  onClick={onToggleMute}
                >
                  <MpvIcon name={volIcon} size={22} />
                </button>

                {kept.has("volumebar") && (
                  <div
                    ref={volTrackRef}
                    className={`mpv-vol-slider${volDragging ? " dragging" : ""}`}
                    role="slider"
                    aria-label="音量"
                    aria-valuemin={0}
                    aria-valuemax={100}
                    aria-valuenow={volPct}
                    onPointerDown={(e) => {
                      if (e.button !== 0) return;
                      e.preventDefault();
                      e.stopPropagation();
                      e.currentTarget.setPointerCapture(e.pointerId);
                      setVolDragging(true);
                      setVolFromClientX(e.clientX);
                    }}
                    onPointerMove={(e) => {
                      if (!volDragging) return;
                      setVolFromClientX(e.clientX);
                    }}
                    onPointerUp={(e) => {
                      if (e.currentTarget.hasPointerCapture(e.pointerId)) {
                        e.currentTarget.releasePointerCapture(e.pointerId);
                      }
                      setVolDragging(false);
                    }}
                    onPointerCancel={() => setVolDragging(false)}
                  >
                    <div className="mpv-vol-rail">
                      <div className="mpv-vol-fg" style={{ width: `${volPct}%` }} />
                    </div>
                    <div className="mpv-vol-handle" style={{ left: `${volPct}%` }} />
                  </div>
                )}

                {renderTip("vol_ctrl", `音量: ${rawVolPct}${muted ? " (静音)" : ""}`)}
              </div>
            )}
          </div>

          {/* ── 中组：上一集 / 快退 10s / 播放暂停(44×44) / 快进 10s / 下一集 ── */}
          <div className="mpv-group mpv-group-center">
            {kept.has("playlist_prev") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="playlist_prev"
                  className="mpv-btn mpv-btn-transport"
                  disabled={!hasPrev && !playlistLoop}
                  aria-label="上一集"
                  {...bindPlainTip("playlist_prev", "上一集")}
                  onClick={onPrevEp}
                >
                  <MpvIcon name="previous" size={24} />
                </button>
                {renderTip("playlist_prev", "上一集")}
              </div>
            )}

            {kept.has("jump_backward") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="jump_backward"
                  className="mpv-btn mpv-btn-transport"
                  aria-label="快退 10 秒"
                  {...bindPlainTip("jump_backward", "快退 10 秒（右键 60 秒）")}
                  onClick={(e) => {
                    if (e.shiftKey) onFrameStep(-1);
                    else onSeekRelative(-10);
                  }}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onSeekRelative(-60);
                  }}
                >
                  <MpvIcon name="jump_back_10" size={24} />
                </button>
                {renderTip("jump_backward", "快退 10 秒（右键 60 秒）")}
              </div>
            )}

            <div className="mpv-btn-wrap">
              <button
                type="button"
                data-mpv-btn="play_pause"
                className="mpv-btn mpv-btn-play"
                aria-label={eofReached ? "重新播放" : playing ? "暂停" : "播放"}
                {...bindPlainTip("play_pause", eofReached ? "重新播放" : playing ? "暂停" : "播放")}
                onClick={() => (eofReached ? onReplay() : onTogglePlay())}
                onAuxClick={(e) => {
                  if (e.button === 1) {
                    e.preventDefault();
                    onTogglePlaylistLoop();
                  }
                }}
                onContextMenu={(e) => {
                  e.preventDefault();
                  e.stopPropagation();
                  onToggleFileLoop();
                }}
              >
                <MpvIcon name={playIcon} size={30} />
              </button>
              {renderTip("play_pause", eofReached ? "重新播放" : playing ? "暂停" : "播放")}
            </div>

            {kept.has("jump_forward") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="jump_forward"
                  className="mpv-btn mpv-btn-transport"
                  aria-label="快进 10 秒"
                  {...bindPlainTip("jump_forward", "快进 10 秒（右键 60 秒）")}
                  onClick={(e) => {
                    if (e.shiftKey) onFrameStep(1);
                    else onSeekRelative(10);
                  }}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onSeekRelative(60);
                  }}
                >
                  <MpvIcon name="jump_fwd_10" size={24} />
                </button>
                {renderTip("jump_forward", "快进 10 秒（右键 60 秒）")}
              </div>
            )}

            {kept.has("playlist_next") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="playlist_next"
                  className="mpv-btn mpv-btn-transport"
                  disabled={!hasNext && !playlistLoop}
                  aria-label="下一集"
                  {...bindPlainTip("playlist_next", "下一集")}
                  onClick={onNextEp}
                >
                  <MpvIcon name="next" size={24} />
                </button>
                {renderTip("playlist_next", "下一集")}
              </div>
            )}
          </div>

          {/* ── 右组：章节 / 清晰度 / 单集循环 / 跳过片头片尾 / 视频详情 / 播放列表 / 全屏 ── */}
          <div className="mpv-group mpv-group-right">
            {kept.has("chapters") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="chapters"
                  className={`mpv-btn${activeMenuAnchor === "chapters" ? " menu-active" : ""}`}
                  aria-label="章节"
                  {...bindMenuHover("chapters")}
                  onClick={(e) => onMenuButtonClick("chapters", e.currentTarget)}
                >
                  <MpvIcon name="chapters" size={22} />
                </button>
              </div>
            )}

            {kept.has("quality") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="quality"
                  className={`mpv-btn${activeMenuAnchor === "quality" ? " menu-active" : ""}`}
                  aria-label={qualityTip}
                  {...bindMenuHover("quality")}
                  onClick={(e) => onMenuButtonClick("quality", e.currentTarget)}
                >
                  <MpvIcon name="quality" size={22} />
                </button>
              </div>
            )}

            {kept.has("file_loop") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="file_loop"
                  className={`mpv-btn${fileLoop ? " is-active" : ""}`}
                  aria-label={fileLoop ? "文件循环开启" : "文件循环关闭"}
                  {...bindPlainTip("file_loop", fileLoop ? "文件循环开启" : "文件循环关闭")}
                  onClick={onToggleFileLoop}
                  onContextMenu={(e) => {
                    e.preventDefault();
                    e.stopPropagation();
                    onTogglePlaylistLoop();
                  }}
                >
                  <MpvIcon name={fileLoop ? "loop_on" : "loop_off"} size={22} />
                </button>
                {renderTip("file_loop", fileLoop ? "文件循环开启" : "文件循环关闭")}
              </div>
            )}

            {kept.has("skip") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="skip"
                  className={`mpv-btn${activeMenuAnchor === "skip" ? " menu-active" : ""}`}
                  aria-label="跳过片头片尾"
                  {...bindMenuHover("skip")}
                  onClick={(e) => onMenuButtonClick("skip", e.currentTarget)}
                >
                  <MpvIcon name="skip" size={22} />
                </button>
              </div>
            )}

            {kept.has("detail") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="detail"
                  className={`mpv-btn${activeMenuAnchor === "detail" ? " menu-active" : ""}`}
                  aria-label="视频详情"
                  {...bindMenuHover("detail")}
                  onClick={(e) => onMenuButtonClick("detail", e.currentTarget)}
                >
                  <MpvIcon name="detail" size={22} />
                </button>
              </div>
            )}

            {kept.has("playlist") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="playlist"
                  className={`mpv-btn${activeMenuAnchor === "playlist" ? " menu-active" : ""}`}
                  aria-label={playlistPosText ? `播放列表 ${playlistPosText}` : "播放列表"}
                  {...bindMenuHover("playlist")}
                  onClick={(e) => onMenuButtonClick("playlist", e.currentTarget)}
                >
                  <MpvIcon name="playlist" size={22} />
                </button>
              </div>
            )}

            {kept.has("fullscreen") && (
              <div className="mpv-btn-wrap">
                <button
                  type="button"
                  data-mpv-btn="fullscreen"
                  className="mpv-btn"
                  aria-label={fullscreen ? "退出全屏" : "全屏"}
                  {...bindPlainTip("fullscreen", fullscreen ? "退出全屏" : "全屏")}
                  onClick={onToggleFullscreen}
                >
                  <MpvIcon name={fullscreen ? "fullscreen_exit" : "fullscreen"} size={22} />
                </button>
                {renderTip("fullscreen", fullscreen ? "退出全屏" : "全屏")}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
