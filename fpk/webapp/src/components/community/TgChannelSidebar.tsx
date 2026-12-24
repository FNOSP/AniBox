/* Telegram 频道右侧信息栏（复刻 Telegram Desktop Channel Info 侧栏）：
   · 基于当前频道已加载动态实时聚合统计（动态数 / 作品数 / 高分推荐数）
   · 聚合「正在热议的作品」列表，每项展示小海报、片名、年份、星级与讨论数，点击直达对应详情页 */
import { useMemo } from "react";
import { ChevronRight as IcoChevronRight, Film as IcoFilm, Flame as IcoFlame, Star as IcoStar } from "@/components/icons";
import type { CommunityPost, TmdbMiniMeta } from "../../lib/community";
import { tmdbImg } from "../../lib/images";
import type { TmdbDiscoverItem } from "../../types";

type HotWork = {
  key: string;
  tmdbId: number;
  mediaType: "movie" | "tv";
  title: string;
  originalTitle: string;
  year: string;
  poster: string;
  backdropPath: string;
  rating: number;
  postCount: number;
  scoreSum: number;
  scoreCnt: number;
};

export function TgChannelSidebar({
  posts,
  workMetaMap,
  onOpenWork,
}: {
  posts: CommunityPost[];
  workMetaMap: Record<string, TmdbMiniMeta>;
  onOpenWork?: (it: TmdbDiscoverItem, mediaType: "tv" | "movie") => void;
}) {
  const { hotWorks, highScoreCount } = useMemo(() => {
    const map = new Map<string, HotWork>();
    let high = 0;

    for (const p of posts) {
      if (p.deleted) continue;
      if ((p.score ?? 0) >= 4) high += 1;
      if (!p.tmdbId || p.tmdbId <= 0 || !p.workTitle || p.mediaType === "chat") continue;

      const mt: "movie" | "tv" = p.mediaType === "movie" ? "movie" : "tv";
      const key = `${mt}:${p.tmdbId}`;
      const meta = workMetaMap[key];
      const existing = map.get(key);
      if (existing) {
        existing.postCount += 1;
        if (p.score && p.score > 0) {
          existing.scoreSum += p.score;
          existing.scoreCnt += 1;
        }
      } else {
        map.set(key, {
          key,
          tmdbId: p.tmdbId,
          mediaType: mt,
          title: meta?.title || p.workTitle,
          originalTitle: meta?.originalTitle || "",
          year: meta?.year || "",
          poster: meta?.poster || "",
          backdropPath: meta?.backdropPath || "",
          rating: meta?.rating ?? 0,
          postCount: 1,
          scoreSum: p.score && p.score > 0 ? p.score : 0,
          scoreCnt: p.score && p.score > 0 ? 1 : 0,
        });
      }
    }

    const list = [...map.values()].sort((a, b) => b.postCount - a.postCount || b.scoreSum - a.scoreSum);
    return { hotWorks: list.slice(0, 8), highScoreCount: high };
  }, [posts, workMetaMap]);

  const openItem = (w: HotWork) => {
    if (!onOpenWork) return;
    onOpenWork(
      {
        tmdbId: w.tmdbId,
        title: w.title,
        originalTitle: w.originalTitle,
        year: w.year,
        date: w.year ? `${w.year}-01-01` : "",
        state: "unknown",
        rating: w.rating,
        votes: 0,
        popularity: 0,
        poster: w.poster,
        backdropPath: w.backdropPath,
        overview: "",
        genres: [],
      },
      w.mediaType,
    );
  };

  return (
    <aside className="tg-chan-aside" aria-label="频道信息与热议作品">
      <section className="tg-aside-card">
        <div className="tg-aside-hd">频道概览</div>
        <div className="tg-aside-stats">
          <div className="tg-aside-stat">
            <b>{posts.length}</b>
            <span>动态</span>
          </div>
          <div className="tg-aside-stat">
            <b>{hotWorks.length}</b>
            <span>作品</span>
          </div>
          <div className="tg-aside-stat">
            <b>{highScoreCount}</b>
            <span>高分推荐</span>
          </div>
        </div>
      </section>

      <section className="tg-aside-card tg-aside-works">
        <div className="tg-aside-hd">
          <IcoFlame size={13} aria-hidden="true" />
          <span>提及的影视作品</span>
        </div>

        {hotWorks.length === 0 ? (
          <div className="tg-aside-empty">发布关联作品的动态后将在此汇总</div>
        ) : (
          <div className="tg-aside-list">
            {hotWorks.map((w) => {
              const posterSrc = w.poster ? tmdbImg(w.poster, "w185") : "";
              const avg = w.scoreCnt > 0 ? (w.scoreSum / w.scoreCnt).toFixed(1) : "";
              return (
                <button
                  key={w.key}
                  type="button"
                  className="tg-aside-work"
                  disabled={!onOpenWork}
                  onClick={() => openItem(w)}
                  title={`查看《${w.title}》详情`}
                >
                  <span className="tg-aside-thumb">
                    {posterSrc ? (
                      <img src={posterSrc} alt="" loading="lazy" draggable={false} />
                    ) : (
                      <IcoFilm size={14} />
                    )}
                  </span>
                  <span className="tg-aside-wmeta">
                    <span className="tg-aside-wtitle">{w.title}</span>
                    <span className="tg-aside-wsub">
                      <span>{w.mediaType === "movie" ? "电影" : "剧集"}</span>
                      {w.year && <span>{w.year}</span>}
                      {avg && (
                        <span className="tg-aside-wstar">
                          <IcoStar size={11} /> {avg}
                        </span>
                      )}
                      <span>{w.postCount} 条</span>
                    </span>
                  </span>
                  {onOpenWork && (
                    <span className="tg-aside-go" aria-hidden="true">
                      <IcoChevronRight size={14} />
                    </span>
                  )}
                </button>
              );
            })}
          </div>
        )}
      </section>
    </aside>
  );
}
