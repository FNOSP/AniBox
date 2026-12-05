/* Telegram 频道消息日期分组与时间格式化纯函数 */

export function formatTgTime(ms: number): string {
  const d = new Date(ms);
  const hh = String(d.getHours()).padStart(2, "0");
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${hh}:${mm}`;
}

export function formatTgFullDateTime(ms: number): string {
  const d = new Date(ms);
  const y = d.getFullYear();
  const m = String(d.getMonth() + 1).padStart(2, "0");
  const day = String(d.getDate()).padStart(2, "0");
  return `${y}-${m}-${day} ${formatTgTime(ms)}`;
}

export function formatTgDatePill(ms: number): string {
  const d = new Date(ms);
  const now = new Date();
  const todayStart = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  const targetStart = new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
  const diffDays = Math.round((todayStart - targetStart) / 86_400_000);

  if (diffDays === 0) return "今天";
  if (diffDays === 1) return "昨天";
  if (d.getFullYear() === now.getFullYear()) {
    return `${d.getMonth() + 1}月${d.getDate()}日`;
  }
  return `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日`;
}

export function tgDayKey(ms: number): string {
  const d = new Date(ms);
  return `${d.getFullYear()}-${d.getMonth() + 1}-${d.getDate()}`;
}

export type TgDateGroup<T> = {
  dayKey: string;
  label: string;
  items: T[];
};

/** 将按时间排列的消息序列按自然日分组（保持原排序不变） */
export function groupByTgDate<T extends { createdAt: number }>(items: T[]): TgDateGroup<T>[] {
  const groups: TgDateGroup<T>[] = [];
  for (const item of items) {
    const key = tgDayKey(item.createdAt);
    const last = groups[groups.length - 1];
    if (last && last.dayKey === key) {
      last.items.push(item);
    } else {
      groups.push({
        dayKey: key,
        label: formatTgDatePill(item.createdAt),
        items: [item],
      });
    }
  }
  return groups;
}
