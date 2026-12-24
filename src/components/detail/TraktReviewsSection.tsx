import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Eye as IcoEye, ThumbsUp as IcoThumb } from "@/components/icons";

export type TraktComment = {
  id: number;
  author: string;
  username: string;
  rating: number | null;
  comment: string;
  spoiler: boolean;
  likes: number;
  replies: number;
  createdAt: string;
};

type TraktCommentsResp = {
  ok?: boolean;
  items?: TraktComment[];
};

const memCache = new Map<string, TraktComment[]>();

export function TraktReviewsSection({
  tmdbId,
  mediaType,
}: {
  tmdbId?: number;
  mediaType: "movie" | "tv";
}) {
  const id = Number(tmdbId || 0);
  const key = id > 0 ? `${mediaType}:${id}` : "";
  const [items, setItems] = useState<TraktComment[]>(() => (key ? memCache.get(key) ?? [] : []));
  const [revealed, setRevealed] = useState<Record<number, boolean>>({});
  const [expanded, setExpanded] = useState(false);

  useEffect(() => {
    setRevealed({});
    setExpanded(false);
    if (!key) {
      setItems([]);
      return;
    }
    const cached = memCache.get(key);
    if (cached) {
      setItems(cached);
      return;
    }
    let alive = true;
    setItems([]);
    invoke<TraktCommentsResp>("trakt_comments", { tmdbId: id, mediaType, limit: 12 })
      .then((res) => {
        if (!alive) return;
        const list = Array.isArray(res?.items) ? res.items : [];
        if (res?.ok) memCache.set(key, list);
        setItems(list);
      })
      .catch(() => {
        if (alive) setItems([]);
      });
    return () => {
      alive = false;
    };
  }, [key, id, mediaType]);

  if (items.length === 0) return null;

  const visible = expanded ? items : items.slice(0, 6);

  return (
    <section className="pdt-trakt-rev" aria-label="Trakt 热门影评">
      <div className="pdt-trakt-rev-head">
        <span className="pdt-heading">Trakt 热门影评</span>
        <span className="pdt-trakt-rev-count">{items.length} 条</span>
      </div>
      <div className="pdt-trakt-rev-grid">
        {visible.map((item) => {
          const isHiddenSpoiler = item.spoiler && !revealed[item.id];
          return (
            <article className="pdt-trakt-card" key={item.id}>
              <div className="pdt-trakt-card-top">
                <div className="pdt-trakt-author-wrap">
                  <span className="pdt-trakt-avatar" aria-hidden="true">
                    {item.author.slice(0, 1).toUpperCase()}
                  </span>
                  <div className="pdt-trakt-author-meta">
                    <span className="pdt-trakt-author">{item.author}</span>
                    {item.createdAt && <span className="pdt-trakt-date">{item.createdAt}</span>}
                  </div>
                </div>
                <div className="pdt-trakt-badges">
                  {item.rating != null && item.rating > 0 && (
                    <span className="pdt-trakt-score">{item.rating}/10</span>
                  )}
                  {item.likes > 0 && (
                    <span className="pdt-trakt-likes" title="点赞数">
                      <IcoThumb size={11} strokeWidth={2.2} aria-hidden="true" />
                      {item.likes}
                    </span>
                  )}
                </div>
              </div>
              {isHiddenSpoiler ? (
                <button
                  type="button"
                  className="pdt-trakt-spoiler-btn"
                  onClick={() => setRevealed((prev) => ({ ...prev, [item.id]: true }))}
                >
                  <IcoEye size={13} strokeWidth={2} aria-hidden="true" />
                  含剧透内容，点击查看
                </button>
              ) : (
                <p className="pdt-trakt-body">{item.comment}</p>
              )}
            </article>
          );
        })}
      </div>
      {items.length > 6 && (
        <button
          type="button"
          className="pdt-trakt-more"
          onClick={() => setExpanded((v) => !v)}
        >
          {expanded ? "收起影评" : `展开全部 ${items.length} 条影评`}
        </button>
      )}
    </section>
  );
}
