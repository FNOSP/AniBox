/* 社区正文内置 Fluent 3D 表情渲染组件：
   · 纯 1~3 个内置表情消息：以大表情包（Sticker）形式展示；
   · 图文混排或多表情消息：以行内 3D 表情图标与文字自然混排。 */
import { useMemo } from "react";
import { parseCommunityEmojiBody } from "../../lib/communityEmoji";
import { presetAvatarUrl } from "../../lib/presetAvatars";

export function RichEmojiText({
  text,
  allowSticker = true,
}: {
  text: string;
  /** 是否允许纯 1~3 表情放大为大表情包（动态气泡默认开启，紧凑回复可关闭） */
  allowSticker?: boolean;
}) {
  const parsed = useMemo(() => parseCommunityEmojiBody(text), [text]);

  if (parsed.emojiCount === 0) {
    return <>{text}</>;
  }

  if (allowSticker && parsed.stickerOnly) {
    const stickers = parsed.segments.filter((s) => s.type === "emoji");
    const sizeCls = stickers.length === 1 ? " is-single" : " is-multi";
    return (
      <span className={`tg-sticker-row${sizeCls}`}>
        {stickers.map((s, idx) => (
          <img
            key={`${s.item.key}-${idx}`}
            src={presetAvatarUrl(s.item.key)}
            alt={s.item.glyph}
            title={s.item.name}
            className="tg-sticker-img"
            loading="lazy"
            draggable={false}
          />
        ))}
      </span>
    );
  }

  return (
    <>
      {parsed.segments.map((seg, idx) =>
        seg.type === "text" ? (
          <span key={idx}>{seg.text}</span>
        ) : (
          <img
            key={`${seg.item.key}-${idx}`}
            src={presetAvatarUrl(seg.item.key)}
            alt={seg.item.glyph}
            title={seg.item.name}
            className="tg-inline-emoji"
            loading="lazy"
            draggable={false}
          />
        ),
      )}
    </>
  );
}
