// player/subtitles/subtitleParser.ts —— 纯函数字幕识别与 SRT / WebVTT 解析器。
// 零第三方依赖，用于统一识别 ASS/SSA 与文本字幕，并支持毫秒级精度解析与样式标签清洗。

export interface SubtitleCue {
  start: number;
  end: number;
  text: string;
}

/** 判断字幕文本是否为 ASS / SSA 格式。 */
export function isAssSubtitle(text: string, formatHint?: string): boolean {
  const hint = (formatHint || "").toLowerCase().trim();
  if (hint === "ass" || hint === "ssa") return true;
  const head = text.slice(0, 1024);
  return /\[Script Info\]/i.test(head) || /\[Events\]/i.test(head);
}

function parseTimestamp(raw: string): number {
  const cleaned = raw.trim().replace(",", ".");
  const parts = cleaned.split(":");
  if (parts.length === 3) {
    const h = Number(parts[0]) || 0;
    const m = Number(parts[1]) || 0;
    const s = Number(parts[2]) || 0;
    return h * 3600 + m * 60 + s;
  }
  if (parts.length === 2) {
    const m = Number(parts[0]) || 0;
    const s = Number(parts[1]) || 0;
    return m * 60 + s;
  }
  return Number(cleaned) || 0;
}

function cleanCueText(raw: string): string {
  return raw
    .replace(/\{\\[^}]*\}/g, "") // 去除残余 ASS 内联标签
    .replace(/<\/?(?:b|i|u|font|c|v|lang)[^>]*>/gi, "") // 清理 HTML/VTT 标签
    .replace(/\r/g, "")
    .trim();
}

/** 解析 SRT 或 WebVTT 为有序时间片段列表。 */
export function parseTextSubtitles(content: string): SubtitleCue[] {
  const normalized = content.replace(/^\uFEFF/, "").replace(/\r\n/g, "\n").replace(/\r/g, "\n");
  const blocks = normalized.split(/\n{2,}/);
  const cues: SubtitleCue[] = [];

  for (const block of blocks) {
    const lines = block
      .split("\n")
      .map((l) => l.trimEnd())
      .filter((l) => l.length > 0);
    if (lines.length === 0) continue;
    if (/^WEBVTT/i.test(lines[0]) || /^NOTE\b/i.test(lines[0]) || /^STYLE\b/i.test(lines[0])) {
      continue;
    }

    let timeIdx = -1;
    for (let i = 0; i < Math.min(2, lines.length); i++) {
      if (lines[i].includes("-->")) {
        timeIdx = i;
        break;
      }
    }
    if (timeIdx < 0) continue;

    const match = lines[timeIdx].match(
      /(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3})\s*-->\s*(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3})/,
    );
    if (!match) continue;

    const start = parseTimestamp(match[1]);
    const end = parseTimestamp(match[2]);
    if (!(end > start)) continue;

    const text = cleanCueText(lines.slice(timeIdx + 1).join("\n"));
    if (!text) continue;
    cues.push({ start, end, text });
  }

  cues.sort((a, b) => a.start - b.start || a.end - b.end);
  return cues;
}

/** 查找当前播放时刻命中的全部文本字幕（支持时间轴偏移）。 */
export function findActiveCues(cues: SubtitleCue[], timeSec: number, offsetSec = 0): SubtitleCue[] {
  if (cues.length === 0) return [];
  const t = timeSec - offsetSec;
  const active: SubtitleCue[] = [];
  for (let i = 0; i < cues.length; i++) {
    const c = cues[i];
    if (c.start > t) break;
    if (c.end >= t) active.push(c);
  }
  return active;
}
