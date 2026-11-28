// pages/SearchPage.tsx —— 全局搜索页容器（桌面 SearchLauncher 的页面化）。
// 飞牛全局聚合搜索（GET search/list?q=）→ 前端按 category 过滤（上游无分类参数）。
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { searchItems } from "../lib/api";
import { PosterCard } from "../components/common/PosterCard";
import type { MediaItem } from "../types";

const CATEGORIES = ["全部", "Movie", "TV", "Episode", "Season", "Person"] as const;
const CATEGORY_LABELS: Record<string, string> = {
  全部: "全部",
  Movie: "电影",
  TV: "剧集",
  Episode: "单集",
  Season: "季",
  Person: "人物",
};

export function SearchPage({
  reportErr,
  onOpenItem,
  onClose,
}: {
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (it: any) => void;
  onClose: () => void;
}) {
  const [query, setQuery] = useState("");
  const [category, setCategory] = useState<string>("全部");
  const [results, setResults] = useState<any[]>([]);
  const [searching, setSearching] = useState(false);
  const seq = useRef(0);

  const run = useCallback(async (q: string) => {
    const s = ++seq.current;
    setSearching(true);
    try {
      const r = await searchItems(q);
      if (s !== seq.current) return;
      setResults(Array.isArray(r?.list) ? r.list : []);
    } catch (e) {
      if (s === seq.current) reportErr(e, "搜索失败");
    } finally {
      if (s === seq.current) setSearching(false);
    }
  }, [reportErr]);

  useEffect(() => {
    const t = window.setTimeout(() => {
      const q = query.trim();
      if (q) void run(q);
      else setResults([]);
    }, 300);
    return () => window.clearTimeout(t);
  }, [query, run]);

  const shown = results.filter((it) => {
    if (category === "全部") return true;
    return String(it?.type ?? "") === category;
  });

  return (
    <div className="search-page">
      <div className="search-bar">
        <input
          autoFocus
          type="text"
          className="search-input"
          placeholder="搜索标题、人物…"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          onKeyDown={(e) => e.key === "Escape" && onClose()}
        />
        <button type="button" className="search-close" onClick={onClose}>
          关闭
        </button>
      </div>
      <div className="search-cats">
        {CATEGORIES.map((c) => (
          <button
            key={c}
            type="button"
            className={`search-cat${category === c ? " on" : ""}`}
            onClick={() => setCategory(c)}
          >
            {CATEGORY_LABELS[c] ?? c}
          </button>
        ))}
      </div>
      <div className="search-results">
        {searching && <div className="page-empty">搜索中…</div>}
        {!searching && query && shown.length === 0 && <div className="page-empty">没有匹配的结果</div>}
        <div className="poster-wall">
          {shown.map((it) => (
            <PosterCard key={it.guid} item={it} onOpen={(x) => onOpenItem(x)} />
          ))}
        </div>
      </div>
    </div>
  );
}
