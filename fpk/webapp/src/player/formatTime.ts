// player/formatTime.ts —— 播放时间格式化（对齐 modernz.lua:7885-7953 dynamic / timems / remaining 语义）。

/** 秒 → 01:23 或 1:02:03（showMs=true 时附加 .mmm，对齐 modernz.conf:94-98） */
export function formatTime(sec: number, showMs = false): string {
  const safe = Math.max(0, Number.isFinite(sec) ? sec : 0);
  const whole = Math.floor(safe);
  const h = Math.floor(whole / 3600);
  const m = Math.floor((whole % 3600) / 60);
  const r = whole % 60;
  const pad = (n: number) => (n < 10 ? `0${n}` : `${n}`);
  const base = h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
  if (!showMs) return base;
  const ms = Math.floor((safe - whole) * 1000);
  return `${base}.${String(ms).padStart(3, "0")}`;
}

/** 剩余时间格式化（-MM:SS，对齐 modernz.lua:7939-7941） */
export function formatRemaining(remainingSec: number, showMs = false): string {
  return `-${formatTime(Math.max(0, remainingSec), showMs)}`;
}

/** 紧凑分:秒（用于跳过片头片尾打点菜单，对齐 smart_skip/menu.lua:50-54） */
export function formatShortTs(sec: number | undefined | null): string {
  if (sec == null || !Number.isFinite(sec) || sec < 0) return "未标";
  const s = Math.floor(sec);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/**
 * 解析手动输入的时间字符串（支持纯秒数、m:ss、h:mm:ss，兼容中文冒号）。
 * 返回非负整数秒；无效输入返回 null。
 */
export function parseTimeInput(raw: string): number | null {
  const s = raw.trim().replace(/：/g, ":");
  if (!s) return null;
  if (/^\d+(\.\d+)?$/.test(s)) {
    const n = Math.floor(Number(s));
    return Number.isFinite(n) && n >= 0 ? n : null;
  }
  const parts = s.split(":");
  if (parts.length < 2 || parts.length > 3) return null;
  if (!parts.every((p) => /^\d+$/.test(p))) return null;
  const nums = parts.map(Number);
  if (nums.length === 2) {
    const [m, sec] = nums;
    if (sec >= 60) return null;
    return m * 60 + sec;
  }
  const [h, m, sec] = nums;
  if (m >= 60 || sec >= 60) return null;
  return h * 3600 + m * 60 + sec;
}

/** 码率 bps → "12.4Mbps" / "850kbps"（对齐 modernz.lua:3956-3957） */
export function formatBitrate(bps: number | undefined): string {
  const n = Number(bps) || 0;
  if (n <= 0) return "";
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)}Mbps`;
  if (n >= 1_000) return `${Math.round(n / 1_000)}kbps`;
  return `${n}bps`;
}

/** 声道数 → 通用声道名称（对齐 modernz.lua:3534-3537） */
export function formatChannels(n: number | undefined): string {
  if (!n || n <= 0) return "";
  const map: Record<number, string> = {
    1: "Mono",
    2: "Stereo",
    3: "3.0",
    4: "4.0",
    5: "5.0",
    6: "5.1",
    7: "6.1",
    8: "7.1",
  };
  return map[n] ?? `${n} ch`;
}

/** 预计结束时刻（保留兼容导出） */
export function formatEndTime(remainingSec: number, playbackRate = 1): string {
  const rate = playbackRate > 0 && Number.isFinite(playbackRate) ? playbackRate : 1;
  const rem = Math.max(0, Number.isFinite(remainingSec) ? remainingSec : 0);
  if (rem <= 1) return "";
  const end = new Date(Date.now() + (rem / rate) * 1000);
  const hh = end.getHours();
  const mm = end.getMinutes();
  return `${hh < 10 ? "0" : ""}${hh}:${mm < 10 ? "0" : ""}${mm}`;
}
