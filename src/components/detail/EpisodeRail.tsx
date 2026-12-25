import { memo, useEffect, useMemo, useRef, useState, type RefObject } from "react";
import {
  Check as IcoCheckL,
  Clapperboard as IcoClapL,
  LayoutGrid as IcoGridL,
  LayoutList as IcoListL,
} from "@/components/icons";
import { PlayGlyph, PlayingGlyph } from "../common/PlayGlyph";
import { WebrsPanel } from "../webrs/WebrsPanel";
import type { MetaTarget } from "./MetaEditModal";
import { fmtDur } from "../../lib/format";
import { imgUrl, tmdbImg } from "../../lib/images";
import { prefersReducedMotion } from "../../lib/motion";
import {
  EP_LABEL_KEY,
  EP_LABEL_MODES,
  EP_VIEW_KEY,
  epLabelOf,
  readEpLabelMode,
  readEpViewMode,
  seasonLabelOf,
  versionLabels,
  type EpLabelMode,
  type EpViewMode,
} from "./episodeUtils";
import type { BgmEpisodeRow, Episode, MediaItem, MediaVersion, Season } from "../../types";

export interface EpisodeRailProps {
  base: MediaItem;
  title: string;
  poster: string;
  movieBackdrop: string;
  isSeries: boolean;
  isMovie: boolean;
  noFnOS: boolean;
  isAnimeItem: boolean | undefined;
  bgmSubjectId: number;
  webrsOn: boolean;
  onlineMode: boolean;
  showingWebrs: boolean;
  playing: boolean;
  playingGuid: string | null;
  resumeAt: boolean;
  seasons: Season[];
  seasonIdx: number;
  episodes: Episode[];
  epsLoading: boolean;
  totalEps: number;
  seasonLibraryTotal: number;
  seriesFinished: boolean;
  lastAir: string;
  seasonEpInfo: { text: string; title: string } | null;
  resumeTarget: Episode | null;
  resumePct: number;
  versionGuid: string;
  mediaVersions: MediaVersion[];
  selectedMediaGuid: string;
  bgmEpByNum: Map<number, BgmEpisodeRow>;
  epWatchedManual: Record<string, boolean>;
  localWatched: Set<string>;
  currentStillMap: Record<number, string>;
  episodeThumbFallback: string;
  epListRef: RefObject<HTMLDivElement | null>;
  onUserTouchList: () => void;
  onSeasonChange: (idx: number) => void;
  onSelectVersion: (guid: string, mediaGuid: string) => void;
  onStartPlay: () => void;
  onPlayResume: (target: Episode) => void;
  onPlayEpisode: (guid: string) => void;
  onToggleEpWatched: (ep: Episode, current: boolean) => void;
  onOpenMeta: (target: MetaTarget) => void;
}

/**
 * 经典详情页右侧选集栏（支持网格/列表视图、集号格式切换、季轨道、多版本盒、在线资源面板）。
 * 独立持有 epLabelMode / epView 状态与 React.memo，切换视图风格或集号格式时不触发 DetailView 重渲染。
 */
export const EpisodeRail = memo(function EpisodeRail({
  base,
  title,
  poster,
  movieBackdrop,
  isSeries,
  isMovie,
  noFnOS,
  isAnimeItem,
  bgmSubjectId,
  webrsOn,
  onlineMode,
  showingWebrs,
  playing,
  playingGuid,
  resumeAt,
  seasons,
  seasonIdx,
  episodes,
  epsLoading,
  totalEps,
  seasonLibraryTotal,
  seriesFinished,
  lastAir,
  seasonEpInfo,
  resumeTarget,
  resumePct,
  versionGuid,
  mediaVersions,
  selectedMediaGuid,
  bgmEpByNum,
  epWatchedManual,
  localWatched,
  currentStillMap,
  episodeThumbFallback,
  epListRef,
  onUserTouchList,
  onSeasonChange,
  onSelectVersion,
  onStartPlay,
  onPlayResume,
  onPlayEpisode,
  onToggleEpWatched,
  onOpenMeta,
}: EpisodeRailProps) {
  const [epLabelMode, setEpLabelMode] = useState<EpLabelMode>(readEpLabelMode);
  useEffect(() => {
    try {
      localStorage.setItem(EP_LABEL_KEY, epLabelMode);
    } catch {
      /* ignore */
    }
  }, [epLabelMode]);

  const [epView, setEpView] = useState<EpViewMode>(readEpViewMode);
  useEffect(() => {
    try {
      localStorage.setItem(EP_VIEW_KEY, epView);
    } catch {
      /* ignore */
    }
  }, [epView]);

  const seasonRailRef = useRef<HTMLDivElement | null>(null);
  useEffect(() => {
    const el = seasonRailRef.current;
    if (!el) return;
    const btn = el.querySelector<HTMLElement>(".season-tab.active");
    if (!btn) return;
    const railRect = el.getBoundingClientRect();
    const btnRect = btn.getBoundingClientRect();
    const target = el.scrollLeft + (btnRect.left - railRect.left) - (el.clientWidth - btnRect.width) / 2;
    el.scrollTo({
      left: Math.max(0, target),
      behavior: prefersReducedMotion() ? "auto" : "smooth",
    });
  }, [seasonIdx, seasons.length]);

  const computedVersionLabels = useMemo(
    () => (mediaVersions.length > 1 ? versionLabels(mediaVersions) : []),
    [mediaVersions],
  );

  const webrsKind =
    Number(base.bgm_id ?? 0) > 0 || bgmSubjectId > 0 || isAnimeItem ? undefined : "maccms";
  const webrsPoster = poster || movieBackdrop || undefined;

  return (
    <aside className="dv2-right" style={isMovie ? { display: "none" } : undefined}>
      {!isSeries && !noFnOS && (
        <button
          className="dv2-solo-play pl-solid pl-h-md"
          disabled={playing}
          onClick={playing ? undefined : onStartPlay}
        >
          <PlayGlyph size={15} />
          <span>{playing ? "打开中…" : resumeAt ? "继续播放" : "播放"}</span>
        </button>
      )}

      {!showingWebrs && (
        <div className="dv2e-hd">
          <div className="dv2e-hd-top">
            {isSeries && (
              <div className="dv2e-hd-pills">
                {resumeTarget && (
                  <button
                    className="dv2e-play-btn"
                    disabled={playing}
                    onClick={() => onPlayResume(resumeTarget)}
                    title={
                      resumePct > 0
                        ? `从第 ${resumeTarget.episode_number ?? 1} 集的 ${resumePct}% 继续看`
                        : `继续看 第 ${resumeTarget.episode_number ?? 1} 集`
                    }
                  >
                    <PlayGlyph size={14} />
                    <span>
                      {playing ? "打开中…" : `继续看 第 ${resumeTarget.episode_number ?? 1} 集`}
                    </span>
                    {resumePct > 0 && <i className="dv2e-play-pct">{resumePct}%</i>}
                  </button>
                )}
                <span className={`dv2e-state${seriesFinished ? " done" : " airing"}`}>
                  {seriesFinished ? "已完结" : "连载中"}
                </span>
                <div className="dv2e-tools">
                  <div className="ep-mode" role="group" aria-label="集数显示样式">
                    {EP_LABEL_MODES.map((m) => (
                      <button
                        key={m.key}
                        type="button"
                        className={`ep-mode-btn${epLabelMode === m.key ? " active" : ""}`}
                        title={m.hint}
                        aria-pressed={epLabelMode === m.key}
                        onClick={() => setEpLabelMode(m.key)}
                      >
                        {m.label}
                      </button>
                    ))}
                  </div>
                  <div className="dv2e-view" role="group" aria-label="选集视图">
                    <button
                      type="button"
                      className={`dv2e-view-btn${epView === "grid" ? " active" : ""}`}
                      title="网格视图"
                      aria-label="网格视图"
                      aria-pressed={epView === "grid"}
                      onClick={() => setEpView("grid")}
                    >
                      <IcoGridL size={15} strokeWidth={2} />
                    </button>
                    <button
                      type="button"
                      className={`dv2e-view-btn${epView === "list" ? " active" : ""}`}
                      title="列表视图"
                      aria-label="列表视图"
                      aria-pressed={epView === "list"}
                      onClick={() => setEpView("list")}
                    >
                      <IcoListL size={15} strokeWidth={2} />
                    </button>
                  </div>
                </div>
              </div>
            )}

            {isSeries ? (
              <div className="dv2e-hd-meta">
                <h3 className="dv2e-hd-h">{noFnOS ? "总集数" : "已入库"}</h3>
                <span className="dv2e-meta-n">
                  {noFnOS
                    ? totalEps > 0
                      ? totalEps
                      : "—"
                    : `${episodes.length}${seasonLibraryTotal > 0 && seasonLibraryTotal !== episodes.length ? ` / ${seasonLibraryTotal}` : ""}`}{" "}
                  集
                </span>
                {seasonEpInfo && (
                  <span className="dv2e-meta-season" title={seasonEpInfo.title || undefined}>
                    {seasonEpInfo.text}
                  </span>
                )}
                {lastAir && <span className="dv2e-meta-d">更新至 {String(lastAir).slice(0, 10)}</span>}
              </div>
            ) : (
              <h3 className="dv2e-hd-h">选集</h3>
            )}
          </div>

          {isSeries && versionGuid && mediaVersions.length > 1 && (
            <div className="dv2e-versions" role="group" aria-label="选择版本">
              <span className="dv2e-versions-h">版本</span>
              {mediaVersions.map((v, i) => {
                const label = computedVersionLabels[i];
                return (
                  <button
                    key={v.media_guid}
                    type="button"
                    className={`dv2e-version${v.media_guid === selectedMediaGuid ? " active" : ""}`}
                    title={label}
                    aria-pressed={v.media_guid === selectedMediaGuid}
                    onClick={() => onSelectVersion(versionGuid, v.media_guid)}
                  >
                    {label}
                  </button>
                );
              })}
            </div>
          )}

          {isSeries && seasons.length > 1 && (
            <div className="dv2e-seasons">
              <div className="season-tabs" ref={seasonRailRef} role="tablist" aria-label="选择季">
                {seasons.map((sn, i) => {
                  const sl = seasonLabelOf(sn, i);
                  return (
                    <button
                      key={sn.guid}
                      type="button"
                      role="tab"
                      aria-selected={i === seasonIdx}
                      className={`season-tab ${i === seasonIdx ? "active" : ""}`}
                      title={`${sl.no}${sl.name ? ` · ${sl.name}` : ""}`}
                      onClick={() => onSeasonChange(i)}
                    >
                      <span className="season-no">{sl.no}</span>
                      {sl.name && <span className="season-name">{sl.name}</span>}
                    </button>
                  );
                })}
              </div>
              <select
                className="season-select"
                aria-label="选择季"
                value={seasonIdx}
                onChange={(e) => onSeasonChange(Number(e.target.value))}
              >
                {seasons.map((sn, i) => {
                  const sl = seasonLabelOf(sn, i);
                  return (
                    <option key={sn.guid} value={i}>
                      {sl.no}
                      {sl.name ? ` · ${sl.name}` : ""}
                    </option>
                  );
                })}
              </select>
            </div>
          )}
        </div>
      )}

      <div
        ref={epListRef}
        className={`dv2e-list${isSeries && epView === "grid" ? " dv2e-list-grid" : ""}${
          showingWebrs ? " dv2e-list-solo" : ""
        }`}
        onWheel={onUserTouchList}
        onTouchStart={onUserTouchList}
        onPointerDown={onUserTouchList}
      >
        {onlineMode ? (
          webrsOn ? (
            <WebrsPanel title={title || base.title} kind={webrsKind} poster={webrsPoster} />
          ) : (
            <div className="empty">
              在线资源搜索未开启 —— 到「设置 → 播放器」打开「在线资源搜索」开关后，再用 Switch 切换
            </div>
          )
        ) : !isSeries ? (
          noFnOS && webrsOn ? (
            <WebrsPanel title={title || base.title} kind={webrsKind} poster={webrsPoster} />
          ) : (
            <div className="empty">
              {webrsOn
                ? "电影条目 · 本片在库内：点上方「播放」起播；Switch 可切在线资源搜索"
                : "本条目不是剧集"}
            </div>
          )
        ) : episodes.length === 0 && seasons.length === 0 && !noFnOS ? (
          epView === "grid" ? (
            <div className="dv2e-grid" aria-hidden="true">
              {Array.from({ length: 12 }, (_, i) => (
                <div className="dv2e-cell dv2e-cell-sk" key={`skg${i}`} />
              ))}
            </div>
          ) : (
            [0, 1, 2, 3].map((i) => (
              <div className="dv2e-row" key={`sk${i}`}>
                <div className="dv2e-thumb">
                  <div className="dsk dsk-dthumb" />
                </div>
                <div className="dv2e-main">
                  <div className="dsk dsk-sline" />
                  <div className={`dsk dsk-sline${i % 2 ? " short" : ""}`} />
                  <div className="dsk dsk-sline short" />
                </div>
              </div>
            ))
          )
        ) : episodes.length === 0 ? (
          epsLoading ? (
            <div className="empty">加载中…</div>
          ) : noFnOS && webrsOn ? (
            <WebrsPanel title={title || base.title} kind={webrsKind} poster={webrsPoster} />
          ) : webrsOn ? (
            <div className="empty">本季暂无剧集 · Switch 可切在线资源搜索</div>
          ) : noFnOS ? (
            <div className="empty">未查询到资源</div>
          ) : (
            <div className="empty">暂无剧集</div>
          )
        ) : epView === "grid" ? (
          <div className="dv2e-grid" data-label={epLabelMode} role="list" aria-label="选集">
            {episodes.map((ep, i) => {
              const num = ep.episode_number ?? i + 1;
              const sNo =
                Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
              const epLabel = epLabelOf(num, sNo, epLabelMode);
              const bgmEp = bgmEpByNum.get(num);
              const sub = String(bgmEp?.name_cn || bgmEp?.name || "").trim();
              const progress =
                ep.ts && ep.duration && ep.duration > 0 ? Math.min(100, (ep.ts / ep.duration) * 100) : 0;
              const seen =
                epWatchedManual[ep.guid] ??
                (localWatched.has(ep.guid) || Number(ep.watched) === 1 || progress >= 80);
              const isEpPlaying = playingGuid === ep.guid;
              return (
                <div
                  key={ep.guid}
                  role="listitem"
                  tabIndex={0}
                  data-ep-guid={ep.guid}
                  data-ep-num={String(num)}
                  className={`dv2e-cell${isEpPlaying ? " playing" : ""}${seen ? " seen" : ""}`}
                  title={`播放 ${epLabel}`}
                  onClick={() => onPlayEpisode(ep.guid)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" || e.key === " ") {
                      e.preventDefault();
                      onPlayEpisode(ep.guid);
                    }
                  }}
                >
                  <span className="dv2e-cell-no">{epLabel}</span>
                  <button
                    type="button"
                    className={`dv2e-cell-mark${seen ? " on" : ""}`}
                    title={seen ? "已看（点击取消标记）" : "标记为已看"}
                    aria-pressed={seen}
                    onClick={(e) => {
                      e.stopPropagation();
                      onToggleEpWatched(ep, seen);
                    }}
                  >
                    <IcoCheckL size={10} strokeWidth={2.4} />
                  </button>
                  {progress > 0 && (
                    <span className="dv2e-cell-prog" aria-hidden="true">
                      <i style={{ width: `${progress}%` }} />
                    </span>
                  )}
                  <button
                    className="dv2e-cell-meta"
                    title="本集元数据（编辑 / 手动匹配 / 解除匹配 / 刷新）"
                    onClick={(e) => {
                      e.stopPropagation();
                      onOpenMeta({
                        guid: ep.guid,
                        title: `第 ${num} 集${ep.title ? `. ${ep.title}` : sub ? `. ${sub}` : ""}`,
                        type: "TV",
                        seriesGuid: base.guid,
                        seriesTitle: title || base.title,
                        seasonNumber: ep.season_number,
                        episodeNumber: ep.episode_number ?? num,
                        isEpisode: true,
                        isAnime: isAnimeItem,
                      });
                    }}
                  >
                    ⋯
                  </button>
                </div>
              );
            })}
          </div>
        ) : (
          episodes.map((ep, i) => {
            const num = ep.episode_number ?? i + 1;
            const sNo =
              Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
            const epLabel = epLabelOf(num, sNo, epLabelMode);
            const bgmEp = bgmEpByNum.get(num);
            const sub = String(bgmEp?.name_cn || bgmEp?.name || "").trim();
            const desc = String(ep.overview || bgmEp?.desc || "").trim();
            const progress =
              ep.ts && ep.duration && ep.duration > 0 ? Math.min(100, (ep.ts / ep.duration) * 100) : 0;
            const seen =
              epWatchedManual[ep.guid] ??
              (localWatched.has(ep.guid) || Number(ep.watched) === 1 || progress >= 80);
            const isEpPlaying = playingGuid === ep.guid;
            const thumb = ep.poster
              ? imgUrl(ep.poster)
              : currentStillMap[num]
                ? imgUrl(tmdbImg(currentStillMap[num], "w300"))
                : episodeThumbFallback;
            return (
              <div
                key={ep.guid}
                data-ep-guid={ep.guid}
                data-ep-num={String(num)}
                className={`dv2e-row${isEpPlaying ? " playing" : ""}${seen ? " seen" : ""}`}
                onClick={() => onPlayEpisode(ep.guid)}
                title={`播放 ${epLabel}`}
              >
                <div className="dv2e-thumb">
                  {thumb ? (
                    <img src={thumb} loading="lazy" alt="" draggable={false} />
                  ) : (
                    <div className="poster-empty">
                      <IcoClapL size={18} strokeWidth={1.8} />
                    </div>
                  )}
                  <div className="dv2e-actions">
                    <span className="dv2e-play pl-circle pl-xs">
                      {isEpPlaying ? <PlayingGlyph size={13} /> : <PlayGlyph size={11} />}
                    </span>
                    {seen && (
                      <span className="ep-mark seen">
                        <IcoCheckL size={11} strokeWidth={2.2} /> 已看
                      </span>
                    )}
                    {!seen && progress > 0 && (
                      <span className="ep-mark now">看到 {Math.round(progress)}%</span>
                    )}
                  </div>
                  <button
                    type="button"
                    className={`dv2e-watched-btn${seen ? " on" : ""}`}
                    title={seen ? "已看（点击取消标记）" : "标记为已看"}
                    aria-pressed={seen}
                    onClick={(e) => {
                      e.stopPropagation();
                      onToggleEpWatched(ep, seen);
                    }}
                  >
                    <IcoCheckL size={11} strokeWidth={2.2} />
                  </button>
                  <button
                    className="dv2e-meta-btn"
                    title="本集元数据（编辑 / 手动匹配 / 解除匹配 / 刷新）"
                    onClick={(e) => {
                      e.stopPropagation();
                      onOpenMeta({
                        guid: ep.guid,
                        title: `第 ${num} 集${ep.title ? `. ${ep.title}` : sub ? `. ${sub}` : ""}`,
                        type: "TV",
                        seriesGuid: base.guid,
                        seriesTitle: title || base.title,
                        seasonNumber: ep.season_number,
                        episodeNumber: ep.episode_number ?? num,
                        isEpisode: true,
                        isAnime: isAnimeItem,
                      });
                    }}
                  >
                    ⋯
                  </button>
                  {progress > 0 && (
                    <div className="progress">
                      <div style={{ width: `${progress}%` }} />
                    </div>
                  )}
                </div>
                <div className="dv2e-main">
                  <div className="dv2e-t">
                    <span className="dv2e-name">
                      <span className="dv2e-epno">{epLabel}</span>
                      {ep.title ? `. ${ep.title}` : sub ? `. ${sub}` : ""}
                    </span>
                    {ep.quality && <span className="ep-quality">{ep.quality}</span>}
                  </div>
                  {desc && <p className="dv2e-desc">{desc}</p>}
                  {fmtDur(ep.duration) && <div className="dv2e-dur">{fmtDur(ep.duration)}</div>}
                </div>
              </div>
            );
          })
        )}
      </div>
    </aside>
  );
});
