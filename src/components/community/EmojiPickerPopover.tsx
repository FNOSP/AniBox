/* 社区讨论内置 Fluent 3D 表情包选择浮层：
   · 复用 PRESET_AVATARS 与中文分组，点击表情插入输入框（支持连续点选或单发大表情包）；
   · 点击外部或按 Esc 自动收起。 */
import { useEffect, useMemo, useRef, useState } from "react";
import {
  PRESET_AVATARS,
  PRESET_AVATAR_GROUPS,
  presetAvatarUrl,
  type PresetAvatar,
} from "../../lib/presetAvatars";

export function EmojiPickerPopover({
  onSelect,
  onClose,
  triggerRef,
}: {
  onSelect: (item: PresetAvatar) => void;
  onClose: () => void;
  triggerRef?: React.RefObject<HTMLElement | null>;
}) {
  const [group, setGroup] = useState<string>("全部");
  const popRef = useRef<HTMLDivElement | null>(null);

  const filtered = useMemo(
    () => (group === "全部" ? PRESET_AVATARS : PRESET_AVATARS.filter((item) => item.zh === group)),
    [group],
  );

  useEffect(() => {
    const onDown = (e: MouseEvent) => {
      const t = e.target as Node;
      if (popRef.current?.contains(t)) return;
      if (triggerRef?.current?.contains(t)) return;
      onClose();
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [onClose, triggerRef]);

  return (
    <div
      ref={popRef}
      className="tg-emoji-pop"
      role="dialog"
      aria-label="选择预制表情包"
      onClick={(e) => e.stopPropagation()}
    >
      <div className="tg-emoji-groups" role="tablist" aria-label="表情分类">
        <button
          type="button"
          role="tab"
          aria-selected={group === "全部"}
          className={`tg-emoji-gtab${group === "全部" ? " on" : ""}`}
          onClick={() => setGroup("全部")}
        >
          全部
        </button>
        {PRESET_AVATAR_GROUPS.map((g) => (
          <button
            key={g}
            type="button"
            role="tab"
            aria-selected={group === g}
            className={`tg-emoji-gtab${group === g ? " on" : ""}`}
            onClick={() => setGroup(g)}
          >
            {g}
          </button>
        ))}
      </div>

      <div className="tg-emoji-grid">
        {filtered.map((item) => (
          <button
            key={item.key}
            type="button"
            className="tg-emoji-cell"
            title={item.name}
            aria-label={item.name}
            onClick={() => onSelect(item)}
          >
            <img
              src={presetAvatarUrl(item.key)}
              alt={item.glyph}
              loading="lazy"
              draggable={false}
            />
          </button>
        ))}
      </div>
    </div>
  );
}
