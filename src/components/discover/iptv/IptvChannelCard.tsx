// 桌面端「直播 IPTV」卡片体系：纯净台标舞台、网格卡、紧凑列表行、最近观看 16:9 荧幕卡与多线选择弹层
import { useEffect, useRef, useState } from "react";
import {
  Layers as IcoLines,
  Play as IcoPlay,
  Radio as IcoRadio,
  Star as IcoStar,
  Tv as IcoTv,
} from "@/components/icons";
import type { FlatIptvChannel } from "./types";

function ChannelLogoStage({
  logo,
  isRadio,
}: {
  logo: string;
  isRadio: boolean;
}) {
  const [dead, setDead] = useState(!logo);

  useEffect(() => {
    setDead(!logo);
  }, [logo]);

  if (dead || !logo) {
    return (
      <span className="niptv-ph" aria-hidden="true">
        {isRadio ? <IcoRadio size={26} strokeWidth={1.7} /> : <IcoTv size={26} strokeWidth={1.7} />}
      </span>
    );
  }

  return (
    <img
      src={logo}
      alt=""
      loading="lazy"
      decoding="async"
      referrerPolicy="no-referrer"
      draggable={false}
      onError={() => setDead(true)}
    />
  );
}

/** 最近观看 16:9 荧幕卡（横向轨） */
export function IptvRecentCard({
  channel,
  isPlaying,
  onPlay,
}: {
  channel: FlatIptvChannel;
  isPlaying: boolean;
  onPlay: (ch: FlatIptvChannel) => void;
}) {
  return (
    <button
      type="button"
      className={`niptv-recent-card${isPlaying ? " busy" : ""}`}
      title={channel.name}
      disabled={isPlaying}
      onClick={() => onPlay(channel)}
    >
      <div className="niptv-recent-stage">
        <ChannelLogoStage logo={channel.logo} isRadio={channel.isRadio} />
        <span className={`niptv-live-pill${channel.isRadio ? " fm" : ""}`}>
          <span className="niptv-live-dot" aria-hidden="true" />
          <span>{channel.isRadio ? "FM" : "LIVE"}</span>
        </span>
        <span className="niptv-hover-play" aria-hidden="true">
          <IcoPlay size={14} strokeWidth={2.2} />
        </span>
      </div>
      <div className="niptv-recent-meta">
        <span className="niptv-recent-name">{channel.name}</span>
        <span className="niptv-recent-group">{channel.group}</span>
      </div>
    </button>
  );
}

/** 网格频道卡（同心圆角、纯净台标零遮挡、收藏星标位于底部右侧、多线路角标支持选线起播） */
export function IptvGridCard({
  channel,
  index,
  isFavorite,
  isPlaying,
  onPlay,
  onPlayLine,
  onToggleFavorite,
}: {
  channel: FlatIptvChannel;
  index: number;
  isFavorite: boolean;
  isPlaying: boolean;
  onPlay: (ch: FlatIptvChannel) => void;
  onPlayLine: (ch: FlatIptvChannel, lineIdx: number) => void;
  onToggleFavorite: (ch: FlatIptvChannel) => void;
}) {
  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement | null>(null);
  const lineCount = channel.urls.length;

  useEffect(() => {
    if (!menuOpen) return;
    const onDown = (e: MouseEvent) => {
      if (!menuRef.current?.contains(e.target as Node)) setMenuOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setMenuOpen(false);
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [menuOpen]);

  return (
    <div
      className={`niptv-card${isPlaying ? " busy" : ""}${menuOpen ? " menu-open" : ""}`}
      style={{ animationDelay: `${Math.min(index, 14) * 18}ms` }}
    >
      <button
        type="button"
        className="niptv-card-hit"
        title={channel.name}
        disabled={isPlaying}
        onClick={() => onPlay(channel)}
      >
        <div className="niptv-stage">
          <ChannelLogoStage logo={channel.logo} isRadio={channel.isRadio} />
          {channel.isRadio && <span className="niptv-tag-fm">FM</span>}
          <span className="niptv-hover-play" aria-hidden="true">
            <IcoPlay size={15} strokeWidth={2.2} />
          </span>
        </div>
      </button>

      {lineCount > 1 && (
        <div ref={menuRef} className="niptv-line-anchor">
          <button
            type="button"
            className="niptv-line-badge"
            title="选择播放线路"
            onClick={(e) => {
              e.stopPropagation();
              setMenuOpen((v) => !v);
            }}
          >
            <IcoLines size={11} strokeWidth={2.2} />
            <span>{lineCount} 线</span>
          </button>
          {menuOpen && (
            <div className="niptv-line-pop" role="menu" aria-label="选择线路">
              {channel.urls.map((_, idx) => (
                <button
                  key={idx}
                  type="button"
                  role="menuitem"
                  className="niptv-line-opt"
                  onClick={(e) => {
                    e.stopPropagation();
                    setMenuOpen(false);
                    onPlayLine(channel, idx);
                  }}
                >
                  <IcoPlay size={12} strokeWidth={2.2} />
                  <span>线路 {idx + 1}</span>
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      <div className="niptv-card-foot">
        <div className="niptv-card-text" onClick={() => !isPlaying && onPlay(channel)}>
          <span className="niptv-card-name" title={channel.name}>
            {channel.name}
          </span>
          <span className="niptv-card-sub">{isPlaying ? "正在起播…" : channel.group}</span>
        </div>
        <button
          type="button"
          className={`niptv-fav-btn${isFavorite ? " on" : ""}`}
          title={isFavorite ? "取消收藏" : "收藏频道"}
          aria-label={isFavorite ? "取消收藏" : "收藏频道"}
          aria-pressed={isFavorite}
          onClick={(e) => {
            e.stopPropagation();
            onToggleFavorite(channel);
          }}
        >
          <IcoStar size={14} strokeWidth={2} className={`rating-ico${isFavorite ? " fill" : ""}`} />
        </button>
      </div>
    </div>
  );
}

/** 紧凑列表行（支持多线路按钮快捷切线） */
export function IptvListRow({
  channel,
  isFavorite,
  isPlaying,
  onPlay,
  onPlayLine,
  onToggleFavorite,
}: {
  channel: FlatIptvChannel;
  isFavorite: boolean;
  isPlaying: boolean;
  onPlay: (ch: FlatIptvChannel) => void;
  onPlayLine: (ch: FlatIptvChannel, lineIdx: number) => void;
  onToggleFavorite: (ch: FlatIptvChannel) => void;
}) {
  const lineCount = channel.urls.length;
  return (
    <div className={`niptv-row${isPlaying ? " busy" : ""}`} onClick={() => !isPlaying && onPlay(channel)}>
      <div className="niptv-row-logo">
        <ChannelLogoStage logo={channel.logo} isRadio={channel.isRadio} />
      </div>
      <div className="niptv-row-info">
        <span className="niptv-row-name">{channel.name}</span>
        <span className="niptv-row-group">{channel.group}</span>
      </div>
      {lineCount > 1 && (
        <div className="niptv-row-lines" onClick={(e) => e.stopPropagation()}>
          {channel.urls.slice(0, 4).map((_, idx) => (
            <button
              key={idx}
              type="button"
              className="niptv-row-line-btn"
              disabled={isPlaying}
              onClick={() => onPlayLine(channel, idx)}
            >
              线路 {idx + 1}
            </button>
          ))}
        </div>
      )}
      <button
        type="button"
        className={`niptv-fav-btn${isFavorite ? " on" : ""}`}
        title={isFavorite ? "取消收藏" : "收藏频道"}
        aria-label={isFavorite ? "取消收藏" : "收藏频道"}
        aria-pressed={isFavorite}
        onClick={(e) => {
          e.stopPropagation();
          onToggleFavorite(channel);
        }}
      >
        <IcoStar size={14} strokeWidth={2} className={`rating-ico${isFavorite ? " fill" : ""}`} />
      </button>
    </div>
  );
}
