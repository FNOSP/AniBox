/** [lc-2588] 排序与筛选。纯函数，与渲染无关。
 *
 *  对照 boxplayer `files/fileSorting.ts` 与 `files/preferences.ts` 的做法：
 *  排序/筛选是**用户偏好**，要跨会话记住（他们存 store，我们存 localStorage）；
 *  但计算过程是纯函数，便于单测与双向验证。
 */
import type { NetdiskEntry, SortState, TypeFilter } from "./types";

/** 排序：目录永远在前（文件管理器通例），同类再按选定键排。 */
export function sortEntries(rows: NetdiskEntry[], sort: SortState): NetdiskEntry[] {
  const dir = sort.desc ? -1 : 1;
  return [...rows].sort((a, b) => {
    // 目录优先，不受升降序影响 —— 否则「名称降序」会把文件夹甩到最后，翻起来很反直觉
    if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
    let cmp = 0;
    switch (sort.key) {
      case "mtime":
        cmp = (a.mtimeMs ?? 0) - (b.mtimeMs ?? 0);
        break;
      case "size":
        cmp = a.size - b.size;
        break;
      case "kind": {
        const ka = `${a.kind}`;
        const kb = `${b.kind}`;
        cmp = ka.localeCompare(kb);
        break;
      }
      case "name":
      default:
        // 数字感知：`第 2 集` 排在 `第 10 集` 前（截图里那种番剧目录必须这个口径）
        cmp = a.name.localeCompare(b.name, void 0, { numeric: true, sensitivity: "base" });
        break;
    }
    return cmp * dir;
  });
}

/** 类型筛选。`all` 不过滤。 */
export function filterEntries(rows: NetdiskEntry[], filter: TypeFilter): NetdiskEntry[] {
  if (filter === "all") return rows;
  if (filter === "dir") return rows.filter((r) => r.isDir);
  return rows.filter((r) => !r.isDir && r.kind === filter);
}

/** 名称过滤（工具栏搜索框用）。空串不过滤。 */
export function searchEntries(rows: NetdiskEntry[], q: string): NetdiskEntry[] {
  const key = q.trim().toLowerCase();
  if (!key) return rows;
  return rows.filter((r) => r.name.toLowerCase().includes(key));
}

/** 一次跑完 筛选 → 搜索 → 排序（列表渲染前唯一入口，避免三处顺序不一致）。 */
export function presentEntries(
  rows: NetdiskEntry[],
  filter: TypeFilter,
  q: string,
  sort: SortState,
): NetdiskEntry[] {
  return sortEntries(searchEntries(filterEntries(rows, filter), q), sort);
}

/** 统计（工具栏「文件夹 N 文件 M 总 N」用）。 */
export function summarize(rows: NetdiskEntry[]): { dirs: number; files: number; total: number } {
  let dirs = 0;
  let files = 0;
  for (const r of rows) {
    if (r.isDir) dirs++;
    else files++;
  }
  return { dirs, files, total: rows.length };
}
