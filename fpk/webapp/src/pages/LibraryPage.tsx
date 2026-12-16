// pages/LibraryPage.tsx —— 媒体库页容器（页面域）。
// 目标库从 location.hash（#lib/<guid>）读取（壳层 openLib 写入）。
// 数据编排照桌面 LibView 的 props 面：库内条目分页 / 筛选 / 排序 / 文件夹钻取。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "../platform";
import { LibView } from "../components/library/LibView";
import type { DeleteMediaTarget } from "../components/common/DeleteMediaModal";
import { fetchLibPage } from "../lib/api";
import type { Lib, MediaItem, PersonTarget, PlayTarget } from "../types";

export function LibraryPage({
  libs,
  reportErr,
  onOpenItem,
  onPlay,
  onOpenPerson,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
}: {
  libs: Lib[];
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (item: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenPerson: (t: PersonTarget) => void;
  onMatchMeta?: (item: MediaItem) => void;
  onUnscrapMeta?: (item: MediaItem) => void;
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
}) {
  const targetGuid = useMemo(() => {
    const m = /^#lib\/(.+)$/.exec(location.hash);
    return m ? m[1] : libs[0]?.guid ?? "";
  }, [libs]);

  const activeLib = libs.find((l) => l.guid === targetGuid) ?? libs[0] ?? null;
  const [items, setItems] = useState<MediaItem[]>([]);
  const [total, setTotal] = useState(0);
  const [loading, setLoading] = useState(false);
  const [pageNo, setPageNo] = useState(1);
  const [filters, setFilters] = useState<Record<string, unknown> | null>(null);
  const [sortColumn, setSortColumn] = useState<string | null>(null);
  const [sortType, setSortType] = useState<string | null>(null);
  const loadSeq = useRef(0);

  const loadPage = useCallback(
    async (page: number) => {
      if (!activeLib) return;
      const seq = ++loadSeq.current;
      setLoading(true);
      try {
        const { list, total: t } = await fetchLibPage(
          activeLib.guid,
          null,
          page,
          filters,
          sortColumn,
          sortType,
        );
        if (seq !== loadSeq.current) return; // 过期响应丢弃
        setItems((prev) => (page === 1 ? list : [...prev, ...list]));
        setTotal(t);
        setPageNo(page);
      } catch (e) {
        reportErr(e, "加载库条目失败");
      } finally {
        if (seq === loadSeq.current) setLoading(false);
      }
    },
    [activeLib, filters, sortColumn, sortType, reportErr],
  );

  useEffect(() => {
    if (!activeLib) return;
    setItems([]);
    setTotal(0);
    setPageNo(1);
    void loadPage(1);
  }, [activeLib?.guid]); // eslint-disable-line react-hooks/exhaustive-deps

  if (!activeLib) {
    return <div className="page-empty">没有可浏览的媒体库</div>;
  }

  return (
    <LibView
      lib={activeLib}
      onBackHome={() => {
        location.hash = "#home";
      }}
      onOpenItem={onOpenItem as any}
      onMatchMeta={onMatchMeta}
      onUnscrapMeta={onUnscrapMeta}
      onEditMeta={onEditMeta}
      onRefreshMeta={onRefreshMeta}
      onDeleteMedia={onDeleteMedia}
    />
  );
}
