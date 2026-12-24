/* 详情页「写评价」弹窗：
   · 展示当前作品竖版海报与基础信息；
   · 支持 1–5 星评分、可选一句话标题与评价正文；
   · 发布时直接以 talk 动态发送到社区讨论区，仅关联 tmdbId / mediaType（imageIds 为空，不占用云端存储），
     讨论区渲染时自动拉取 TMDB 竖版海报展示。 */
import { useEffect, useState } from "react";
import { Film as IcoFilm, Send as IcoSend, Star as IcoStar, X as IcoX } from "@/components/icons";
import { createPost, fetchSession } from "../../lib/community";

const SCORE_HINTS: Record<number, string> = {
  1: "1 星 很差",
  2: "2 星 较差",
  3: "3 星 还行",
  4: "4 星 推荐",
  5: "5 星 力荐",
};

export function DetailReviewModal({
  tmdbId,
  mediaType,
  title,
  year,
  poster,
  onClose,
}: {
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  year?: string;
  poster?: string;
  onClose: () => void;
}) {
  const [loggedIn, setLoggedIn] = useState<boolean | null>(null);
  const [score, setScore] = useState<number | null>(null);
  const [hoverScore, setHoverScore] = useState<number | null>(null);
  const [postTitle, setPostTitle] = useState("");
  const [body, setBody] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [done, setDone] = useState(false);

  useEffect(() => {
    let alive = true;
    void fetchSession()
      .then((s) => {
        if (alive) setLoggedIn(!!s);
      })
      .catch(() => {
        if (alive) setLoggedIn(false);
      });
    return () => {
      alive = false;
    };
  }, []);

  const displayStar = hoverScore ?? score ?? 0;

  const submit = async () => {
    if (busy || done) return;
    if (loggedIn === false) {
      setErr("请先前往「社区」页登录社区账号后再发布评价");
      return;
    }
    if (tmdbId <= 0) {
      setErr("当前作品暂未匹配 TMDB 信息，暂时无法关联竖版海报发送到讨论区");
      return;
    }
    const text = body.trim();
    if (text.length < 3) {
      setErr("评价内容至少 3 个字");
      return;
    }
    setBusy(true);
    setErr("");
    try {
      await createPost({
        board: "talk",
        mediaType,
        tmdbId,
        workTitle: title,
        score: score ?? null,
        title: postTitle.trim(),
        body: text,
        imageIds: [],
      });
      setDone(true);
      window.setTimeout(() => {
        onClose();
      }, 900);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="dhub-modal pdt-review-modal" role="dialog" aria-modal="true" aria-label="写评价并发送到讨论区">
        <div className="dhub-modal-hd">
          <h3>写评价并发送到讨论区</h3>
          <button type="button" className="dhub-icon-btn" onClick={onClose} aria-label="关闭">
            <IcoX size={16} />
          </button>
        </div>

        <div className="dhub-modal-body pdt-review-body">
          {/* 作品竖版海报锚点预览 */}
          <div className="pdt-review-work">
            <div className="pdt-review-poster">
              {poster ? <img src={poster} alt="" draggable={false} /> : <IcoFilm size={20} />}
            </div>
            <div className="pdt-review-workinfo">
              <div className="pdt-review-worktitle">{title || "未命名作品"}</div>
              <div className="pdt-review-workmeta">
                <span>{mediaType === "tv" ? "剧集" : "电影"}</span>
                {year && <span>{year}</span>}
              </div>
              <div className="pdt-review-hint">
                发布后将自动关联竖版海报展示在讨论区，不占用云端图片存储
              </div>
            </div>
          </div>

          {loggedIn === false && (
            <div className="set-warn cv2-warn">
              当前未登录社区账号，请先在「社区」页登录后再发送评价动态
            </div>
          )}

          {/* 1-5 星评分 */}
          <div
            className="cv2-composer-stars pdt-review-stars"
            role="group"
            aria-label="评分"
            onMouseLeave={() => setHoverScore(null)}
          >
            {[1, 2, 3, 4, 5].map((n) => {
              const active = displayStar >= n;
              return (
                <button
                  key={n}
                  type="button"
                  className={`cv2-star${active ? " on" : ""}`}
                  style={{ transitionDelay: active ? `${(n - 1) * 18}ms` : "0ms" }}
                  onMouseEnter={() => setHoverScore(n)}
                  onClick={() => setScore(score === n ? null : n)}
                  title={SCORE_HINTS[n]}
                  aria-label={SCORE_HINTS[n]}
                  aria-pressed={score === n}
                >
                  <IcoStar
                    size={20}
                    strokeWidth={2}
                    fill={active ? "currentColor" : "none"}
                    aria-hidden="true"
                  />
                </button>
              );
            })}
            <span className="cv2-composer-starh">
              {displayStar ? SCORE_HINTS[displayStar] : "点击星级打分（可选）"}
            </span>
          </div>

          <input
            className="cv2-input"
            value={postTitle}
            maxLength={80}
            onChange={(e) => setPostTitle(e.target.value)}
            placeholder="可选标题（一句话概括你的评价）"
          />

          <textarea
            className="cv2-input cv2-ta"
            rows={4}
            value={body}
            maxLength={5000}
            onChange={(e) => setBody(e.target.value)}
            placeholder="写下你的观后感、剧情亮点或推荐理由…（Ctrl+Enter 快速发送）"
            onKeyDown={(e) => {
              if ((e.ctrlKey || e.metaKey) && e.key === "Enter") {
                e.preventDefault();
                void submit();
              }
            }}
          />

          {err && <div className="set-warn cv2-warn">{err}</div>}
          {done && <div className="pdt-review-ok">已成功发送到社区讨论区</div>}

          <div className="cv2-composer-ft">
            <span className="cv2-counter">{body.trim().length} / 5000</span>
            <div className="cv2-composer-ft-acts">
              <button type="button" className="cv2-btn-ghost" onClick={onClose}>
                取消
              </button>
              <button
                type="button"
                className="pl-solid pl-h-sm"
                disabled={busy || done || loggedIn === false}
                onClick={() => void submit()}
              >
                <IcoSend size={13} strokeWidth={2} />
                {done ? "已发送" : busy ? "发送中…" : "发送到讨论区"}
              </button>
            </div>
          </div>
        </div>
      </div>
    </div>
  );
}
