// player/components/MpvOverlays.tsx —— 复刻桌面 mpv 全部辅助反馈浮层：
//   1. seek-feedback.lua（L48-174）：左上角累计快进/快退提示「▶  10 秒  ·  01:23 / 24:00  ·  5%」（#55E6F2 + 深棕描边 #040B16）；
//   2. evafast.lua（L13-143）：按住 → 临时 2.0× 倍速快进指示；
//   3. fntv_format_badge.lua（L86-170）：右上角起播/切音轨格式徽标（Dolby Vision/HDR10/HLG/SDR + 音频编码，4.5s 自动淡出）；
//   4. mpv show-text OSD 消息条（左上角简洁文字提示）；
//   5. smart_skip 跳过片头/片尾浮标 + fntv_next_hint.lua（L35, L101-106）播完提示；
//   6. 加载环、自动静音解锁条、错误重试卡片。

import { memo } from "react";
import { MpvIcon } from "../icons/mpvIcons";
import { formatTime } from "../formatTime";
import type { MediaSourceStats } from "../PlaybackManager";

export interface SeekFeedbackState {
  accumulated: number;
  position: number;
  duration: number;
}

export interface FormatBadgeItem {
  text: string;
  bg: string;
  fg: string;
}

// 对齐 fntv_format_badge.lua:86-170 真源配色表
export function deriveFormatBadges(meta?: MediaSourceStats): FormatBadgeItem[] {
  if (!meta) return [];
  const badges: FormatBadgeItem[] = [];
  const tr = `${meta.colorTransfer} ${meta.colorRangeType} ${meta.videoProfile}`.toLowerCase();
  if (meta.hdrKind === "dv" || tr.includes("dovi") || tr.includes("dolby")) {
    badges.push({ text: "Dolby Vision", bg: "#000000", fg: "#FFFFFF" });
  } else if (tr.includes("vivid")) {
    badges.push({ text: "HDR Vivid", bg: "#E2231A", fg: "#FFFFFF" });
  } else if (meta.hdrKind === "hdr10plus" || tr.includes("hdr10+") || tr.includes("hdr10p")) {
    badges.push({ text: "HDR10+", bg: "#2563EB", fg: "#FFFFFF" });
  } else if (meta.hdrKind === "hdr10" || meta.hdrKind === "hdr" || tr.includes("pq") || tr.includes("smpte2084") || tr.includes("hdr10") || tr.includes("hdr")) {
    badges.push({ text: "HDR10", bg: "#F59E0B", fg: "#141414" });
  } else if (meta.hdrKind === "hlg" || tr.includes("hlg") || tr.includes("arib")) {
    badges.push({ text: "HLG", bg: "#7C3AED", fg: "#FFFFFF" });
  } else if (meta.videoCodec) {
    badges.push({ text: "SDR", bg: "#4B5563", fg: "#FFFFFF" });
  }

  const ac = (meta.audioCodec || "").toLowerCase();
  if (ac.includes("atmos")) badges.push({ text: "Dolby Atmos", bg: "#000000", fg: "#FFFFFF" });
  else if (ac.includes("truehd")) badges.push({ text: "TrueHD", bg: "#101010", fg: "#F0F0F0" });
  else if (ac.includes("dts") && ac.includes("ma")) badges.push({ text: "DTS-HD MA", bg: "#C8102E", fg: "#FFFFFF" });
  else if (ac.includes("dts")) badges.push({ text: "DTS", bg: "#C8102E", fg: "#FFFFFF" });
  else if (ac.includes("eac3") || ac.includes("e-ac-3")) badges.push({ text: "E-AC-3", bg: "#1F2937", fg: "#FFFFFF" });
  else if (ac.includes("ac3") || ac.includes("ac-3")) badges.push({ text: "AC-3", bg: "#1F2937", fg: "#FFFFFF" });
  else if (ac.includes("flac")) badges.push({ text: "FLAC", bg: "#1E40AF", fg: "#FFFFFF" });
  else if (ac.includes("opus")) badges.push({ text: "Opus", bg: "#B45309", fg: "#FFFFFF" });
  else if (ac.includes("pcm")) badges.push({ text: "PCM", bg: "#4B5563", fg: "#FFFFFF" });
  else if (ac.includes("aac") || ac.includes("mp4a")) badges.push({ text: "AAC", bg: "#6B7280", fg: "#FFFFFF" });
  else if (ac.includes("mp3")) badges.push({ text: "MP3", bg: "#6B7280", fg: "#FFFFFF" });

  return badges;
}

export const MpvOverlays = memo(function MpvOverlays({
  seekFeedback,
  fastForwardRate,
  osdMessage,
  formatBadges,
  showFormatBadges,
  skipPrompt,
  onTriggerSkip,
  showNextHint,
  nextEpLabel,
  buffering,
  booting,
  stalled,
  autoplayMuted,
  error,
  onUnmute,
  onRetry,
  onManualTranscode,
  onBack,
}: {
  seekFeedback: SeekFeedbackState | null;
  fastForwardRate: number | null;
  osdMessage: string | null;
  formatBadges: FormatBadgeItem[];
  showFormatBadges: boolean;
  skipPrompt: { kind: "intro" | "outro"; label: string } | null;
  onTriggerSkip: () => void;
  showNextHint: boolean;
  nextEpLabel?: string;
  buffering: boolean;
  booting: boolean;
  stalled: boolean;
  autoplayMuted: boolean;
  error: string;
  onUnmute: () => void;
  onRetry: () => void;
  onManualTranscode?: () => void;
  onBack: () => void;
}) {
  const showSpinner = !error && (booting || buffering);

  return (
    <>
      {/* 1. seek-feedback.lua：左上角快进/快退累计反馈 */}
      {seekFeedback && (
        <div className="mpv-seek-feedback" aria-live="polite">
          {(() => {
            const dir = seekFeedback.accumulated >= 0 ? "▶" : "◀";
            const abs = Math.abs(seekFeedback.accumulated);
            const deltaText = Number.isInteger(abs) ? String(abs) : abs.toFixed(1);
            const pct =
              seekFeedback.duration > 0
                ? Math.round(Math.max(0, Math.min(100, (seekFeedback.position / seekFeedback.duration) * 100)))
                : 0;
            const prog =
              seekFeedback.duration > 0
                ? `${formatTime(seekFeedback.position)} / ${formatTime(seekFeedback.duration)}  ·  ${pct}%`
                : formatTime(seekFeedback.position);
            return `${dir}  ${deltaText} 秒  ·  ${prog}`;
          })()}
        </div>
      )}

      {/* 2. evafast.lua：按住 → 临时 2.0× 倍速快进指示 */}
      {fastForwardRate !== null && (
        <div className="mpv-evafast-pill" aria-live="polite">
          ⏩ ×{fastForwardRate.toFixed(1)}
        </div>
      )}

      {/* 3. mpv show-text OSD 消息 */}
      {osdMessage && !seekFeedback && (
        <div className="mpv-osd-text" aria-live="polite">
          {osdMessage}
        </div>
      )}

      {/* 4. fntv_format_badge.lua：右上角起播格式徽标（4.5s 自动淡出） */}
      {showFormatBadges && formatBadges.length > 0 && (
        <div className="mpv-format-badges" aria-label="媒体格式">
          {formatBadges.map((b) => (
            <span
              key={b.text}
              className="mpv-format-badge"
              style={{ backgroundColor: b.bg, color: b.fg }}
            >
              {b.text}
            </span>
          ))}
        </div>
      )}

      {/* 5. smart_skip 跳过片头 / 跳过片尾浮标 */}
      {skipPrompt && !error && (
        <button
          type="button"
          className="mpv-skip-btn"
          onClick={(e) => {
            e.stopPropagation();
            onTriggerSkip();
          }}
        >
          <MpvIcon name="skip" size={16} />
          <span>{skipPrompt.label}</span>
        </button>
      )}

      {/* 6. fntv_next_hint.lua：播完兜底提示（控制栏中间按钮正上方） */}
      {showNextHint && !error && (
        <div className="mpv-next-hint" aria-live="polite">
          {nextEpLabel ? `点击控制栏中间按钮播放下一集（${nextEpLabel}）` : "点击控制栏中间按钮播放下一集"}
        </div>
      )}

      {/* 7. 浏览器自动静音播放恢复声音胶囊 */}
      {autoplayMuted && !error && (
        <button
          type="button"
          className="mpv-unmute-pill"
          onClick={(e) => {
            e.stopPropagation();
            onUnmute();
          }}
        >
          <MpvIcon name="volume_mute" size={16} />
          <span>点击恢复声音</span>
        </button>
      )}

      {/* 8. 单一加载状态 */}
      {showSpinner && (
        <div className="mpv-loading-wrap">
          <div className="mpv-spinner" aria-label="加载中" />
          {stalled && (
            <div className="mpv-stalled-box">
              <span>起播较慢，可能正在等待转码</span>
              <button
                type="button"
                className="mpv-action-btn"
                onClick={(e) => {
                  e.stopPropagation();
                  onRetry();
                }}
              >
                重试
              </button>
            </div>
          )}
        </div>
      )}

      {/* 9. 播放错误卡片 */}
      {error && (
        <div className="mpv-error-card" onClick={(e) => e.stopPropagation()}>
          <div className="mpv-error-title">播放失败</div>
          <div className="mpv-error-msg" style={{ whiteSpace: "pre-line", wordBreak: "break-word" }}>
            {error}
          </div>
          <div className="mpv-error-actions">
            <button type="button" className="mpv-action-btn primary" onClick={onRetry}>
              重试
            </button>
            {onManualTranscode && (
              <button type="button" className="mpv-action-btn" onClick={onManualTranscode}>
                服务端转码
              </button>
            )}
            <button type="button" className="mpv-action-btn" onClick={onBack}>
              返回
            </button>
          </div>
        </div>
      )}
    </>
  );
});
