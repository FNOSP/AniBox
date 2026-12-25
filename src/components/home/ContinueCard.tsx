/* 首页「继续观看」卡片组件：
 * - 同时适配普通横滑模式（misty）与放映厅首屏模式（spotlight / heroMode）；
 * - 完整接入飞牛网页端悬浮操作栏（已看 / 收藏 / 更多）与 Portal 下拉菜单
 *   （从“继续观看”中移除 / 继续播放 / 从头开始播放 / 删除视频）；
 * - 严格区分 guid（剧级，用于点卡片进详情）与 playGuid（单集/电影真实 guid，
 *   用于播放、已看、收藏、从继续观看移除、从头播放、删除视频）。 */
import { memo, useEffect, useMemo, useRef, useState, type MouseEvent } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  CircleMinus as IcoMinusL,
  Eye as IcoEyeL,
  EyeOff as IcoEyeOffL,
  Film as IcoFilmL,
  Heart as IcoHeartL,
  Loader2 as IcoLoaderL,
  MoreHorizontal as IcoMoreL,
  PlayCircle as IcoPlayCircleL,
  RotateCcw as IcoRestartL,
  Trash2 as IcoTrashL,
} from "@/components/icons";
import { CardActionMenu, type CardMenuItem } from "../common/CardActionMenu";
import type { DeleteMediaTarget } from "../common/DeleteMediaModal";
import { PlayGlyph } from "../common/PlayGlyph";
import { loadFavoriteGuids, setFavoriteCached, subscribeFavoriteChange } from "../../lib/favorites";
import { pick } from "../../lib/format";
import { imgUrl } from "../../lib/images";
import { showAppToast } from "../../lib/metaApply";
import { loadWatchedOverrides, setWatchedOverride } from "../../lib/watched";
import type { MediaItem, PlayItem, PlayTarget } from "../../types";

/** 去掉标题里的装饰性音乐符号（飞牛单集标题常见 ♪ ♫ 等） */
const stripDecor = (s: string) => s.replace(/[♪♫♬♩🎵🎶]/g, "").replace(/\s{2,}/g, " ").trim();

const isExternalSource = (guid: string) =>
  guid.startsWith("fncloud:") || guid.startsWith("fnemby:") || guid.startsWith("guest-");

export const ContinueCard = memo(function ContinueCard({
  raw,
  heroMode,
  onPlay,
  onOpenItem,
  onRemoved,
  onDeleteMedia,
}: {
  raw: PlayItem;
  heroMode: boolean;
  onPlay: (t: PlayTarget) => void;
  onOpenItem: (item: MediaItem) => void;
  /** 从「继续观看」移除或标已看后，通知父级从 continueList 移除该卡片 */
  onRemoved?: (guid: string, playGuid: string) => void;
  /** 触发两步确认删除视频弹窗 */
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
}) {
  const guid = String(pick(raw, ["guid"]) ?? "");
  const playGuid = String(pick(raw, ["playGuid", "play_guid"]) ?? "") || guid;
  const rawTitle = stripDecor(String(pick(raw, ["title"]) ?? ""));
  const tvTitle = stripDecor(String(pick(raw, ["tv_title", "tvTitle"]) ?? ""));
  const type = String(pick(raw, ["type"]) ?? "");
  const poster = pick(raw, ["poster"]) as string | undefined;
  const ts = Number(pick(raw, ["ts"]) ?? 0);
  const duration = Number(pick(raw, ["duration"]) ?? 0);
  const sn = Number(pick(raw, ["season_number", "seasonNumber"]) ?? 0);
  const en = Number(pick(raw, ["episode_number", "episodeNumber"]) ?? 0);
  const initialWatched = Number(pick(raw, ["watched"]) ?? 0) === 1;
  const initialFav = Number(pick(raw, ["is_favorite", "isFavorite"]) ?? 0) === 1;
  const isEpisode = type === "Episode" || (type === "TV" && en > 0);
  const canManageFn = !isExternalSource(playGuid);

  const mainTitle = tvTitle || rawTitle;
  const progress = duration > 0 ? Math.min(100, (ts / duration) * 100) : 0;
  const epLabel = isEpisode && en > 0 ? `第 ${en} 集` : "";
  const epTitle = rawTitle && rawTitle !== mainTitle && rawTitle !== epLabel ? rawTitle : "";
  const remainLabel =
    initialWatched || (duration > 0 && ts >= duration)
      ? "已看完"
      : duration > 0 && ts > 0
        ? `剩余 ${Math.max(1, Math.round((duration - ts) / 60))} 分钟`
        : duration === 0 && ts > 0
          ? `已看 ${Math.max(1, Math.round(ts / 60))} 分钟`
          : "";
  const epCombined =
    [epLabel, epTitle].filter(Boolean).join(" ") || (type === "Movie" ? "电影" : "");
  const sub =
    [epLabel, epTitle, remainLabel].filter(Boolean).join(" · ") ||
    (type === "Movie" ? "电影" : "");

  const [watched, setWatched] = useState(initialWatched);
  const [favorited, setFavorited] = useState(initialFav);
  const [busyWatched, setBusyWatched] = useState(false);
  const [busyFavorite, setBusyFavorite] = useState(false);
  const [busyMenu, setBusyMenu] = useState(false);
  const [menuOpen, setMenuOpen] = useState(false);
  const [hovered, setHovered] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [imgErr, setImgErr] = useState(false);
  const moreBtnRef = useRef<HTMLButtonElement | null>(null);
  const removeTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (removeTimerRef.current !== null) window.clearTimeout(removeTimerRef.current);
    };
  }, []);

  useEffect(() => {
    setImgErr(false);
  }, [poster]);

  useEffect(() => {
    setWatched(initialWatched);
    setFavorited(initialFav);
    setMenuOpen(false);
    setRemoving(false);
  }, [guid, playGuid, initialWatched, initialFav]);

  useEffect(() => {
    let alive = true;
    void loadWatchedOverrides().then((set) => {
      if (alive && (set.has(playGuid) || set.has(guid))) setWatched(true);
    });
    if (!initialFav) {
      void loadFavoriteGuids().then((set) => {
        if (alive && (set.has(playGuid) || set.has(guid))) setFavorited(true);
      });
    }
    return () => {
      alive = false;
    };
  }, [guid, playGuid, initialFav]);

  // 跨页面实时同步收藏状态（按 guid 精准 O(1) 订阅）
  useEffect(() => {
    return subscribeFavoriteChange(
      (_changedGuid, nextFav) => {
        setFavorited(nextFav);
      },
      [playGuid, guid],
    );
  }, [guid, playGuid]);

  const stop = (e: MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
  };

  const triggerRemoveAnim = () => {
    setRemoving(true);
    if (removeTimerRef.current !== null) window.clearTimeout(removeTimerRef.current);
    removeTimerRef.current = window.setTimeout(() => {
      removeTimerRef.current = null;
      onRemoved?.(guid, playGuid);
    }, 260);
  };

  const onToggleWatched = async (e: MouseEvent) => {
    stop(e);
    if (busyWatched || removing) return;
    setBusyWatched(true);
    try {
      const r = await invoke<{ watched: boolean; local: boolean }>("set_item_watched", {
        guid: playGuid,
        watched: !watched,
      });
      const next = !!r.watched;
      setWatched(next);
      setWatchedOverride(playGuid, !!r.local && next);
      showAppToast(next ? "已标记为已观看" : "已标记为未观看");
      // 对齐飞牛网页端：在「继续观看」中标记为已观看后，卡片左滑淡出并移出列表
      if (next) {
        triggerRemoveAnim();
      }
    } catch (err) {
      showAppToast(`操作失败：${String(err)}`);
    } finally {
      setBusyWatched(false);
    }
  };

  const onToggleFavorite = async (e: MouseEvent) => {
    stop(e);
    if (busyFavorite || removing) return;
    setBusyFavorite(true);
    const prev = favorited;
    setFavorited(!prev);
    try {
      const r = await invoke<{ favorited: boolean }>("favorite_toggle", {
        item: {
          guid: playGuid,
          title: rawTitle || mainTitle,
          tvTitle,
          poster,
          type: isEpisode ? "Episode" : type || "Movie",
          seasonNumber: sn,
          episodeNumber: en,
          is_favorite: prev ? 1 : 0,
          fromContinue: true,
        },
      });
      const next = !!r.favorited;
      setFavorited(next);
      setFavoriteCached(playGuid, next);
      showAppToast(next ? "已加入收藏" : "已取消收藏");
    } catch {
      setFavorited(prev);
      showAppToast("收藏操作失败");
    } finally {
      setBusyFavorite(false);
    }
  };

  const handleRemoveFromContinue = async () => {
    if (busyMenu || removing) return;
    setBusyMenu(true);
    try {
      await invoke("delete_play_record", { guid: playGuid });
      showAppToast("已从“继续观看”中移除");
      triggerRemoveAnim();
    } catch (err) {
      showAppToast(`移除失败：${String(err)}`);
    } finally {
      setBusyMenu(false);
    }
  };

  const menuItems = useMemo<CardMenuItem[]>(() => {
    if (!menuOpen) return [];
    const list: CardMenuItem[] = [];
    if (canManageFn) {
      list.push({
        key: "remove-continue",
        label: "从“继续观看”中移除",
        icon: <IcoMinusL size={15} strokeWidth={1.85} />,
        onClick: () => void handleRemoveFromContinue(),
      });
    }
    list.push(
      {
        key: "continue-play",
        label: "继续播放",
        icon: <IcoPlayCircleL size={15} strokeWidth={1.85} />,
        onClick: () => onPlay({ guid: playGuid, title: rawTitle || mainTitle, tvTitle }),
      },
      {
        key: "restart-play",
        label: "从头开始播放",
        icon: <IcoRestartL size={15} strokeWidth={1.85} />,
        onClick: () =>
          onPlay({ guid: playGuid, title: rawTitle || mainTitle, tvTitle, fromStart: true }),
      },
    );
    if (canManageFn && onDeleteMedia) {
      const delSub =
        isEpisode && en > 0 ? `第 ${sn > 0 ? sn : 1} 季 第 ${en} 集` : undefined;
      list.push(
        { type: "divider", key: "div-danger" },
        {
          key: "delete-video",
          label: "删除视频",
          icon: <IcoTrashL size={15} strokeWidth={1.85} />,
          danger: true,
          onClick: () =>
            onDeleteMedia({
              guid: playGuid,
              title: mainTitle,
              subtitle: delSub,
            }),
        },
      );
    }
    return list;
  }, [menuOpen, canManageFn, playGuid, rawTitle, mainTitle, tvTitle, isEpisode, sn, en, onPlay, onDeleteMedia]);

  return (
    <div
      className={`card continue-card${menuOpen ? " is-menu-open" : ""}${
        removing ? " is-removing" : ""
      }`}
      onMouseEnter={() => setHovered(true)}
      onMouseLeave={() => setHovered(false)}
      onFocus={() => setHovered(true)}
      onBlur={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setHovered(false);
      }}
      onClick={() => {
        if (removing) return;
        onOpenItem({
          guid,
          title: mainTitle,
          tv_title: tvTitle || undefined,
          type,
          poster,
          season_number: sn,
          episode_number: en,
          ts,
          duration,
        });
      }}
    >
      <div className="poster-box wide">
        {poster && imgUrl(poster) && !imgErr ? (
          <img
            src={imgUrl(poster)}
            loading="lazy"
            alt={mainTitle}
            onError={() => setImgErr(true)}
          />
        ) : (
          <div className="poster-empty poster-empty-wide" aria-hidden="true">
            <span className="poster-empty-badge">
              <IcoFilmL size={20} strokeWidth={1.8} />
            </span>
          </div>
        )}

        {/* 悬浮暗幕与操作层：悬停/展开菜单时按需挂载动态图标 */}
        {(hovered || menuOpen) && (
          <div className="continue-actions">
            <button
              type="button"
              className="continue-play pl-circle pl-sm"
              title="继续播放"
              aria-label="继续播放"
              onClick={(e) => {
                stop(e);
                onPlay({ guid: playGuid, title: rawTitle || mainTitle, tvTitle });
              }}
            >
              <PlayGlyph size={16} />
            </button>

            <div className="pa-row continue-pa-row">
              <button
                type="button"
                className={`pa-btn${watched ? " is-on" : ""}`}
                onClick={onToggleWatched}
                title={watched ? "标记为未观看" : "标记为已观看"}
                aria-label={watched ? "标记为未观看" : "标记为已观看"}
                disabled={busyWatched}
              >
                {busyWatched ? (
                  <IcoLoaderL size={16} strokeWidth={2} className="cam-spin" />
                ) : watched ? (
                  <IcoEyeOffL size={17} strokeWidth={1.9} />
                ) : (
                  <IcoEyeL size={17} strokeWidth={1.9} />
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
                  <IcoLoaderL size={16} strokeWidth={2} className="cam-spin" />
                ) : (
                  <IcoHeartL
                    size={17}
                    strokeWidth={1.9}
                    className={favorited ? "fill" : undefined}
                  />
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
                disabled={busyMenu}
              >
                {busyMenu ? (
                  <IcoLoaderL size={16} strokeWidth={2} className="cam-spin" />
                ) : (
                  <IcoMoreL size={17} strokeWidth={2} />
                )}
              </button>
            </div>
          </div>
        )}

        {menuOpen && (
          <CardActionMenu
            open={menuOpen}
            anchorRef={moreBtnRef}
            items={menuItems}
            onClose={() => setMenuOpen(false)}
          />
        )}

        {!heroMode && progress > 0 && (
          <div className="progress">
            <div style={{ width: `${progress}%` }} />
          </div>
        )}
        {isEpisode && en > 0 && (
          <span className="ep-badge">
            S{sn > 0 ? sn : 1}E{en}
          </span>
        )}
      </div>

      {heroMode ? (
        <div className="sphot-cont-dock">
          <div className="card-title">{mainTitle}</div>
          {(epCombined || remainLabel) && (
            <div className="sphot-cont-meta">
              {epCombined && <span className="sphot-cont-ep">{epCombined}</span>}
              {remainLabel && <span className="sphot-cont-rem">{remainLabel}</span>}
            </div>
          )}
        </div>
      ) : (
        <>
          <div className="card-title">{mainTitle}</div>
          {sub && <div className="card-sub">{sub}</div>}
        </>
      )}
    </div>
  );
});
