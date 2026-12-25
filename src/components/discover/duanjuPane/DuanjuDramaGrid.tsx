import { Star as IcoStar } from "@/components/icons";
import { djImg } from "../../../lib/images";
import { DState } from "../shared";
import { DuanjuLoading } from "../DuanjuLoading";
import {
  compactNum,
  type DjRankItem,
  type DuanjuDrama,
  type FavDrama,
  type SortMode,
} from "./duanjuPaneShared";

function DramaCard({
  drama,
  rank,
  metaText,
  isFav,
  onOpen,
  onToggleFav,
}: {
  drama: DuanjuDrama | FavDrama;
  rank?: number;
  metaText: string;
  isFav: boolean;
  onOpen: () => void;
  onToggleFav: () => void;
}) {
  return (
    <button type="button" className="dj-card" onClick={onOpen}>
      <span className="dj-poster">
        {drama.cover ? (
          <img src={djImg(drama.cover)} alt="" loading="lazy" draggable={false} />
        ) : (
          <span className="dj-ph" aria-hidden="true" />
        )}
        {rank !== undefined && (
          <span className={`dj-rank dj-rank-${rank <= 3 ? rank : "n"}`}>{rank}</span>
        )}
        {drama.vip === true && <span className="dj-vip">VIP</span>}
        <span
          className={`dj-star${isFav ? " on" : ""}`}
          role="button"
          tabIndex={0}
          aria-label={isFav ? "取消收藏" : "收藏"}
          onClick={(e) => {
            e.stopPropagation();
            onToggleFav();
          }}
          onKeyDown={(e) => {
            if (e.key === "Enter" || e.key === " ") {
              e.stopPropagation();
              e.preventDefault();
              onToggleFav();
            }
          }}
        >
          <IcoStar size={13} strokeWidth={2} className={`rating-ico${isFav ? " fill" : ""}`} />
        </span>
      </span>
      <span className="dj-title">{drama.title}</span>
      <span className="dj-meta">{metaText}</span>
    </button>
  );
}

export function DuanjuRankingView({
  rankErr,
  rankBusy,
  rankItems,
  rankUpdated,
  rankHasMore,
  favIds,
  onRetry,
  onLoadMore,
  onOpenDetail,
  onToggleFav,
}: {
  rankErr: string;
  rankBusy: boolean;
  rankItems: DjRankItem[];
  rankUpdated: string;
  rankHasMore: boolean;
  favIds: Set<string>;
  onRetry: () => void;
  onLoadMore: () => void;
  onOpenDetail: (d: DuanjuDrama) => void;
  onToggleFav: (d: DuanjuDrama | FavDrama) => void;
}) {
  if (rankErr) return <DState err={rankErr} emptyText="" onRetry={onRetry} />;
  if (rankBusy && rankItems.length === 0) {
    return <DuanjuLoading progress={55} label="正在加载榜单…" />;
  }
  if (rankItems.length === 0) {
    return <DState err="" emptyText="该榜单暂无内容" onRetry={onRetry} />;
  }
  return (
    <>
      {rankUpdated && <div className="dj-rank-updated">{rankUpdated}</div>}
      <div className="dj-grid">
        {rankItems.map((it) => {
          const d = it.drama;
          const metaText = [d.episodes ? `${d.episodes}集` : "", it.metric || ""]
            .filter(Boolean)
            .join(" · ");
          return (
            <DramaCard
              key={d.id}
              drama={d}
              rank={it.rank}
              metaText={metaText}
              isFav={favIds.has(d.id)}
              onOpen={() => onOpenDetail(d)}
              onToggleFav={() => onToggleFav(d)}
            />
          );
        })}
      </div>
      {rankHasMore && (
        <div className="dj-more-hint">
          <button type="button" className="dj-morebtn" disabled={rankBusy} onClick={onLoadMore}>
            {rankBusy ? "加载中…" : "加载更多"}
          </button>
        </div>
      )}
    </>
  );
}

export function DuanjuFavoritesView({
  favs,
  shownFavs,
  onOpenDetail,
  onToggleFav,
}: {
  favs: FavDrama[];
  shownFavs: FavDrama[];
  onOpenDetail: (d: DuanjuDrama) => void;
  onToggleFav: (d: DuanjuDrama | FavDrama) => void;
}) {
  if (favs.length === 0) {
    return (
      <div className="dlib-stub">
        <div className="dlib-stub-t">还没有收藏的短剧</div>
        <div className="dlib-stub-hint">在任意短剧详情页点右上角星标即可收藏</div>
      </div>
    );
  }
  return (
    <div className="dj-grid">
      {shownFavs.map((d) => {
        const metaText = [d.episodes ? `${d.episodes}集` : "", d.score ? `${d.score}分` : ""]
          .filter(Boolean)
          .join(" · ");
        return (
          <DramaCard
            key={d.id}
            drama={d}
            metaText={metaText}
            isFav
            onOpen={() => onOpenDetail(d)}
            onToggleFav={() => onToggleFav(d)}
          />
        );
      })}
    </div>
  );
}

export function DuanjuCatalogGrid({
  shownItems,
  sort,
  favIds,
  onOpenDetail,
  onToggleFav,
}: {
  shownItems: DuanjuDrama[];
  sort: SortMode;
  favIds: Set<string>;
  onOpenDetail: (d: DuanjuDrama) => void;
  onToggleFav: (d: DuanjuDrama | FavDrama) => void;
}) {
  return (
    <div className="dj-grid">
      {shownItems.map((d) => {
        const ep = d.episodes ? `${d.episodes}集` : "";
        const sc = d.score ? `${d.score}分` : "";
        const ht = compactNum(d.heat) ? `热度${compactNum(d.heat)}` : "";
        const vw = compactNum(d.views) ? `播放${compactNum(d.views)}` : "";
        const order =
          sort === "score"
            ? [sc, ht, vw, ep]
            : sort === "heat"
              ? [ht, sc, vw, ep]
              : sort === "views"
                ? [vw, sc, ht, ep]
                : sort === "episodes"
                  ? [ep, sc, ht, vw]
                  : [ep, sc, ht || vw];
        const metaText = order.filter(Boolean).slice(0, 2).join(" · ");
        return (
          <DramaCard
            key={d.id}
            drama={d}
            metaText={metaText}
            isFav={favIds.has(d.id)}
            onOpen={() => onOpenDetail(d)}
            onToggleFav={() => onToggleFav(d)}
          />
        );
      })}
    </div>
  );
}
