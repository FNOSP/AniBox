// player/danmaku/DanmakuService.ts —— 弹幕业务层（计划书 §8.1：自写 ~300 行）。
//
//   · 数据：bridge 三源通道（自建 danmu_api → B站 → 弹弹play）不变，
//     走 platform invoke 的 danmaku:prepare / danmaku:candidates / danmaku:pick；
//   · 分段喂：按 60s 窗口切弹幕，只把当前窗口交给渲染核（控内存——自建源单集十几万条）；
//   · 业务：屏蔽词（继承 fpk 网页端编辑语义：biliDanmakuBlacklist + biliDanmakuBlockTypes）、
//     类型过滤、合并重复、时间轴校正（bridge 偏移存储）、seek 后重置、密度上限。
//
// §8.4 验收口径：1.5 万条/集分段喂下 60fps（渲染核逐帧只 drawImage）；seek 无鬼影；
// 屏蔽词即时生效；样式设置持久化（localStorage）。

import { invoke } from "../../platform";
import type { DanmakuItem } from "./DanmakuEngine";

const SEGMENT_SEC = 60; // 分段喂窗口（§8.1）
const LS_STYLE_KEY = "fntv:webapp-danmaku-style";
const LS_ENABLED_KEY = "fntv:webapp-danmaku-enabled";
const LS_OFFSET_KEY = "fntv:webapp-danmaku-offset";

export interface DanmakuSourceDetail {
  key: string;
  label: string;
  enabled: boolean;
  used: boolean;
  rawCount: number;
  count: number;
  blocked: number;
  note?: string;
  matchedTitle?: string;
  episodeTitle?: string;
  bvid?: string;
  cid?: number;
  sim?: number;
}

export interface DanmakuMeta {
  searchTitle: string;
  matchedTitle: string;
  source: string;
  bvid?: string | null;
  cid?: any;
  sim?: number | null;
  ep: number;
  season: number;
  isMovie: boolean;
  count: number;
  error?: string;
  sources?: DanmakuSourceDetail[];
}

/** 屏蔽词/类型过滤（继承 fpk 网页端语义）。 */
interface FilterConfig {
  blacklist: string[]; // 屏蔽词（子串匹配，大小写不敏感）
  blockTypes: number[]; // 类型屏蔽（4=底部 5=顶部；滚动 1/2/3）
}

const LS_FILTER_KEY = "fntv:webapp-danmaku-filter";

export class DanmakuService {
  private allItems: DanmakuItem[] = [];
  private meta: DanmakuMeta | null = null;
  private filter: FilterConfig = { blacklist: [], blockTypes: [] };
  private offsetSec = 0; // 时间轴校正（bridge 偏移存储已有，本地镜像）
  /** 当前已喂给渲染核的窗口下标（-1 = 未喂）。 */
  private fedSegment = -1;
  private segmentSize = SEGMENT_SEC;
  private loading = false;
  private inflight = false;
  private lastGuid: string | null = null;
  /** guid → 结果的内存 LRU（照 danmakuWeb：上限 3，控内存）。 */
  private cache = new Map<string, { items: DanmakuItem[]; meta: DanmakuMeta | null }>();
  private static CACHE_MAX = 3;

  onLoaded?: (items: DanmakuItem[], meta: DanmakuMeta | null) => void;
  onError?: (e: string) => void;

  constructor() {
    try {
      const raw = localStorage.getItem(LS_FILTER_KEY);
      if (raw) {
        const f = JSON.parse(raw);
        if (Array.isArray(f.blacklist)) this.filter.blacklist = f.blacklist;
        if (Array.isArray(f.blockTypes)) this.filter.blockTypes = f.blockTypes;
      }
      const off = localStorage.getItem(LS_OFFSET_KEY);
      if (off) this.offsetSec = Number(off) || 0;
    } catch {
      /* ignore */
    }
  }

  /* ── 样式持久化（§8.4）── */
  static loadStyle(): Record<string, unknown> {
    try {
      return JSON.parse(localStorage.getItem(LS_STYLE_KEY) || "{}");
    } catch {
      return {};
    }
  }
  static saveStyle(style: Record<string, unknown>): void {
    try {
      localStorage.setItem(LS_STYLE_KEY, JSON.stringify(style));
    } catch {
      /* ignore */
    }
  }
  static loadEnabled(): boolean {
    return localStorage.getItem(LS_ENABLED_KEY) !== "0";
  }
  static saveEnabled(on: boolean): void {
    try {
      localStorage.setItem(LS_ENABLED_KEY, on ? "1" : "0");
    } catch {
      /* ignore */
    }
  }

  /* ── 屏蔽词（§8.4：即时生效）── */
  setFilter(blacklist: string[], blockTypes: number[]): void {
    this.filter = { blacklist, blockTypes };
    try {
      localStorage.setItem(LS_FILTER_KEY, JSON.stringify(this.filter));
    } catch {
      /* ignore */
    }
  }
  getFilter(): FilterConfig {
    return { ...this.filter, blacklist: this.filter.blacklist.slice(), blockTypes: this.filter.blockTypes.slice() };
  }

  /* ── 时间轴校正 ── */
  setOffset(sec: number): void {
    this.offsetSec = sec;
    try {
      localStorage.setItem(LS_OFFSET_KEY, String(sec));
    } catch {
      /* ignore */
    }
  }
  getOffset(): number {
    return this.offsetSec;
  }

  setSegmentSize(sec: number): void {
    this.segmentSize = Math.max(30, sec);
  }

  /** 拉取弹幕（同一 guid 单飞 + LRU 命中）。 */
  async load(guid: string, opts: { force?: boolean } = {}): Promise<void> {
    if (!guid) return;
    if (this.inflight) return;
    if (this.lastGuid === guid && this.allItems.length > 0 && !opts.force) return;
    const hit = this.cache.get(guid);
    if (hit && !opts.force) {
      this.cache.delete(guid);
      this.cache.set(guid, hit);
      this.allItems = hit.items;
      this.meta = hit.meta;
      this.lastGuid = guid;
      this.fedSegment = -1;
      this.onLoaded?.(hit.items, hit.meta);
      return;
    }
    this.loading = true;
    this.inflight = true;
    try {
      const r = await invoke<any>("danmaku:prepare-web", [guid]);
      if (r && r.ok === false) {
        this.onError?.(String(r.error ?? "弹幕获取失败"));
        return;
      }
      const items = this.filterItems(toStringItems(r?.items ?? r?.danmaku ?? []));
      const meta = (r?.meta ?? null) as DanmakuMeta | null;
      if (r?.maxScreen) this.onMaxScreen?.(Number(r.maxScreen) || 0);
      // LRU
      this.cache.delete(guid);
      this.cache.set(guid, { items, meta });
      while (this.cache.size > DanmakuService.CACHE_MAX) {
        const oldest = this.cache.keys().next().value;
        if (oldest === undefined) break;
        this.cache.delete(oldest);
      }
      this.allItems = items;
      this.meta = meta;
      this.lastGuid = guid;
      this.fedSegment = -1;
      this.onLoaded?.(items, meta);
    } catch (e: any) {
      this.onError?.(String(e?.message ?? e));
    } finally {
      this.loading = false;
      this.inflight = false;
    }
  }

  onMaxScreen?: (n: number) => void;

  get isLoading(): boolean {
    return this.loading;
  }
  get metaRef(): DanmakuMeta | null {
    return this.meta;
  }

  /** 屏蔽词/类型过滤（多源合并重复 ±2s 同文本去重在 bridge 侧已做，本地 ±1s 由渲染核做）。 */
  private filterItems(items: DanmakuItem[]): DanmakuItem[] {
    const bl = this.filter.blacklist.map((s) => s.toLowerCase());
    const bt = new Set(this.filter.blockTypes);
    return items.filter((d) => {
      if (bt.has(d.type)) return false;
      if (bl.length > 0) {
        const t = d.text.toLowerCase();
        for (const w of bl) {
          if (w && t.includes(w)) return false;
        }
      }
      return true;
    });
  }

  /** 分段喂（§8.1：60s 窗口，只把当前窗口交给渲染核）。
   *  返回值 = [segmentStart, segmentEnd) 内的弹幕（已含时间轴校正）；窗口没变返回 null。 */
  feed(tSec: number): { items: DanmakuItem[]; from: number; to: number } | null {
    const t = tSec - this.offsetSec;
    const idx = Math.floor(Math.max(0, t) / this.segmentSize);
    if (idx === this.fedSegment) return null;
    this.fedSegment = idx;
    const from = idx * this.segmentSize;
    const to = from + this.segmentSize;
    // 窗口带前后各 2s 预垫，避免切窗瞬间边界弹幕丢
    const items = this.allItems.filter((d) => d.time >= from - 2 && d.time < to + 2);
    return { items, from, to };
  }

  /** 全量（面板统计/导出用）。 */
  get all(): DanmakuItem[] {
    return this.allItems;
  }

  get count(): number {
    return this.allItems.length;
  }

  /** 手动搜索候选（§8.2 面板：来源详情 + 手动搜索语义保留）。 */
  async searchCandidates(keyword: string): Promise<any[]> {
    const r = await invoke<any>("danmaku:candidates", { keyword });
    return Array.isArray(r?.list) ? r.list : Array.isArray(r?.candidates) ? r.candidates : [];
  }

  async pick(bvid: string, ep?: number): Promise<DanmakuItem[]> {
    const r = await invoke<any>("danmaku:pick", { bvid, ep: ep ?? 0 });
    const items = this.filterItems(toStringItems(r?.items ?? r?.danmaku ?? []));
    this.allItems = items;
    this.fedSegment = -1;
    this.meta = r?.meta ?? null;
    this.onLoaded?.(items, this.meta);
    return items;
  }

  /** 清除弹幕匹配（lc-1307 同语义：后端按剧清缓存 + 本地会话清理）。 */
  async clearMatch(): Promise<void> {
    if (this.lastGuid) {
      await invoke("danmaku:clear", { guid: this.lastGuid }).catch(() => {});
    }
    this.cache.clear();
    this.allItems = [];
    this.meta = null;
    this.lastGuid = null;
    this.fedSegment = -1;
    this.onLoaded?.([], null);
  }
}

/** 后端弹幕条目 → 渲染核形状（兼容 {time,type,color,text} 与 {progress,type,color,text}）。 */
function toStringItems(raw: any[]): DanmakuItem[] {
  const out: DanmakuItem[] = [];
  for (const d of raw ?? []) {
    const time = Number(d?.time ?? d?.progress ?? 0);
    const text = String(d?.text ?? d?.content ?? "");
    if (!text || !isFinite(time) || time < 0) continue;
    out.push({
      time,
      type: Number(d?.type ?? d?.mode ?? 1) || 1,
      color: Number(d?.color ?? 0xffffff) || 0xffffff,
      text,
    });
  }
  out.sort((a, b) => a.time - b.time);
  return out;
}
