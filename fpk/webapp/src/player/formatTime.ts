// player/formatTime.ts —— 播放时间与 Emby 预计结束时刻格式化。

/** 秒 → 01:23 或 1:02:03 */
export function formatTime(sec: number): string {
  const s = Math.max(0, Math.floor(Number.isFinite(sec) ? sec : 0));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const r = s % 60;
  const pad = (n: number) => (n < 10 ? `0${n}` : `${n}`);
  return h > 0 ? `${h}:${pad(m)}:${pad(r)}` : `${pad(m)}:${pad(r)}`;
}

/** Emby 招牌能力：按剩余时长与当前倍速计算预计结束时刻（HH:mm）。 */
export function formatEndTime(remainingSec: number, playbackRate = 1): string {
  const rate = playbackRate > 0 && Number.isFinite(playbackRate) ? playbackRate : 1;
  const rem = Math.max(0, Number.isFinite(remainingSec) ? remainingSec : 0);
  if (rem <= 1) return "";
  const end = new Date(Date.now() + (rem / rate) * 1000);
  const hh = end.getHours();
  const mm = end.getMinutes();
  return `${hh < 10 ? "0" : ""}${hh}:${mm < 10 ? "0" : ""}${mm}`;
}

/** 码率 bps → "12.4 Mbps" / "850 kbps" */
export function formatBitrate(bps: number | undefined): string {
  const n = Number(bps) || 0;
  if (n <= 0) return "";
  if (n >= 1_000_000) return `${(n / 1_000_000).toFixed(1)} Mbps`;
  if (n >= 1_000) return `${Math.round(n / 1_000)} kbps`;
  return `${n} bps`;
}
