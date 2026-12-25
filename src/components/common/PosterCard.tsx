/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
/* [lc-1654] 海报卡四项操作（对齐飞牛网页端卡片）：
 *   中间大圆「播放」 / 左下「眼睛带斜杠（已看切换）」 / 中下「心形（本地收藏）」 / 右下「⋯ 更多」。
 *   · 播放 → invoke("play_item")
 *   · 已看 → invoke("set_item_watched")（飞牛 item/watched，失败自动降级本地 watched.json）
 *   · 收藏 → 本地收藏 favorite_get / favorite_toggle（飞牛 favorite 接口未实现，沿用本地）
 *   · 更多 → 查看详情 / 编辑元数据 / 刷新元数据（编辑弹窗由父组件注入回调，不塞进卡片）
 *   只对真实媒体条目显示（Movie/TV/Episode/Video）；Directory、discover-* 占位条目保持原样。 */
import { memo, useCallback, useEffect, useMemo, useRef, useState, type MouseEvent } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Check as IcoCheckL,
  Eye as IcoEyeL,
  EyeOff as IcoEyeOffL,
  FilePenLine as IcoEditMetaL,
  Film as IcoFilmL,
  Heart as IcoHeartL,
  Link2Off as IcoUnlinkL,
  Loader2 as IcoLoaderL,
  MoreHorizontal as IcoMoreL,
  Pencil as IcoMatchL,
  RefreshCw as IcoRefreshL,
  Star as IcoStarL,
  Trash2 as IcoTrashL,
} from "@/components/icons";
import { CardActionMenu, type CardMenuItem } from "./CardActionMenu";
import type { DeleteMediaTarget } from "./DeleteMediaModal";
import { PlayGlyph } from "./PlayGlyph";
import { loadFavoriteGuids, setFavoriteCached, subscribeFavoriteChange } from "../../lib/favorites";
import { imgUrl } from "../../lib/images";
import { showAppToast } from "../../lib/metaApply";
import { loadWatchedOverrides, setWatchedOverride } from "../../lib/watched";
import { MediaItem } from "../../types";

/** 真实媒体条目才显示四项操作（Directory / discover-* 占位不要） */
const REAL_MEDIA_TYPES = new Set(["Movie", "TV", "Episode", "Video"]);
const isExternalGuid = (guid: string) =>
  guid.startsWith("fncloud:") ||
  guid.startsWith("fnemby:") ||
  guid.startsWith("guest-") ||
  guid.startsWith("discover-");

const numOf = (v: unknown): number => {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
};

/** 入库时间紧凑展示：支持秒/毫秒时间戳与 "YYYY-MM-DD" 字符串 → "M/D"。 */
const fmtShortDate = (v: unknown): string => {
  const asDate = (n: number): string => {
    if (!Number.isFinite(n) || n <= 0) return "";
    const d = new Date(n > 1e12 ? n : n * 1000);
    return Number.isNaN(d.getTime()) ? "" : `${d.getMonth() + 1}/${d.getDate()}`;
  };
  if (typeof v === "number") return asDate(v);
  const s = String(v ?? "").trim();
  if (/^\d{9,}$/.test(s)) return asDate(Number(s));
  const m = s.match(/(\d{4})-(\d{2})-(\d{2})/);
  return m ? `${Number(m[2])}/${Number(m[3])}` : "";
};

/** [lc-1714] 卡片元信息行：字段全部来自 item/list，缺失项直接隐藏（不占位）。
 *  参考飞牛原生卡片：年份 · 季/集 · 更新日期，继续观看剩余时长。
 *  [lc-1726] 季/集数只取**飞牛实际入库**口径：优先 local_*（本机实际入库数量），
 *  缺失时才回退 number_*。本地 TMDB/BGM 元数据覆盖已不再改写这两组字段，
 *  所以无论用户是否选了元数据，卡片显示的都是入库数量。 */
function buildCardMeta(item: MediaItem): { line: string; remain: string } {
  const dateStr = String(item.release_date || item.air_date || "");
  const year = /^\d{4}/.test(dateStr) ? dateStr.slice(0, 4) : "";
  const seasons = numOf(item.local_number_of_seasons) || numOf(item.number_of_seasons);
  const episodes = numOf(item.local_number_of_episodes) || numOf(item.number_of_episodes);
  const updated = fmtShortDate(item.create_time);
  const parts = [
    year,
    seasons > 0 ? `${seasons} 季` : "",
    episodes > 0 ? `共 ${episodes} 集` : "",
    updated ? `更新 ${updated}` : "",
  ].filter(Boolean);

  const ts = numOf(item.ts);
  const duration = numOf(item.duration);
  const remain =
    duration > 0 && ts > 0 && ts < duration
      ? `剩余 ${Math.max(1, Math.round((duration - ts) / 60))} 分钟`
      : "";

  return { line: parts.join(" · "), remain };
}


export const PosterCard = memo(function PosterCard({
  item,
  onOpen,
  subtitle,
  showMeta,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
  onShowDetail,
  onWatchedChange,
  onFavoriteChange,
}: {
  item: MediaItem;
  onOpen: (item: MediaItem) => void;
  subtitle?: string;
  /** [lc-1714] 首页媒体库行：标题下方补充年份/季集/更新时间/续看剩余（缺字段自动隐藏） */
  showMeta?: boolean;
  /** 飞牛媒体库管理：手动匹配影片 */
  onMatchMeta?: (item: MediaItem) => void;
  /** 飞牛媒体库管理：解除匹配影片 */
  onUnscrapMeta?: (item: MediaItem) => void;
  /** [lc-1654] 父组件注入：打开元数据编辑弹窗 */
  onEditMeta?: (item: MediaItem) => void;
  /** [lc-1654] 父组件注入：刷新元数据 */
  onRefreshMeta?: (item: MediaItem) => void;
  /** 飞牛媒体库管理：两步确认删除 */
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
  /** [lc-1654] 父组件注入：查看详情（缺省 = onOpen） */
  onShowDetail?: (item: MediaItem) => void;
  onWatchedChange?: (item: MediaItem, watched: boolean) => void;
  onFavoriteChange?: (item: MediaItem, favorited: boolean) => void;
}) {
  const isRealMedia = REAL_MEDIA_TYPES.has(item.type ?? "");
  const isPlayable = item.type === "Movie" || item.type === "Episode";
  const canManageFn = isRealMedia && !isExternalGuid(item.guid ?? "");
  const progress =
    item.ts && item.duration && item.duration > 0 ? Math.min(100, (item.ts / item.duration) * 100) : 0;
  const meta = showMeta ? buildCardMeta(item) : null;
  // [GH#6] 评分统一截到 1 位小数：TMDB 会给全精度浮点（如 7.444400420747814），
  // 直接渲染成超长数字串（mac 用户截图实锤）。string/number 两种类型都接。
  const ratingText = (() => {
    const raw = item.vote_average;
    if (!raw || raw === "0") return "";
    const n = typeof raw === "number" ? raw : parseFloat(String(raw));
    return Number.isFinite(n) && n > 0 ? n.toFixed(1) : "";
  })();

  const [watched, setWatched] = useState(item.watched === 1);
  const [favorited, setFavorited] = useState(item.is_favorite === 1);
  const [busyWatched, setBusyWatched] = useState(false);
  const [busyFavorite, setBusyFavorite] = useState(false);
  const [menuOpen, setMenuOpen] = useState(false);
  const [hovered, setHovered] = useState(false);
  const [imgLoaded, setImgLoaded] = useState(false);
  const [imgError, setImgError] = useState(false);
  const moreBtnRef = useRef<HTMLButtonElement | null>(null);
  const posterSrc = item.poster ? imgUrl(item.poster) : "";
  const showInteractiveOverlay = hovered || menuOpen;

  // 图片地址切换时重置骨架显隐与错误态（图片本身始终可见，绝不走 opacity:0，无竞态风险）
  useEffect(() => {
    setImgLoaded(false);
    setImgError(false);
  }, [posterSrc]);

  const imgRefCb = useCallback((el: HTMLImageElement | null) => {
    if (!el || !el.complete) return;
    if (el.naturalWidth > 0) {
      setImgLoaded(true);
    } else {
      setImgError(true);
      setImgLoaded(true);
    }
  }, []);

  // 换条目（列表复用节点）时重置本地状态
  useEffect(() => {
    setWatched(item.watched === 1);
    setFavorited(item.is_favorite === 1);
    setMenuOpen(false);
  }, [item.guid, item.watched, item.is_favorite]);

  // 首屏：合并本地降级已看标记 + 本地收藏状态（全部卡片共享单次 IPC 缓存，避免百次并发读盘）
  useEffect(() => {
    if (!isRealMedia) return;
    let alive = true;
    void loadWatchedOverrides().then((set) => {
      if (alive && set.has(item.guid)) setWatched(true);
    });
    if (item.is_favorite !== 1) {
      void loadFavoriteGuids().then((set) => {
        if (alive && set.has(item.guid)) setFavorited(true);
      });
    }
    return () => {
      alive = false;
    };
  }, [item.guid, isRealMedia, item.is_favorite]);

  // 跨页面实时同步收藏状态：按 guid 精准订阅（O(1) 派发，不遍历全站数百张卡片）
  useEffect(() => {
    if (!isRealMedia || !item.guid) return;
    return subscribeFavoriteChange((_changedGuid, nextFav) => {
      setFavorited(nextFav);
    }, item.guid);
  }, [item.guid, isRealMedia]);

  const stop = (e: MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
  };

  const onPlay = (e: MouseEvent) => {
    stop(e);
    void invoke("play_item", { guid: item.guid }).catch(() => {});
  };

  const onToggleWatched = async (e: MouseEvent) => {
    stop(e);
    if (busyWatched) return;
    setBusyWatched(true);
    try {
      const r = await invoke<{ watched: boolean; local: boolean }>("set_item_watched", {
        guid: item.guid,
        watched: !watched,
      });
      setWatched(!!r.watched);
      // 降级到本地时才需要覆盖集合；远程成功则清掉旧的本地痕迹
      setWatchedOverride(item.guid, !!r.local && !!r.watched);
      onWatchedChange?.(item, !!r.watched);
      showAppToast(r.watched ? "已标记为已观看" : "已标记为未观看");
    } catch {
      showAppToast("操作失败");
    } finally {
      setBusyWatched(false);
    }
  };

  const onToggleFavorite = async (e: MouseEvent) => {
    stop(e);
    if (busyFavorite) return;
    setBusyFavorite(true);
    // [lc-1744] 乐观更新：先翻转本地状态（心形立即实心/变空），失败再回滚 ——
    // 以前只在 await 成功后改 state，网络慢时点了没反馈，像「按钮坏了」。
    const prev = favorited;
    setFavorited(!prev);
    try {
      const r = await invoke<{ favorited: boolean }>("favorite_toggle", {
        item: { ...item, tvTitle: item.tv_title ?? "" },
      });
      setFavorited(!!r.favorited);
      setFavoriteCached(item.guid, !!r.favorited);
      onFavoriteChange?.(item, !!r.favorited);
    } catch {
      // 失败回滚到点击前的状态
      setFavorited(prev);
    } finally {
      setBusyFavorite(false);
    }
  };

  const menuItems = useMemo<CardMenuItem[]>(() => {
    if (!menuOpen) return [];
    const groups: CardMenuItem[][] = [];

    // 组 1：手动匹配影片 / 解除匹配影片（仅飞牛原生条目）
    const group1: CardMenuItem[] = [];
    if (canManageFn && onMatchMeta) {
      group1.push({
        key: "match-meta",
        label: "手动匹配影片",
        icon: <IcoMatchL size={15} strokeWidth={1.85} />,
        onClick: () => onMatchMeta(item),
      });
    }
    const canUnscrap =
      canManageFn &&
      onUnscrapMeta &&
      (item.type === "Movie" || item.type === "TV" || item.type === "Season" || item.type === "Episode") &&
      item.trim_id !== "";
    if (canUnscrap) {
      group1.push({
        key: "unscrap-meta",
        label: "解除匹配影片",
        icon: <IcoUnlinkL size={15} strokeWidth={1.85} />,
        onClick: () => onUnscrapMeta(item),
      });
    }
    if (group1.length) groups.push(group1);

    // 组 2：刷新元数据 / 编辑元数据
    const group2: CardMenuItem[] = [];
    if (onRefreshMeta) {
      group2.push({
        key: "refresh-meta",
        label: "刷新元数据",
        icon: <IcoRefreshL size={15} strokeWidth={1.85} />,
        onClick: () => onRefreshMeta(item),
      });
    }
    if (onEditMeta) {
      group2.push({
        key: "edit-meta",
        label: "编辑元数据",
        icon: <IcoEditMetaL size={15} strokeWidth={1.85} />,
        onClick: () => onEditMeta(item),
      });
    }
    if (group2.length) groups.push(group2);

    // 组 3：删除（仅飞牛原生条目）
    if (canManageFn && onDeleteMedia) {
      groups.push([
        {
          key: "delete-item",
          label: "删除",
          icon: <IcoTrashL size={15} strokeWidth={1.85} />,
          danger: true,
          onClick: () =>
            onDeleteMedia({
              guid: item.guid,
              title: item.title,
            }),
        },
      ]);
    }

    if (groups.length === 0) {
      return [
        {
          key: "show-detail",
          label: "查看详情",
          onClick: () => (onShowDetail ?? onOpen)(item),
        },
      ];
    }

    const flat: CardMenuItem[] = [];
    groups.forEach((g, idx) => {
      if (idx > 0) flat.push({ type: "divider", key: `div-${idx}` });
      flat.push(...g);
    });
    return flat;
  }, [menuOpen, canManageFn, item, onMatchMeta, onUnscrapMeta, onRefreshMeta, onEditMeta, onDeleteMedia, onShowDetail, onOpen]);

  return (
    <div
      className={`card${showMeta ? " card-meta-center" : ""}${menuOpen ? " is-menu-open" : ""}`}
      onClick={() => onOpen(item)}
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      onFocus={() => setHovered(true)}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setHovered(false);
      }}
      title={item.title}
    >
      <div className="poster-box">
        {posterSrc && !imgError ? (
          <>
            {/* [lc-114] 图片永远保持可见、绝不靠 opacity:0 隐藏；加载完成后卸载底层骨架屏，
                避免首页/媒体库上百张已加载海报下方仍持续运行无限 shimmer 重绘动画。 */}
            {!imgLoaded && <div className="poster-skeleton" />}
            <img
              ref={imgRefCb}
              src={posterSrc}
              loading="lazy"
              decoding="async"
              alt={item.title}
              onLoad={() => setImgLoaded(true)}
              onError={() => {
                setImgError(true);
                setImgLoaded(true);
              }}
            />
          </>
        ) : (
          <div className="poster-empty"><IcoFilmL size={22} strokeWidth={1.8} /></div>
        )}
        {isRealMedia ? (
          showInteractiveOverlay ? (
            /* [lc-1654] 飞牛同款四按钮覆盖层：仅悬停/菜单展开/获焦时按需挂载动态图标，
               避免首屏 300+ 张静态海报卡片同时常驻上千个 Framer Motion 动画控制器。 */
            <div className="poster-actions">
              <button
                className="pa-play pl-circle pl-md"
                onClick={onPlay}
                title="播放"
                aria-label="播放"
              >
                <PlayGlyph size={20} />
              </button>
              <div className="pa-row">
                <button
                  type="button"
                  className={`pa-btn${watched ? " is-on" : ""}`}
                  onClick={onToggleWatched}
                  title={watched ? "标记为未观看" : "标记为已观看"}
                  aria-label={watched ? "标记为未观看" : "标记为已观看"}
                  disabled={busyWatched}
                >
                  {busyWatched ? (
                    <IcoLoaderL size={17} strokeWidth={2} className="cam-spin" />
                  ) : watched ? (
                    <IcoEyeOffL size={18} strokeWidth={1.9} />
                  ) : (
                    <IcoEyeL size={18} strokeWidth={1.9} />
                  )}
                </button>
                <button
                  type="button"
                  className={`pa-btn pa-heart${favorited ? " is-on" : ""}`}
                  onClick={onToggleFavorite}
                  title={favorited ? "取消收藏" : "收藏"}
                  aria-label={favorited ? "取消收藏" : "收藏"}
                  disabled={busyFavorite}
                >
                  {busyFavorite ? (
                    <IcoLoaderL size={17} strokeWidth={2} className="cam-spin" />
                  ) : (
                    <IcoHeartL size={18} strokeWidth={1.9} className={favorited ? "fill" : undefined} />
                  )}
                </button>
                <button
                  ref={moreBtnRef}
                  type="button"
                  className={`pa-btn${menuOpen ? " is-menu-active" : ""}`}
                  onClick={(e) => {
                    stop(e);
                    setMenuOpen((v) => !v);
                  }}
                  title="更多"
                  aria-label="更多"
                  aria-haspopup="true"
                  aria-expanded={menuOpen}
                >
                  <IcoMoreL size={18} strokeWidth={2} />
                </button>
              </div>
              {menuOpen && (
                <CardActionMenu
                  open={menuOpen}
                  anchorRef={moreBtnRef}
                  items={menuItems}
                  onClose={() => setMenuOpen(false)}
                />
              )}
            </div>
          ) : null
        ) : (
          <div className="card-hover">
            <span className="play-pill pl-pill">
              {isPlayable ? (
                <>
                  <PlayGlyph size={13} />
                  播放
                </>
              ) : (
                "打开"
              )}
            </span>
          </div>
        )}
        {ratingText && (
          <span className="rating"><IcoStarL size={12} strokeWidth={2} className="rating-ico fill" /> {ratingText}</span>
        )}
        {progress > 0 && (
          <div className="progress">
            <div style={{ width: `${progress}%` }} />
          </div>
        )}
        {item.type === "Episode" && item.season_number != null && (
          <span className="ep-badge">
            S{item.season_number}E{item.episode_number ?? ""}
          </span>
        )}
        {watched && <span className="watched-badge"><IcoCheckL size={11} strokeWidth={2.2} /></span>}
      </div>
      <div className="card-title">{subtitle || item.title}</div>
      {subtitle && item.title !== subtitle && <div className="card-sub">{item.title}</div>}
      {meta && (meta.line || meta.remain) && (
        <div className="card-meta">
          {meta.line && <div className="card-meta-line">{meta.line}</div>}
          {meta.remain && <div className="card-meta-cont">{meta.remain}</div>}
        </div>
      )}
    </div>
  );
});

/** [lc-1407] 可横向翻页的一行（首页「继续观看」与各媒体库横排共用）。
 *
 *  为什么需要它：这两条横排是 `overflow-x: auto`，但本项目**全局隐藏了滚动条**
 *  （`* { scrollbar-width: none }`，WebView2 的 Fluent 滚动条无视 ::-webkit-scrollbar 才这么干的），
 *  而鼠标滚轮默认只滚纵向 —— 于是横排实际上"没有任何可用的滚动入口"
 *  （用户反馈：无法横向滑动）。这里改成**轮播同款雪佛龙箭头**翻页（用户指定）。
 *
 *  实现要点：
 *   - 翻页距离 = **可视宽度 × 0.9**（留一点重叠，让用户看得出是接着翻的），按 smooth 滚；
 *   - 到两端后对应箭头**自动淡出并禁用**（与轮播的 near 透明逻辑同一套观感）；
 *   - 箭头只在鼠标进入这一行时才显形（否则首页一屏里到处是箭头，很吵）；
 *   - 用 ResizeObserver 跟踪可视宽度，窗口缩放后翻页距离自动跟着变。
 */
