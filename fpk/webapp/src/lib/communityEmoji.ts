/* 社区讨论内置 Fluent 3D 表情包解析纯函数（复用 presetAvatars 清单，零额外资源开销）。 */
import { PRESET_AVATARS, type PresetAvatar } from "./presetAvatars";

export type EmojiSegment =
  | { type: "text"; text: string }
  | { type: "emoji"; item: PresetAvatar; raw: string };

export type ParsedEmojiBody = {
  segments: EmojiSegment[];
  /** 是否为纯表情消息（去除空白后仅包含 1~3 个内置 3D 表情） */
  stickerOnly: boolean;
  /** 命中的内置 3D 表情数量 */
  emojiCount: number;
};

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

const GLYPH_TO_PRESET = new Map<string, PresetAvatar>();
const MATCH_TOKENS: string[] = [];

for (const item of PRESET_AVATARS) {
  if (!item.glyph) continue;
  if (!GLYPH_TO_PRESET.has(item.glyph)) {
    GLYPH_TO_PRESET.set(item.glyph, item);
    MATCH_TOKENS.push(item.glyph);
  }
  const stripped = item.glyph.replace(/\uFE0F/g, "");
  if (stripped && stripped !== item.glyph && !GLYPH_TO_PRESET.has(stripped)) {
    GLYPH_TO_PRESET.set(stripped, item);
    MATCH_TOKENS.push(stripped);
  }
}

// 按长度降序排列，保证含 ZWJ / 变体选择符的复合表情优先完整匹配
MATCH_TOKENS.sort((a, b) => b.length - a.length);

const EMOJI_RE =
  MATCH_TOKENS.length > 0
    ? new RegExp(`(${MATCH_TOKENS.map(escapeRegExp).join("|")})`, "g")
    : null;

/** 将正文拆分为普通文本与内置 Fluent 3D 表情片段，并判定是否按大表情包展示 */
export function parseCommunityEmojiBody(text: string): ParsedEmojiBody {
  if (!text || !EMOJI_RE) {
    return {
      segments: text ? [{ type: "text", text }] : [],
      stickerOnly: false,
      emojiCount: 0,
    };
  }

  const segments: EmojiSegment[] = [];
  let emojiCount = 0;
  let hasNonSpaceText = false;
  let lastIdx = 0;

  EMOJI_RE.lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = EMOJI_RE.exec(text)) !== null) {
    const start = match.index;
    const raw = match[0];
    if (start > lastIdx) {
      const chunk = text.slice(lastIdx, start);
      if (chunk.trim().length > 0) hasNonSpaceText = true;
      segments.push({ type: "text", text: chunk });
    }
    const item = GLYPH_TO_PRESET.get(raw);
    if (item) {
      segments.push({ type: "emoji", item, raw });
      emojiCount += 1;
    } else {
      if (raw.trim().length > 0) hasNonSpaceText = true;
      segments.push({ type: "text", text: raw });
    }
    lastIdx = start + raw.length;
  }

  if (lastIdx < text.length) {
    const tail = text.slice(lastIdx);
    if (tail.trim().length > 0) hasNonSpaceText = true;
    segments.push({ type: "text", text: tail });
  }

  const stickerOnly = !hasNonSpaceText && emojiCount >= 1 && emojiCount <= 3;
  return { segments, stickerOnly, emojiCount };
}
