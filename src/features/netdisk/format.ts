/** [lc-2588] 展示格式化：大小 / 日期 / 文件类型。纯函数，无依赖。
 *
 *  为什么单独一个文件：列表行、网格卡、工具栏统计三处都要用，
 *  散在组件里迟早各写一份（项目规范：相同逻辑出现两次必须提取）。
 */

/** 大小（截图里是 `144.69GB` 这种紧凑写法，带两位小数）。
 *  0 返回空串 —— 目录本来就没有大小，列表里留白比显示「0 B」干净。 */
export function fmtSize(bytes: number): string {
  if (!bytes || bytes <= 0) return "";
  const units = ["B", "KB", "MB", "GB", "TB", "PB"];
  let v = bytes;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024;
    i++;
  }
  // 字节与 KB 取整（小数无意义），MB 以上保留两位（截图口径）
  if (i === 0) return `${Math.round(v)}B`;
  if (i === 1) return `${Math.round(v)}KB`;
  return `${v.toFixed(2)}${units[i]}`;
}

const pad2 = (n: number): string => (n < 10 ? `0${n}` : String(n));

/** 修改时间（两行式：上行日期、下行时分）。0 返回空串。 */
export function fmtDate(ms: number | undefined): string {
  if (!ms || ms <= 0) return "";
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "";
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}

export function fmtTime(ms: number | undefined): string {
  if (!ms || ms <= 0) return "";
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return "";
  return `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`;
}

/** 一步到位的两行串（用 \n 分隔，渲染时配合 white-space: pre-line）。
 *  拿不到时间就给空串，不写「未知」这种噪声。 */
export function fmtDateTime(ms: number | undefined): string {
  const d = fmtDate(ms);
  if (!d) return "";
  return `${d}\n${fmtTime(ms)}`;
}

/** 类型标签（列表右侧「文件类型」列 / 筛选计数用）。 */
export function kindLabel(kind: string, isDir: boolean): string {
  if (isDir) return "文件夹";
  switch (kind) {
    case "video":
      return "视频";
    case "audio":
      return "音频";
    case "sub":
      return "字幕";
    default:
      return "文件";
  }
}

/** 扩展名（大小写不敏感）。无扩展名返回空串。 */
export function extOf(name: string): string {
  const i = name.lastIndexOf(".");
  if (i <= 0 || i === name.length - 1) return "";
  return name.slice(i + 1).toLowerCase();
}
