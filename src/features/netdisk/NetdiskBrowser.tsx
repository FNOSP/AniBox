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
  Star,
} from "lucide-react";
import {
  browseAll,
  favoriteFolder,
  isFavorited,
  listFavorites,
  play,
  removeFavorite,
  type ProviderInfo,
  type WebdavAccount,
  type MediaServerAccount,
} from "./api";
import { fmtDateTime, fmtSize, kindLabel } from "./format";
import { presentEntries, summarize } from "./sorting";
import type { Crumb, BrowseMode, NetdiskEntry, SortState, TypeFilter } from "./types";

/** 侧栏条目：一个可点击的浏览入口（盘 或 收藏目录）。 */
type SideEntry = {
  key: string;
  title: string;
  subtitle: string;
  sourceId: string;
  /** 起始路径（收藏目录用；盘为空串 = 根） */
  path: string;
  kind: "drive" | "favorite";
  logged: boolean;
  fid?: string;
  /** 厂商（用于图标与排序） */
  provider: string;
};

export function NetdiskBrowser({
  providers,
  webdav,
  mediaServers,
  onLogin,
  onOpenLibrary,
  onToast,
  externalActiveKey,
  onActiveKey,
  externalSide,
}: {
  providers: ProviderInfo[];
  webdav: WebdavAccount[];
  mediaServers: MediaServerAccount[];
  /** 打开登录弹窗 */
  onLogin: () => void;
  /** 打开已入库的媒体库（保留既有能力） */
  onOpenLibrary: (provider: string, label: string, rootName?: string) => void;
  onToast: (s: string) => void;
  /** [lc-2588] 受控选中项：与页面侧栏共用一份状态（否则点侧栏右侧不跟） */
  externalActiveKey?: string;
  onActiveKey?: (key: string) => void;
  /** 页面已算好的侧栏条目；传了就不在内部重复拉收藏 */
  externalSide?: SideEntry[];
}) {
  const [favorites, setFavorites] = useState<{ provider: string; fid: string; name: string }[]>([]);
  const [innerActiveKey, setInnerActiveKey] = useState("");
  const activeKey = externalActiveKey ?? innerActiveKey;
  const setActiveKey = onActiveKey ?? setInnerActiveKey;
  const [crumbs, setCrumbs] = useState<Crumb[]>([]);
  const [entries, setEntries] = useState<NetdiskEntry[]>([]);
  const [loading, setLoading] = useState(false);
  const [err, setErr] = useState("");
  const [mode, setMode] = useState<BrowseMode>("list");
  const [sort, setSort] = useState<SortState>({ key: "name", desc: false });
  const [filter, setFilter] = useState<TypeFilter>("all");
  const [q, setQ] = useState("");
  const [starred, setStarred] = useState(false);
  const [busyFav, setBusyFav] = useState(false);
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

  /** 侧栏全量条目：已登录的盘 + 收藏目录 + WebDAV/媒体服务器。 */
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
  void setActiveKey; // 受控时由父级持有；未受控时下面的 useEffect 会用它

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
        // ★ 状态：当前目录是否已入库
        void isFavorited(source.sourceId, path)
          .then((yes) => {
            if (mine === seq.current) setStarred(yes);
          })
          .catch(() => {});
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

  // 切换来源时重载根目录
  useEffect(() => {
    if (!active) return;
    setEntries([]);
    setCrumbs([]);
    setQ("");
    setFilter("all");
    setStarred(false);
    void load(active, active.path, true, active.title);
    // active 的 key 变了才重载；active 对象本身每次渲染都是新引用
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeKey]);

  const enter = (e: NetdiskEntry) => {
    if (!active) return;
    if (!e.isDir) {
      void play(active.sourceId, e.fileId, e.name).catch((x) => setErr(String(x)));
      return;
    }
    const cur = crumbs[crumbs.length - 1]?.fid ?? active.path;
    // WebDAV 的 fileId 是完整 URL，目录下钻用 URL 本身；网盘用 fid
    const next = e.fileId;
    void load(active, next, true, e.name);
    void cur;
  };

  const goBack = () => {
    if (!active || crumbs.length <= 1) return;
    const next = crumbs.slice(0, -1);
    setCrumbs(next);
    void load(active, next[next.length - 1]?.fid ?? active.path, false);
  };

  const refresh = () => {
    if (!active) return;
    const cur = crumbs[crumbs.length - 1]?.fid ?? active.path;
    void load(active, cur, false);
  };

  const toggleStar = async () => {
    if (!active || busyFav) return;
    const cur = crumbs[crumbs.length - 1];
    if (!cur || !cur.fid) {
      onToast("根目录不能收藏，请先进到要入库的文件夹");
      return;
    }
    setBusyFav(true);
    try {
      if (starred) {
        await removeFavorite(active.sourceId, cur.fid);
        setStarred(false);
        onToast("已移出媒体库");
      } else {
        await favoriteFolder(active.sourceId, cur.fid, cur.name || active.title);
        setStarred(true);
        onToast("已收藏并入库，正在扫描");
      }
      reloadFavorites();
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
        <button
          className={`nd-icon-btn${starred ? " on" : ""}`}
          onClick={() => void toggleStar()}
          disabled={busyFav || isRoot}
          title={starred ? "已入库，点击移出" : "收藏此目录并入库"}
        >
          <Star size={15} fill={starred ? "currentColor" : "none"} />
        </button>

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
          <button
            className="nd-icon-btn"
            onClick={() => toggleSort(sort.key)}
            title={`按${sortLabel(sort.key)}${sort.desc ? "降序" : "升序"}`}
          >
            {sortLabel(sort.key)}
            <span className="nd-sort-arrow">{sort.desc ? "↓" : "↑"}</span>
          </button>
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

      {/* ── 面包屑 ── */}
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
        <button
          className="nd-crumb nd-crumb-lib"
          onClick={() => onOpenLibrary(active.sourceId, active.title)}
          title="打开这个来源的媒体库（已刮削的海报墙）"
        >
          媒体库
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
          shown.map((e) => (
            <div
              key={e.fileId}
              className={`nd-row${e.isDir ? " nd-row-dir" : ""}`}
              onDoubleClick={() => enter(e)}
              title={e.name}
            >
              <span className="nd-row-check" />
              <span className="nd-row-icon">{iconFor(e)}</span>
              <span className="nd-row-name">{e.name}</span>
              <span className="nd-row-size">{fmtSize(e.size)}</span>
              <span className="nd-row-time">{fmtDateTime(e.mtimeMs)}</span>
              <button className="nd-row-open" onClick={() => enter(e)}>
                {e.isDir ? "打开" : "播放"}
              </button>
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
        <span className="nd-dim">{active.subtitle}</span>
      </div>
    </div>
  );
}

function sortLabel(k: SortState["key"]): string {
  switch (k) {
    case "mtime":
      return "时间";
    case "size":
      return "大小";
    case "kind":
      return "类型";
    default:
      return "名称";
  }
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

/** 侧栏（独立导出，供 NetdiskPage 与后续复用）。 */
export function NetdiskSidebar({
  side,
  activeKey,
  onPick,
  onLogin,
  onLogout,
}: {
  side: SideEntry[];
  activeKey: string;
  onPick: (key: string) => void;
  onLogin: () => void;
  onLogout: (sourceId: string) => void;
}) {
  const drives = side.filter((s) => s.kind === "drive");
  const favs = side.filter((s) => s.kind === "favorite");
  return (
    <aside className="nd-side">
      <div className="nd-side-head">
        <span>网盘文件</span>
        <button className="nd-icon-btn" onClick={onLogin} title="添加账号">
          <Plus size={15} />
        </button>
      </div>
      {drives.length === 0 && <p className="nd-side-empty">点右上角 + 添加网盘</p>}
      {drives.map((s) => (
        <div key={s.key} className={`nd-side-row${s.key === activeKey ? " on" : ""}`}>
          <button className="nd-side-pick" onClick={() => onPick(s.key)} title={`${s.title}（${s.subtitle}）`}>
            <span className="nd-side-name">{s.title}</span>
            <span className="nd-side-sub">{s.subtitle}</span>
          </button>
          <button
            className="nd-side-logout"
            onClick={() => onLogout(s.sourceId)}
            title="退出登录"
          >
            <LogOut size={13} />
          </button>
        </div>
      ))}
      {favs.length > 0 && (
        <>
          <div className="nd-side-group">收藏的目录</div>
          {favs.map((s) => (
            <button
              key={s.key}
              className={`nd-side-pick nd-side-fav${s.key === activeKey ? " on" : ""}`}
              onClick={() => onPick(s.key)}
              title={s.title}
            >
              <Star size={13} fill="currentColor" />
              <span className="nd-side-name">{s.title}</span>
            </button>
          ))}
        </>
      )}
    </aside>
  );
}
