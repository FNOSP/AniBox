// player/formatTime.ts —— 播放器时间码格式化。
//
// 照桌面端 mpv modernz 的 time_sample 口径
// （src-tauri/bundle-resources/third_party/fntv-mpv/portable_config/scripts/modernz.lua:5763-5769）：
//   has_h = sec >= 3600  →  "H:MM:SS"，否则 "M:SS"
//   秒数不足 10 分钟的显示 "M:SS"，不补前导零到小时位。
// 与 ArtPlayer 自带的 F() 不同：它固定 "mm:ss" 且到小时才进位，这里按 modernz 走。

/** 秒 → 时间码（modernz time_sample 口径）。 */
export function formatTime(sec: number): string {
  if (!isFinite(sec) || sec < 0) sec = 0;
  const total = Math.floor(sec);
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const pad = (n: number) => String(n).padStart(2, "0");
  return h > 0 ? `${h}:${pad(m)}:${pad(s)}` : `${m}:${pad(s)}`;
}
