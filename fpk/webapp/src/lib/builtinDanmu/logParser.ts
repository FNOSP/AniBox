// lib/builtinDanmu/logParser.ts —— 弹幕引擎纯函数工具（日志分类解析、弹幕解析、文件名集数识别与格式化）。
import { showAppToast } from "../metaApply";
import type { ParsedDanmuComment, ParsedEngineLog } from "./types";

const LOG_TAG_NORMALIZE: Record<string, string> = {
  "vod fastest mode": "vod",
  "custom source": "custom",
  "bilibili-proxy": "bilibili",
  "tmdb-source": "tmdb",
  "path check": "system",
  "path fix": "system",
  base: "system",
  fongmi: "system",
};

const LOG_TAG_ORDER_GROUPS = [
  ["system", "ai"],
  ["cache", "merge"],
  [
    "360kan",
    "5dm",
    "aiyifan",
    "animeko",
    "bahamut",
    "bilibili",
    "custom",
    "dandan",
    "douban",
    "hanjutv",
    "hongguo",
    "iqiyi",
    "lanerc",
    "leshi",
    "local",
    "maiduidui",
    "mango",
    "migu",
    "other",
    "renren",
    "sohu",
    "tencent",
    "tmdb",
    "vod",
    "xigua",
    "youku",
  ],
];

const LOG_TAG_ORDER_MAP: Record<string, number> = {};
LOG_TAG_ORDER_GROUPS.forEach((grp, gi) => {
  grp.forEach((tag, ti) => {
    LOG_TAG_ORDER_MAP[tag] = gi * 1000 + ti;
  });
});

function detectLogCategory(message: string): string {
  const prefixMatch = message.match(/^(?:\s*\[[^\]]+\])+/);
  if (!prefixMatch) return "_inherit_";
  const tags = (prefixMatch[0].match(/\[([^\]]+)\]/g) || []).map((t) =>
    t.slice(1, -1).trim(),
  );
  if (
    tags.some(
      (t) =>
        t.toLowerCase() === "merge" ||
        ["匹配", "落单", "补全", "合集", "略过", "Merge-Check"].some((k) => t.includes(k)),
    )
  ) {
    return "merge";
  }
  const valid = tags.filter(
    (t) =>
      !/^\d{4}-\d{2}-\d{2}[T ]/.test(t) &&
      !/^\d{2}:\d{2}(:\d{2})?$/.test(t) &&
      !t.includes("08:00") &&
      t !== "请求模拟" &&
      t !== "网络请求",
  );
  if (valid.length === 0) return "_inherit_";
  const key = valid[0].toLowerCase();
  return LOG_TAG_NORMALIZE[key] ?? key;
}

export function parseEngineLogLines(logText: string): ParsedEngineLog[] {
  const out: ParsedEngineLog[] = [];
  let lastCategory = "system";
  let seq = 0;
  for (const rawLine of logText.split(/\r?\n/)) {
    if (!rawLine.trim()) continue;
    const m = rawLine.match(/^\[([^\]]+)\]\s+(\w+):\s*(.*)$/);
    const timestamp = m ? m[1] : "";
    const level = m ? m[2].toLowerCase() : "info";
    const message = m ? m[3] : rawLine;
    const rawCat = m ? detectLogCategory(message) : "_inherit_";
    const category = rawCat === "_inherit_" ? lastCategory : rawCat;
    lastCategory = category;
    out.push({ id: ++seq, timestamp, level, message, category });
  }
  return out;
}

export function sortLogCategories(categories: Iterable<string>): string[] {
  return [...new Set(categories)].sort((a, b) => {
    const ai = LOG_TAG_ORDER_MAP[a] ?? 99999;
    const bi = LOG_TAG_ORDER_MAP[b] ?? 99999;
    return ai !== bi ? ai - bi : a.localeCompare(b);
  });
}

export function parseEpisodeFromFilename(filename: string): number | null {
  const name = String(filename || "")
    .normalize("NFKC")
    .replace(/\.(xml|json|ass|ssa|pb|binpb|protobuf|so|db|sqlite|csv|txt)$/i, "")
    .trim();
  const match =
    name.match(/S[0-9]+[ ._-]*EP?([0-9]+)/i) ||
    name.match(/第\s*([0-9]+)\s*[集话話回]/) ||
    name.match(/(?:^|[^A-Za-z0-9])(?:EP?|Episode)[ ._-]*([0-9]+)/i) ||
    name.match(/^([0-9]+)$/) ||
    name.match(/(?:^|[\s._-])([0-9]{1,3})(?=$|[\s._-]*[[(【])/);
  const ep = match ? Number(match[1]) : null;
  return ep !== null && Number.isSafeInteger(ep) && ep > 0 ? ep : null;
}

function intColorToHex(raw: number): string {
  const n = Number.isFinite(raw) ? Math.max(0, Math.min(0xffffff, Math.floor(raw))) : 0xffffff;
  return `#${n.toString(16).padStart(6, "0")}`;
}

export function parseDanmuCommentsFromPayload(payload: {
  text: string;
  json?: unknown;
}): ParsedDanmuComment[] {
  const out: ParsedDanmuComment[] = [];
  if (payload.json && typeof payload.json === "object") {
    const comments = (payload.json as { comments?: unknown[] }).comments;
    if (Array.isArray(comments)) {
      for (const item of comments) {
        if (!item || typeof item !== "object") continue;
        const rec = item as { p?: string; m?: string };
        const text = String(rec.m ?? "").trim();
        if (!text) continue;
        const parts = String(rec.p ?? "").split(",");
        const time = Number(parts[0]) || 0;
        const mode = Number(parts[1]) || 1;
        const color = intColorToHex(Number(parts[2] ?? 16777215));
        out.push({ time, mode, color, text });
      }
      return out.sort((a, b) => a.time - b.time);
    }
  }
  // XML 兜底解析
  const re = /<d\s+p="([^"]+)"[^>]*>([\s\S]*?)<\/d>/gi;
  let m: RegExpExecArray | null;
  while ((m = re.exec(payload.text)) !== null) {
    const parts = m[1].split(",");
    const time = Number(parts[0]) || 0;
    const mode = Number(parts[1]) || 1;
    const color = intColorToHex(Number(parts[3] ?? parts[2] ?? 16777215));
    const text = m[2]
      .replace(/&lt;/g, "<")
      .replace(/&gt;/g, ">")
      .replace(/&amp;/g, "&")
      .replace(/&quot;/g, '"')
      .trim();
    if (text) out.push({ time, mode, color, text });
  }
  return out.sort((a, b) => a.time - b.time);
}

export function formatDanmuTime(sec: number): string {
  const s = Math.max(0, Math.floor(sec));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = s % 60;
  const pad = (n: number) => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
}

export function formatBytes(bytes: number): string {
  const n = Number(bytes) || 0;
  if (n >= 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(1)} MB`;
  if (n >= 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${n} B`;
}

export function formatUptime(startedAtMs?: number): string {
  if (!startedAtMs) return "";
  const diff = Math.max(0, Math.floor((Date.now() - startedAtMs) / 1000));
  if (diff < 60) return `${diff} 秒`;
  const mins = Math.floor(diff / 60);
  if (mins < 60) return `${mins} 分钟`;
  const hours = Math.floor(mins / 60);
  if (hours < 24) return `${hours} 小时 ${mins % 60} 分`;
  const days = Math.floor(hours / 24);
  return `${days} 天 ${hours % 24} 小时`;
}

export function safeDecodePath(raw: string): string {
  try {
    return decodeURIComponent(raw || "");
  } catch {
    return raw || "";
  }
}

export async function copyTextWithToast(text: string, label: string): Promise<void> {
  if (!text) {
    showAppToast(`${label}为空`);
    return;
  }
  if (
    typeof navigator !== "undefined" &&
    navigator.clipboard &&
    typeof navigator.clipboard.writeText === "function"
  ) {
    try {
      await navigator.clipboard.writeText(text);
      showAppToast(`已复制${label}`);
      return;
    } catch {
      /* 降级 */
    }
  }
  try {
    const ta = document.createElement("textarea");
    ta.value = text;
    ta.setAttribute("readonly", "");
    ta.style.position = "fixed";
    ta.style.top = "-9999px";
    ta.style.opacity = "0";
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    const ok = document.execCommand("copy");
    document.body.removeChild(ta);
    if (ok) {
      showAppToast(`已复制${label}`);
      return;
    }
  } catch {
    /* ignore */
  }
  showAppToast(`复制${label}失败，请手动复制`);
}
