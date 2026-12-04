// player/components/PlayerMenus.tsx —— Emby 风格统一深色毛玻璃弹出菜单体系。
//
// 包含三类面板，全部共用同一套深色毛玻璃材质、圆角与交互动效：
//   1. 音轨选择面板（Audio）
//   2. 字幕选择与样式调节面板（Subtitle：轨列表 + 字号 + 位置 + 时间轴微调）
//   3. Emby 多级设置面板（Settings：画质档位与码率 / 播放倍速 / 画面比例 / 自动连播 / 自动跳过 / 媒体统计）

import { useState } from "react";
import { Check, ChevronLeft, ChevronRight, X } from "lucide-react";
import type { TrackDesc } from "../engine/MediaEngine";
import type { QualityTier } from "../quality";
import { formatBitrate } from "../formatTime";

export type AspectMode = "contain" | "cover" | "fill" | "16:9" | "4:3";

const RATES = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2];

const ASPECT_OPTIONS: { value: AspectMode; label: string }[] = [
  { value: "contain", label: "自适应" },
  { value: "cover", label: "裁剪填满" },
  { value: "fill", label: "拉伸铺满" },
  { value: "16:9", label: "强制 16:9" },
  { value: "4:3", label: "强制 4:3" },
];

function formatChannels(ch?: number): string {
  if (!ch) return "";
  if (ch === 1) return "单声道";
  if (ch === 2) return "2.0";
  if (ch === 6) return "5.1";
  if (ch === 8) return "7.1";
  return `${ch}ch`;
}

export function AudioTrackMenu({
  tracks,
  currentGuid,
  switching,
  onSelect,
  onClose,
}: {
  tracks: TrackDesc[];
  currentGuid: string;
  switching: boolean;
  onSelect: (guid: string) => void;
  onClose: () => void;
}) {
  return (
    <div className="emby-popover" role="menu" aria-label="选择音轨" onClick={(e) => e.stopPropagation()}>
      <div className="emby-pop-head">
        <span>音轨</span>
        <button type="button" className="emby-pop-close" onClick={onClose} aria-label="关闭">
          <X size={16} />
        </button>
      </div>
      <div className="emby-pop-list">
        {tracks.length === 0 ? (
          <div className="emby-pop-empty">无可选音轨</div>
        ) : (
          tracks.map((t) => {
            const on = t.guid === currentGuid;
            const meta = [t.language, t.codec.toUpperCase(), formatChannels(t.channels)]
              .filter(Boolean)
              .join(" ");
            return (
              <button
                key={t.guid}
                type="button"
                className={`emby-pop-item${on ? " on" : ""}`}
                disabled={switching}
                onClick={() => onSelect(t.guid)}
              >
                <span className="emby-pop-check">{on ? <Check size={15} /> : null}</span>
                <span className="emby-pop-text">
                  <span className="emby-pop-label">{t.title}</span>
                  {meta ? <span className="emby-pop-sub">{meta}</span> : null}
                </span>
              </button>
            );
          })
        )}
      </div>
    </div>
  );
}

export function SubtitleMenu({
  tracks,
  activeGuid,
  loading,
  fontScale,
  bottomPct,
  offsetSec,
  onSelect,
  onFontScaleChange,
  onBottomPctChange,
  onOffsetChange,
  onClose,
}: {
  tracks: TrackDesc[];
  activeGuid: string | null;
  loading: boolean;
  fontScale: number;
  bottomPct: number;
  offsetSec: number;
  onSelect: (guid: string | null) => void;
  onFontScaleChange: (v: number) => void;
  onBottomPctChange: (v: number) => void;
  onOffsetChange: (v: number) => void;
  onClose: () => void;
}) {
  return (
    <div className="emby-popover emby-pop-wide" role="menu" aria-label="字幕设置" onClick={(e) => e.stopPropagation()}>
      <div className="emby-pop-head">
        <span>字幕</span>
        <button type="button" className="emby-pop-close" onClick={onClose} aria-label="关闭">
          <X size={16} />
        </button>
      </div>
      <div className="emby-pop-list">
        <button
          type="button"
          className={`emby-pop-item${activeGuid === null ? " on" : ""}`}
          disabled={loading}
          onClick={() => onSelect(null)}
        >
          <span className="emby-pop-check">{activeGuid === null ? <Check size={15} /> : null}</span>
          <span className="emby-pop-text">
            <span className="emby-pop-label">关闭字幕</span>
          </span>
        </button>
        {tracks.map((t) => {
          const on = activeGuid === t.guid;
          const tags = [
            t.language,
            (t.format || t.codec || "").toUpperCase(),
            t.isExternal ? "外挂" : "",
          ]
            .filter(Boolean)
            .join(" ");
          return (
            <button
              key={t.guid}
              type="button"
              className={`emby-pop-item${on ? " on" : ""}`}
              disabled={loading}
              onClick={() => onSelect(t.guid)}
            >
              <span className="emby-pop-check">{on ? <Check size={15} /> : null}</span>
              <span className="emby-pop-text">
                <span className="emby-pop-label">{t.title}</span>
                {tags ? <span className="emby-pop-sub">{tags}</span> : null}
              </span>
            </button>
          );
        })}
      </div>

      {activeGuid !== null && (
        <div className="emby-pop-section">
          <label className="emby-slider-row">
            <span>字号</span>
            <input
              type="range"
              min={70}
              max={160}
              step={5}
              value={Math.round(fontScale * 100)}
              onChange={(e) => onFontScaleChange(Number(e.target.value) / 100)}
            />
            <span className="emby-slider-val">{Math.round(fontScale * 100)}%</span>
          </label>
          <label className="emby-slider-row">
            <span>位置</span>
            <input
              type="range"
              min={4}
              max={28}
              step={1}
              value={bottomPct}
              onChange={(e) => onBottomPctChange(Number(e.target.value))}
            />
            <span className="emby-slider-val">{bottomPct}%</span>
          </label>
          <div className="emby-offset-row">
            <span>时间偏移</span>
            <div className="emby-offset-btns">
              <button type="button" onClick={() => onOffsetChange(Number((offsetSec - 0.5).toFixed(1)))}>
                -0.5s
              </button>
              <button
                type="button"
                className="emby-offset-val"
                onClick={() => onOffsetChange(0)}
                title="点击归零"
              >
                {offsetSec > 0 ? `+${offsetSec.toFixed(1)}s` : `${offsetSec.toFixed(1)}s`}
              </button>
              <button type="button" onClick={() => onOffsetChange(Number((offsetSec + 0.5).toFixed(1)))}>
                +0.5s
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

type SettingsSubPage = "root" | "quality" | "rate" | "aspect";

export function SettingsMenu({
  tiers,
  currentHeight,
  rate,
  aspect,
  autoPlayNext,
  autoSkip,
  statsOpen,
  isLive,
  onSelectQuality,
  onSelectRate,
  onSelectAspect,
  onToggleAutoPlayNext,
  onToggleAutoSkip,
  onToggleStats,
  onClose,
}: {
  tiers: QualityTier[];
  currentHeight: number;
  rate: number;
  aspect: AspectMode;
  autoPlayNext: boolean;
  autoSkip: boolean;
  statsOpen: boolean;
  isLive: boolean;
  onSelectQuality: (height: number) => void;
  onSelectRate: (rate: number) => void;
  onSelectAspect: (mode: AspectMode) => void;
  onToggleAutoPlayNext: () => void;
  onToggleAutoSkip: () => void;
  onToggleStats: () => void;
  onClose: () => void;
}) {
  const [sub, setSub] = useState<SettingsSubPage>("root");

  const currentQualityLabel =
    currentHeight === 0
      ? "原画"
      : tiers.find((t) => t.height === currentHeight)?.resolution ?? `${currentHeight}p`;
  const currentAspectLabel = ASPECT_OPTIONS.find((a) => a.value === aspect)?.label ?? "自适应";

  return (
    <div className="emby-popover emby-pop-wide" role="menu" aria-label="播放设置" onClick={(e) => e.stopPropagation()}>
      <div className="emby-pop-head">
        {sub !== "root" ? (
          <button type="button" className="emby-pop-back" onClick={() => setSub("root")}>
            <ChevronLeft size={16} />
            <span>
              {sub === "quality" ? "清晰度" : sub === "rate" ? "播放速度" : "画面比例"}
            </span>
          </button>
        ) : (
          <span>播放设置</span>
        )}
        <button type="button" className="emby-pop-close" onClick={onClose} aria-label="关闭">
          <X size={16} />
        </button>
      </div>

      {sub === "root" && (
        <div className="emby-pop-list">
          {!isLive && (
            <button type="button" className="emby-pop-nav" onClick={() => setSub("quality")}>
              <span>清晰度</span>
              <span className="emby-pop-val">
                <span>{currentQualityLabel}</span>
                <ChevronRight size={15} />
              </span>
            </button>
          )}
          {!isLive && (
            <button type="button" className="emby-pop-nav" onClick={() => setSub("rate")}>
              <span>播放速度</span>
              <span className="emby-pop-val">
                <span>{rate === 1 ? "正常" : `${rate}x`}</span>
                <ChevronRight size={15} />
              </span>
            </button>
          )}
          <button type="button" className="emby-pop-nav" onClick={() => setSub("aspect")}>
            <span>画面比例</span>
            <span className="emby-pop-val">
              <span>{currentAspectLabel}</span>
              <ChevronRight size={15} />
            </span>
          </button>

          {!isLive && (
            <>
              <div className="emby-pop-divider" />
              <button type="button" className="emby-pop-toggle" onClick={onToggleAutoPlayNext}>
                <span>自动播放下一集</span>
                <span className={`emby-switch${autoPlayNext ? " on" : ""}`} />
              </button>
              <button type="button" className="emby-pop-toggle" onClick={onToggleAutoSkip}>
                <span>自动跳过片头片尾</span>
                <span className={`emby-switch${autoSkip ? " on" : ""}`} />
              </button>
            </>
          )}
          <div className="emby-pop-divider" />
          <button type="button" className="emby-pop-toggle" onClick={onToggleStats}>
            <span>媒体统计信息</span>
            <span className={`emby-switch${statsOpen ? " on" : ""}`} />
          </button>
        </div>
      )}

      {sub === "quality" && (
        <div className="emby-pop-list">
          <button
            type="button"
            className={`emby-pop-item${currentHeight === 0 ? " on" : ""}`}
            onClick={() => {
              onSelectQuality(0);
              onClose();
            }}
          >
            <span className="emby-pop-check">{currentHeight === 0 ? <Check size={15} /> : null}</span>
            <span className="emby-pop-text">
              <span className="emby-pop-label">原画</span>
              <span className="emby-pop-sub">最高画质</span>
            </span>
          </button>
          {tiers.map((t) => {
            const on = currentHeight === t.height;
            const br = formatBitrate(t.bitrate);
            return (
              <button
                key={`${t.resolution}-${t.height}`}
                type="button"
                className={`emby-pop-item${on ? " on" : ""}`}
                onClick={() => {
                  onSelectQuality(t.height);
                  onClose();
                }}
              >
                <span className="emby-pop-check">{on ? <Check size={15} /> : null}</span>
                <span className="emby-pop-text">
                  <span className="emby-pop-label">{t.resolution}</span>
                  {br ? <span className="emby-pop-sub">{br}</span> : null}
                </span>
              </button>
            );
          })}
        </div>
      )}

      {sub === "rate" && (
        <div className="emby-pop-list">
          {RATES.map((r) => {
            const on = Math.abs(rate - r) < 0.01;
            return (
              <button
                key={r}
                type="button"
                className={`emby-pop-item${on ? " on" : ""}`}
                onClick={() => {
                  onSelectRate(r);
                  setSub("root");
                }}
              >
                <span className="emby-pop-check">{on ? <Check size={15} /> : null}</span>
                <span className="emby-pop-text">
                  <span className="emby-pop-label">{r === 1 ? "正常 (1.0x)" : `${r}x`}</span>
                </span>
              </button>
            );
          })}
        </div>
      )}

      {sub === "aspect" && (
        <div className="emby-pop-list">
          {ASPECT_OPTIONS.map((opt) => {
            const on = aspect === opt.value;
            return (
              <button
                key={opt.value}
                type="button"
                className={`emby-pop-item${on ? " on" : ""}`}
                onClick={() => {
                  onSelectAspect(opt.value);
                  setSub("root");
                }}
              >
                <span className="emby-pop-check">{on ? <Check size={15} /> : null}</span>
                <span className="emby-pop-text">
                  <span className="emby-pop-label">{opt.label}</span>
                </span>
              </button>
            );
          })}
        </div>
      )}
    </div>
  );
}
