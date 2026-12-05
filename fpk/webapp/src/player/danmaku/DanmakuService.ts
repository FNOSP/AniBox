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
import { sanitizeDanmakuStyle, type DanmakuItem } from "./DanmakuEngine";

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

/** 屏蔽词/类型过滤（继承 fpk 网页端语义，补齐 mpv danmaku-block 彩色弹幕开关）。 */
export interface FilterConfig {
  blacklist: string[]; // 屏蔽词（子串匹配，大小写不敏感）
  blockTypes: number[]; // 类型屏蔽（1/2/3=滚动 4=底部 5=顶部）
  blockColor?: boolean; // 屏蔽非白色彩色弹幕（对齐 modernz.lua:4349）
}

const LS_FILTER_KEY = "fntv:webapp-danmaku-filter";

export interface DanmakuContextMeta {
  title: string;
  ep: number;
  season: number;
  isMovie: boolean;
}

export class DanmakuService {
  private allItems: DanmakuItem[] = [];
  /** [lc-2579] 未经屏蔽词/类型过滤的原始条目。过滤要能来回切换，
   *  必须保留一份原样数据，否则「先屏蔽顶部、再取消」时被丢的条目回不来。 */
  private rawItems: DanmakuItem[] = [];
  private meta: DanmakuMeta | null = null;
  private contextMeta: DanmakuContextMeta = { title: "", ep: 0, season: 0, isMovie: false };
  private filter: FilterConfig = { blacklist: [], blockTypes: [] };
  private offsetSec = 0; // 时间轴校正（bridge 偏移存储已有，本地镜像）
  /** 当前已喂给渲染核的窗口下标（-1 = 未喂）。 */
  private fedSegment = -1;
  private segmentSize = SEGMENT_SEC;
  private loading = false;
  private inflight = false;
  private lastGuid: string | null = null;
  /** guid → 结果的内存 LRU（照 danmakuWeb：上限 3，控内存）。
   *  [lc-2579] raw = 原始条目，items = 按当时过滤配置算出的结果；
   *  命中时用 raw 按**当前**配置重算，屏蔽项切换才不会互相污染。 */
  private cache = new Map<string, { raw: DanmakuItem[]; items: DanmakuItem[]; meta: DanmakuMeta | null }>();
  private static CACHE_MAX = 3;

  onLoaded?: (items: DanmakuItem[], meta: DanmakuMeta | null) => void;
  onError?: (e: string) => void;

  constructor() {
    this.filter = DanmakuService.loadFilter();
    try {
      const off = localStorage.getItem(LS_OFFSET_KEY);
      if (off) this.offsetSec = Number(off) || 0;
    } catch {
      /* ignore */
    }
  }

  /* ── 过滤配置单源持久化（设置页与播放页共享同一份 localStorage 键）── */
  static loadFilter(): FilterConfig {
    const out: FilterConfig = { blacklist: [], blockTypes: [], blockColor: false };
    try {
      const raw = localStorage.getItem(LS_FILTER_KEY);
      if (raw) {
        const f = JSON.parse(raw);
        if (Array.isArray(f.blacklist)) out.blacklist = f.blacklist.map(String).filter(Boolean);
        if (Array.isArray(f.blockTypes)) out.blockTypes = f.blockTypes.map(Number).filter(Number.isFinite);
        if (typeof f.blockColor === "boolean") out.blockColor = f.blockColor;
      }
    } catch {
      /* ignore */
    }
    return out;
  }

  static saveFilter(filter: FilterConfig): void {
    try {
      localStorage.setItem(
        LS_FILTER_KEY,
        JSON.stringify({
          blacklist: Array.isArray(filter.blacklist) ? filter.blacklist : [],
          blockTypes: Array.isArray(filter.blockTypes) ? filter.blockTypes : [],
          blockColor: !!filter.blockColor,
        }),
      );
    } catch {
      /* ignore */
    }
  }

  /* ── 样式持久化（§8.4：读出时严格做数值清洗，防止历史字符串污染轨道计算）── */
  static loadStyle(): Record<string, unknown> {
    try {
      const parsed = JSON.parse(localStorage.getItem(LS_STYLE_KEY) || "{}");
      if (!parsed || typeof parsed !== "object") return {};
      return sanitizeDanmakuStyle(parsed as Record<string, unknown>) as unknown as Record<string, unknown>;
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
  setFilter(blacklist: string[], blockTypes: number[], blockColor = this.filter.blockColor): void {
    this.filter = { blacklist, blockTypes, blockColor: !!blockColor };
    DanmakuService.saveFilter(this.filter);
  }
  getFilter(): FilterConfig {
    return {
      blacklist: this.filter.blacklist.slice(),
      blockTypes: this.filter.blockTypes.slice(),
      blockColor: !!this.filter.blockColor,
    };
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

  /** 注入播放页已知的片名/集号/季号，供搜索候选、手动选源与清除缓存兜底。 */
  setContextMeta(patch: Partial<DanmakuContextMeta>): void {
    this.contextMeta = {
      title: patch.title !== undefined ? String(patch.title || "").trim() : this.contextMeta.title,
      ep: patch.ep !== undefined ? Number(patch.ep) || 0 : this.contextMeta.ep,
      season: patch.season !== undefined ? Number(patch.season) || 0 : this.contextMeta.season,
      isMovie: patch.isMovie !== undefined ? !!patch.isMovie : this.contextMeta.isMovie,
    };
  }

  private resolveContext(overrideTitle?: string, overrideEp?: number): DanmakuContextMeta {
    const m = this.meta;
    const title = String(overrideTitle || m?.searchTitle || m?.matchedTitle || this.contextMeta.title || "").trim();
    const ep = overrideEp && overrideEp > 0 ? overrideEp : Number(m?.ep || this.contextMeta.ep || 0) || 0;
    const season = Number(m?.season || this.contextMeta.season || 0) || 0;
    const isMovie = typeof m?.isMovie === "boolean" ? m.isMovie : this.contextMeta.isMovie;
    return { title, ep, season, isMovie };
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
      this.rawItems = hit.raw;
      this.allItems = this.filterItems(hit.raw); // [lc-2579] 命中缓存也按当前过滤重跑
      this.meta = hit.meta;
      this.lastGuid = guid;
      this.fedSegment = -1;
      this.onLoaded?.(this.allItems, hit.meta);
      return;
    }
    this.loading = true;
    this.inflight = true;
    try {
      const r = await invoke<any>("danmaku:prepare-web", [guid]);
      const meta = (r?.meta ?? null) as DanmakuMeta | null;
      if (meta) {
        this.meta = meta;
        this.setContextMeta({
          title: meta.searchTitle || meta.matchedTitle || this.contextMeta.title,
          ep: meta.ep,
          season: meta.season,
          isMovie: meta.isMovie,
        });
      }
      if (r && r.ok === false) {
        this.onError?.(String(r.error ?? "弹幕获取失败"));
        return;
      }
      // [lc-2579] 先存原始条目，过滤结果另算（保证屏蔽项可来回切换）
      const raw = toStringItems(r?.items ?? r?.danmaku ?? []);
      const items = this.filterItems(raw);
      if (r?.maxScreen) this.onMaxScreen?.(Number(r.maxScreen) || 0);
      // LRU
      this.cache.delete(guid);
      this.cache.set(guid, { raw, items, meta });
      while (this.cache.size > DanmakuService.CACHE_MAX) {
        const oldest = this.cache.keys().next().value;
        if (oldest === undefined) break;
        this.cache.delete(oldest);
      }
      this.rawItems = raw;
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

  /** [lc-2579] 未经过滤的原始条目（面板切换屏蔽项时用于重新过滤，不重发请求）。 */
  get rawAll(): DanmakuItem[] {
    return this.rawItems;
  }

  /** [lc-2579] 按当前过滤配置重算 allItems（不发请求）。 */
  applyFilterTo(raw: DanmakuItem[]): void {
    this.rawItems = raw;
    this.allItems = this.filterItems(raw);
  }

  /** 屏蔽词/类型过滤（多源合并重复 ±2s 同文本去重在 bridge 侧已做，本地 ±1s 由渲染核做）。 */
  private filterItems(items: DanmakuItem[]): DanmakuItem[] {
    const bl = this.filter.blacklist.map((s) => s.toLowerCase());
    const bt = new Set(this.filter.blockTypes);
    const blockColor = !!this.filter.blockColor;
    return items.filter((d) => {
      if (bt.has(d.type)) return false;
      if (blockColor && (d.color & 0xffffff) !== 0xffffff) return false;
      if (bl.length > 0) {
        const t = d.text.toLowerCase();
        for (const w of bl) {
          if (w && t.includes(w)) return false;
        }
      }
      return true;
    });
  }

  /* [lc-2579] 分段喂（feed）已移除。
     原设计按 60s 窗口只把当前窗口交给渲染核，但调用方每跨窗都会调
     engine.loadItems() —— 而它内部会 resetRenderState（清 active、cursor 归零）。
     结果是跨窗瞬间在飞的弹幕全部消失，且一旦落进没有弹幕的窗口，engine 的
     items 被换成空数组后整段都画不出东西（实测 878s 采样零像素，根因即此）。
     现在改为一次装全量：引擎自带 cursor 二分定位 + 同屏硬顶 200 + 位图按需生成，
     单集一两万条也无压力。分段窗口下标仍保留在 fedSegment 里仅供兼容。 */

  /** 全量（面板统计/导出用）。 */
  get all(): DanmakuItem[] {
    return this.allItems;
  }

  get count(): number {
    return this.allItems.length;
  }

  /** 手动搜索候选（对齐 Go bridge danmaku/candidates：{title, ep, season}）。 */
  async searchCandidates(keyword: string): Promise<any[]> {
    const q = String(keyword || "").trim();
    if (!q) return [];
    const ctx = this.resolveContext();
    const r = await invoke<any>("danmaku:candidates", {
      title: q,
      keyword: q,
      ep: ctx.ep,
      season: ctx.season,
    });
    if (r && r.ok === false) {
      throw new Error(String(r.error || "弹幕搜索失败"));
    }
    return Array.isArray(r?.candidates) ? r.candidates : Array.isArray(r?.list) ? r.list : [];
  }

  /** 手动选定候选源（对齐 Go bridge danmaku/pick：{title, ep, season, isMovie, bvid}，失败绝不清空现有弹幕）。 */
  async pick(bvid: string, ep?: number): Promise<DanmakuItem[]> {
    const ctx = this.resolveContext(undefined, ep);
    const r = await invoke<any>("danmaku:pick", {
      title: ctx.title,
      searchTitle: ctx.title,
      ep: ctx.ep,
      season: ctx.season,
      isMovie: ctx.isMovie,
      bvid,
    });
    if (!r || r.ok === false) {
      throw new Error(String(r?.error || "选定弹幕源失败"));
    }
    const raw = toStringItems(r?.items ?? r?.danmaku ?? []);
    const items = this.filterItems(raw);
    this.rawItems = raw;
    this.allItems = items;
    this.fedSegment = -1;
    this.meta = r?.meta ?? this.meta;
    if (this.lastGuid) {
      this.cache.set(this.lastGuid, { raw, items, meta: this.meta });
    }
    this.onLoaded?.(items, this.meta);
    return items;
  }

  /** 清除弹幕匹配（对齐 Go bridge danmaku/clear：{title}）。 */
  async clearMatch(): Promise<void> {
    const ctx = this.resolveContext();
    if (ctx.title) {
      await invoke("danmaku:clear", { title: ctx.title, searchTitle: ctx.title }).catch(() => {});
    }
    this.cache.clear();
    this.rawItems = [];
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
