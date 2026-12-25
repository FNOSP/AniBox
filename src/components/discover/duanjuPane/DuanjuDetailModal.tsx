import { createPortal } from "react-dom";
import { Star as IcoStar, X as IcoXL } from "@/components/icons";
import { djImg } from "../../../lib/images";
import { Dsk } from "../shared";
import {
  EP_GROUP,
  fmtTime,
  type DetailResp,
  type DjHistory,
  type DuanjuChapter,
  type DuanjuDrama,
  type FavDrama,
} from "./duanjuPaneShared";

export function DuanjuDetailModal({
  dBusy,
  detail,
  dErr,
  hist,
  epGroups,
  epGroup,
  setEpGroup,
  chapters,
  playingIdx,
  playErr,
  needLogin,
  favIds,
  onClose,
  onRetry,
  onToggleFav,
  onPlay,
}: {
  dBusy: boolean;
  detail: DetailResp | null;
  dErr: string;
  hist: DjHistory | null;
  epGroups: DuanjuChapter[][];
  epGroup: number;
  setEpGroup: (g: number) => void;
  chapters: DuanjuChapter[];
  playingIdx: number;
  playErr: string;
  needLogin: boolean;
  favIds: Set<string>;
  onClose: () => void;
  onRetry: () => void;
  onToggleFav: (d: DuanjuDrama | FavDrama) => void;
  onPlay: (idx: number, ch: DuanjuChapter, name: string) => void;
}) {
  if (!dBusy && !detail && !dErr) return null;

  return createPortal(
    <div className="dj-mask" onClick={() => !dBusy && onClose()}>
      <div className="dj-detail" onClick={(e) => e.stopPropagation()}>
        {dBusy ? (
          <div className="dj-dsk" aria-busy="true">
            <div className="dj-dsk-head">
              <div className="dj-dsk-poster">
                <Dsk cls="dsk-poster" />
              </div>
              <div className="dj-dsk-lines">
                <Dsk cls="dsk-line" />
                <Dsk cls="dsk-line short" />
                <Dsk cls="dsk-line" />
                <Dsk cls="dsk-line short" />
              </div>
            </div>
            <div className="dj-dsk-eps">
              {Array.from({ length: 8 }, (_, i) => (
                <Dsk key={i} cls="dj-dsk-ep" />
              ))}
            </div>
            <div className="dj-detail-tip">加载剧集…</div>
          </div>
        ) : dErr ? (
          <>
            <div className="dj-detail-tip">{dErr}</div>
            <button type="button" className="dj-morebtn" onClick={onRetry}>
              重试
            </button>
            <button type="button" className="dj-morebtn" onClick={onClose}>
              关闭
            </button>
          </>
        ) : (
          detail && (
            <>
              <button
                type="button"
                className="dj-close"
                aria-label="关闭详情"
                onClick={onClose}
              >
                <IcoXL size={16} strokeWidth={1.8} />
              </button>
              {detail.drama && (
                <button
                  type="button"
                  className={`dj-dfav${favIds.has(detail.drama.id) ? " on" : ""}`}
                  aria-label={favIds.has(detail.drama.id) ? "取消收藏" : "收藏"}
                  aria-pressed={favIds.has(detail.drama.id)}
                  onClick={() => detail.drama && onToggleFav(detail.drama)}
                >
                  <IcoStar
                    size={15}
                    strokeWidth={1.9}
                    className={`rating-ico${favIds.has(detail.drama.id) ? " fill" : ""}`}
                  />
                </button>
              )}
              <div className="dj-dhead">
                {detail.drama?.cover && (
                  <img
                    className="dj-dposter"
                    src={djImg(detail.drama.cover)}
                    alt=""
                    draggable={false}
                  />
                )}
                <div className="dj-dinfo">
                  <div className="dj-dtitle">{detail.drama?.title}</div>
                  <div className="dj-dmeta">
                    {[
                      detail.drama?.episodes ? `${detail.drama.episodes}集` : "",
                      detail.drama?.releaseStatus === "finished"
                        ? "已完结"
                        : detail.drama?.releaseStatus === "ongoing"
                          ? "连载中"
                          : "",
                      detail.drama?.category || "",
                    ]
                      .filter(Boolean)
                      .join(" · ")}
                  </div>
                  {(detail.drama?.tags || []).length > 0 && (
                    <div className="dj-dtags">
                      {detail.drama!.tags!.slice(0, 6).map((t) => (
                        <span key={t} className="dj-tag">
                          {t}
                        </span>
                      ))}
                    </div>
                  )}
                  {hist && hist.drama.id === detail.drama?.id && (
                    <div className="dj-dhist">
                      <span className="dj-dhist-t">
                        上次看到 第{hist.index + 1}集{hist.pos > 0 && ` · ${fmtTime(hist.pos)}`}
                      </span>
                      <button
                        type="button"
                        className="dj-dhist-go"
                        disabled={playingIdx >= 0}
                        onClick={() => {
                          const ch = chapters[hist.index];
                          if (ch) {
                            setEpGroup(Math.floor(hist.index / EP_GROUP));
                            onPlay(hist.index, ch, detail.drama?.title || "");
                          }
                        }}
                      >
                        继续观看
                      </button>
                    </div>
                  )}
                  {detail.drama?.description && (
                    <div className="dj-ddesc">{detail.drama.description}</div>
                  )}
                </div>
              </div>
              {epGroups.length > 1 && (
                <div className="dj-epgroups">
                  {epGroups.map((_, gi) => (
                    <button
                      key={gi}
                      type="button"
                      className={`dj-chip sm${epGroup === gi ? " on" : ""}`}
                      onClick={() => setEpGroup(gi)}
                    >
                      {gi * EP_GROUP + 1}-{Math.min((gi + 1) * EP_GROUP, chapters.length)}集
                    </button>
                  ))}
                </div>
              )}
              <div className="dj-eps">
                {(epGroups[epGroup] || []).map((ch, i) => {
                  const idx = epGroup * EP_GROUP + i;
                  const watched = !!hist && hist.drama.id === detail.drama?.id && idx < hist.index;
                  const current =
                    !!hist && hist.drama.id === detail.drama?.id && idx === hist.index;
                  return (
                    <button
                      key={ch.id || idx}
                      type="button"
                      className={`dj-ep${watched ? " watched" : ""}${current ? " current" : ""}`}
                      disabled={playingIdx >= 0}
                      onClick={() => onPlay(idx, ch, detail.drama?.title || "")}
                      title={current ? "上次看到这里" : undefined}
                    >
                      {playingIdx === idx ? "起播中…" : ch.title || `第${idx + 1}集`}
                    </button>
                  );
                })}
              </div>
              {playErr && <div className="dj-hint">{playErr}</div>}
              {needLogin && (
                <div className="dj-hint">
                  青空账号已迁移至「设置 → 源 → 点播源」，请前往登录或注册
                </div>
              )}
              <div className="dj-src">站源数据 guoapp（红果鉴，GPL-3.0）</div>
            </>
          )
        )}
      </div>
    </div>,
    document.body,
  );
}
