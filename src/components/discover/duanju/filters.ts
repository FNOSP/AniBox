// components/discover/duanju/filters.ts —— 解析 NAS /api/v1/duanju/filters 多维筛选行（与手机端及上游红果字段严格对齐）。
import type { NasDuanjuFilterRow } from "./types";

export function mapDuanjuFilterKey(raw: string): string {
  switch (raw.trim().toLowerCase()) {
    case "theme":
    case "category_dim_theme":
      return "theme";
    case "setting":
    case "role":
    case "category_dim_role":
      return "setting";
    case "background":
    case "epoch":
    case "category_dim_epoch":
      return "background";
    case "sort":
      return "sort";
    case "gender":
      return "gender";
    case "days":
    case "online_time":
      return "days";
    case "status":
    case "creation_status":
      return "status";
    default:
      return raw.trim();
  }
}

export function defaultDuanjuFilterName(key: string): string {
  switch (key) {
    case "theme":
      return "题材";
    case "setting":
      return "设定";
    case "background":
      return "背景";
    case "sort":
      return "排序";
    case "gender":
      return "频道";
    case "days":
      return "时间";
    case "status":
      return "状态";
    default:
      return key;
  }
}

function firstNonEmpty(...vals: unknown[]): string {
  for (const v of vals) {
    if (v === null || v === undefined) continue;
    const s = String(v).trim();
    if (s && s !== "null" && s !== "undefined") return s;
  }
  return "";
}

/**
 * 兼容上游红果返回的 `{ type, row_name, items: [{ id, name }] }` 以及
 * `{ key/field, name/label, options: [{ value, label }] }` 两种结构，
 * 并自动补齐「时间」「排序」快选维度。
 */
export function parseDuanjuFilterRows(payload: unknown): NasDuanjuFilterRow[] {
  const root = payload && typeof payload === "object" ? (payload as Record<string, unknown>) : null;
  const rawRows = Array.isArray(root?.rows) ? root.rows : [];
  const out: NasDuanjuFilterRow[] = [];
  const seenKeys = new Set<string>();

  for (const item of rawRows) {
    if (!item || typeof item !== "object") continue;
    const r = item as Record<string, unknown>;
    const rawKey = firstNonEmpty(r.type, r.key, r.field);
    const key = mapDuanjuFilterKey(rawKey);
    if (!key || seenKeys.has(key)) continue;

    const name = firstNonEmpty(r.row_name, r.name, r.label) || defaultDuanjuFilterName(key);
    const rawOpts = Array.isArray(r.items)
      ? r.items
      : Array.isArray(r.options)
        ? r.options
        : [];
    const options: { value: string; label: string }[] = [];
    const seenVals = new Set<string>();

    for (const rawOpt of rawOpts) {
      if (typeof rawOpt === "string") {
        const t = rawOpt.trim();
        if (t && t !== "全部" && !seenVals.has(t)) {
          seenVals.add(t);
          options.push({ value: t, label: t });
        }
      } else if (rawOpt && typeof rawOpt === "object") {
        const o = rawOpt as Record<string, unknown>;
        const value = firstNonEmpty(o.value, o.id, o.name);
        const label = firstNonEmpty(o.label, o.name, o.value, o.id);
        if (value && label && label !== "全部" && !seenVals.has(value)) {
          seenVals.add(value);
          options.push({ value, label });
        }
      }
    }

    if (options.length > 0) {
      seenKeys.add(key);
      out.push({ key, name, options });
    }
  }

  if (!seenKeys.has("days")) {
    out.push({
      key: "days",
      name: "时间",
      options: [
        { value: "7", label: "7天内" },
        { value: "14", label: "14天内" },
        { value: "30", label: "30天内" },
        { value: "90", label: "90天内" },
      ],
    });
  }

  if (!seenKeys.has("sort")) {
    out.push({
      key: "sort",
      name: "排序",
      options: [
        { value: "online_time", label: "最新" },
        { value: "hot_score", label: "最热" },
      ],
    });
  }

  return out;
}
