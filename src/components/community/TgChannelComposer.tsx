/* Telegram 频道底部双模式发送栏：
   · 默认「消息模式」：复刻 Telegram 桌面端输入条（左侧「剧集动态」切换钮 + 自适应消息输入框 + 右侧圆形纸飞机发送按钮，Enter 直发）
   · 点击左侧切换钮可展开「剧集动态模式」：关联影视作品 + 5 星打分 + 可选标题 + 影评正文，发完自动切回消息模式 */
import { useRef, useState } from "react";
import {
  Film as IcoFilm,
  MessageCircle as IcoChat,
  Send as IcoSend,
  Smile as IcoSmile,
  X as IcoX,
} from "@/components/icons";
import { createPost, type CommunityPost } from "../../lib/community";
import type { PresetAvatar } from "../../lib/presetAvatars";
import { EmojiPickerPopover } from "./EmojiPickerPopover";
import { PostComposer } from "./PostComposer";

export type TgComposeMode = "chat" | "work";

export function TgChannelComposer({
  mode,
  onModeChange,
  onPosted,
}: {
  mode: TgComposeMode;
  onModeChange: (next: TgComposeMode) => void;
  onPosted: (p: CommunityPost) => void;
}) {
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [emojiOpen, setEmojiOpen] = useState(false);
  const taRef = useRef<HTMLTextAreaElement | null>(null);
  const emojiBtnRef = useRef<HTMLButtonElement | null>(null);

  const adjustHeight = (el: HTMLTextAreaElement | null) => {
    if (!el) return;
    el.style.height = "auto";
    el.style.height = `${Math.min(el.scrollHeight, 128)}px`;
  };

  const insertEmoji = (item: PresetAvatar) => {
    const el = taRef.current;
    const glyph = item.glyph;
    if (!glyph) return;
    const start = el?.selectionStart ?? text.length;
    const end = el?.selectionEnd ?? text.length;
    const next = `${text.slice(0, start)}${glyph}${text.slice(end)}`;
    if (next.length > 5000) return;
    setText(next);
    const nextPos = start + glyph.length;
    requestAnimationFrame(() => {
      if (!taRef.current) return;
      taRef.current.focus();
      taRef.current.setSelectionRange(nextPos, nextPos);
      adjustHeight(taRef.current);
    });
  };

  const sendChat = async () => {
    const clean = text.trim();
    if (busy || !clean) return;
    setEmojiOpen(false);
    setBusy(true);
    setErr("");
    try {
      const r = await createPost({
        board: "talk",
        mediaType: "chat",
        tmdbId: 0,
        workTitle: "",
        score: null,
        title: "",
        body: clean,
        imageIds: [],
      });
      setText("");
      if (taRef.current) taRef.current.style.height = "auto";
      onPosted(r.post);
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  if (mode === "work") {
    return (
      <div className="tg-chan-foot is-work-mode">
        <div className="tg-compose-modebar">
          <span className="tg-compose-modetag">
            <IcoFilm size={13} />
            剧集动态模式
          </span>
          <button
            type="button"
            className="tg-mode-back"
            onClick={() => onModeChange("chat")}
          >
            <IcoChat size={12} />
            切回发送消息
            <IcoX size={12} />
          </button>
        </div>
        <PostComposer
          board="talk"
          onPosted={(p) => {
            onModeChange("chat");
            onPosted(p);
          }}
          onCancel={() => onModeChange("chat")}
        />
      </div>
    );
  }

  const canSend = text.trim().length > 0 && !busy;

  return (
    <div className="tg-chan-foot">
      {emojiOpen && (
        <EmojiPickerPopover
          triggerRef={emojiBtnRef}
          onSelect={insertEmoji}
          onClose={() => setEmojiOpen(false)}
        />
      )}
      <div className="tg-chat-bar">
        <button
          type="button"
          className="tg-mode-toggle"
          onClick={() => {
            setErr("");
            setEmojiOpen(false);
            onModeChange("work");
          }}
          title="切换为剧集动态（关联影视作品与星级评分）"
        >
          <IcoFilm size={15} strokeWidth={2} />
          <span>剧集动态</span>
        </button>

        <div className="tg-chat-inputwrap">
          <textarea
            ref={taRef}
            className="tg-chat-input"
            rows={1}
            value={text}
            maxLength={5000}
            placeholder="发送消息…（Enter 发送，Shift+Enter 换行）"
            onChange={(e) => {
              setText(e.target.value);
              adjustHeight(e.target);
            }}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !e.shiftKey) {
                e.preventDefault();
                void sendChat();
              }
            }}
          />
          <button
            ref={emojiBtnRef}
            type="button"
            className={`tg-emoji-trigger${emojiOpen ? " on" : ""}`}
            onClick={() => setEmojiOpen((v) => !v)}
            title="选择表情包"
            aria-label="选择表情包"
            aria-expanded={emojiOpen}
          >
            <IcoSmile size={18} strokeWidth={1.9} />
          </button>
        </div>

        <button
          type="button"
          className={`tg-send-circle${canSend ? " ready" : ""}`}
          disabled={!canSend}
          onClick={() => void sendChat()}
          title="发送消息"
          aria-label="发送消息"
        >
          <IcoSend size={16} strokeWidth={2} />
        </button>
      </div>

      {err && <div className="set-warn cv2-warn tg-chat-err">{err}</div>}
    </div>
  );
}
