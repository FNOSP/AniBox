/* 手动切换 / 纠正 Bangumi 条目匹配弹层。 */
import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { Search as IcoSearch, X as IcoX } from "@/components/icons";
import { bgmImg } from "../../lib/images";
import type { BgmMatch } from "../../types";

type BgmSearchCandidate = {
  subject_id: number;
  name: string;
  name_cn: string;
  date: string;
  platform: string;
  eps: number;
  score: number | null;
  rank: number | null;
  images?: { small?: string; medium?: string; common?: string; grid?: string } | null;
};

type Props = {
  open: boolean;
  cacheKey: string;
  defaultQuery: string;
  originalTitle?: string;
  currentSubjectId?: number | null;
  onClose: () => void;
  /** 选定新条目（m 为 BgmMatch）或解除绑定（m 为 null）后的回调。 */
  onApplied: (m: BgmMatch | null, action: "override" | "clear" | "disable") => void;
};

export function BgmMatchModal({
  open,
  cacheKey,
  defaultQuery,
  originalTitle,
  currentSubjectId,
  onClose,
  onApplied,
}: Props) {
  const [kw, setKw] = useState(defaultQuery);
  const [items, setItems] = useState<BgmSearchCandidate[]>([]);
  const [loading, setLoading] = useState(false);
  const [savingId, setSavingId] = useState<number | null>(null);
  const [err, setErr] = useState("");

  const runSearch = async (query: string) => {
    const q = query.trim();
    if (!q) return;
    setLoading(true);
    setErr("");
    try {
      const r = await invoke<{ items?: BgmSearchCandidate[] }>("bgm_search", {
        query: q,
        limit: 15,
      });
      setItems(Array.isArray(r?.items) ? r.items : []);
    } catch (e) {
      setErr(String(e));
      setItems([]);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (!open) return;
    setKw(defaultQuery);
    void runSearch(defaultQuery);
  }, [open, defaultQuery]);

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, onClose]);

  if (!open) return null;

  const pickCandidate = async (subjectId: number) => {
    if (!cacheKey || savingId != null) return;
    setSavingId(subjectId);
    setErr("");
    try {
      const m = await invoke<BgmMatch>("bgm_match_override", {
        cacheKey,
        subjectId,
      });
      onApplied(m, "override");
      onClose();
    } catch (e) {
      setErr(String(e));
    } finally {
      setSavingId(null);
    }
  };

  const clearMatch = async (disable: boolean) => {
    if (!cacheKey || savingId != null) return;
    setSavingId(disable ? -1 : -2);
    setErr("");
    try {
      await invoke("bgm_match_clear", { cacheKey, disable });
      onApplied(null, disable ? "disable" : "clear");
      onClose();
    } catch (e) {
      setErr(String(e));
    } finally {
      setSavingId(null);
    }
  };

  return createPortal(
    <div className="bgm-pick-mask" onClick={onClose}>
      <div className="bgm-pick-modal" onClick={(e) => e.stopPropagation()} role="dialog" aria-label="切换 Bangumi 匹配">
        <div className="bgm-pick-hd">
          <h3>选择 Bangumi 条目</h3>
          <button type="button" className="bgm-pick-close" onClick={onClose} aria-label="关闭">
            <IcoX size={16} strokeWidth={2.2} />
          </button>
        </div>

        <form
          className="bgm-pick-bar"
          onSubmit={(e) => {
            e.preventDefault();
            void runSearch(kw);
          }}
        >
          <div className="bgm-pick-input-wrap">
            <IcoSearch size={14} strokeWidth={2} />
            <input
              type="text"
              value={kw}
              onChange={(e) => setKw(e.target.value)}
              placeholder="输入中文名或日文原名搜索"
              autoFocus
            />
          </div>
          <button type="submit" className="bgm-pick-submit" disabled={loading}>
            {loading ? "搜索中" : "搜索"}
          </button>
          {originalTitle && originalTitle !== defaultQuery && (
            <button
              type="button"
              className="bgm-pick-alt"
              onClick={() => {
                setKw(originalTitle);
                void runSearch(originalTitle);
              }}
              title={originalTitle}
            >
              搜原名
            </button>
          )}
        </form>

        {err && <div className="bgm-pick-err">{err}</div>}

        <div className="bgm-pick-list">
          {loading && items.length === 0 ? (
            <div className="bgm-pick-empty">正在搜索 Bangumi…</div>
          ) : items.length === 0 ? (
            <div className="bgm-pick-empty">未找到匹配候选，可尝试输入日文原名</div>
          ) : (
            items.map((it) => {
              const coverRaw = it.images?.medium || it.images?.common || it.images?.small || it.images?.grid || "";
              const cover = coverRaw ? bgmImg(coverRaw) : "";
              const isCurrent = currentSubjectId != null && currentSubjectId === it.subject_id;
              const title = it.name_cn || it.name || `#${it.subject_id}`;
              return (
                <button
                  key={it.subject_id}
                  type="button"
                  className={`bgm-pick-row${isCurrent ? " is-current" : ""}`}
                  disabled={savingId != null}
                  onClick={() => void pickCandidate(it.subject_id)}
                >
                  <div className="bgm-pick-thumb">
                    {cover ? <img src={cover} alt="" loading="lazy" /> : <span>BGM</span>}
                  </div>
                  <div className="bgm-pick-info">
                    <div className="bgm-pick-name">
                      <span>{title}</span>
                      {isCurrent && <span className="bgm-pick-badge">当前</span>}
                    </div>
                    {it.name && it.name !== title && (
                      <div className="bgm-pick-sub">{it.name}</div>
                    )}
                    <div className="bgm-pick-meta">
                      {it.date && <span>{it.date.slice(0, 10)}</span>}
                      {it.platform && <span>{it.platform}</span>}
                      {it.eps > 0 && <span>{it.eps} 话</span>}
                      {it.score != null && Number(it.score) > 0 && (
                        <span>{Number(it.score).toFixed(1)} 分</span>
                      )}
                      {it.rank != null && Number(it.rank) > 0 && <span>#{it.rank}</span>}
                    </div>
                  </div>
                </button>
              );
            })
          )}
        </div>

        <div className="bgm-pick-ft">
          <button
            type="button"
            className="bgm-pick-ghost"
            disabled={savingId != null}
            onClick={() => void clearMatch(false)}
          >
            恢复自动匹配
          </button>
          <button
            type="button"
            className="bgm-pick-danger"
            disabled={savingId != null}
            onClick={() => void clearMatch(true)}
          >
            解除 Bangumi 关联
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
