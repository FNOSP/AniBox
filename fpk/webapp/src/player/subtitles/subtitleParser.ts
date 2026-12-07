// player/subtitles/subtitleParser.ts —— 字幕智能解码 + 格式嗅探 + SRT / WebVTT / ASS(SSA) 全格式解析器。
// 零第三方依赖：
//   · 自动识别 UTF-8 / UTF-16LE / UTF-16BE / GB18030 / Big5 / Shift_JIS，解决网盘非 UTF-8 字幕乱码或空白；
//   · 内容嗅探优先于元数据 formatHint，避免飞牛流元数据误标格式导致选轨无内容；
//   · 支持解析 ASS/SSA 对白时间轴与顶/底对齐（\an7/\an8/\an9），在无特效中文字体或自定义样式模式下稳定渲染。

export interface SubtitleCue {
  start: number;
  end: number;
  text: string;
  align?: "bottom" | "top";
}

/** 自动识别并解码字幕字节流（支持 UTF-8 / UTF-16LE / UTF-16BE / GB18030 / Big5 / Shift_JIS）。 */
export function decodeSubtitleBytes(buf: ArrayBuffer): string {
  const bytes = new Uint8Array(buf);
  if (bytes.length === 0) return "";

  // 1. BOM 精确识别
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return new TextDecoder("utf-8").decode(bytes.subarray(3));
  }
  if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
    return new TextDecoder("utf-16le").decode(bytes.subarray(2));
  }
  if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
    try {
      return new TextDecoder("utf-16be").decode(bytes.subarray(2));
    } catch {
      return decodeUtf16BeManual(bytes.subarray(2));
    }
  }

  // 2. 无 BOM 的 UTF-16 启发式检测（大量 0x00 落在偶数或奇数位）
  const sampleLen = Math.min(bytes.length, 4096);
  let evenNulls = 0;
  let oddNulls = 0;
  for (let i = 0; i < sampleLen; i++) {
    if (bytes[i] === 0) {
      if ((i & 1) === 0) evenNulls++;
      else oddNulls++;
    }
  }
  const half = sampleLen / 2;
  if (half > 16) {
    if (oddNulls > half * 0.25 && evenNulls < oddNulls * 0.2) {
      return new TextDecoder("utf-16le").decode(bytes);
    }
    if (evenNulls > half * 0.25 && oddNulls < evenNulls * 0.2) {
      try {
        return new TextDecoder("utf-16be").decode(bytes);
      } catch {
        return decodeUtf16BeManual(bytes);
      }
    }
  }

  // 3. 严格 UTF-8 优先，失败依次尝试中文/日文常见编码
  for (const enc of ["utf-8", "gb18030", "big5", "shift_jis"]) {
    try {
      return new TextDecoder(enc, { fatal: true }).decode(bytes);
    } catch {
      /* try next */
    }
  }
  return new TextDecoder("utf-8").decode(bytes);
}

function decodeUtf16BeManual(bytes: Uint8Array): string {
  const swapped = new Uint8Array(bytes.length - (bytes.length % 2));
  for (let i = 0; i < swapped.length; i += 2) {
    swapped[i] = bytes[i + 1];
    swapped[i + 1] = bytes[i];
  }
  return new TextDecoder("utf-16le").decode(swapped);
}

/** 内容优先嗅探字幕真实格式（仅当内容特征不明确时才参考 formatHint）。 */
export function detectSubtitleFormat(text: string, formatHint?: string): "ass" | "text" {
  const sample = text.replace(/^\uFEFF/, "").slice(0, 8192);
  const looksAss =
    /\[Script Info\]/i.test(sample) ||
    /\[V4\+?\s*Styles\]/i.test(sample) ||
    /(?:^|\n)\s*Dialogue\s*:/i.test(sample);
  if (looksAss) return "ass";

  const looksText =
    /^WEBVTT\b/i.test(sample.trimStart()) ||
    /\d{1,3}:\d{2}(?::\d{2})?(?:[.,]\d{1,3})?\s*-->\s*\d{1,3}:\d{2}/.test(sample);
  if (looksText) return "text";

  const hint = (formatHint || "").toLowerCase().trim();
  if (hint === "ass" || hint === "ssa" || hint.endsWith(".ass") || hint.endsWith(".ssa")) {
    return "ass";
  }
  return "text";
}

/** 兼容旧签名：判断字幕是否为 ASS / SSA 格式。 */
export function isAssSubtitle(text: string, formatHint?: string): boolean {
  return detectSubtitleFormat(text, formatHint) === "ass";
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
    .replace(/<\/?(?:b|i|u|s|font|c|v|lang|ruby|rt)[^>]*>/gi, "") // 清理 HTML/VTT 标签
    .replace(/\\N/g, "\n")
    .replace(/\\n/g, "\n")
    .replace(/\\h/g, " ")
    .replace(/\r/g, "")
    .split("\n")
    .map((line) => line.trim())
    .filter((line) => line.length > 0)
    .join("\n")
    .trim();
}

/** 解析 SRT 或 WebVTT 为有序时间片段列表（容忍空白行、无毫秒与 VTT 尾缀）。 */
export function parseTextSubtitles(content: string): SubtitleCue[] {
  const normalized = content
    .replace(/^\uFEFF/, "")
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n");
  // 容忍空行中含有空格或制表符（网盘 SRT 常见）
  const blocks = normalized.split(/\n[ \t]*\n+/);
  const cues: SubtitleCue[] = [];

  const timeRe =
    /(\d{1,3}:\d{2}(?::\d{2})?(?:[.,]\d{1,3})?)\s*-->\s*(\d{1,3}:\d{2}(?::\d{2})?(?:[.,]\d{1,3})?)/;

  for (const block of blocks) {
    const lines = block
      .split("\n")
      .map((l) => l.trimEnd())
      .filter((l) => l.trim().length > 0);
    if (lines.length === 0) continue;
    const firstTrim = lines[0].trim();
    if (/^WEBVTT\b/i.test(firstTrim) || /^NOTE\b/i.test(firstTrim) || /^STYLE\b/i.test(firstTrim) || /^REGION\b/i.test(firstTrim)) {
      continue;
    }

    let timeIdx = -1;
    for (let i = 0; i < Math.min(3, lines.length); i++) {
      if (lines[i].includes("-->")) {
        timeIdx = i;
        break;
      }
    }
    if (timeIdx < 0) continue;

    const match = lines[timeIdx].match(timeRe);
    if (!match) continue;

    const start = parseTimestamp(match[1]);
    const end = parseTimestamp(match[2]);
    if (!(end > start)) continue;

    const text = cleanCueText(lines.slice(timeIdx + 1).join("\n"));
    if (!text) continue;
    const isTop = /\{\\an[789]\b/.test(lines.slice(timeIdx + 1).join("\n"));
    cues.push({ start, end, text, align: isTop ? "top" : "bottom" });
  }

  cues.sort((a, b) => a.start - b.start || a.end - b.end);
  return cues;
}

/** 解析 ASS / SSA 字幕为有序时间片段（过滤矢量绘图命令，保留换行与顶/底对齐）。 */
export function parseAssSubtitles(content: string): SubtitleCue[] {
  const normalized = content
    .replace(/^\uFEFF/, "")
    .replace(/\r\n/g, "\n")
    .replace(/\r/g, "\n");
  const lines = normalized.split("\n");

  let inEvents = false;
  let inStyles = false;
  let styleNameIdx = 0;
  let styleAlignIdx = -1;
  const topStyles = new Set<string>();

  let startIdx = 1;
  let endIdx = 2;
  let styleIdx = 3;
  let textIdx = 9;
  let formatCols = 10;

  const cues: SubtitleCue[] = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith(";")) continue;

    if (line.startsWith("[") && line.endsWith("]")) {
      const sec = line.toLowerCase();
      inEvents = sec === "[events]";
      inStyles = sec === "[v4+ styles]" || sec === "[v4 styles]";
      continue;
    }

    if (inStyles) {
      if (/^Format\s*:/i.test(line)) {
        const cols = line
          .slice(line.indexOf(":") + 1)
          .split(",")
          .map((c) => c.trim().toLowerCase());
        const ni = cols.indexOf("name");
        const ai = cols.indexOf("alignment");
        if (ni >= 0) styleNameIdx = ni;
        styleAlignIdx = ai;
      } else if (/^Style\s*:/i.test(line) && styleAlignIdx >= 0) {
        const vals = line
          .slice(line.indexOf(":") + 1)
          .split(",")
          .map((c) => c.trim());
        const name = (vals[styleNameIdx] || "").toLowerCase();
        const alignNum = Number(vals[styleAlignIdx] || "2");
        if (name && (alignNum === 7 || alignNum === 8 || alignNum === 9)) {
          topStyles.add(name);
        }
      }
      continue;
    }

    if (inEvents && /^Format\s*:/i.test(line)) {
      const cols = line
        .slice(line.indexOf(":") + 1)
        .split(",")
        .map((c) => c.trim().toLowerCase());
      if (cols.length >= 4) {
        formatCols = cols.length;
        const si = cols.indexOf("start");
        const ei = cols.indexOf("end");
        const sti = cols.indexOf("style");
        const ti = cols.indexOf("text");
        if (si >= 0) startIdx = si;
        if (ei >= 0) endIdx = ei;
        if (sti >= 0) styleIdx = sti;
        if (ti >= 0) textIdx = ti;
      }
      continue;
    }

    if (!/^Dialogue\s*:/i.test(line)) continue;
    const payload = line.slice(line.indexOf(":") + 1).trimStart();

    // 按前 formatCols-1 个逗号拆分，保留 Text 字段内部的所有逗号
    const parts: string[] = [];
    let cursor = 0;
    const maxSplits = Math.max(textIdx, formatCols - 1);
    for (let i = 0; i < maxSplits; i++) {
      const comma = payload.indexOf(",", cursor);
      if (comma < 0) break;
      parts.push(payload.slice(cursor, comma).trim());
      cursor = comma + 1;
    }
    parts.push(payload.slice(cursor));

    const startRaw = parts[startIdx];
    const endRaw = parts[endIdx];
    const textRaw = parts[textIdx] ?? parts[parts.length - 1] ?? "";
    if (!startRaw || !endRaw || !textRaw) continue;

    // 过滤纯矢量绘图指令（如 {\p1}m 0 0 l 100 0...），避免把坐标代码当文字显示
    if (/\{\\[^}]*p[1-9]\d*[^}]*\}/i.test(textRaw)) continue;

    const start = parseTimestamp(startRaw);
    const end = parseTimestamp(endRaw);
    if (!(end > start)) continue;

    const styleName = (parts[styleIdx] || "").toLowerCase();
    const overrideTop = /\{\\[^}]*\\an[789](?![0-9])/.test(textRaw) || /\{\\an[789](?![0-9])/.test(textRaw);
    const overrideBottom = /\{\\[^}]*\\an[123](?![0-9])/.test(textRaw) || /\{\\an[123](?![0-9])/.test(textRaw);
    const align: "top" | "bottom" = overrideTop
      ? "top"
      : overrideBottom
        ? "bottom"
        : topStyles.has(styleName)
          ? "top"
          : "bottom";

    const text = cleanCueText(textRaw);
    if (!text) continue;
    cues.push({ start, end, text, align });
  }

  cues.sort((a, b) => a.start - b.start || a.end - b.end);

  // 去重同一时刻完全相同的重叠行（常见于 ASS 双层描边/阴影特效轨）
  const deduped: SubtitleCue[] = [];
  for (const c of cues) {
    const prev = deduped[deduped.length - 1];
    if (
      prev &&
      Math.abs(prev.start - c.start) < 0.05 &&
      Math.abs(prev.end - c.end) < 0.05 &&
      prev.text === c.text &&
      prev.align === c.align
    ) {
      continue;
    }
    deduped.push(c);
  }
  return deduped;
}

/** 统一解析入口：自动按内容识别 ASS/SSA 或 SRT/VTT 并产出 SubtitleCue[]。 */
export function parseAnySubtitles(
  content: string,
  formatHint?: string,
): { format: "ass" | "text"; cues: SubtitleCue[] } {
  const format = detectSubtitleFormat(content, formatHint);
  const cues = format === "ass" ? parseAssSubtitles(content) : parseTextSubtitles(content);
  return { format, cues };
}

/** 查找当前播放时刻命中的全部字幕片段（支持时间轴偏移）。 */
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
