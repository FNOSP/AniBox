// player/components/PlayerOsdHud.tsx —— 播放器中央状态反馈层。
//
// 包含：
//   1. 瞬时操作反馈气泡（播放/暂停/快退/快进/音量/静音/倍速/切轨提示）；
//   2. 单一居中的影院圆环加载指示（彻底杜绝双转圈），慢速时展示一键重试；
//   3. 自动播放策略静音提示条；
//   4. 居中错误与重试卡片。

import {
  Pause,
  Play,
  RefreshCw,
  RotateCcw,
  RotateCw,
  Volume2,
  VolumeX,
} from "lucide-react";

export type HudToast = {
  id: number;
  icon: "play" | "pause" | "back" | "forward" | "volume" | "mute" | "info";
  text: string;
};

export function PlayerOsdHud({
  hud,
  loading,
  stalled,
  error,
  autoplayMuted,
  onUnmuteAutoplay,
  onRetry,
}: {
  hud: HudToast | null;
  loading: boolean;
  stalled: boolean;
  error: string;
  autoplayMuted: boolean;
  onUnmuteAutoplay: () => void;
  onRetry: () => void;
}) {
  return (
    <>
      {autoplayMuted && !error && (
        <button
          type="button"
          className="emby-unmute-pill"
          onClick={(e) => {
            e.stopPropagation();
            onUnmuteAutoplay();
          }}
        >
          <VolumeX size={16} />
          <span>浏览器限制已静音起播，点击恢复声音</span>
        </button>
      )}

      {hud && (
        <div key={hud.id} className="emby-hud-toast" aria-live="polite">
          {hud.icon === "play" && <Play size={22} fill="currentColor" />}
          {hud.icon === "pause" && <Pause size={22} fill="currentColor" />}
          {hud.icon === "back" && <RotateCcw size={22} />}
          {hud.icon === "forward" && <RotateCw size={22} />}
          {hud.icon === "volume" && <Volume2 size={22} />}
          {hud.icon === "mute" && <VolumeX size={22} />}
          <span>{hud.text}</span>
        </div>
      )}

      {loading && !error && (
        <div className="emby-loading-wrap" aria-live="polite">
          <div className="emby-spinner" />
          {stalled && (
            <div className="emby-stalled-box">
              <span>起播响应较慢，仍在连接媒体流…</span>
              <button
                type="button"
                className="emby-action-btn"
                onClick={(e) => {
                  e.stopPropagation();
                  onRetry();
                }}
              >
                <RefreshCw size={14} />
                <span>重新加载</span>
              </button>
            </div>
          )}
        </div>
      )}

      {error && (
        <div className="emby-error-card" role="alert" onClick={(e) => e.stopPropagation()}>
          <div className="emby-error-title">无法播放此视频</div>
          <div className="emby-error-msg">{error}</div>
          <button type="button" className="emby-action-btn primary" onClick={onRetry}>
            <RefreshCw size={15} />
            <span>重试播放</span>
          </button>
        </div>
      )}
    </>
  );
}
