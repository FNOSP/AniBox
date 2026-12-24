/** [lc-2588] 网盘文件浏览器：左账号侧栏 + 右文件区（工具栏 + 列表/网格）。
 *
 *  形态对照 boxplayer：
 *    · 左侧 `FilesSidebar.vue`（账号/收藏目录列表，可折叠）
 *    · 右侧 `TauriDirectoryController.vue`（工具栏 Teleport + 文件区）
 *    · 行/卡片 `FileBrowserCard.vue`（列表模式：图 86×129 + 名称 + 副标题）
 *
 *  我们的取舍：
 *    · **不做选择模式/右键菜单/播放列表**（boxplayer 有，但那是它的媒体库逻辑；
 *      我们这一版只解决用户当下诉求：像文件管理器一样浏览、能播、能入库）；
 *    · 列表默认带「大小 + 日期时间」两列，这是截图里的关键视觉特征；
 *    · 网格视图保留（文件夹多时更好看），与列表共用同一份排序/筛选。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ChevronLeft,
  Folder,
  Film,
  Music,
  FileText,
  File as FileIcon,
  LayoutGrid,
  List as ListIcon,
  LogOut,
  Plus,
  RefreshCw,
} from "@/components/icons";
import {
  browseAll,
  favoriteFolder,
  notifyLibraryChanged,
  scrapePaths,
  listFavorites,
  play,
  type ProviderInfo,
  type WebdavAccount,
  type MediaServerAccount,
} from "./api";
import { fmtDate, fmtDateTime, fmtSize, kindLabel } from "./format";
import { presentEntries, summarize } from "./sorting";
import type { Crumb, BrowseMode, NetdiskEntry, SortState, TypeFilter } from "./types";

/** 一个可点击的浏览入口（盘 / WebDAV / 媒体服务器 / 收藏目录）。 */
type SideEntry = {
  key: string;
  title: string;
  subtitle: string;
  sourceId: string;
  /** 起始路径（收藏目录用；盘为空串 = 根） */
  path: string;
  kind: "drive" | "favorite";
  /** [lc-2589] 横向 tab 版不再展示登录态字段；保留可选以兼容内部推导路径 */
  logged?: boolean;
  fid?: string;
  /** 厂商（用于图标与排序） */
  provider: string;
};

export function NetdiskBrowser({
  providers,
  webdav,
  mediaServers,
  favorites: favoritesProp,
  onLogin,
  onToast,
  onLogout,
  externalActiveKey,
  onActiveKey,
  externalSide,
}: {
  providers: ProviderInfo[];
  webdav: WebdavAccount[];
  mediaServers: MediaServerAccount[];
  /** [lc-2590] 已收藏的目录（页面统一拉取；这里只用于「本平台已收藏」快捷条） */
  favorites?: { provider: string; fid: string; name: string }[];
  /** 打开登录弹窗 */
  onLogin: () => void;
  onToast: (s: string) => void;
  /** [lc-2589] 断开当前来源（侧栏取消后改由工具栏承载） */
  onLogout?: (sourceId: string) => void;
  /** [lc-2588] 受控选中项：与页面 tab 共用一份状态（否则点 tab 右侧不跟） */
  externalActiveKey?: string;
  onActiveKey?: (key: string) => void;
  /** 页面已算好的 tab 条目；传了就不在内部重复推导 */
  externalSide?: SideEntry[];
}) {
  const [innerFavorites, setInnerFavorites] = useState<{ provider: string; fid: string; name: string }[]>([]);
  const favorites = favoritesProp ?? innerFavorites;
  const setFavorites = setInnerFavorites;
  const [innerActiveKey, setInnerActiveKey] = useState("");
  const activeKey = externalActiveKey ?? innerActiveKey;
  const setActiveKey = onActiveKey ?? setInnerActiveKey;
  const [crumbs, setCrumbs] = useState<Crumb[]>([]);
  const [entries, setEntries] = useState<NetdiskEntry[]>([]);
  const [loading, setLoading] = useState(false);
  const [err, setErr] = useState("");
  const [mode, setMode] = useState<BrowseMode>("list");
  /** [lc-2593] 键盘/鼠标手势：当前焦点行（方向键移动，Enter 进入，Backspace 返回） */
  const [focusIdx, setFocusIdx] = useState(-1);
  /** [lc-2593] 右键菜单：坐标 + 目标条目 */
  const [ctxMenu, setCtxMenu] = useState<{ x: number; y: number; entry: NetdiskEntry } | null>(null);
  // [lc-2590] 默认 native = 不重排，按网盘自己返回的顺序（用户要「原始目录树」）
  const [sort, setSort] = useState<SortState>({ key: "native", desc: false });
  const [filter, setFilter] = useState<TypeFilter>("all");
  const [q, setQ] = useState("");
  const [busyFav, setBusyFav] = useState(false);
  /** [lc-2595] 已勾选的条目 fileId（只统计文件夹，用来「刮削成库」） */
  const [selected, setSelected] = useState<Set<string>>(new Set());
  /** 竞态：切目录时旧回包不能覆盖新目录 */
  const seq = useRef(0);

  const reloadFavorites = useCallback(() => {
    void listFavorites()
      .then(setFavorites)
      .catch(() => setFavorites([]));
  }, []);

  useEffect(() => {
    reloadFavorites();
  }, [reloadFavorites]);

  /** 侧栏条目。`externalSide` 传了就用页面的 tab（此时只有盘，无收藏）；
   *  未传时内部自己拼（含收藏目录，供独立使用时用）。 */
  const side = useMemo<SideEntry[]>(() => {
    if (externalSide) return externalSide as SideEntry[];
    const out: SideEntry[] = [];
    for (const p of providers) {
      if (!p.logged) continue;
      out.push({
        key: `drive:${p.id}`,
        title: p.label,
        subtitle: p.userName || "已登录",
        sourceId: p.id,
        path: "",
        kind: "drive",
        logged: true,
        provider: p.id,
      });
    }
    for (const a of webdav) {
      out.push({
        key: `drive:webdav:${a.id}`,
        title: a.name,
        subtitle: "WebDAV",
        sourceId: `webdav:${a.id}`,
        path: "",
        kind: "drive",
        logged: true,
        provider: "webdav",
      });
    }
    for (const m of mediaServers) {
      out.push({
        key: `drive:${m.kind}:${m.id}`,
        title: m.name,
        subtitle: m.label,
        sourceId: `${m.kind}:${m.id}`,
        path: "",
        kind: "drive",
        logged: true,
        provider: m.kind,
      });
    }
    // 收藏目录排在后面（像截图那样：盘在上、收藏的文件夹在下方）
    for (const f of favorites) {
      const base = out.find((s) => s.sourceId === f.provider);
      out.push({
        key: `fav:${f.provider}:${f.fid}`,
        title: f.name || f.fid,
        subtitle: base?.title ?? f.provider,
        sourceId: f.provider,
        path: f.fid,
        kind: "favorite",
        logged: true,
        fid: f.fid,
        provider: f.provider,
      });
    }
    return out;
  }, [providers, webdav, mediaServers, favorites, externalSide]);

  const active = side.find((s) => s.key === activeKey) ?? null;

  /** [lc-2589] 侧栏有内容但没选中任何一项时自动选第一个。
   *
   *  这是用户报障的真 bug：账号已经加载出来（侧栏看得到「夸克网盘 / nas（Emby）」），
   *  右侧却是「还没有可浏览的网盘」—— 因为 activeKey 初值是空串，
   *  而 `load` 只在 activeKey 变化时触发，没人去点第一项就永远空着。
   *  文件管理器的通例是「进来默认选第一个来源」，这里补齐。 */
  useEffect(() => {
    if (activeKey) return;
    const first = side[0];
    if (first) setActiveKey(first.key);
  }, [activeKey, side, setActiveKey]);

  /** 载入某目录。`path` 缺省取当前目录的最后一段（刷新用）。 */
  const load = useCallback(
    async (source: SideEntry, path: string, addCrumb = true, crumbName = "") => {
      const mine = ++seq.current;
      setLoading(true);
      setErr("");
      try {
        const rows = await browseAll(source.sourceId, path);
        if (mine !== seq.current) return;
        setEntries(rows);
        setCrumbs((prev) => {
          if (!addCrumb) return prev;
          const crumb: Crumb = { fid: path, name: crumbName || path };
          // 同层刷新不叠加面包屑
          if (prev.length && prev[prev.length - 1].fid === path) {
            return prev.map((c, i) => (i === prev.length - 1 ? crumb : c));
          }
          return [...prev, crumb];
        });
      } catch (e) {
        if (mine === seq.current) {
          setErr(String(e));
          setEntries([]);
        }
      } finally {
        if (mine === seq.current) setLoading(false);
      }
    },
    [],
  );

  // 切换来源时重载根目录。
  // [lc-2589] 这里不能依赖 `active` 对象（每次渲染都是新引用），也不能只靠
  // `active` 的快照 —— 用 activeKey 查表拿到当期那一项，避免读到上一次的 active。
  useEffect(() => {
    const picked = side.find((s) => s.key === activeKey);
    if (!picked) return;
    setEntries([]);
    setCrumbs([]);
    setQ("");
    setFilter("all");
    void load(picked, picked.path, true, picked.title);
    // side 变化才重算；否则每次侧栏重建都会重新加载根目录
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeKey, side.length]);

  /** 当前目录的 fid（唯一真相来源，避免各处重复读 crumbs 末尾）。 */
  const curFid = crumbs.length ? crumbs[crumbs.length - 1].fid : (active?.path ?? "");

  const enter = useCallback(
    (e: NetdiskEntry) => {
      if (!active) return;
      if (!e.isDir) {
        void play(active.sourceId, e.fileId, e.name).catch((x) => setErr(String(x)));
        return;
      }
      void load(active, e.fileId, true, e.name);
    },
    [active, load],
  );

  const goBack = useCallback(() => {
    if (!active || crumbs.length <= 1) return;
    const next = crumbs.slice(0, -1);
    setCrumbs(next);
    void load(active, next[next.length - 1]?.fid ?? active.path, false);
  }, [active, crumbs, load]);

  const refresh = () => {
    if (!active) return;
    void load(active, curFid, false);
  };

  /* [lc-2595] 「选中项目刮削成库」—— 替代旧的「收藏此目录」单点入口。
     用户明确要求：勾选若干文件夹 → 点这个按钮 → 把里面的视频刮削成媒体库，
     首页按网盘名展示成一张卡（与飞牛媒体库同样的位置与形态）。 */
  const scrapeSelected = async () => {
    if (!active || busyFav) return;
    const picked = shown.filter((e) => e.isDir && selected.has(e.fileId));
    if (picked.length === 0) {
      onToast("请先勾选要入库的文件夹");
      return;
    }
    setBusyFav(true);
    onToast(`正在扫描 ${picked.length} 个文件夹并刮削…`);
    try {
      const r = await scrapePaths(
        active.sourceId,
        picked.map((e) => ({ fid: e.fileId, name: e.name })),
      );
      const s = r.scan;
      const sc = r.scrape;
      const parts = [
        `已入库 ${picked.length} 个文件夹`,
        s?.count ? `索引 ${s.count} 项` : "",
        sc?.matched ? `TMDB 识别 ${sc.matched} 部` : "",
        sc?.unmatched?.length ? `未匹配 ${sc.unmatched.length} 部` : "",
      ].filter(Boolean);
      onToast(parts.join("，"));
      setSelected(new Set());
      reloadFavorites();
      // [lc-2596] 通知首页重拉网盘库 —— 否则回首页看不到刚入库的媒体库
      notifyLibraryChanged();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusyFav(false);
    }
  };

  const shown = useMemo(() => presentEntries(entries, filter, q, sort), [entries, filter, q, sort]);
  const stats = useMemo(() => summarize(shown), [shown]);

  const toggleSort = (key: SortState["key"]) => {
    setSort((s) => (s.key === key ? { key, desc: !s.desc } : { key, desc: false }));
  };

  // [lc-2593] 列表变化 / 切换目录时重置焦点，避免选中一条已不存在的行
  useEffect(() => {
    setFocusIdx(-1);
  }, [curFid, activeKey, q, filter]);

  /* [lc-2593] 手势层：键盘。
     · ↑/↓（或 j/k）移动焦点
     · Enter / 空格 进入目录或播放
     · Backspace / ← 返回上一级（有面包屑时）
     这些是文件管理器的标准手势，用户「我要带手势的操作」直接对应到这一组。 */
  useEffect(() => {
    const onKey = (ev: KeyboardEvent) => {
      // 输入框里打字不抢键
      const tgt = ev.target as HTMLElement | null;
      if (tgt && /^(INPUT|TEXTAREA|SELECT)$/.test(tgt.tagName)) return;
      if (ev.key === "Escape") {
        setCtxMenu(null);
        return;
      }
      if (!shown.length) return;
      if (ev.key === "ArrowDown" || ev.key === "j") {
        ev.preventDefault();
        setFocusIdx((i) => Math.min(shown.length - 1, i + 1));
      } else if (ev.key === "ArrowUp" || ev.key === "k") {
        ev.preventDefault();
        setFocusIdx((i) => Math.max(0, i - 1));
      } else if (ev.key === "Enter") {
        const row = shown[focusIdx >= 0 ? focusIdx : 0];
        if (row) {
          ev.preventDefault();
          enter(row);
        }
      } else if (ev.key === "Backspace") {
        if (crumbs.length > 1) {
          ev.preventDefault();
          goBack();
        }
      } else if (ev.key === "ArrowLeft" && crumbs.length > 1) {
        ev.preventDefault();
        goBack();
      } else if (ev.key === "ArrowRight") {
        const row = shown[focusIdx];
        if (row?.isDir) {
          ev.preventDefault();
          enter(row);
        }
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [shown, focusIdx, crumbs.length, enter, goBack]);

  /* [lc-2593] 手势层：右键菜单。点空白处关闭。 */
  useEffect(() => {
    if (!ctxMenu) return;
    const close = () => setCtxMenu(null);
    // 捕获阶段监听，保证菜单外的任何点击都能关掉
    window.addEventListener("click", close, true);
    window.addEventListener("scroll", close, true);
    return () => {
      window.removeEventListener("click", close, true);
      window.removeEventListener("scroll", close, true);
    };
  }, [ctxMenu]);

  if (!active) {
    return (
      <div className="nd-empty">
        <p>还没有可浏览的网盘</p>
        <button className="nd-btn nd-btn-primary" onClick={onLogin}>
          <Plus size={15} /> 添加网盘账号
        </button>
      </div>
    );
  }

  const isRoot = crumbs.length <= 1;

  /** [lc-2591] 当前平台下已收藏目录的 fid 集合 —— 只用于在目录树里原位标星，
   *  **不再**拿它铺任何额外的列表（用户要的就是一棵干净的目录树）。 */
  const favFids = new Set(favorites.filter((f) => f.provider === active?.sourceId).map((f) => f.fid));

  return (
    <div className="nd-main">
      {/* ── 工具栏：返回 / 刷新 / 收藏入库 / 排序 / 视图切换 ── */}
      <div className="nd-toolbar">
        <button className="nd-icon-btn" onClick={goBack} disabled={isRoot} title="返回上一级">
          <ChevronLeft size={17} />
        </button>
        <button className="nd-icon-btn" onClick={refresh} disabled={loading} title="刷新">
          <RefreshCw size={15} className={loading ? "nd-spin" : ""} />
        </button>
        {/* [lc-2600] 「选中项目刮削成库」已移到面包屑行右端（见下方 nd-crumbs），
            用户要求让出工具栏这一格，按钮与面包屑同一水平线。 */}
        {onLogout && (
          <button
            className="nd-icon-btn"
            onClick={() => {
              if (window.confirm(`断开「${active.title}」？本机凭据会被清除。`)) {
                onLogout(active.sourceId);
              }
            }}
            title="退出这个来源"
          >
            <LogOut size={15} />
          </button>
        )}

        <div className="nd-toolbar-right">
          <input
            className="nd-search"
            placeholder="在当前位置筛选"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
          <select
            className="nd-select"
            value={filter}
            onChange={(e) => setFilter(e.target.value as TypeFilter)}
            title="按类型筛选"
          >
            <option value="all">全部</option>
            <option value="dir">文件夹</option>
            <option value="video">视频</option>
            <option value="audio">音频</option>
            <option value="other">其它</option>
          </select>
          {/* [lc-2590] 排序：默认「原始顺序」。用户明确要网盘自己的目录顺序，
              所以不提供隐式排序；想看别的顺序得自己显式选。 */}
          <select
            className="nd-select"
            value={sort.key}
            onChange={(e) => {
              const key = e.target.value as SortState["key"];
              setSort({ key, desc: false });
            }}
            title="排序方式（默认保持网盘原始顺序）"
          >
            <option value="native">原始顺序</option>
            <option value="name">名称</option>
            <option value="mtime">时间</option>
            <option value="size">大小</option>
            <option value="kind">类型</option>
          </select>
          {sort.key !== "native" && (
            <button
              className="nd-icon-btn"
              onClick={() => toggleSort(sort.key)}
              title={sort.desc ? "当前降序，点击切升序" : "当前升序，点击切降序"}
            >
              {sort.desc ? "↓" : "↑"}
            </button>
          )}
          <div className="nd-mode">
            <button
              className={`nd-icon-btn${mode === "list" ? " on" : ""}`}
              onClick={() => setMode("list")}
              title="列表"
            >
              <ListIcon size={15} />
            </button>
            <button
              className={`nd-icon-btn${mode === "grid" ? " on" : ""}`}
              onClick={() => setMode("grid")}
              title="网格"
            >
              <LayoutGrid size={15} />
            </button>
          </div>
        </div>
      </div>

      {/* [lc-2591] 这里**不再**单独铺一排「已收藏」胶囊。
          用户原话「你把文件夹全摊开出来干嘛，我要的是直接展示网盘的原始目录树」——
          那排胶囊就是把目录树里的文件夹又拽出来复制成一份横向列表，
          等于同一批条目在页面上出现两次，看起来就是「摊开」。
          收藏状态改为在目录树里**原地标记**（见行内的 ★ 与 toolbar 的星标按钮），
          目录树本身与网盘网页版完全一致，一行不多一行不少。 */}

      {/* ── 面包屑行：左侧路径可横滚，右侧固定「选中项目刮削成库」 ──
          [lc-2600] 按钮原本在工具栏，用户要求挪到这一行右端（红框位置）。
          放在 .nd-crumbs 内部会跟着 overflow-x 一起被裁掉，所以拆成外层 flex：
          左边 .nd-crumbs 自己横滚，右边按钮始终贴边可见。 */}
      <div className="nd-crumb-bar">
        <div className="nd-crumbs">
          {crumbs.map((c, i) => (
            <span key={`${c.fid}-${i}`}>
              {i > 0 && <span className="nd-crumb-sep">/</span>}
              <button
                className="nd-crumb"
                onClick={() => {
                  const next = crumbs.slice(0, i + 1);
                  setCrumbs(next);
                  void load(active, c.fid, false);
                }}
              >
                {c.name}
              </button>
            </span>
          ))}
          {/* [lc-2595] 「媒体库」入口已移除（用户要求）。它打开的是这个来源的海报墙，
              与首页的媒体库卡片重复；现在入库统一走「选中项目刮削成库」。 */}
        </div>
        {/* [lc-2600] 勾选若干文件夹 → 一次扫描刮削 → 首页出现对应网盘的媒体库。 */}
        <button
          className={`nd-scrape-btn nd-scrape-btn-end${selected.size > 0 ? " ready" : ""}`}
          onClick={() => void scrapeSelected()}
          disabled={busyFav || selected.size === 0}
          title={
            selected.size === 0
              ? "先勾选要入库的文件夹"
              : `把选中的 ${selected.size} 个文件夹刮削成媒体库`
          }
        >
          {busyFav ? "刮削中…" : `选中项目刮削成库${selected.size > 0 ? `（${selected.size}）` : ""}`}
        </button>
      </div>

      {err && <p className="nd-err">{err}</p>}

      {/* ── 文件区 ── */}
      <div className={`nd-files${mode === "grid" ? " nd-files-grid" : ""}`}>
        {loading && entries.length === 0 && <p className="nd-dim nd-loading">读取中…</p>}
        {!loading && shown.length === 0 && !err && (
          <p className="nd-dim nd-loading">{q.trim() || filter !== "all" ? "没有匹配的条目" : "这个文件夹是空的"}</p>
        )}

        {mode === "list" &&
          shown.map((e, idx) => (
            <div
              key={e.fileId}
              className={`nd-row${e.isDir ? " nd-row-dir" : ""}${idx === focusIdx ? " nd-row-focus" : ""}`}
              // [lc-2593] 单击即进目录/播放（上一版只绑 onDoubleClick，第一次点击无反馈）
              onClick={() => {
                setFocusIdx(idx);
                enter(e);
              }}
              onMouseEnter={() => setFocusIdx(idx)}
              onContextMenu={(ev) => {
                ev.preventDefault();
                setFocusIdx(idx);
                setCtxMenu({ x: ev.clientX, y: ev.clientY, entry: e });
              }}
              title={e.name}
            >
              <span className="nd-row-icon">{iconFor(e)}</span>
              {/* [lc-2595] 每行一个复选框：勾选后工具栏「选中项目刮削成库」才可用。
                  只允许勾选文件夹（文件没有「入库」语义）。
                  点复选框不触发行点击（stopPropagation）。 */}
              <span
                className="nd-row-check"
                onClick={(ev) => {
                  ev.stopPropagation();
                  if (!e.isDir) return;
                  setSelected((prev) => {
                    const next = new Set(prev);
                    if (next.has(e.fileId)) next.delete(e.fileId);
                    else next.add(e.fileId);
                    return next;
                  });
                }}
                role="checkbox"
                aria-checked={selected.has(e.fileId)}
                aria-disabled={!e.isDir}
                title={e.isDir ? (selected.has(e.fileId) ? "取消选择" : "选择这个文件夹入库") : "文件不能入库"}
              >
                <span className={`nd-check-box${selected.has(e.fileId) ? " on" : ""}${e.isDir ? "" : " disabled"}`}>
                  {selected.has(e.fileId) ? "✓" : ""}
                </span>
              </span>
              {/* [lc-2594] 名称 + 一行副信息：能显示多少显示多少（项数 / 时长 / 扩展名） */}
              <span className="nd-row-main">
                <span className="nd-row-name">
                  {e.name}
                  {/* 已入库的目录就在原位标一个星 */}
                  <span className="nd-row-fav-hit" data-fav={favFids.has(e.fileId) ? "1" : undefined}>
                    {favFids.has(e.fileId) ? "★" : ""}
                  </span>
                </span>
                <span className="nd-row-sub">{subLine(e)}</span>
              </span>
              <span className="nd-row-size">{e.isDir ? "" : fmtSize(e.size)}</span>
              <span className="nd-row-kind">{kindLabel(e.kind, e.isDir)}</span>
              <span className="nd-row-time">{fmtDateTime(e.mtimeMs)}</span>
            </div>
          ))}

        {mode === "grid" &&
          shown.map((e) => (
            <button key={e.fileId} className="nd-card" onClick={() => enter(e)} title={e.name}>
              <span className="nd-card-art">{iconFor(e, true)}</span>
              <span className="nd-card-name">{e.name}</span>
              <span className="nd-card-meta">
                {e.isDir ? kindLabel(e.kind, true) : `${fmtSize(e.size)} ${kindLabel(e.kind, false)}`}
              </span>
            </button>
          ))}
      </div>

      {/* ── 底部统计（对齐截图左下角「总空间 / 文件夹 N 文件 M 总 N」） ── */}
      <div className="nd-foot">
        <span>
          文件夹 {stats.dirs} · 文件 {stats.files} · 总 {stats.total}
        </span>
        {/* [lc-2595] 全选/反选：只作用于当前列表里的文件夹 */}
        <span className="nd-foot-sel">
          {selected.size > 0 && <span className="nd-foot-selcount">已选 {selected.size}</span>}
          <button
            className="nd-foot-link"
            onClick={() => {
              const dirs = shown.filter((e) => e.isDir);
              const allPicked = dirs.length > 0 && dirs.every((e) => selected.has(e.fileId));
              setSelected(allPicked ? new Set() : new Set(dirs.map((e) => e.fileId)));
            }}
          >
            {(() => {
              const dirs = shown.filter((e) => e.isDir);
              return dirs.length > 0 && dirs.every((e) => selected.has(e.fileId)) ? "取消全选" : "全选文件夹";
            })()}
          </button>
        </span>
        <span className="nd-dim">{active.subtitle}</span>
      </div>

      {/* [lc-2593] 右键菜单：文件管理器标准手势 */}
      {ctxMenu && (
        <div
          className="nd-ctx"
          style={{ left: ctxMenu.x, top: ctxMenu.y }}
          onClick={(ev) => ev.stopPropagation()}
          role="menu"
        >
          <button
            role="menuitem"
            onClick={() => {
              const en = ctxMenu.entry;
              setCtxMenu(null);
              enter(en);
            }}
          >
            {ctxMenu.entry.isDir ? "打开" : "播放"}
          </button>
          {ctxMenu.entry.isDir && (
            <button
              role="menuitem"
              onClick={() => {
                const en = ctxMenu.entry;
                setCtxMenu(null);
                // 收藏这个目录并入库
                void (async () => {
                  try {
                    await favoriteFolder(active.sourceId, en.fileId, en.name);
                    reloadFavorites();
                    onToast(`已收藏「${en.name}」并入库`);
                  } catch (ex) {
                    setErr(String(ex));
                  }
                })();
              }}
            >
              收藏并入库
            </button>
          )}
          <button
            role="menuitem"
            onClick={() => {
              void navigator.clipboard
                ?.writeText(ctxMenu.entry.name)
                .then(() => onToast("已复制名称"))
                .catch(() => {});
              setCtxMenu(null);
            }}
          >
            复制名称
          </button>
        </div>
      )}
    </div>
  );
}

/** [lc-2594] 行的副信息：把上游真给了的字段都列出来，能显示多少显示多少。
 *
 *  「只显示大小和时间」是浪费 —— 夸克其实还给了目录内项数、时长、扩展名。
 *  这里按优先级拼，没有的就不占位（不写「未知」这种噪声）。 */
function subLine(e: NetdiskEntry): string {
  const parts: string[] = [];
  if (e.isDir) {
    if (e.itemCount && e.itemCount > 0) parts.push(`${e.itemCount} 项`);
  } else {
    if (e.durationSec && e.durationSec > 0) parts.push(fmtDuration(e.durationSec));
    if (e.ext) parts.push(`.${e.ext}`);
  }
  if (e.ctimeMs && e.ctimeMs > 0 && e.ctimeMs !== e.mtimeMs) {
    parts.push(`创建 ${fmtDate(e.ctimeMs)}`);
  }
  return parts.join(" · ");
}

/** 秒 → `1:23:45` / `23:45` */
function fmtDuration(sec: number): string {
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = Math.floor(sec % 60);
  const p2 = (n: number) => (n < 10 ? `0${n}` : String(n));
  return h > 0 ? `${h}:${p2(m)}:${p2(s)}` : `${m}:${p2(s)}`;
}

/** 条目图标：目录 / 视频 / 音频 / 其它。网格模式给大尺寸。 */
function iconFor(e: NetdiskEntry, big = false) {
  const size = big ? 34 : 17;
  if (e.isDir) return <Folder size={size} />;
  if (e.kind === "video") return <Film size={size} />;
  if (e.kind === "audio") return <Music size={size} />;
  if (e.kind === "sub") return <FileText size={size} />;
  return <FileIcon size={size} />;
}
