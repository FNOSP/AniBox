/* 观影记录作品详情浮层：TMDB/Bangumi/我的三栏评分、评语保存、Bangumi 同步、社区分享与播放分段记录 */
import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Share2 as IcoShare } from "@/components/icons";
import { createPost, fetchSession, type CommunitySession } from "../../lib/community";
import { imgUrl } from "../../lib/images";
import { STAR_PATH, artForName, fmtAbs, type HistoryItem } from "./historyShared";

type TmdbInfo = {
  rating?: number;
  votes?: number;
  year?: string;
  genres?: string[];
  overview?: string;
  episodes?: number;
};

type BgmInfo = {
  rating?: { score?: number; total?: number };
  date?: string;
  eps?: number;
  name_cn?: string;
  name?: string;
};

export function HistoryDetailModal({
  it,
  rating,
  onClose,
  onViewDetail,
  onSaved,
  onNote,
}: {
  it: HistoryItem;
  rating: { score: number; review: string };
  onClose: () => void;
  onViewDetail: () => void;
  onSaved: (v: { score: number; review: string }) => void;
  onNote: (msg: string) => void;
}) {
  const [score, setScore] = useState(rating.score);
  const [review, setReview] = useState(rating.review);
  const [saving, setSaving] = useState(false);
  const [syncBgm, setSyncBgm] = useState(false);
  const [tmdb, setTmdb] = useState<TmdbInfo | null>(null);
  const [bgm, setBgm] = useState<BgmInfo | null>(null);
  const [cSession, setCSession] = useState<CommunitySession | null>(null);
  const [sharing, setSharing] = useState(false);

  // 切换条目时重置编辑状态，防止复用挂载时跨作品串值
  useEffect(() => {
    setScore(rating.score);
    setReview(rating.review);
    setSyncBgm(false);
    setTmdb(null);
    setBgm(null);
  }, [it.guid, rating.score, rating.review]);

  useEffect(() => {
    let alive = true;
    if (it.tmdbId) {
      invoke<TmdbInfo>("tmdb_show_details", {
        tmdbId: Number(it.tmdbId),
        mediaType: it.type === "Movie" ? "movie" : "tv",
        title: it.title,
      })
        .then((r) => alive && setTmdb(r ?? null))
        .catch(() => {});
    }
    if (it.bgmId) {
      invoke<BgmInfo>("bgm_subject", { id: Number(it.bgmId) })
        .then((r) => alive && setBgm(r ?? null))
        .catch(() => {});
    }
    return () => {
      alive = false;
    };
  }, [it.guid, it.tmdbId, it.bgmId, it.type, it.title]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  useEffect(() => {
    let alive = true;
    void fetchSession().then((v) => {
      if (alive) setCSession(v);
    });
    return () => {
      alive = false;
    };
  }, []);

  const shareToCommunity = async () => {
    if (!cSession || !it.tmdbId || sharing) return;
    setSharing(true);
    try {
      const text = review.trim() || `看了《${it.title || "这部作品"}》`;
      await createPost({
        board: "talk",
        mediaType: it.type === "Movie" ? "movie" : "tv",
        tmdbId: Number(it.tmdbId),
        workTitle: it.title || "",
        score: score > 0 ? score : null,
        body: text,
      });
      onNote("已分享到社区");
    } catch (e) {
      onNote(`分享失败：${String(e)}`);
    } finally {
      setSharing(false);
    }
  };

  const save = async () => {
    setSaving(true);
    try {
      await invoke("set_my_rating", { key: it.guid, score, review });
      if (syncBgm && it.bgmId) {
        try {
          await invoke("bgm_collect_set", { subjectId: Number(it.bgmId), kind: 2 });
          onNote("已保存并同步到 Bangumi（标记为看过）");
        } catch {
          onNote("已保存；Bangumi 同步失败（可稍后重试）");
        }
      } else {
        onNote("已保存你的评价");
      }
      onSaved({ score, review });
    } catch (e) {
      onNote(`保存失败：${String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const typeLabel = it.type === "Movie" ? "电影" : it.source === "webrs" ? "在线源" : "剧集";
  const year = String(tmdb?.year ?? "").trim() || String(bgm?.date ?? "").slice(0, 4);
  const genres = tmdb?.genres ?? [];
  const totalEps = Number(tmdb?.episodes ?? 0) || Number(bgm?.eps ?? 0) || 0;
  const tmdbScore = Number(tmdb?.rating ?? 0);
  const tmdbVotes = Number(tmdb?.votes ?? 0);
  const bgmScore = Number(bgm?.rating?.score ?? 0);
  const bgmTotal = Number(bgm?.rating?.total ?? 0);
  const sessions = it.sessions ?? [];

  const fmtVotes = (v: number) =>
    v <= 0 ? "" : v >= 10000 ? `${(v / 10000).toFixed(1)} 万人评` : `${v} 人评`;

  return (
    <div className="hist-overlay" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="hist-detail">
        <div className="hist-detail-hero">
          {it.poster ? (
            <img className="hist-detail-poster" src={imgUrl(it.poster)} alt="" />
          ) : (
            <div
              className="hist-detail-poster fallback"
              style={{ background: artForName(it.title || it.guid) }}
            />
          )}
          <div className="hist-detail-scrim" />
        </div>
        <div className="hist-detail-body">
          <button className="hist-detail-close" onClick={onClose} title="关闭（Esc）">
            ✕
          </button>
          <div className="hist-detail-name">{it.title || "未知作品"}</div>
          <div className="hist-detail-meta">
            <span>{typeLabel}</span>
            {year && <span>{year}</span>}
            {totalEps > 0 && <span>共 {totalEps} 集</span>}
            {it.episodeCount && it.episodeCount > 0 ? (
              <span>已看 {it.episodeCount} 集</span>
            ) : null}
          </div>
          {genres.length > 0 && (
            <div className="hist-detail-chips">
              {genres.map((g) => (
                <span className="hist-detail-chip" key={g}>
                  {g}
                </span>
              ))}
            </div>
          )}

          <div className="hist-ratings">
            <div className="hist-rating">
              <div className="hist-rating-label">TMDB</div>
              <div className="hist-rating-score">
                {tmdbScore > 0 ? tmdbScore.toFixed(1) : "暂无"}
              </div>
              <div className="hist-rating-count">{fmtVotes(tmdbVotes) || "—"}</div>
            </div>
            <div className="hist-rating">
              <div className="hist-rating-label">Bangumi</div>
              <div className="hist-rating-score">
                {bgmScore > 0 ? bgmScore.toFixed(1) : "暂无"}
              </div>
              <div className="hist-rating-count">{fmtVotes(bgmTotal) || "—"}</div>
            </div>
            <div className="hist-rating mine">
              <div className="hist-rating-label">我的评分</div>
              <div className="hist-rating-score mine-score">
                {score > 0 ? `${score}.0` : "未评"}
              </div>
              <div className="hist-rating-count">{score > 0 ? "★".repeat(score) : "—"}</div>
            </div>
          </div>

          {tmdb?.overview && <div className="hist-detail-overview">{tmdb.overview}</div>}

          <div className="hist-detail-divider" />
          <div className="hist-detail-label">我的评分</div>
          <div className="hist-rate">
            {[1, 2, 3, 4, 5].map((i) => (
              <button
                key={i}
                className={`hist-rate-star${i <= score ? " on" : ""}`}
                onClick={() => setScore(score === i ? 0 : i)}
                title={`${i} 星`}
                type="button"
              >
                <svg viewBox="0 0 24 24">
                  <path d={STAR_PATH} />
                </svg>
              </button>
            ))}
          </div>
          <textarea
            className="hist-review"
            value={review}
            placeholder="写下你对这部作品的看法…"
            onChange={(e) => setReview(e.target.value)}
          />
          {it.bgmId && (
            <label className="hist-sync-bgm">
              <input
                type="checkbox"
                checked={syncBgm}
                onChange={(e) => setSyncBgm(e.target.checked)}
              />
              同步到 Bangumi（标记为看过）
            </label>
          )}
          <div className="hist-detail-actions">
            <button className="hist-btn primary" onClick={() => void save()} disabled={saving}>
              {saving ? "保存中…" : "保存我的评价"}
            </button>
            {cSession && it.tmdbId && (
              <button
                className="hist-btn ghost"
                onClick={() => void shareToCommunity()}
                disabled={sharing}
              >
                <IcoShare size={13} strokeWidth={2} aria-hidden="true" />
                {sharing ? "分享中…" : "分享到社区"}
              </button>
            )}
            <button className="hist-btn ghost" onClick={onViewDetail}>
              查看详情
            </button>
          </div>

          <div className="hist-detail-divider" />
          <div className="hist-sessions">
            <div className="hist-detail-label">播放记录</div>
            {sessions.length > 0 ? (
              sessions.slice(0, 30).map((s, i) => {
                const p = Math.round(Math.min(1, Math.max(0, s.progress ?? 0)) * 100);
                return (
                  <div className="hist-sess" key={i}>
                    <span>{fmtAbs(s.playedAt)}</span>
                    <span className="pos">
                      {[s.episode, p > 0 ? `${p}%` : ""].filter(Boolean).join(" · ") || "—"}
                    </span>
                  </div>
                );
              })
            ) : (
              <div className="hist-sess">
                <span>暂无分段记录</span>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
