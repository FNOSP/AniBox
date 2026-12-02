/** [lc-2629] 资源模块数据类型（与 `src-tauri/src/resource_search.rs` 一一对应）。
 *
 *  两块内容合在一页：
 *   · 「资源搜索」——PanHub 聚合：一次搜全网，按网盘平台分组出链接卡片；
 *   · 「资源站点」——93 个资源站点的分类导航，点开交给内置浏览器窗口。
 */

/** 一条搜索到的分享链接。 */
export type ResourceLink = {
  url: string;
  /** 提取码（可能为空串，后端已 skip 空字段，这里统一兜底成空串） */
  password?: string;
  /** 标题 / 说明（上游 `note`，常带清晰度与集数） */
  note?: string;
  /** 发布时间（ISO 字符串，可能为空） */
  datetime?: string;
  /** 来源（`plugin:xxx` 或 `tg:xxx`） */
  source?: string;
};

/** 平台标识 → 该平台下的链接列表。 */
export type ResourcePlatforms = Record<string, ResourceLink[]>;

export type ResourceSearchResult = {
  total: number;
  platforms: ResourcePlatforms;
};

export type HotSearch = { term: string; score: number };

export type ResourceSite = {
  title: string;
  url: string;
  tip?: string;
  group?: string;
};

export type ResourceSiteGroup = {
  group: string;
  title: string;
  count: number;
};

export type ResourceSitesPayload = {
  groups: ResourceSiteGroup[];
  sites: ResourceSite[];
};

/** 平台展示信息（名称 + 品牌色）。
 *
 *  颜色取自各家网盘品牌色，与页面 tokens 不冲突（只在分组标记/卡片顶条上用）。
 *  未收录的平台回落成「其他网盘」灰蓝，不会因为上游新增平台而丢结果。
 */
export const PLATFORM_INFO: Record<string, { name: string; color: string }> = {
  aliyun: { name: "阿里云盘", color: "#7c3aed" },
  quark: { name: "夸克网盘", color: "#6366f1" },
  uc: { name: "UC 网盘", color: "#ef4444" },
  baidu: { name: "百度网盘", color: "#2563eb" },
  "115": { name: "115 网盘", color: "#f59e0b" },
  xunlei: { name: "迅雷云盘", color: "#fbbf24" },
  tianyi: { name: "天翼云盘", color: "#ec4899" },
  "123": { name: "123 网盘", color: "#10b981" },
  guangya: { name: "光鸭云盘", color: "#14b8a6" },
  mobile: { name: "移动云盘", color: "#0ea5e9" },
  pikpak: { name: "PikPak", color: "#f97316" },
  lanzou: { name: "蓝奏云", color: "#06b6d4" },
  magnet: { name: "磁力链接", color: "#64748b" },
  ed2k: { name: "电驴链接", color: "#475569" },
  others: { name: "其他网盘", color: "#6b7280" },
};

export function platformName(key: string): string {
  return PLATFORM_INFO[key]?.name ?? key;
}

export function platformColor(key: string): string {
  return PLATFORM_INFO[key]?.color ?? PLATFORM_INFO.others.color;
}

/** 站点分组色（资源站点页专用）。
 *
 *  分组是「搜索/论坛/影视/磁力/导航/文档」这类**功能分类**，与网盘平台的品牌色是两套
 *  语义，所以单独一张表。未知分组（上游新增）回落成中性灰，不会丢站点。
 */
const SITE_GROUP_COLOR: Record<string, string> = {
  search: "#6366f1",
  bbs: "#0ea5e9",
  video: "#f59e0b",
  magnet: "#64748b",
  nav: "#10b981",
  doc: "#8b5cf6",
};

export function siteGroupColor(group?: string): string {
  return SITE_GROUP_COLOR[group ?? ""] ?? "#94a3b8";
}

/** 平台排序：常见网盘在前，磁力/其他在后。上游返回的 key 顺序不稳定，必须自己定。 */
const PLATFORM_ORDER = [
  "aliyun",
  "quark",
  "uc",
  "115",
  "baidu",
  "xunlei",
  "tianyi",
  "123",
  "guangya",
  "pikpak",
  "mobile",
  "lanzou",
  "magnet",
  "ed2k",
  "others",
];

export function sortPlatformKeys(keys: string[]): string[] {
  const rank = (k: string) => {
    const i = PLATFORM_ORDER.indexOf(k);
    return i < 0 ? PLATFORM_ORDER.length : i;
  };
  return [...keys].sort((a, b) => rank(a) - rank(b));
}

export function totalLinks(platforms: ResourcePlatforms): number {
  return Object.values(platforms).reduce((n, arr) => n + (arr?.length ?? 0), 0);
}

/** 链接归属（卡片上那行小字）：磁力/电驴写中文，其余取域名去掉 www。 */
export function linkHost(url: string): string {
  if (/^magnet:/i.test(url)) return "磁力下载";
  if (/^ed2k:/i.test(url)) return "电驴链接";
  try {
    return new URL(url).host.replace(/^www\./, "");
  } catch {
    return url.split("/")[0] || "分享链接";
  }
}

/** 是否能在软件内嵌视图（子 webview）里打开 —— 只有 http(s) 是网页。 */
export function isWebUrl(url: string): boolean {
  return /^https?:\/\//i.test(url);
}
