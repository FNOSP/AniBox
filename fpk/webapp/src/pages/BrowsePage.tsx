// pages/BrowsePage.tsx —— 收藏页（FavPage）与分类浏览页（CatPage）。
// 数据面：收藏 = POST favorite/list {page}（飞牛半边，形状同 item/list）；
// 分类 = item/list {tags:{type:[...]}}（get_items_global 语义，Sidebar SIDEBAR_CATS 的 types）。
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { useRefresh } from "../hooks/useRefresh";
import { PosterCard } from "../components/common/PosterCard";
import { subscribeFavoriteChange } from "../lib/favorites";
import type { MediaItem } from "../types";

function PosterGrid({ items, onOpenItem }: { items: any[]; onOpenItem: (it: MediaItem) => void }) {
  return (
    <div className="grid browse-wall">
      {items.map((it) => (
        <PosterCard key={it.guid} item={it} showMeta onOpen={(x) => onOpenItem(x as any)} />
      ))}
    </div>
  );
}

function loadMoreGuard(loaded: number, total: number | undefined, pageSize: number): boolean {
  if (total && total > 0 && loaded >= total) return false;
  return loaded % pageSize === 0;
}

/** 收藏页：POST favorite/list（lib.rs get_favorites 的飞牛半边；形状 {total, list} 同 item/list）。 */
export function FavPage({
  reportErr,
  onOpenItem,
  onBack,
}: {
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (it: MediaItem) => void;
  onBack: () => void;
}) {
  const [items, setItems] = useState<any[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [page, setPage] = useState(1);
  const seq = useRef(0);
  const PAGE = 60;

  const load = useCallback(
    async (pg: number) => {
      const s = ++seq.current;
      setLoading(true);
      try {
        const v = await invoke<any>("get_favorites_list", { page: pg });
        const d = v?.data ?? v;
        const rawList = Array.isArray(d?.list) ? d.list : (Array.isArray(d) ? d : []);
        const list = rawList.map((it: any) =>
          it && typeof it === "object" ? { ...it, is_favorite: 1 } : it,
        );
        if (s !== seq.current) return;
        setItems((prev) => (pg === 1 ? list : [...prev, ...list]));
        setTotal(typeof d?.total === "number" ? d.total : 0);
        setPage(pg);
      } catch (e) {
        if (s === seq.current) reportErr(e, "加载收藏失败");
      } finally {
        if (s === seq.current) setLoading(false);
      }
    },
    [reportErr],
  );

  useEffect(() => {
    void load(1);
  }, [load]);

  // 取消收藏后立刻从收藏页移出该条目
  useEffect(() => {
    return subscribeFavoriteChange((guid, favorited) => {
      if (!favorited) {
        setItems((prev) => prev.filter((it) => it?.guid !== guid));
        setTotal((t) => Math.max(0, t - 1));
      }
    });
  }, []);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    reportBusy("fav", true);
    void load(1).finally(() => reportBusy("fav", false));
  }, [refreshTick, load, reportBusy]);

  return (
    <main className="content browse-page">
      <div className="browse-head">
        <button type="button" className="browse-back" onClick={onBack}>
          ‹ 返回
        </button>
        <h2>收藏</h2>
        <span className="muted">{total > 0 ? `${total} 部` : ""}</span>
      </div>
      {loading && items.length === 0 ? (
        <div className="page-empty">加载中…</div>
      ) : items.length === 0 ? (
        <div className="page-empty">还没有收藏的影片</div>
      ) : (
        <>
          <PosterGrid items={items} onOpenItem={onOpenItem} />
          {loadMoreGuard(items.length, total, PAGE) && items.length < total && (
            <div className="browse-more">
              <button type="button" className="browse-more-btn" onClick={() => void load(page + 1)}>
                加载更多
              </button>
            </div>
          )}
        </>
      )}
    </main>
  );
}

/** 分类浏览页：item/list 按 tags.type 过滤（Sidebar SIDEBAR_CATS 的 types）。 */
export function CatPage({
  cat,
  reportErr,
  onOpenItem,
  onBack,
}: {
  cat: { key: string; types: string[] };
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (it: MediaItem) => void;
  onBack: () => void;
}) {
  const [items, setItems] = useState<any[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(true);
  const [page, setPage] = useState(1);
  const seq = useRef(0);
  const PAGE = 60;

  const load = useCallback(
    async (pg: number) => {
      const s = ++seq.current;
      setLoading(true);
      try {
        const body = {
          tags: { type: cat.types },
          sort_type: "DESC",
          sort_column: "create_time",
          exclude_grouped_video: 1,
          page: pg,
          page_size: PAGE,
        };
        const v = await invoke<any>("get_items_global", { typeFilter: cat.types, page: pg, pageSize: PAGE, sortColumn: "create_time", sortType: "DESC", filters: null, body });
        const d = v?.data ?? v;
        const rawList = Array.isArray(d?.list) ? d.list : (Array.isArray(d) ? d : []);
        const list = rawList.map((it: any) =>
          it && typeof it === "object" ? { ...it, is_favorite: 1 } : it,
        );
        if (s !== seq.current) return;
        setItems((prev) => (pg === 1 ? list : [...prev, ...list]));
        setTotal(typeof d?.total === "number" ? d.total : 0);
        setPage(pg);
      } catch (e) {
        if (s === seq.current) reportErr(e, "加载分类失败");
      } finally {
        if (s === seq.current) setLoading(false);
      }
    },
    [cat.types, reportErr],
  );

  useEffect(() => {
    setItems([]);
    void load(1);
  }, [load]);

  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);
  useEffect(() => {
    if (refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    reportBusy("cat", true);
    void load(1).finally(() => reportBusy("cat", false));
  }, [refreshTick, load, reportBusy]);

  return (
    <main className="content browse-page">
      <div className="browse-head">
        <button type="button" className="browse-back" onClick={onBack}>
          ‹ 返回
        </button>
        <h2>{cat.key}</h2>
        <span className="muted">{total > 0 ? `${total} 部` : ""}</span>
      </div>
      {loading && items.length === 0 ? (
        <div className="page-empty">加载中…</div>
      ) : items.length === 0 ? (
        <div className="page-empty">该分类下暂无条目</div>
      ) : (
        <>
          <PosterGrid items={items} onOpenItem={onOpenItem} />
          {loadMoreGuard(items.length, total, PAGE) && items.length < total && (
            <div className="browse-more">
              <button type="button" className="browse-more-btn" onClick={() => void load(page + 1)}>
                加载更多
              </button>
            </div>
          )}
        </>
      )}
    </main>
  );
}
