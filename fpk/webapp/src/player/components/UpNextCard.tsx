// player/components/UpNextCard.tsx —— Emby 经典「跳过片头」胶囊与「即将播放下一集」倒计时卡片。

import { Play, SkipForward, X } from "lucide-react";
import { imgUrl } from "../../lib/images";
import type { EpisodeItem } from "../EpisodePanel";

export function SkipIntroPill({
  visible,
  onSkip,
}: {
  visible: boolean;
  onSkip: () => void;
}) {
  if (!visible) return null;
  return (
    <button
      type="button"
      className="emby-skip-pill"
      onClick={(e) => {
        e.stopPropagation();
        onSkip();
      }}
    >
      <SkipForward size={15} />
      <span>跳过片头</span>
    </button>
  );
}

export function UpNextCard({
  nextEpisode,
  countdownSec,
  totalSec,
  onPlayNow,
  onDismiss,
}: {
  nextEpisode: EpisodeItem;
  countdownSec: number;
  totalSec: number;
  onPlayNow: () => void;
  onDismiss: () => void;
}) {
  const pct = totalSec > 0 ? Math.max(0, Math.min(100, ((totalSec - countdownSec) / totalSec) * 100)) : 0;
  const epNo = nextEpisode.episode_number ? `第 ${nextEpisode.episode_number} 集` : "下一集";
  const epName = nextEpisode.title || epNo;

  return (
    <div className="emby-upnext" role="region" aria-label="即将播放下一集" onClick={(e) => e.stopPropagation()}>
      <div className="emby-upnext-top">
        <span className="emby-upnext-tag">
          {countdownSec > 0 ? `${Math.ceil(countdownSec)} 秒后播放下一集` : "下一集"}
        </span>
        <button type="button" className="emby-pop-close" onClick={onDismiss} aria-label="取消自动连播">
          <X size={15} />
        </button>
      </div>
      <div className="emby-upnext-body">
        {nextEpisode.poster ? (
          <div className="emby-upnext-thumb">
            <img src={imgUrl(nextEpisode.poster)} alt="" loading="lazy" />
          </div>
        ) : null}
        <div className="emby-upnext-meta">
          <div className="emby-upnext-no">{epNo}</div>
          <div className="emby-upnext-title" title={epName}>
            {epName}
          </div>
          <div className="emby-upnext-actions">
            <button type="button" className="emby-upnext-play" onClick={onPlayNow}>
              <Play size={14} fill="currentColor" />
              <span>立即播放</span>
            </button>
            <button type="button" className="emby-upnext-cancel" onClick={onDismiss}>
              取消
            </button>
          </div>
        </div>
      </div>
      {countdownSec > 0 && (
        <div className="emby-upnext-bar">
          <div style={{ width: `${pct}%` }} />
        </div>
      )}
    </div>
  );
}
