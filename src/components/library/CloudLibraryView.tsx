/** [lc-2577] 网盘媒体库视图。
 *
 *  和 `LibView`（飞牛库）的关系：
 *    · **不是**同一份数据源 —— 飞牛走 `get_media_libs` / `item/list`（服务端分页），
 *      我们走 `cloud_library_items`（本地索引，一次拉完前端聚合）；
 *    · 但**必须看起来一样** —— 这是用户的核心诉求（「像飞牛影视那样变成一个媒体库」），
 *      所以复用了 `page-head` / `.grid` / `PosterCard` 三件套，不另起一套视觉。
 *
 *  为什么不分页：网盘索引本来受扫描预算约束（单盘上限 400 次列目录），
 *  实测条数在几百到几千量级，一次传输比翻页交互更顺畅；真要上万条再改分页。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { PosterCard } from "../common/PosterCard";
import type { MediaItem } from "../../types";
import {
  fetchLibrary,
  groupTitles,
  scrapeLibrary,
  type CloudLibItem,
  type CloudMeta,
  type CloudTitle,
} from "../../lib/cloudLibrary";
import { toMediaItem } from "../../lib/cloudAdapter";

export function CloudLibraryView({
  provider,
  label,
  rootName,
  onBack,
  onOpenItem,
}: {
  provider: string;
  label: string;
  /** [lc-2585] 这个库对应的媒体根目录名；只展示该目录下的内容 */
  rootName?: string;
  onBack: () => void;
  /** 打开详情：传入适配后的 MediaItem（App 层据此走网盘详情分支） */
  onOpenItem: (item: MediaItem) => void;
}) {
  const [cards, setCards] = useState<CloudTitle[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [scraping, setScraping] = useState(false);
  const [err, setErr] = useState("");
  const [note, setNote] = useState("");
  const [q, setQ] = useState("");
  // 竞态防护：切盘/刷新时旧请求回包不能覆盖新数据
  const seq = useRef(0);

  const load = useCallback(
    async (forceScrape = false) => {
      const mine = ++seq.current;
      setLoading(true);
      setErr("");
      setNote("");
      try {
        if (forceScrape) {
          setScraping(true);
          try {
            const s = await scrapeLibrary(provider, false);
            if (mine === seq.current) {
              setNote(
                `刮削 ${s.matched} 部` +
                  (s.unmatched.length ? `，未匹配 ${s.unmatched.length}` : "") +
                  (s.seasonsFetched ? `，拉取 ${s.seasonsFetched} 部季集` : ""),
              );
            }
          } finally {
            if (mine === seq.current) setScraping(false);
          }
        }
        const data = await fetchLibrary(provider, rootName);
        if (mine !== seq.current) return;
        setCards(groupTitles(provider, data.items, data.meta));
      } catch (e) {
        if (mine === seq.current) setErr(String(e));
      } finally {
        if (mine === seq.current) setLoading(false);
      }
    },
    [provider, rootName],
  );

  useEffect(() => {
    void load(false);
  }, [load]);

  const items = useMemo<MediaItem[]>(() => (cards ?? []).map(toMediaItem), [cards]);

  // 本地过滤：网盘库条数受扫描预算约束，客户端过滤比往返后端快得多
  const shown = useMemo(() => {
    const key = q.trim().toLowerCase();
    if (!key) return items;
    // 年份从 release_date 前 4 位取（MediaItem 没有 year 字段）
    return items.filter(
      (it) =>
        it.title.toLowerCase().includes(key) ||
        String(it.release_date ?? "").slice(0, 4).includes(key),
    );
  }, [items, q]);

  return (
    <main className="content lib-root">
      <div className="page-head">
        <button className="back" onClick={onBack}>
          ‹
        </button>
        <h3>{label}</h3>
        <span className="muted">{shown.length} 部</span>
        <button
          className="lib-retry"
          style={{ marginLeft: "auto" }}
          disabled={loading || scraping}
          onClick={() => void load(true)}
          title="重新扫描索引并刮削缺失的元数据"
        >
          {scraping ? "刮削中…" : "刷新元数据"}
        </button>
      </div>
      <div className="libf-bar">
        <input
          className="set-input"
          style={{ maxWidth: 260 }}
          placeholder="搜索本盘标题或年份"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
      </div>
      {note && <div className="muted" style={{ padding: "0 0 8px" }}>{note}</div>}
      {err && (
        <div className="err">
          <span>{err}</span>
          {!loading && (
            <button className="lib-retry" onClick={() => void load(false)}>
              重试
            </button>
          )}
        </div>
      )}
      {loading && <div className="empty">加载中…</div>}
      {!loading && !err && (
        <div className="grid">
          {shown.map((it) => (
            <PosterCard key={it.guid} item={it} onOpen={onOpenItem} showMeta />
          ))}
        </div>
      )}
      {!loading && !err && shown.length === 0 && (
        <div className="empty">
          {q.trim() ? "没有匹配的标题" : "这个盘还没有入库 —— 在网盘页进到媒体目录点「加入媒体库」"}
        </div>
      )}
    </main>
  );
}

/** [lc-2577] 网盘「剧」的季集选择：详情页在点播放前先用它选集。
 *
 *  为什么单独一个组件：`DetailView` 是飞牛专用的（guid → get_item_detail），
 *  塞进去会打乱它 2000+ 行的既有分支；这里独立成一个小面板，
 *  由 App 的网盘详情分支直接渲染。 */
export function CloudEpisodePicker({
  meta,
  files,
  onPlay,
}: {
  /** TMDB 季集元数据（可能为 null —— 未刮削时只按文件名集号显示） */
  meta: CloudMeta | null;
  files: CloudLibItem[];
  onPlay: (file: CloudLibItem) => void;
}) {
  const [season, setSeason] = useState<number>(() => files[0]?.season || 1);
  const seasonNumbers = useMemo(() => {
    const s = new Set<number>();
    for (const f of files) s.add(f.season || 1);
    return [...s].sort((a, b) => a - b);
  }, [files]);

  const inSeason = useMemo(
    () => files.filter((f) => (f.season || 1) === season),
    [files, season],
  );

  // TMDB 里这一季的集详情（集名/剧照/简介）；索引里没有的集也要显示为「缺失」占位
  const metaSeason = meta?.seasons?.find((s) => s.seasonNumber === season);

  return (
    <div className="cloud-ep-picker">
      {seasonNumbers.length > 1 && (
        <div className="libf-bar">
          {seasonNumbers.map((sn) => (
            <button
              key={sn}
              type="button"
              className={`libf-chip${sn === season ? " on" : ""}`}
              onClick={() => setSeason(sn)}
            >
              第 {sn} 季
            </button>
          ))}
        </div>
      )}
      <div className="cloud-ep-grid">
        {inSeason.map((f) => {
          const epMeta = metaSeason?.episodes?.find((e) => e.episodeNumber === (f.episode || 1));
          return (
            <button
              key={f.fileId}
              type="button"
              className="cloud-ep"
              onClick={() => onPlay(f)}
              title={f.name}
            >
              <span className="cloud-ep-no">{f.episode || 1}</span>
              <span className="cloud-ep-name">
                {epMeta?.name || f.epTitle || `第 ${f.episode || 1} 集`}
              </span>
            </button>
          );
        })}
      </div>
      {inSeason.length === 0 && <div className="empty">这一季没有文件</div>}
      {metaSeason && metaSeason.episodes.length > inSeason.length && (
        <div className="muted" style={{ padding: "8px 0" }}>
          TMDB 记录 {metaSeason.episodes.length} 集，本盘有 {inSeason.length} 集
        </div>
      )}
    </div>
  );
}
