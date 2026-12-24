/* [lc-1577] 发现页左栏 —— 按用户设计稿（`媒体库_动画版.html`）整体重做。
   [lc-2076] 升级为**源切换面板**（文件随之更名 TmdbPane → SourcePane）：顶行三枚源徽标
   （TMDB / IPTV / 短剧）切换左栏内容源；徽标后的概览标题（当季新剧（周三）等）**删除**
   （当前列表是什么由源徽标 + 概览统计说明）。
   结构（lc-2074：概览统计在第三行、视图切换右侧）：
     ① 顶行：源徽标（TMDB / IPTV / 短剧）—— 点击切换源
     ② 次行（仅 TMDB）：主标签（节目/电影）+ 子标签（当季/热门/即将播出）+ 搜索框
     ③ 第三行（仅 TMDB）：排序（按时间/按评分）+ 视图切换（时间线/网格/紧凑列表）+ 概览统计（共 N 部作品 / 平均分 / 最高分 / 更新于）
     ④ 内容区：TMDB 三视图（时间线按月分组、按评分时=排行榜 / 海报网格 / 紧凑列表）；
        IPTV = 真实面板（[lc-2190] 自托管 iPTV（akiralereal/iptv）聚合播放列表，见 IptvPane.tsx）；
        短剧 = 真实面板（[lc-2078] guoapp Go 核心 FFI 接入，见 DuanjuPane.tsx / duanju.rs）。
   TMDB 数据全部真实接 TMDB：`tmdb_discover`（当季/热门/即将播出）+ `tmdb_search`（搜索框）。
   设计稿里的假数据一律不要；颜色一律走主题变量（**不照抄设计稿的白色底/浅灰渐变**，那会破深色主题）。
   类名一律 `dlib-` 前缀（根容器 `dlib`）—— 本项目踩过 `.dmore` 撞名的坑（用户看到莫名的大椭圆）。 */

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  CalendarDays as IcoCalendarL,
  Clapperboard as IcoClapperL,
  Clock as IcoClockL,
  Film as IcoFilmL,
  Flame as IcoFlameL,
  LayoutGrid as IcoGridL,
  LayoutList as IcoListL,
  Rows3 as IcoRowsL,
  Search as IcoSearchL,
  Sparkles as IcoSparklesL,
  Star as IcoStarL,
  TrendingUp as IcoTrendingL,
  Tv as IcoTvL,
  X as IcoXL,
} from "@/components/icons";
import { DState, Dsk, UP_MAX_PAGE } from "./shared";
import { IptvPane } from "./IptvPane";
import { DuanjuPane } from "./DuanjuPane";
import { tmdbImg } from "../../lib/images";
import { readPersist, writePersist } from "../../lib/discoverCache";
import { fetchTraktDiscover } from "../../lib/trakt";
import { ALLOW_THIRD_PARTY_SOURCES } from "../../lib/storeEdition";
import { useRefresh } from "../../hooks/useRefresh";
import { TmdbDiscoverItem } from "../../types";

type MediaKind = "tv" | "movie";
type SubTab = "season" | "popular" | "upcoming";
type TraktMode = "trending" | "popular" | "anticipated";
type ViewMode = "timeline" | "grid" | "list";
type SortMode = "time" | "rating";

/** `tmdb_discover` 的返回（items + 分页/窗口元信息；`changed===false` = 缓存命中/304，**一个 state 都不许碰**） */
type DiscoverResp = {
  items?: TmdbDiscoverItem[];
  total?: number;
  totalPages?: number;
  changed?: boolean;
};

/** `tmdb_search` 的返回（与 discover 同一套 item 形状） */
type SearchResp = {
  items?: TmdbDiscoverItem[];
  total?: number;
  totalPages?: number;
};

const WEEKDAYS_CN = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"];

/** 子标签 → 徽章文案/配色（当季=绿系、热门=主色系、即将播出=橙系） */
const SUB_LABEL: Record<SubTab, string> = { season: "当季", popular: "热门", upcoming: "即将播出" };
const SUB_TONE: Record<SubTab, string> = { season: "airing", popular: "hot", upcoming: "soon" };
const TRAKT_LABEL: Record<TraktMode, string> = { trending: "实时热门", popular: "最受欢迎", anticipated: "最受期待" };
const TRAKT_TONE: Record<TraktMode, string> = { trending: "hot", popular: "airing", anticipated: "soon" };

/** ── [lc-2076] 左栏内容源（顶行徽标切换：TMDB / Trakt / IPTV / 短剧） ── */
type Source = "tmdb" | "trakt" | "iptv" | "duanju";
const SRC_META: Record<Source, { label: string; tone: string }> = {
  tmdb: { label: "TMDB", tone: "tmdb" },
  trakt: { label: "Trakt", tone: "trakt" },
  iptv: { label: "IPTV", tone: "iptv" },
  duanju: { label: "短剧", tone: "duanju" },
};
const AVAILABLE_SOURCES: Source[] = ALLOW_THIRD_PARTY_SOURCES
  ? ["tmdb", "trakt", "iptv", "duanju"]
  : ["tmdb", "trakt"];

/** 「更新于」：形如「周三 下午 9:12」（本机时区、12 小时制；中文上午/下午，非设计稿的 AM/PM） */
function nowLabel(ts: number): string {
  const d = new Date(ts);
  const h = d.getHours();
  const h12 = h % 12 || 12;
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${WEEKDAYS_CN[d.getDay()]} ${h >= 12 ? "下午" : "上午"} ${h12}:${mm}`;
}

/** "YYYY-MM-DD" → {y,m,d}；空/非法日期返回 null（发现页偶有缺日期的条目） */
function parseYmd(s: string): { y: number; m: number; d: number } | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec((s || "").trim());
  if (!m) return null;
  return { y: Number(m[1]), m: Number(m[2]), d: Number(m[3]) };
}

function weekdayOf(s: string): string {
  const p = parseYmd(s);
  if (!p) return "";
  return WEEKDAYS_CN[new Date(p.y, p.m - 1, p.d).getDay()] || "";
}

/** 评分色阶：≥8 绿 / 6–8 黄 / <6 红（与既有 .dsc 同一套口径） */
function scoreClass(r: number): "hi" | "mid" | "lo" {
  return r >= 8 ? "hi" : r >= 6 ? "mid" : "lo";
}

/** 副标题：**真实数据里没有「副标题」字段**（设计稿那条是编的）——
 *  originalTitle 非空且与 title 不同就用它，否则回退「YYYY 年」。 */
function subtitleOf(it: TmdbDiscoverItem): string {
  const o = (it.originalTitle || "").trim();
  if (o && o !== (it.title || "").trim()) return o;
  return it.year ? `${it.year} 年` : "—";
}

/** 原题（**仅在与 title 不同时**返回）：网格卡的「年份 · 原题」用，避免出现「2024 · 2024 年」这种重复 */
function altTitleOf(it: TmdbDiscoverItem): string {
  const o = (it.originalTitle || "").trim();
  return o && o !== (it.title || "").trim() ? o : "";
}

/** 列表去重/React key：tmdbId + 首播日（同一部剧跨页可能出现，日期一起当键更稳） */
function keyOf(it: TmdbDiscoverItem): string {
  return `${it.tmdbId}-${it.date}`;
}

function tipOf(it: TmdbDiscoverItem): string {
  return [it.title, it.date, it.overview].filter(Boolean).join("\n\n");
}

/** 海报块：**缺 poster 一律走占位块（Film 图标），不留破图** */
function DlibPoster({ it, size, cls }: { it: TmdbDiscoverItem; size: string; cls: string }) {
  return (
    <div className={cls}>
      <Dsk cls="dsk-poster" />
      {it.poster ? (
        <img src={tmdbImg(it.poster, size)} alt="" loading="lazy" draggable={false} />
      ) : (
        <span className="dlib-ph" aria-hidden="true">
          <IcoFilmL size={20} strokeWidth={1.7} />
        </span>
      )}
    </div>
  );
}

/** 子标签徽章：文案与配色由当前子标签或 Trakt 模式决定 */
function DlibBadge({ label, tone }: { label: string; tone: string }) {
  return <span className={`dlib-badge dlib-badge-${tone}`}>{label}</span>;
}

/** 时间线行里的横卡：竖版海报 + 标题/徽章 + 副标题 + 题材 + 2 行简介 + 右侧大号评分 */
function TimelineCard({
  it,
  badgeLabel,
  badgeTone,
  onOpen,
}: {
  it: TmdbDiscoverItem;
  badgeLabel: string;
  badgeTone: string;
  onOpen: () => void;
}) {
  const genres = (it.genres || []).slice(0, 4);
  return (
    <div className="dlib-card" title={tipOf(it)} onClick={onOpen}>
      <DlibPoster it={it} size="w185" cls="dlib-poster" />
      <div className="dlib-cinfo">
        <div className="dlib-chead">
          <span className="dlib-ctitle">{it.title}</span>
          <DlibBadge label={badgeLabel} tone={badgeTone} />
        </div>
        <div className="dlib-csub">{subtitleOf(it)}</div>
        {genres.length > 0 && (
          <div className="dlib-genres">
            {genres.map((g) => (
              <span key={g} className="dlib-genre">
                {g}
              </span>
            ))}
          </div>
        )}
        {it.overview ? <div className="dlib-cov">{it.overview}</div> : null}
      </div>
      <div className="dlib-cscore">
        {it.rating > 0 ? (
          <>
            <b className={`dlib-scorenum ${scoreClass(it.rating)}`}>{it.rating.toFixed(1)}</b>
            <span className="dlib-scorelab">评分</span>
          </>
        ) : (
          <span className="dlib-scorelab">暂无评分</span>
        )}
      </div>
    </div>
  );
}

/** 骨架：**按当前视图摆形状**（贴近真实内容，避免加载完跳动） */
function DlibSkeleton({ view }: { view: ViewMode }) {
  if (view === "grid") {
    return (
      <div className="dlib-skgrid">
        {[0, 1, 2, 3, 4, 5].map((i) => (
          <div key={i} className="dlib-skg">
            <div className="dlib-skgp">
              <Dsk cls="dsk-poster" />
            </div>
            <div className="dlib-sklines">
              <Dsk cls="dsk-line" />
              <Dsk cls="dsk-line short" />
            </div>
          </div>
        ))}
      </div>
    );
  }
  if (view === "list") {
    return (
      <div className="dlib-sklist">
        {[0, 1, 2, 3, 4].map((i) => (
          <div key={i} className="dlib-skl">
            <div className="dlib-sklp">
              <Dsk cls="dsk-poster" />
            </div>
            <div className="dlib-sklines">
              <Dsk cls="dsk-line" />
              <Dsk cls="dsk-line short" />
            </div>
          </div>
        ))}
      </div>
    );
  }
  return (
    <div className="dlib-sktl">
      {[0, 1, 2, 3].map((i) => (
        <div key={i} className="dlib-skrow">
          <div className="dlib-skdate">
            <Dsk cls="dsk-line" />
          </div>
          <div className="dlib-skdot" />
          <div className="dlib-skcard">
            <div className="dlib-skp">
              <Dsk cls="dsk-poster" />
            </div>
            <div className="dlib-sklines">
              <Dsk cls="dsk-line" />
              <Dsk cls="dsk-line short" />
              <Dsk cls="dsk-line" />
            </div>
          </div>
        </div>
      ))}
    </div>
  );
}

/** 左栏（源切换：TMDB / IPTV / 短剧）。`active` = 首次激活闸门（懒加载）。
    导出名由 TmdbPane 改为 SourcePane（lc-2076，DiscoverView 同步更新）。 */
export function SourcePane({
  active,
  onOpenDetail,
}: {
  active: boolean;
  /** [lc-1444] 点条目 → 直接进主详情页（复用 DetailView；父级合成 MediaItem） */
  onOpenDetail: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
}) {
  const [src, setSrc] = useState<Source>("tmdb"); // 当前内容源（顶行徽标）
  const [mediaType, setMediaType] = useState<MediaKind>("tv");
  const [subTab, setSubTab] = useState<SubTab>("season");
  const [traktMode, setTraktMode] = useState<TraktMode>("trending");
  const [view, setView] = useState<ViewMode>("timeline");
  const [sort, setSort] = useState<SortMode>("time");

  // ── 当前子标签的列表（当季/热门/即将播出共用一份；切标签即清空重取） ──
  const [items, setItems] = useState<TmdbDiscoverItem[]>([]);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [page, setPage] = useState(1); // 「即将播出」已载入页数（1..UP_MAX_PAGE）
  const [total, setTotal] = useState(0); // 上游总条数（0 = 未知）
  const [totalPages, setTotalPages] = useState(0);
  const [moreBusy, setMoreBusy] = useState(false);
  const [moreErr, setMoreErr] = useState(""); // 追加页失败：只提示，不动已显示的列表

  // ── Trakt 公开发现列表（仅需 Client ID） ──
  const [tItems, setTItems] = useState<TmdbDiscoverItem[]>([]);
  const [tBusy, setTBusy] = useState(false);
  const [tErr, setTErr] = useState("");
  const [tNonce, setTNonce] = useState(0);
  const tForceRef = useRef(false);

  // ── 搜索（回车触发；结果与标签列表共用同一套三视图） ──
  const [query, setQuery] = useState("");
  const [searchTerm, setSearchTerm] = useState("");
  const [sItems, setSItems] = useState<TmdbDiscoverItem[]>([]);
  const [sBusy, setSBusy] = useState(false);
  const [sErr, setSErr] = useState("");

  const [now, setNow] = useState(() => Date.now()); // 「更新于」每分钟刷新一次
  const [nonce, setNonce] = useState(0); // 失败重试触发器（force + noEtag：强制全量）

  // 失败重试与"到期探测"走**不同**的 force 语义：重试 = force + noEtag（强制全量，别拿坏缓存反复撞）
  const retryRef = useRef(false);
  const hardRetry = useCallback(() => {
    retryRef.current = true;
    setNonce((n) => n + 1);
  }, []);

  /* ── [lc-1640] 顶栏 ⟳ 的「软强制刷新」：force=true 跳过本地 TTL、**仍带 If-None-Match**
     （"检测新增"口径，见 tmdb_discover 注释）——与 hardRetry 的 force+noEtag（全量重拉）刻意分开。
     refreshingRef 标记"本次取数由顶栏 ⟳ 触发"，用于给顶栏 spinning 收尾（普通进页面/切标签不上报）。 */
  const { tick: refreshTick, reportBusy } = useRefresh();
  const softForceRef = useRef(false);
  const refreshingRef = useRef(false);
  const lastRefreshTick = useRef(refreshTick);

  // changed=false（缓存命中/304/内容未变）时**不碰 UI**：用 ref 记"已经渲染过哪一份数据"
  const appliedKeyRef = useRef("");
  const keyRef = useRef(""); // 当前列表对应的 (mediaType|subTab)
  const itemsRef = useRef<TmdbDiscoverItem[]>([]);
  useEffect(() => {
    itemsRef.current = items;
  }, [items]);

  // 「更新于」：每分钟重算一次（只影响栏头文本，内容区不重挂 ⇒ 不重播入场动画）
  useEffect(() => {
    const t = window.setInterval(() => setNow(Date.now()), 60_000);
    return () => window.clearInterval(t);
  }, []);

  // 取数：当季/热门各 1 页；即将播出先取第 1 页（3 天本地持久化快照，未满 3 天零请求直出）
  useEffect(() => {
    if (!active || src !== "tmdb") return;
    const key = `${mediaType}|${subTab}`;
    const cacheKey = `classic.tmdb.${mediaType}.${subTab}`;
    const switched = keyRef.current !== key;
    keyRef.current = key;
    const hard = retryRef.current;
    retryRef.current = false;
    const soft = softForceRef.current;
    softForceRef.current = false;

    if (!hard && !soft) {
      const snap = readPersist<{ items: TmdbDiscoverItem[]; total: number; totalPages: number }>(cacheKey);
      if (snap.fresh && snap.data && snap.data.items.length > 0) {
        appliedKeyRef.current = key;
        setItems(snap.data.items);
        setTotal(snap.data.total);
        setTotalPages(snap.data.totalPages);
        setPage(1);
        setErr("");
        setMoreErr("");
        return;
      }
    }

    if (switched) {
      setItems([]);
      setPage(1);
      setTotal(0);
      setTotalPages(0);
      setMoreErr("");
    }
    let alive = true;
    setBusy(true);
    setErr("");
    invoke<DiscoverResp>("tmdb_discover", {
      arg: { mode: subTab, mediaType, season: "current", page: 1, force: hard || soft, noEtag: hard },
    })
      .then((d) => {
        if (!alive) return;
        if (d?.changed === false && appliedKeyRef.current === key && itemsRef.current.length) return;
        const nextItems = Array.isArray(d?.items) ? d.items : [];
        const nextTotal = typeof d?.total === "number" ? d.total : 0;
        const nextPages = typeof d?.totalPages === "number" ? d.totalPages : 0;
        appliedKeyRef.current = key;
        setItems(nextItems);
        setTotal(nextTotal);
        setTotalPages(nextPages);
        setPage(1);
        if (nextItems.length > 0) {
          writePersist(cacheKey, { items: nextItems, total: nextTotal, totalPages: nextPages });
        }
      })
      .catch((e) => {
        if (alive) setErr(String(e));
      })
      .finally(() => {
        if (alive) setBusy(false);
        if (refreshingRef.current) {
          refreshingRef.current = false;
          reportBusy("tmdb", false);
        }
      });
    return () => {
      alive = false;
    };
  }, [active, src, mediaType, subTab, nonce, reportBusy]);

  // Trakt 公开发现取数（3 天本地持久化，未满 3 天零请求直出）
  const traktKeyRef = useRef("");
  useEffect(() => {
    if (!active || src !== "trakt") return;
    const key = `${mediaType}|${traktMode}`;
    const cacheKey = `classic.trakt.${mediaType}.${traktMode}`;
    const force = tForceRef.current;
    tForceRef.current = false;

    if (!force) {
      const snap = readPersist<TmdbDiscoverItem[]>(cacheKey);
      if (snap.fresh && snap.data && snap.data.length > 0) {
        traktKeyRef.current = key;
        setTItems(snap.data);
        setTErr("");
        return;
      }
    }

    if (traktKeyRef.current !== key) {
      traktKeyRef.current = key;
      setTItems([]);
    }
    let alive = true;
    setTBusy(true);
    setTErr("");
    fetchTraktDiscover({ mediaType, mode: traktMode, page: 1, force })
      .then((d) => {
        if (!alive) return;
        if (d?.changed === false && tItems.length > 0 && traktKeyRef.current === key) return;
        const nextItems = Array.isArray(d?.items) ? d.items : [];
        setTItems(nextItems);
        if (nextItems.length > 0) writePersist(cacheKey, nextItems);
      })
      .catch((e) => {
        if (alive) setTErr(String(e));
      })
      .finally(() => {
        if (alive) setTBusy(false);
        if (refreshingRef.current) {
          refreshingRef.current = false;
          reportBusy("tmdb", false);
        }
      });
    return () => {
      alive = false;
    };
  }, [active, src, mediaType, traktMode, tNonce, reportBusy]);

  const upLastPage = Math.min(totalPages > 0 ? totalPages : UP_MAX_PAGE, UP_MAX_PAGE);
  const moreAvail =
    subTab === "upcoming" &&
    !searchTerm &&
    items.length > 0 &&
    page < upLastPage &&
    (total === 0 || items.length < total);

  // 「加载更多」：**只追加**、不重置已显示内容（先出列表，追加失败只在尾部提示）
  async function loadMore() {
    if (moreBusy) return;
    const next = page + 1;
    setMoreBusy(true);
    setMoreErr("");
    try {
      const d = await invoke<DiscoverResp>("tmdb_discover", {
        arg: { mode: "upcoming", mediaType, page: next, force: false },
      });
      const more = Array.isArray(d?.items) ? d.items : [];
      setItems((prev) => {
        const seen = new Set(prev.map(keyOf));
        return [...prev, ...more.filter((x) => !seen.has(keyOf(x)))];
      });
      setPage(next);
      if (typeof d?.total === "number" && d.total > 0) setTotal(d.total);
      if (typeof d?.totalPages === "number" && d.totalPages > 0) setTotalPages(d.totalPages);
    } catch (e) {
      setMoreErr(String(e));
    } finally {
      setMoreBusy(false);
    }
  }

  // ── 搜索 ──
  // [lc-2200] 搜索框本体 ref：胶囊任意位置（放大镜 / 留白）点击都聚焦到输入框
  const searchInRef = useRef<HTMLInputElement | null>(null);
  const searchSeqRef = useRef(0); // 竞态护栏：只认最后一次搜索的响应
  const doSearch = useCallback((q: string, mt: MediaKind) => {
    const term = q.trim();
    const seq = ++searchSeqRef.current;
    if (!term) {
      setSearchTerm("");
      setSItems([]);
      setSErr("");
      setSBusy(false);
      return;
    }
    setSearchTerm(term);
    setSItems([]);
    setSErr("");
    setSBusy(true);
    invoke<SearchResp>("tmdb_search", { arg: { query: term, mediaType: mt, page: 1 } })
      .then((d) => {
        if (seq !== searchSeqRef.current) return;
        setSItems(Array.isArray(d?.items) ? d.items : []);
      })
      .catch((e) => {
        if (seq !== searchSeqRef.current) return;
        setSErr(String(e));
      })
      .finally(() => {
        if (seq === searchSeqRef.current) setSBusy(false);
        // [lc-1640] 顶栏 ⟳ 在搜索态下重跑搜索 → 这里给顶栏 spinning 收尾。
        if (refreshingRef.current) {
          refreshingRef.current = false;
          reportBusy("tmdb", false);
        }
      });
  }, [reportBusy]);

  const clearSearch = useCallback(() => {
    searchSeqRef.current++; // 作废在途响应
    setQuery("");
    setSearchTerm("");
    setSItems([]);
    setSErr("");
    setSBusy(false);
  }, []);

  // [lc-1640] 顶栏 ⟳ 消费：force 重取当前列表（软强制，仍带条件头）。
  //   仅在本栏激活时响应（tick 在 lib/history/detail 页也会自增，本栏常驻挂载，必须靠 active 闸门挡掉）。
  //   搜索态：重跑搜索；否则 bump nonce 让主取数 effect 带 softForce 重取（「即将播出」会回到第 1 页，与切标签同口径）。
  useEffect(() => {
    if (!active || refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    refreshingRef.current = true;
    reportBusy("tmdb", true);
    if (src === "trakt") {
      tForceRef.current = true;
      setTNonce((n) => n + 1);
      return;
    }
    if (searchTerm) {
      doSearch(searchTerm, mediaType);
      return;
    }
    softForceRef.current = true;
    setNonce((n) => n + 1);
  }, [active, src, refreshTick, searchTerm, mediaType, doSearch, reportBusy]);

  // 切主标签：子标签重置为「当季」+ 退出搜索（搜索用的是**主标签的 mediaType**）
  function pickMedia(mt: MediaKind) {
    if (mt === mediaType) return;
    setMediaType(mt);
    setSubTab("season");
    clearSearch();
  }
  // 切子标签：退出搜索，回到该标签自己的列表
  function pickSub(s: SubTab) {
    if (s === subTab) return;
    setSubTab(s);
    clearSearch();
  }

  const isTrakt = src === "trakt";
  const searching = !isTrakt && searchTerm !== "";
  const list = isTrakt ? tItems : searching ? sItems : items;
  const badgeLabel = isTrakt ? TRAKT_LABEL[traktMode] : SUB_LABEL[subTab];
  const badgeTone = isTrakt ? TRAKT_TONE[traktMode] : SUB_TONE[subTab];

  // 概览数字按**当前显示的列表**实时算（搜索时按搜索结果算）；rating=0 视为「无评分」，不参与均值（否则会把均分拉低到失真）
  const rated = list.filter((x) => x.rating > 0);
  const avg = rated.length ? rated.reduce((s, x) => s + x.rating, 0) / rated.length : 0;
  const max = rated.length ? Math.max(...rated.map((x) => x.rating)) : 0;

  const sorted = useMemo(() => {
    const arr = list.slice();
    if (sort === "rating") arr.sort((a, b) => b.rating - a.rating || a.tmdbId - b.tmdbId);
    else arr.sort((a, b) => (b.date || "").localeCompare(a.date || "") || a.tmdbId - b.tmdbId);
    return arr;
  }, [list, sort]);

  // 时间线（按时间）：按 `YYYY-MM` 分月分组（组头 = 「YYYY 年 M 月」+ N 部作品）
  const groups = useMemo(() => {
    if (sort !== "time") return null;
    const out: { key: string; label: string; rows: TmdbDiscoverItem[] }[] = [];
    const at = new Map<string, number>();
    for (const it of sorted) {
      const p = parseYmd(it.date);
      const k = p ? `${p.y}-${String(p.m).padStart(2, "0")}` : "__none__";
      let i = at.get(k);
      if (i === undefined) {
        i = out.length;
        at.set(k, i);
        out.push({ key: k, label: p ? `${p.y} 年 ${p.m} 月` : "日期待定", rows: [] });
      }
      out[i].rows.push(it);
    }
    return out;
  }, [sorted, sort]);

  const loadingNow = isTrakt
    ? tBusy && tItems.length === 0
    : searching
      ? sBusy && sItems.length === 0
      : busy && items.length === 0;
  const errNow = isTrakt ? (tItems.length ? "" : tErr) : searching ? sErr : items.length ? "" : err;
  // 内容切换（标签/视图/排序/搜索词）时换 key ⇒ 重新挂载 ⇒ 条目依次入场（不靠每次 render 乱触发）
  const contentKey = `${src}|${mediaType}|${isTrakt ? traktMode : subTab}|${view}|${sort}|${searchTerm}`;
  const retryNow = isTrakt
    ? () => {
        tForceRef.current = true;
        setTNonce((n) => n + 1);
      }
    : searching
      ? () => doSearch(searchTerm, mediaType)
      : hardRetry;

  function renderTimeline() {
    if (sort === "rating") {
      // 按评分 = 「评分排行榜」：行首 #1/#2/#3…（前三名配色不同），**不再按月分组**
      return (
        <div className="dlib-tl">
          <div className="dlib-grp">
            <div className="dlib-ghd">
              <span className="dlib-gpill">
                <IcoStarL size={13} strokeWidth={2.2} />
                评分排行榜
              </span>
              <span className="dlib-gcnt">共 {sorted.length} 部作品</span>
            </div>
            <div className="dlib-rows">
              <span className="dlib-line" aria-hidden="true" />
              {sorted.map((it, i) => (
                <div
                  key={keyOf(it)}
                  className={`dlib-row${i < 3 ? ` rm${i + 1}` : ""}`}
                  style={{ animationDelay: `${Math.min(i, 8) * 0.04}s` }}
                >
                  <div className={`dlib-rank r${i + 1}`}>{`#${i + 1}`}</div>
                  <div className="dlib-dotcol">
                    <span className="dlib-dot" />
                  </div>
                  <TimelineCard
                    it={it}
                    badgeLabel={badgeLabel}
                    badgeTone={badgeTone}
                    onOpen={() => onOpenDetail(it, mediaType)}
                  />
                </div>
              ))}
            </div>
          </div>
        </div>
      );
    }
    return (
      <div className="dlib-tl">
        {(groups ?? []).map((g, gi) => (
          <div key={g.key} className="dlib-grp" style={{ animationDelay: `${Math.min(gi, 6) * 0.04}s` }}>
            <div className="dlib-ghd">
              <span className="dlib-gpill">
                <IcoCalendarL size={13} strokeWidth={2.2} />
                {g.label}
              </span>
              <span className="dlib-gcnt">{g.rows.length} 部作品</span>
            </div>
            <div className="dlib-rows">
              <span className="dlib-line" aria-hidden="true" />
              {g.rows.map((it, i) => {
                const p = parseYmd(it.date);
                return (
                  <div key={keyOf(it)} className="dlib-row" style={{ animationDelay: `${Math.min(i, 8) * 0.04}s` }}>
                    <div className="dlib-date">
                      <span className="dlib-day">{p ? p.d : "—"}</span>
                      <span className="dlib-wd">{p ? weekdayOf(it.date) : ""}</span>
                    </div>
                    <div className="dlib-dotcol">
                      <span className="dlib-dot" />
                    </div>
                    <TimelineCard
                    it={it}
                    badgeLabel={badgeLabel}
                    badgeTone={badgeTone}
                    onOpen={() => onOpenDetail(it, mediaType)}
                  />
                  </div>
                );
              })}
            </div>
          </div>
        ))}
      </div>
    );
  }

  function renderGrid() {
    return (
      <div className="dlib-gv">
        {sorted.map((it, i) => {
          const meta = [it.year, altTitleOf(it)].filter(Boolean).join(" · ");
          const genres = (it.genres || []).slice(0, 2);
          return (
            <div
              key={keyOf(it)}
              className="dlib-gcard"
              title={tipOf(it)}
              onClick={() => onOpenDetail(it, mediaType)}
              style={{ animationDelay: `${Math.min(i, 11) * 0.03}s` }}
            >
              <div className="dlib-gposter">
                <Dsk cls="dsk-poster" />
                {it.poster ? (
                  <img src={tmdbImg(it.poster, "w342")} alt="" loading="lazy" draggable={false} />
                ) : (
                  <span className="dlib-ph" aria-hidden="true">
                    <IcoFilmL size={20} strokeWidth={1.7} />
                  </span>
                )}
                <DlibBadge label={badgeLabel} tone={badgeTone} />
                {it.rating > 0 && (
                  <span className={`dlib-gscore ${scoreClass(it.rating)}`}>
                    <IcoStarL size={10} strokeWidth={2} className="rating-ico fill" />
                    {it.rating.toFixed(1)}
                  </span>
                )}
              </div>
              <div className="dlib-ginfo">
                <div className="dlib-gtitle">{it.title}</div>
                {meta ? <div className="dlib-gmeta">{meta}</div> : null}
                {genres.length > 0 && (
                  <div className="dlib-genres">
                    {genres.map((g) => (
                      <span key={g} className="dlib-genre">
                        {g}
                      </span>
                    ))}
                  </div>
                )}
              </div>
            </div>
          );
        })}
      </div>
    );
  }

  function renderList() {
    return (
      <div className="dlib-lv">
        {sorted.map((it, i) => {
          const meta = [it.year, (it.genres || []).slice(0, 3).join(" / ")].filter(Boolean).join(" · ");
          return (
            <div
              key={keyOf(it)}
              className="dlib-lrow"
              title={tipOf(it)}
              onClick={() => onOpenDetail(it, mediaType)}
              style={{ animationDelay: `${Math.min(i, 9) * 0.035}s` }}
            >
              <DlibPoster it={it} size="w185" cls="dlib-lposter" />
              <div className="dlib-linfo">
                <div className="dlib-lhead">
                  <span className="dlib-ltitle">{it.title}</span>
                  <DlibBadge label={badgeLabel} tone={badgeTone} />
                </div>
                <div className="dlib-lsub">{subtitleOf(it)}</div>
                {meta ? <div className="dlib-lmeta">{meta}</div> : null}
              </div>
              <div className={`dlib-lscore ${it.rating > 0 ? scoreClass(it.rating) : ""}`}>
                {it.rating > 0 ? it.rating.toFixed(1) : "—"}
              </div>
            </div>
          );
        })}
      </div>
    );
  }

  return (
    <section className="dpane">
      <div className="dlib-pane">
        {/* ① 顶行：源徽标（TMDB / IPTV / 短剧）—— 点击切换左栏内容源（lc-2076） */}
        <header className="dpane-hd dlib-hd">
          <div className="dlib-row1">
            {AVAILABLE_SOURCES.map((s) => (
              <button
                key={s}
                type="button"
                className={`dlib-src dsrc-${SRC_META[s].tone}${src === s ? " on" : ""}`}
                onClick={() => setSrc(s)}
              >
                {s === "tmdb" ? (
                  <IcoFilmL size={13} strokeWidth={2.4} />
                ) : s === "trakt" ? (
                  <IcoTrendingL size={13} strokeWidth={2.4} />
                ) : s === "iptv" ? (
                  <IcoTvL size={13} strokeWidth={2.4} />
                ) : (
                  <IcoClapperL size={13} strokeWidth={2.4} />
                )}
                {SRC_META[s].label}
              </button>
            ))}
            {ALLOW_THIRD_PARTY_SOURCES && (
              /* 源徽标后的浅字说明（用户定稿文案）：IPTV/短剧是测试功能 + 版权风险规避
                 （第三方公开渠道、本应用不存储） */
              <span
                className="dlib-note"
                title="IPTV 与短剧为测试功能，内容来自第三方公开渠道，本应用不存储任何节目。"
              >
                IPTV 与短剧为测试功能，内容来自第三方公开渠道，本应用不存储任何节目。
              </span>
            )}
          </div>

          {/* ②③ 次行/第三行：TMDB 与 Trakt 共用媒体类型 + 排序/视图/统计栏 */}
          {(src === "tmdb" || src === "trakt") && (
            <>
          {/* ② 次行：主/子标签 + 搜索框（Trakt 源免搜索框） */}
          <div className="dlib-row2">
            <div className="dlib-tabs">
              <div className="dlib-tgroup">
                <button className={`dlib-tab${mediaType === "tv" ? " on" : ""}`} onClick={() => pickMedia("tv")}>
                  <IcoTvL size={14} strokeWidth={2} />
                  <span>节目</span>
                </button>
                <button className={`dlib-tab${mediaType === "movie" ? " on" : ""}`} onClick={() => pickMedia("movie")}>
                  <IcoFilmL size={14} strokeWidth={2} />
                  <span>电影</span>
                </button>
              </div>
              <span className="dlib-tdiv" aria-hidden="true" />
              {src === "tmdb" ? (
                <div className="dlib-tgroup">
                  <button className={`dlib-tab${subTab === "season" ? " on" : ""}`} onClick={() => pickSub("season")}>
                    <IcoCalendarL size={14} strokeWidth={2} />
                    <span>当季</span>
                  </button>
                  <button className={`dlib-tab${subTab === "popular" ? " on" : ""}`} onClick={() => pickSub("popular")}>
                    <IcoFlameL size={14} strokeWidth={2} />
                    <span>热门</span>
                  </button>
                  <button className={`dlib-tab${subTab === "upcoming" ? " on" : ""}`} onClick={() => pickSub("upcoming")}>
                    <IcoClockL size={14} strokeWidth={2} />
                    <span>即将播出</span>
                  </button>
                </div>
              ) : (
                <div className="dlib-tgroup">
                  <button className={`dlib-tab${traktMode === "trending" ? " on" : ""}`} onClick={() => setTraktMode("trending")}>
                    <IcoFlameL size={14} strokeWidth={2} />
                    <span>实时热门</span>
                  </button>
                  <button className={`dlib-tab${traktMode === "popular" ? " on" : ""}`} onClick={() => setTraktMode("popular")}>
                    <IcoTrendingL size={14} strokeWidth={2} />
                    <span>最受欢迎</span>
                  </button>
                  <button className={`dlib-tab${traktMode === "anticipated" ? " on" : ""}`} onClick={() => setTraktMode("anticipated")}>
                    <IcoSparklesL size={14} strokeWidth={2} />
                    <span>最受期待</span>
                  </button>
                </div>
              )}
            </div>
            {src === "tmdb" && (
              <form
                className="dlib-search"
                // [lc-2200] 点胶囊任意位置（放大镜、留白）都聚焦输入框；X 清除键除外
                onMouseDown={(e) => {
                  const t = e.target as HTMLElement;
                  if (t.closest(".dlib-search-x")) return;
                  if (t !== searchInRef.current) {
                    e.preventDefault();
                    searchInRef.current?.focus();
                  }
                }}
                onSubmit={(e) => {
                  e.preventDefault();
                  doSearch(query, mediaType);
                }}
              >
                <IcoSearchL size={15} strokeWidth={2} className="dlib-search-ico" />
                <input
                  className="dlib-search-in"
                  ref={searchInRef}
                  value={query}
                  placeholder="搜索电影、剧集…"
                  onChange={(e) => {
                    const v = e.target.value;
                    setQuery(v);
                    // 输入清空 = 退出搜索（否则列表会停在旧结果上，看着像"卡住"）
                    if (!v.trim()) clearSearch();
                  }}
                />
                {query ? (
                  <button type="button" className="dlib-search-x" title="清除" onClick={clearSearch}>
                    <IcoXL size={13} strokeWidth={2.4} />
                  </button>
                ) : null}
              </form>
            )}
          </div>

          {/* ③ 第三行：排序 + 视图切换 + 概览统计（lc-2074：统计从栏头第一行挪来此处、占视图切换右侧余宽；
              半宽栏放不下时整块换到下一行） */}
          <div className="dlib-row3">
            <div className="dlib-switch dlib-sort">
              <button className={`dlib-sbtn${sort === "time" ? " on" : ""}`} onClick={() => setSort("time")}>
                <IcoClockL size={14} strokeWidth={2} />
                <span>按时间</span>
              </button>
              <button className={`dlib-sbtn${sort === "rating" ? " on" : ""}`} onClick={() => setSort("rating")}>
                <IcoStarL size={14} strokeWidth={2} />
                <span>按评分</span>
              </button>
            </div>
            <div className="dlib-switch">
              <button
                className={`dlib-vbtn${view === "timeline" ? " on" : ""}`}
                title="时间线视图"
                onClick={() => setView("timeline")}
              >
                <IcoListL size={16} strokeWidth={2} />
              </button>
              <button className={`dlib-vbtn${view === "grid" ? " on" : ""}`} title="网格视图" onClick={() => setView("grid")}>
                <IcoGridL size={16} strokeWidth={2} />
              </button>
              <button className={`dlib-vbtn${view === "list" ? " on" : ""}`} title="紧凑列表" onClick={() => setView("list")}>
                <IcoRowsL size={16} strokeWidth={2} />
              </button>
            </div>
            <div className="dlib-ov">
              <span className="dlib-ov-i">
                <span className="dlib-ov-k">共</span>
                <b className="dlib-ov-v accent">{list.length}</b>
                <span className="dlib-ov-k">部作品</span>
              </span>
              <span className="dlib-ov-i">
                <span className="dlib-ov-k">平均分</span>
                <b className="dlib-ov-v orange">{avg.toFixed(1)}</b>
              </span>
              <span className="dlib-ov-i">
                <span className="dlib-ov-k">最高分</span>
                <b className="dlib-ov-v green">{max.toFixed(1)}</b>
              </span>
              {/* [lc-2216] 去掉「更新于」三个字（宽度不够，胶囊要保一行），时间值直接跟在后面 */}
              <span className="dlib-ov-i">
                <b className="dlib-ov-v">{nowLabel(now)}</b>
              </span>
            </div>
          </div>
            </>
          )}
        </header>

        {/* ④ 内容区（独立滚动；头部固定）：IPTV / 短剧 = 真面板，TMDB 走三视图 */}
        <div className="dscroll dlib-scroll">
          {ALLOW_THIRD_PARTY_SOURCES && src === "iptv" ? (
            /* [lc-2190] IPTV 已转真面板：自托管 iPTV（akiralereal/iptv）聚合播放列表（见 IptvPane.tsx / iptv.rs） */
            <IptvPane active={active} />
          ) : ALLOW_THIRD_PARTY_SOURCES && src === "duanju" ? (
            /* [lc-2078] 短剧已转真面板：guoapp Go 核心 FFI 接入（见 DuanjuPane.tsx / duanju.rs） */
            <DuanjuPane />
          ) : (
            <>
          {loadingNow ? (
            <DlibSkeleton view={view} />
          ) : errNow ? (
            <DState err={errNow} emptyText="" onRetry={retryNow} />
          ) : !list.length ? (
            <DState
              err=""
              emptyText={searching ? `未找到与「${searchTerm}」相关的条目` : `${badgeLabel}暂无数据`}
              onRetry={retryNow}
            />
          ) : (
            <div className="dlib-content" key={contentKey}>
              {view === "grid" ? renderGrid() : view === "list" ? renderList() : renderTimeline()}
            </div>
          )}
          {/* 「加载更多」按钮类名用既有的 .dmore-btn（**.dmore** 是详情页容器，不能撞） */}
          {!isTrakt && moreAvail && (
            <button className="dmore-btn" onClick={loadMore} disabled={moreBusy}>
              {moreBusy ? "加载中…" : "加载更多"}
            </button>
          )}
          {/* 上游页数被后端夹在上限内：如实说明"只显示到第 N 部"，不谎称"已全部加载" */}
          {!isTrakt && !searching && subTab === "upcoming" && items.length > 0 && !moreAvail && page >= upLastPage && total > items.length && (
            <div className="dup-hint">
              已显示前 {items.length} 部 · 共 {total} 部
            </div>
          )}
          {!isTrakt && !searching && subTab === "upcoming" && moreErr && <div className="dup-hint">加载失败：{moreErr}</div>}
            </>
          )}
        </div>
      </div>
    </section>
  );
}
