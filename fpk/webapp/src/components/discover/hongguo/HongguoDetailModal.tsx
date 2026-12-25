// components/discover/hongguo/HongguoDetailModal.tsx —— 红果短剧详情与选集浮层（30 集分组 + 多季切换 + 收藏）。
import { useEffect, useMemo, useState } from "react";
import { createPortal } from "react-dom";
import { Film as IcoFilm, Play as IcoPlay, Star as IcoStar, X as IcoClose } from "@/components/icons";
import {
  fetchHongguoEpisodes,
  fetchHongguoSeasons,
  hongguoImgUrl,
  type HongguoDramaItem,
  type HongguoEpisodeItem,
  type HongguoSeasonLink,
} from "../../../lib/builtinDuanjuApi";
import { formatDuanjuClock, formatEpisodeLabel, pickDramaCover, pickDramaIntro, pickDramaTags } from "./types";

const EP_GROUP_SIZE = 30;

export function HongguoDetailModal({
  drama,
  isFav,
  lastEpIndex,
  lastPositionSec,
  lastDurationSec,
  onToggleFav,
  onClose,
  onSwitchDrama,
  onPlayEpisode,
}: {
  drama: HongguoDramaItem;
  isFav: boolean;
  lastEpIndex?: number;
  lastPositionSec?: number;
  lastDurationSec?: number;
  onToggleFav: () => void;
  onClose: () => void;
  onSwitchDrama: (next: HongguoDramaItem) => void;
  onPlayEpisode: (metaTitle: string, episodes: HongguoEpisodeItem[], index: number, startSec?: number) => void;
}) {
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState("");
  const [meta, setMeta] = useState<HongguoDramaItem>(drama);
  const [episodes, setEpisodes] = useState<HongguoEpisodeItem[]>([]);
  const [seasons, setSeasons] = useState<HongguoSeasonLink[]>([]);
  const [groupIdx, setGroupIdx] = useState(0);

  useEffect(() => {
    let alive = true;
    setLoading(true);
    setErr("");
    setMeta(drama);
    setEpisodes([]);
    setSeasons([]);
    setGroupIdx(0);

    fetchHongguoEpisodes(drama.series_id)
      .then((res) => {
        if (!alive) return;
        const merged: HongguoDramaItem = {
          ...drama,
          ...(res.meta || {}),
          series_id: drama.series_id,
          title: String(res.meta?.title || drama.title || ""),
        };
        const eps = Array.isArray(res.episodes) ? res.episodes : [];
        setMeta(merged);
        setEpisodes(eps);
        if (typeof lastEpIndex === "number" && lastEpIndex >= 0 && lastEpIndex < eps.length) {
          setGroupIdx(Math.floor(lastEpIndex / EP_GROUP_SIZE));
        }
        // 异步查询同系列其他季
        void fetchHongguoSeasons(drama.series_id, merged.title, merged.copyright)
          .then((list) => {
            if (alive) setSeasons(list.filter((s) => s.series_id && s.series_id !== drama.series_id));
          })
          .catch(() => {});
      })
      .catch((e) => {
        if (alive) setErr(e instanceof Error ? e.message : String(e));
      })
      .finally(() => {
        if (alive) setLoading(false);
      });

    return () => {
      alive = false;
    };
  }, [drama.series_id]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  const groups = useMemo(() => {
    const out: { label: string; start: number; items: HongguoEpisodeItem[] }[] = [];
    for (let i = 0; i < episodes.length; i += EP_GROUP_SIZE) {
      const slice = episodes.slice(i, i + EP_GROUP_SIZE);
      const firstNo = slice[0]?.index || i + 1;
      const lastNo = slice[slice.length - 1]?.index || i + slice.length;
      out.push({ label: `${firstNo}-${lastNo}`, start: i, items: slice });
    }
    return out;
  }, [episodes]);

  const curGroup = groups[groupIdx] ?? groups[0];
  const coverUrl = hongguoImgUrl(pickDramaCover(meta));
  const intro = pickDramaIntro(meta);
  const tags = pickDramaTags(meta);
  const hasResume = typeof lastEpIndex === "number" && lastEpIndex >= 0 && lastEpIndex < episodes.length;
  const resumeIdx = hasResume ? lastEpIndex : 0;
  const resumeStartSec =
    hasResume &&
    typeof lastPositionSec === "number" &&
    lastPositionSec > 3 &&
    (!lastDurationSec || lastPositionSec < lastDurationSec - 5)
      ? lastPositionSec
      : 0;

  return createPortal(
    <div className="hg-modal-mask" onClick={onClose} role="dialog" aria-modal="true" aria-label={meta.title}>
      <div className="hg-modal" onClick={(e) => e.stopPropagation()}>
        <div className="hg-modal-head">
          <div className="hg-modal-poster">
            {coverUrl ? (
              <img src={coverUrl} alt="" loading="lazy" draggable={false} />
            ) : (
              <IcoFilm size={28} strokeWidth={1.6} />
            )}
          </div>
          <div className="hg-modal-meta">
            <div className="hg-modal-title-row">
              <h3>{meta.title || "未命名短剧"}</h3>
              <div className="hg-modal-head-actions">
                <button
                  type="button"
                  className={`hg-icon-btn${isFav ? " on" : ""}`}
                  onClick={onToggleFav}
                  aria-label={isFav ? "取消收藏" : "收藏"}
                  title={isFav ? "取消收藏" : "收藏"}
                >
                  <IcoStar size={16} />
                </button>
                <button type="button" className="hg-icon-btn" onClick={onClose} aria-label="关闭">
                  <IcoClose size={16} />
                </button>
              </div>
            </div>

            <div className="hg-modal-badges">
              {episodes.length > 0 && <span className="hg-badge">全 {episodes.length} 集</span>}
              {meta.score && <span className="hg-badge">{String(meta.score)} 分</span>}
              {meta.status && <span className="hg-badge">{String(meta.status)}</span>}
              {tags.slice(0, 4).map((t) => (
                <span key={t} className="hg-badge is-soft">
                  {t}
                </span>
              ))}
            </div>

            {intro && <p className="hg-modal-intro">{intro}</p>}

            <div className="hg-modal-cta">
              <button
                type="button"
                className="hg-play-btn"
                disabled={loading || episodes.length === 0}
                onClick={() => onPlayEpisode(meta.title || drama.title, episodes, resumeIdx, resumeStartSec)}
              >
                <IcoPlay size={15} />
                <span>
                  {hasResume
                    ? `续播 第 ${episodes[resumeIdx]?.index || resumeIdx + 1} 集${resumeStartSec > 3 ? ` ${formatDuanjuClock(resumeStartSec)}` : ""}`
                    : "立即播放"}
                </span>
              </button>
            </div>
          </div>
        </div>

        {seasons.length > 0 && (
          <div className="hg-seasons">
            <span className="hg-seasons-label">关联季</span>
            <div className="hg-seasons-row">
              {seasons.map((s) => (
                <button
                  key={s.series_id}
                  type="button"
                  className="hg-chip"
                  onClick={() =>
                    onSwitchDrama({
                      series_id: s.series_id,
                      title: s.title,
                      cover: s.cover,
                      episode_count: s.episode_count,
                      copyright: s.copyright,
                    })
                  }
                >
                  {s.title}
                </button>
              ))}
            </div>
          </div>
        )}

        <div className="hg-modal-body">
          {loading ? (
            <div className="hg-state">正在加载选集…</div>
          ) : err ? (
            <div className="hg-state is-err">{err}</div>
          ) : episodes.length === 0 ? (
            <div className="hg-state">暂无可播放剧集</div>
          ) : (
            <>
              {groups.length > 1 && (
                <div className="hg-ep-groups">
                  {groups.map((g, i) => (
                    <button
                      key={g.label}
                      type="button"
                      className={`hg-chip${i === groupIdx ? " on" : ""}`}
                      onClick={() => setGroupIdx(i)}
                    >
                      {g.label}
                    </button>
                  ))}
                </div>
              )}
              <div className="hg-ep-grid">
                {(curGroup?.items ?? []).map((ep, localIdx) => {
                  const globalIdx = (curGroup?.start ?? 0) + localIdx;
                  const active = globalIdx === lastEpIndex;
                  return (
                    <button
                      key={`${ep.vid}-${globalIdx}`}
                      type="button"
                      className={`hg-ep-btn${active ? " on" : ""}`}
                      onClick={() => onPlayEpisode(meta.title || drama.title, episodes, globalIdx, active ? resumeStartSec : 0)}
                      title={formatEpisodeLabel(ep, globalIdx)}
                    >
                      {ep.index > 0 ? ep.index : globalIdx + 1}
                    </button>
                  );
                })}
              </div>
            </>
          )}
        </div>
      </div>
    </div>,
    document.body,
  );
}
