/* Telegram 风格快捷表情回应栏（Message Reactions）：
   · 展示已有表情胶囊（emoji + 数量），本人点过的胶囊高亮；
   · 点击胶囊或通过「+」快捷选择器发表/取消表情时立即乐观更新并触发弹跳动效，后台同步至社区服务。 */
import { useEffect, useRef, useState } from "react";
import { SmilePlus as IcoSmilePlus } from "@/components/icons";
import {
  QUICK_REACTIONS,
  togglePostReaction,
  type PostReactionItem,
} from "../../lib/community";

export function ReactionBar({
  postId,
  reactions,
  canWrite,
  onChange,
  onRequireAuth,
}: {
  postId: string;
  reactions: PostReactionItem[];
  canWrite: boolean;
  onChange: (next: PostReactionItem[]) => void;
  onRequireAuth?: () => void;
}) {
  const [pickerOpen, setPickerOpen] = useState(false);
  const [popEmoji, setPopEmoji] = useState("");
  const [busy, setBusy] = useState(false);
  const [errTip, setErrTip] = useState("");
  const wrapRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    if (!pickerOpen) return;
    const onDocClick = (e: MouseEvent) => {
      if (wrapRef.current && !wrapRef.current.contains(e.target as Node)) {
        setPickerOpen(false);
      }
    };
    document.addEventListener("mousedown", onDocClick);
    return () => document.removeEventListener("mousedown", onDocClick);
  }, [pickerOpen]);

  const myReaction = reactions.find((r) => r.mine);

  const handleToggle = async (emoji: string) => {
    if (!canWrite) {
      onRequireAuth?.();
      return;
    }
    if (busy) return;
    setPickerOpen(false);
    setErrTip("");

    const prev = reactions;
    const existing = prev.find((r) => r.emoji === emoji);
    const removing = Boolean(existing?.mine);

    // 每个账户对每条动态只能发表一次表情回应
    if (!removing && myReaction) {
      setErrTip("每条动态只能发表一次表情回应，点击已选表情可取消");
      window.setTimeout(() => setErrTip(""), 2600);
      return;
    }

    // 乐观更新并触发弹跳动画
    let next: PostReactionItem[];
    if (removing && existing) {
      if (existing.count <= 1) {
        next = prev.filter((r) => r.emoji !== emoji);
      } else {
        next = prev.map((r) =>
          r.emoji === emoji ? { ...r, count: r.count - 1, mine: false, myCommentId: null } : r,
        );
      }
    } else if (existing) {
      next = prev.map((r) => (r.emoji === emoji ? { ...r, count: r.count + 1, mine: true } : r));
    } else {
      next = [...prev, { emoji, count: 1, mine: true, myCommentId: null }];
    }

    onChange(next);
    setPopEmoji(emoji);
    window.setTimeout(() => setPopEmoji((cur) => (cur === emoji ? "" : cur)), 340);

    setBusy(true);
    try {
      const res = await togglePostReaction({
        postId,
        emoji,
        removeCommentId: removing ? existing?.myCommentId : null,
      });
      if (res.action === "added" && res.commentId) {
        onChange(
          next.map((r) => (r.emoji === emoji ? { ...r, myCommentId: res.commentId } : r)),
        );
      }
    } catch (e) {
      // 同步失败时回滚乐观状态
      onChange(prev);
      setErrTip(String(e));
      window.setTimeout(() => setErrTip(""), 2600);
    } finally {
      setBusy(false);
    }
  };

  const hasAny = reactions.length > 0;
  if (!hasAny && !canWrite) return null;

  return (
    <div className="cv2-react-wrap" ref={wrapRef} onClick={(e) => e.stopPropagation()}>
      <div className="cv2-react-list">
        {reactions.map((r) => (
          <button
            key={r.emoji}
            type="button"
            disabled={(!canWrite && !onRequireAuth) || busy}
            className={`cv2-react-pill${r.mine ? " mine" : ""}${popEmoji === r.emoji ? " pop" : ""}`}
            onClick={() => void handleToggle(r.emoji)}
            title={!canWrite ? "登录后可回应" : r.mine ? `取消 ${r.emoji}` : `回应 ${r.emoji}`}
            aria-pressed={r.mine}
          >
            <span className="cv2-react-emo" aria-hidden="true">
              {r.emoji}
            </span>
            <span className="cv2-react-cnt">{r.count}</span>
          </button>
        ))}

        {canWrite && !myReaction && (
          <div className="cv2-react-addwrap">
            <button
              type="button"
              className={`cv2-react-add${pickerOpen ? " on" : ""}`}
              onClick={() => setPickerOpen((v) => !v)}
              title="添加快捷表情回应"
              aria-label="添加快捷表情回应"
              aria-expanded={pickerOpen}
            >
              <IcoSmilePlus size={14} />
            </button>

            {pickerOpen && (
              <div className="cv2-react-picker" role="menu" aria-label="快捷表情">
                {QUICK_REACTIONS.map((emo) => {
                  const active = reactions.some((r) => r.emoji === emo && r.mine);
                  return (
                    <button
                      key={emo}
                      type="button"
                      role="menuitem"
                      className={`cv2-react-pickbtn${active ? " on" : ""}`}
                      onClick={() => void handleToggle(emo)}
                      title={emo}
                    >
                      {emo}
                    </button>
                  );
                })}
              </div>
            )}
          </div>
        )}
      </div>

      {errTip && <span className="cv2-react-err">{errTip}</span>}
    </div>
  );
}
