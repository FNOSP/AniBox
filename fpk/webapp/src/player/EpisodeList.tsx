// player/EpisodeList.tsx —— 播放页右侧选集面板（照 bilibili 番剧页实测版式）。
//
// 版式取材：2026-12-01 打开 bilibili.com/bangumi/play/ss28747 实测（Playwright 读 DOM 计算样式）：
//   · 右侧容器宽 320px，深色底，与播放器块之间有间距；
//   · 顶部一行分组/分页 tab：字号 12px、圆角 4px、内边距 0 4px；
//     激活态 = 背景 rgba(255,255,255,.08) + 青色文字 rgb(0,174,236)，
//     未激活 = 透明底 + rgb(148,153,160)；
//   · 下面若干「分组」（正片 / 特别花絮…），每组标题一行；
//   · 组内是 6 列方格，格子约 44×48，深色底，纯数字 12px 居中；
//   · 当前集 = **青色文字**（rgb(0,174,236)），格子不加实心背景 ——
//     这点很多人会做错：B站 不用实心高亮当前集；
//   · 集数超过一页（50）时分页 tab 起「1-50 / 51-100」作用。
//
// 我们只有「正片」一组数据，所以分组标题在只有一组时省略，多组时保留。
// 面板只负责渲染与回调，数据由 PlayerPage 传入（本组件不发请求）。

import { useEffect, useMemo, useRef, useState } from "react";

export interface EpisodeEntry {
  guid: string;
  title?: string;
  episode_number?: number;
  /** 已看进度（秒），>0 视为看过 */
  watched_ts?: number;
  is_watched?: number;
}

/** 每页集数（B站 番剧页按 50 一页分段）。 */
const PAGE_SIZE = 50;
/** 网格列数（B站 6 列）。 */
const GRID_COLS = 6;

export function EpisodeList({
  episodes,
  currentGuid,
  onPick,
  title,
}: {
  episodes: EpisodeEntry[];
  currentGuid: string;
  onPick: (ep: EpisodeEntry) => void;
  title?: string;
}) {
  const activeRef = useRef<HTMLButtonElement | null>(null);
  const [page, setPage] = useState(0);

  /** 条目序号：优先 episode_number，缺失时按数组下标 +1。 */
  const numbered = useMemo(
    () =>
      episodes.map((ep, i) => {
        const n = Number(ep.episode_number ?? 0);
        return { ep, no: n > 0 ? n : i + 1 };
      }),
    [episodes],
  );

  const pageCount = Math.max(1, Math.ceil(numbered.length / PAGE_SIZE));
  const pageStart = page * PAGE_SIZE;
  const pageItems = numbered.slice(pageStart, pageStart + PAGE_SIZE);

  // 当前集变化：自动切到它所在的分页，并滚进可视区
  useEffect(() => {
    const idx = numbered.findIndex(({ ep }) => ep.guid === currentGuid);
    if (idx >= 0) {
      const want = Math.floor(idx / PAGE_SIZE);
      setPage((p) => (p === want ? p : want));
    }
  }, [currentGuid, numbered]);

  useEffect(() => {
    activeRef.current?.scrollIntoView({ block: "nearest" });
  }, [currentGuid, page]);

  if (!episodes.length) return null;

  return (
    <aside className="ep-panel">
      {title ? (
        <div className="ep-head">
          <span className="ep-head-title">{title}</span>
          <span className="ep-head-count">{episodes.length} 集</span>
        </div>
      ) : null}

      {pageCount > 1 && (
        <div className="ep-tabs">
          {Array.from({ length: pageCount }, (_, i) => {
            const from = i * PAGE_SIZE + 1;
            const to = Math.min((i + 1) * PAGE_SIZE, numbered.length);
            return (
              <button
                key={i}
                type="button"
                className={`ep-tab${i === page ? " on" : ""}`}
                onClick={() => setPage(i)}
              >
                {from}-{to}
              </button>
            );
          })}
        </div>
      )}

      <div className="ep-scroll">
        <div className="ep-grid" style={{ gridTemplateColumns: `repeat(${GRID_COLS}, minmax(0, 1fr))` }}>
          {pageItems.map(({ ep, no }) => {
            const active = ep.guid === currentGuid;
            const watched = Number(ep.watched_ts ?? 0) > 0 || Number(ep.is_watched ?? 0) === 1;
            return (
              <button
                key={ep.guid || no}
                ref={active ? activeRef : undefined}
                type="button"
                className={`ep-cell${active ? " on" : ""}${watched && !active ? " watched" : ""}`}
                onClick={() => { if (!active) onPick(ep); }}
                title={ep.title || `第 ${no} 集`}
              >
                {no}
              </button>
            );
          })}
        </div>
      </div>
    </aside>
  );
}
