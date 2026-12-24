/* 社区无图片纯净发帖器：
   · board="talk"：搜索关联影视作品（带海报年份预览）+ 1–5 星评分（含定性文案）+ 可选标题 + 影评感受
   · board="feedback"：分类胶囊（优化建议 / 反馈Bug）+ 简明标题 + 详细描述 */
import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Film as IcoFilm, Search as IcoSearch, Send as IcoSend, Star as IcoStar } from "@/components/icons";
import { createPost, type CommunityPost } from "../../lib/community";
import { tmdbImg } from "../../lib/images";

type SearchItem = {
  id?: number;
  tmdbId?: number;
  title?: string;
  name?: string;
  original_title?: string;
  original_name?: string;
  poster?: string;
  poster_path?: string;
  release_date?: string;
  first_air_date?: string;
  year?: string;
};

type SearchResp = { items?: SearchItem[] };

const SCORE_HINTS: Record<number, string> = {
  1: "1 星 很差",
  2: "2 星 较差",
  3: "3 星 还行",
  4: "4 星 推荐",
  5: "5 星 力荐",
};

export const FEEDBACK_CATEGORIES = ["优化建议", "反馈Bug"] as const;
export type FeedbackCategory = (typeof FEEDBACK_CATEGORIES)[number];

export function PostComposer({
  board = "talk",
  initial,
  onPosted,
  onCancel,
}: {
  board?: "talk" | "feedback";
  initial?: {
    mediaType: "movie" | "tv";
    tmdbId: number;
    workTitle: string;
    score?: number | null;
    title?: string;
    body?: string;
  };
  onPosted: (p: CommunityPost) => void;
  onCancel?: () => void;
}) {
  const [mediaType, setMediaType] = useState<"movie" | "tv">(initial?.mediaType ?? "tv");
  const [picked, setPicked] = useState<{ tmdbId: number; workTitle: string; poster?: string; year?: string } | null>(
    initial ? { tmdbId: initial.tmdbId, workTitle: initial.workTitle } : null,
  );
  const [term, setTerm] = useState("");
  const [results, setResults] = useState<SearchItem[]>([]);
  const [searching, setSearching] = useState(false);

  const [fbCat, setFbCat] = useState<FeedbackCategory>("优化建议");
  const [title, setTitle] = useState(initial?.title ?? "");
  const [score, setScore] = useState<number | null>(initial?.score ?? null);
  const [hoverScore, setHoverScore] = useState<number | null>(null);
  const [body, setBody] = useState(initial?.body ?? "");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const seqRef = useRef(0);

  useEffect(() => {
    if (board !== "talk" || picked || term.trim().length < 1) {
      setResults([]);
      return;
    }
    const t = window.setTimeout(() => {
      const seq = ++seqRef.current;
      setSearching(true);
      invoke<SearchResp>("tmdb_search", { arg: { query: term.trim(), mediaType, page: 1 } })
        .then((d) => {
          if (seq !== seqRef.current) return;
          setResults(Array.isArray(d?.items) ? d.items.slice(0, 8) : []);
        })
        .catch(() => {
          if (seq !== seqRef.current) return;
          setResults([]);
        })
        .finally(() => {
          if (seq === seqRef.current) setSearching(false);
        });
    }, 360);
    return () => window.clearTimeout(t);
  }, [board, term, mediaType, picked]);

  const itemId = (it: SearchItem) => Number(it.tmdbId ?? it.id ?? 0);
  const itemTitle = (it: SearchItem) =>
    it.title || it.name || it.original_title || it.original_name || "（无标题）";
  const itemYear = (it: SearchItem) =>
    it.year || (it.release_date || it.first_air_date || "").slice(0, 4);
  const itemPoster = (it: SearchItem) => it.poster || it.poster_path || "";

  const submit = async () => {
    const text = body.trim();
    const cleanTitle = title.trim();
    if (busy) return;
    if (board === "talk" && !picked) {
      setErr("请先搜索并选择要讨论的影视作品");
      return;
    }
    if (board === "feedback" && cleanTitle.length < 2) {
      setErr("请填写简明的建议标题（至少 2 个字）");
      return;
    }
    if (text.length < 3) {
      setErr("正文内容至少 3 个字");
      return;
    }

    const finalTitle =
      board === "feedback" ? `[${fbCat}] ${cleanTitle}` : cleanTitle;

    setBusy(true);
    setErr("");
    try {
      const r = await createPost({
        board,
        mediaType,
        tmdbId: board === "talk" ? (picked?.tmdbId ?? 0) : 0,
        workTitle: board === "talk" ? (picked?.workTitle ?? "") : "",
        score: board === "talk" ? (score ?? null) : null,
        title: finalTitle,
        body: text,
        imageIds: [],
      });
      setBody("");
      setTitle("");
      setScore(null);
      onPosted(r.post);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const displayStar = hoverScore ?? score ?? 0;

  return (
    <div className="cv2-composer">
      {board === "talk" ? (
        <>
          {!picked ? (
            <div className="cv2-pick-box">
              <div className="cv2-pick-bar">
                <div className="cv2-composer-mt">
                  {(["tv", "movie"] as const).map((mt) => (
                    <button
                      key={mt}
                      type="button"
                      className={mediaType === mt ? "on" : ""}
                      onClick={() => {
                        setMediaType(mt);
                        setResults([]);
                      }}
                    >
                      {mt === "tv" ? "剧集" : "电影"}
                    </button>
                  ))}
                </div>
                <div className="cv2-composer-search">
                  <IcoSearch size={14} strokeWidth={2} aria-hidden="true" />
                  <input
                    className="cv2-input"
                    value={term}
                    onChange={(e) => setTerm(e.target.value)}
                    placeholder="搜索要评价或讨论的剧集 / 电影…"
                  />
                </div>
              </div>

              {(results.length > 0 || searching) && (
                <div className="cv2-composer-results">
                  {searching && <div className="cv2-sr-loading">正在检索作品…</div>}
                  {results.map((it) => {
                    const tid = itemId(it);
                    const p = tmdbImg(itemPoster(it), "w185");
                    return (
                      <button
                        key={`${mediaType}-${tid}`}
                        type="button"
                        className="cv2-sr-item"
                        onClick={() => {
                          setPicked({
                            tmdbId: tid,
                            workTitle: itemTitle(it),
                            poster: itemPoster(it),
                            year: itemYear(it),
                          });
                          setResults([]);
                        }}
                      >
                        <span className="cv2-sr-thumb">
                          {p ? <img src={p} alt="" loading="lazy" /> : <IcoFilm size={13} />}
                        </span>
                        <span className="cv2-sr-name">{itemTitle(it)}</span>
                        {itemYear(it) && <span className="cv2-sr-year">{itemYear(it)}</span>}
                      </button>
                    );
                  })}
                </div>
              )}
            </div>
          ) : (
            <div className="cv2-composer-picked">
              {picked.poster && (
                <img
                  className="cv2-picked-poster"
                  src={tmdbImg(picked.poster, "w185")}
                  alt=""
                  draggable={false}
                />
              )}
              <span className="cv2-work-chip">{mediaType === "movie" ? "电影" : "剧集"}</span>
              <b className="cv2-picked-title">{picked.workTitle}</b>
              {picked.year && <span className="cv2-sr-year">{picked.year}</span>}
              {!initial && (
                <button type="button" className="cmlink" onClick={() => setPicked(null)}>
                  更换作品
                </button>
              )}
            </div>
          )}

          <div className="cv2-composer-ratebar">
            <span className="cv2-rate-label">我的评分</span>
            <div
              className="cv2-composer-stars"
              onMouseLeave={() => setHoverScore(null)}
            >
              {[1, 2, 3, 4, 5].map((i) => (
                <button
                  key={i}
                  type="button"
                  className={`cv2-star${i <= displayStar ? " on" : ""}`}
                  onMouseEnter={() => setHoverScore(i)}
                  onClick={() => setScore(score === i ? null : i)}
                  title={`${i} 星`}
                >
                  <IcoStar size={17} strokeWidth={2} aria-hidden="true" />
                </button>
              ))}
              <span className="cv2-composer-starh">
                {displayStar ? SCORE_HINTS[displayStar] : "可选打分"}
              </span>
            </div>
          </div>

          <input
            className="cv2-input"
            value={title}
            maxLength={80}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="可选标题（一句话概括你的观点）"
          />
        </>
      ) : (
        <>
          <div className="cv2-fb-cats" role="radiogroup" aria-label="反馈类型">
            {FEEDBACK_CATEGORIES.map((cat) => (
              <button
                key={cat}
                type="button"
                className={`cv2-cat-pill${fbCat === cat ? " on" : ""}`}
                onClick={() => setFbCat(cat)}
              >
                {cat}
              </button>
            ))}
          </div>
          <input
            className="cv2-input"
            value={title}
            maxLength={80}
            onChange={(e) => setTitle(e.target.value)}
            placeholder="简明概括你的建议或遇到的问题（必填，2–80 字）"
          />
        </>
      )}

      <textarea
        className="cv2-input cv2-ta"
        rows={4}
        value={body}
        maxLength={5000}
        onChange={(e) => setBody(e.target.value)}
        placeholder={
          board === "talk"
            ? "聊聊剧情亮点、观感体验或想吐槽的细节…（Ctrl+Enter 快速发布）"
            : "补充具体使用场景、复现步骤或你期望的交互效果…（Ctrl+Enter 快速提交）"
        }
        onKeyDown={(e) => {
          if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
            e.preventDefault();
            void submit();
          }
        }}
      />

      <div className="cv2-composer-ft">
        <span className="cv2-counter">{body.trim().length} / 5000</span>
        <div className="cv2-composer-ft-acts">
          {onCancel && (
            <button type="button" className="cv2-btn-ghost" onClick={onCancel}>
              取消
            </button>
          )}
          <button
            type="button"
            className="pl-solid pl-h-sm"
            onClick={() => void submit()}
            disabled={busy}
          >
            <IcoSend size={13} strokeWidth={2} />
            {busy ? "发布中…" : board === "feedback" ? (fbCat === "反馈Bug" ? "提交反馈" : "提交建议") : "发布动态"}
          </button>
        </div>
      </div>

      {err && <div className="set-warn cv2-warn">{err}</div>}
    </div>
  );
}
