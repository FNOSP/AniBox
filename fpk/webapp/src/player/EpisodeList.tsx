// player/EpisodeList.tsx —— 播放页右侧选集面板（B站网页版形态：左播放、右选集）。
//
// 设计口径：
//   · 只负责渲染选集 + 触发切集回调，不发请求（数据由 PlayerPage 取好传进来）；
//   · 竖排网格，当前集高亮；已看过的集用弱化色标出；
//   · 顶部一行「选集」标题 + 总集数，下面是可滚动列表；
//   · 没有集数据时整块不渲染（单片/直播场景）。
//
// 与桌面端 mpv 皮肤的差异：桌面是 mpv 窗口内的 OSC 选单，网页端按用户要求
// 做成 B站 那种常驻右栏。

import { useEffect, useRef } from "react";

export interface EpisodeEntry {
  guid: string;
  title?: string;
  episode_number?: number;
  /** 已看过的进度（秒），>0 即视为看过 */
  watched_ts?: number;
  is_watched?: number;
}

export function EpisodeList({
  episodes,
  currentGuid,
  onPick,
  title,
}: {
  episodes: EpisodeEntry[];
  currentGuid: string;
  onPick: (ep: EpisodeEntry) => void;
  /** 剧名（标题行下方小字用） */
  title?: string;
}) {
  const activeRef = useRef<HTMLButtonElement | null>(null);

  // 当前集自动滚进可视区（长番几十集时进播放页就能看到自己那一集）
  useEffect(() => {
    activeRef.current?.scrollIntoView({ block: "nearest" });
  }, [currentGuid]);

  if (!episodes.length) return null;

  const idxOf = (ep: EpisodeEntry, i: number) => {
    const n = Number(ep.episode_number ?? 0);
    return n > 0 ? n : i + 1;
  };

  return (
    <aside className="ep-panel">
      <div className="ep-head">
        <span className="ep-head-title">选集</span>
        <span className="ep-head-count">{episodes.length} 集</span>
      </div>
      {title ? <div className="ep-subtitle">{title}</div> : null}
      <div className="ep-scroll">
        <div className="ep-grid">
          {episodes.map((ep, i) => {
            const active = ep.guid === currentGuid;
            const watched = Number(ep.watched_ts ?? 0) > 0 || Number(ep.is_watched ?? 0) === 1;
            return (
              <button
                key={ep.guid || i}
                ref={active ? activeRef : undefined}
                type="button"
                className={`ep-cell${active ? " on" : ""}${watched && !active ? " watched" : ""}`}
                onClick={() => { if (!active) onPick(ep); }}
                title={ep.title || `第 ${idxOf(ep, i)} 集`}
              >
                {idxOf(ep, i)}
              </button>
            );
          })}
        </div>
      </div>
    </aside>
  );
}
