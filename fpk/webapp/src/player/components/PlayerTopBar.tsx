// player/components/PlayerTopBar.tsx —— Emby 风格播放器顶栏。
// 左侧：返回按钮 + 主副标题（严格无中点分隔符，靠字重与色阶表达层次）；
// 右侧：播放方式徽章（点击一键切换 Emby 媒体统计浮窗）、收藏按钮、选集抽屉按钮。

import { Activity, ArrowLeft, Heart, ListVideo } from "lucide-react";

export function PlayerTopBar({
  visible,
  primaryTitle,
  secondaryTitle,
  badgeText,
  statsOpen,
  isFavorite,
  hasEpisodes,
  episodesOpen,
  onBack,
  onToggleStats,
  onToggleFavorite,
  onToggleEpisodes,
  onHoverChange,
}: {
  visible: boolean;
  primaryTitle: string;
  secondaryTitle?: string;
  badgeText: string;
  statsOpen: boolean;
  isFavorite?: boolean | null;
  hasEpisodes: boolean;
  episodesOpen: boolean;
  onBack: () => void;
  onToggleStats: () => void;
  onToggleFavorite?: () => void;
  onToggleEpisodes: () => void;
  onHoverChange?: (hovering: boolean) => void;
}) {
  return (
    <header
      className={`emby-top-bar${visible ? " visible" : ""}`}
      onMouseEnter={() => onHoverChange?.(true)}
      onMouseLeave={() => onHoverChange?.(false)}
      onClick={(e) => e.stopPropagation()}
    >
      <div className="emby-top-left">
        <button
          type="button"
          className="emby-icon-btn emby-back-btn"
          onClick={onBack}
          title="返回 (Esc)"
          aria-label="返回"
        >
          <ArrowLeft size={21} strokeWidth={2} />
        </button>
        <div className="emby-title-group">
          <div className="emby-title-main" title={primaryTitle}>
            {primaryTitle}
          </div>
          {secondaryTitle ? (
            <div className="emby-title-sub" title={secondaryTitle}>
              {secondaryTitle}
            </div>
          ) : null}
        </div>
      </div>

      <div className="emby-top-right">
        <button
          type="button"
          className={`emby-mode-pill${statsOpen ? " active" : ""}`}
          onClick={onToggleStats}
          title="查看播放统计信息 (I)"
        >
          <Activity size={14} strokeWidth={2} />
          <span>{badgeText}</span>
        </button>
        {onToggleFavorite && isFavorite !== undefined && isFavorite !== null && (
          <button
            type="button"
            className={`emby-icon-btn${isFavorite ? " is-fav" : ""}`}
            onClick={onToggleFavorite}
            title={isFavorite ? "取消收藏" : "收藏"}
            aria-label={isFavorite ? "取消收藏" : "收藏"}
          >
            <Heart size={19} strokeWidth={2} fill={isFavorite ? "currentColor" : "none"} />
          </button>
        )}
        {hasEpisodes && (
          <button
            type="button"
            className={`emby-icon-btn${episodesOpen ? " active" : ""}`}
            onClick={onToggleEpisodes}
            title="选集列表"
            aria-label="选集列表"
          >
            <ListVideo size={20} strokeWidth={2} />
          </button>
        )}
      </div>
    </header>
  );
}
