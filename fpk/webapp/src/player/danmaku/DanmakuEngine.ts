// player/danmaku/DanmakuEngine.ts —— 弹幕渲染核（B站同款 canvas 逐帧重绘引擎）。
//
// 核心保障：
//   1. 离屏位图预渲染（createCommentBitmap）：严格用与绘制一致的字体实测
//      actualBoundingBoxLeft/Right/Ascent/Descent，alphabetic 基线精确落笔，上下左右永不裁字；
//   2. 轨道按「会不会撞」释放（slotCollides / allocLane）+ 轻量 pending 队列：
//      顶部/底部/滚动三类轨道互不阻塞，彻底消除高能时刻 FIFO 队头卡死导致的漏画；
//   3. 严格数值清洗（sanitizeDanmakuStyle）：杜绝 localStorage 字符串/异常值把 dur+s.time 拼成字符串锁死全部轨道；
//   4. 容忍 MSE/HLS 轻微时间回抖（-0.6s 内不误删在飞弹幕，seeked/play/playing 自动唤醒并重对齐游标）；
//   5. 首次加载/续播/seek/尺寸变化/样式变化均以真实字号走 relocateCursor 二分定位 + 回填在飞弹幕；
//   6. 窄屏超长顶部/底部固定弹幕按画布宽等比缩放居中，不裁出画布外。

import { DanmakuFrameTimeSmoother } from "./DanmakuFrameTimeSmoother";

export interface DanmakuItem {
  time: number;   // 秒
  type: number;   // 1/2/3=滚动 4=底部 5=顶部
  color: number;  // 十进制 RGB
  text: string;
}

export interface DanmakuStyle {
  bold: boolean;
  fontScale: number;      // 字号 / 画布高
  outline: number;        // 0~3
  shadow: number;         // 0~3
  scrollDuration: number; // 滚动横跨秒数
  opacity: number;        // 0.3~1
  displayArea: number;    // 弹幕显示范围（占画布高比例）
  autoScale: boolean;     // 密度自适应
}

export const DEFAULT_DANMAKU_STYLE: DanmakuStyle = {
  bold: false,
  fontScale: 0.036,
  outline: 1.0,
  shadow: 0,
  scrollDuration: 8,
  opacity: 0.9,
  displayArea: 0.85,
  autoScale: false,
};

function clampNum(v: unknown, fallback: number, min: number, max: number): number {
  const n = typeof v === "number" ? v : Number(v);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(min, Math.min(max, n));
}

/** 强制清洗弹幕样式为合法数值与布尔值（防字符串拼接锁死轨道或 NaN 导致全屏无弹幕）。 */
export function sanitizeDanmakuStyle(
  patch?: Partial<Record<keyof DanmakuStyle, unknown>> | null,
  base: DanmakuStyle = DEFAULT_DANMAKU_STYLE,
): DanmakuStyle {
  const src = patch ?? {};
  return {
    bold: typeof src.bold === "boolean" ? src.bold : base.bold,
    fontScale: clampNum(src.fontScale, base.fontScale, 0.015, 0.09),
    outline: clampNum(src.outline, base.outline, 0, 3),
    shadow: clampNum(src.shadow, base.shadow, 0, 3),
    scrollDuration: clampNum(src.scrollDuration, base.scrollDuration, 3, 24),
    opacity: clampNum(src.opacity, base.opacity, 0.2, 1),
    displayArea: clampNum(src.displayArea, base.displayArea, 0.2, 1),
    autoScale: typeof src.autoScale === "boolean" ? src.autoScale : base.autoScale,
  };
}

interface LaneSlot { time: number; width: number }

interface ActiveState {
  appear: number;
  lane: number;
  w: number;
  fix: boolean;
  cvs: HTMLCanvasElement;
  bw: number;
  bh: number;
  pad: number;
}

const LANE_RATIO = 0.034;
const MAX_ACTIVE_HARD_CAP = 200;
const LANE_GRACE_SEC = 1.5;
const PENDING_QUEUE_MAX = 64;
const DUP_TEXT_SEC = 1.0;
const RECENT_TEXTS_MAX = 2048;
const CANVAS_POOL_MAX = 64;
const BACKWARD_RELOCATE_SEC = 0.4;
const BACKWARD_JITTER_DELETE_SEC = -0.6;

/** 计算弹幕画布在播放器局部坐标系下的位置与尺寸（支持 CSS 90° 顺时针伪横屏逆变换 + 手机竖屏贴合真实视频画幅）。 */
export function computeDanmakuLocalRect(
  videoRect: { left: number; top: number; right: number; width: number; height: number },
  hostRect: { left: number; top: number; right: number; clientLeft: number; clientTop: number } | null,
  isPseudoRotated: boolean,
  containVideoMeta?: { videoWidth: number; videoHeight: number; constrainPortraitLetterbox?: boolean },
): { left: number; top: number; width: number; height: number } {
  let width = isPseudoRotated ? videoRect.height : videoRect.width;
  let height = isPseudoRotated ? videoRect.width : videoRect.height;
  let left = 0;
  let top = 0;
  if (hostRect) {
    if (isPseudoRotated) {
      left = videoRect.top - (hostRect.top + hostRect.clientTop);
      top = hostRect.right - hostRect.clientLeft - videoRect.right;
    } else {
      left = videoRect.left - (hostRect.left + hostRect.clientLeft);
      top = videoRect.top - (hostRect.top + hostRect.clientTop);
    }
  } else if (!isPseudoRotated) {
    left = videoRect.left;
    top = videoRect.top;
  }

  // 手机竖屏播放横向视频（object-fit: contain 上下存在大片黑边）时，将弹幕约束到实际视频画幅区域，
  // 避免弹幕全飘在顶部黑边并遮挡顶栏返回键/标题（横屏与桌面端不触发）
  if (
    !isPseudoRotated &&
    containVideoMeta?.constrainPortraitLetterbox &&
    containVideoMeta.videoWidth > 0 &&
    containVideoMeta.videoHeight > 0 &&
    height > width * 1.1 &&
    containVideoMeta.videoWidth > containVideoMeta.videoHeight
  ) {
    const mediaAspect = containVideoMeta.videoWidth / containVideoMeta.videoHeight;
    const contentH = Math.min(height, width / mediaAspect);
    if (contentH >= 60 && height - contentH > 40) {
      top += (height - contentH) / 2;
      height = contentH;
    }
  }

  return { left, top, width, height };
}

/** 返回首条 time > key 的下标。 */
function binsearchTimes(arr: DanmakuItem[], key: number): number {
  let left = 0;
  let right = arr.length;
  while (left < right - 1) {
    const mid = (left + right) >> 1;
    if (key >= arr[mid].time) left = mid;
    else right = mid;
  }
  if (arr[left] && key < arr[left].time) return left;
  return right;
}

/** items 按时间升序校验（O(n)，真乱序才排）。 */
export function ensureAscending(arr: DanmakuItem[]): DanmakuItem[] {
  for (let i = 1; i < arr.length; i++) {
    if (arr[i].time < arr[i - 1].time) {
      arr.sort((a, b) => a.time - b.time);
      break;
    }
  }
  return arr;
}

export class DanmakuEngine {
  private canvas: HTMLCanvasElement | null = null;
  private ctx: CanvasRenderingContext2D | null = null;
  private measureCtx: CanvasRenderingContext2D | null = null;
  private measureFont = "";
  private video: HTMLVideoElement | null = null;
  private rafId = 0;
  private items: DanmakuItem[] = [];
  private style: DanmakuStyle = { ...DEFAULT_DANMAKU_STYLE };
  private maxScreen = 0; // 0 = 不限（渲染层仍受 MAX_ACTIVE_HARD_CAP 硬顶保护）

  // 渲染态
  private active = new Map<number, ActiveState>();
  private canvasPool: HTMLCanvasElement[] = [];
  private pending: number[] = [];
  private cursor = 0;
  private recentTexts = new Map<string, number>();
  private laneScroll: Array<LaneSlot | null> = [];
  private laneTop: Array<LaneSlot | null> = [];
  private laneBottom: Array<LaneSlot | null> = [];
  private laneCount = 0;
  private lastTime = -1;
  private renderDirty = true;
  private sizeChanged = false;
  private pendingSeekRelocate = false;
  private lastPausedDraw = false;
  private appliedSignature: string | null = null;
  private autoScaleK = -1;
  private needRectSync = true;
  private rectRO: ResizeObserver | null = null;
  private cleanupListeners: (() => void) | null = null;
  private enabled = true;
  private timeOffset = 0;
  private pendingOffsetRelocate = false;
  private readonly frameSmoother = new DanmakuFrameTimeSmoother();
  private smoothTime = -1;
  private lastRafMs = 0;

  private acquireCanvas(w: number, h: number): HTMLCanvasElement {
    const cvs = this.canvasPool.pop() ?? document.createElement("canvas");
    if (cvs.width !== w) cvs.width = w;
    if (cvs.height !== h) cvs.height = h;
    return cvs;
  }

  private releaseCanvas(cvs: HTMLCanvasElement): void {
    if (this.canvasPool.length < CANVAS_POOL_MAX) {
      this.canvasPool.push(cvs);
    } else {
      cvs.width = 0;
      cvs.height = 0;
    }
  }

  private clearActiveMap(): void {
    for (const a of this.active.values()) {
      this.releaseCanvas(a.cvs);
    }
    this.active.clear();
  }

  private wakeLoop(): void {
    if (!this.enabled || !this.canvas || !this.video) return;
    if (typeof document !== "undefined" && document.hidden) return;
    if (!this.rafId) this.startRender();
  }

  /** 外部驱动入口：引擎在 rAF 里读 video.currentTime（暂停跳帧省电）。 */
  attach(canvas: HTMLCanvasElement, video: HTMLVideoElement): void {
    this.cleanupAttach();
    this.canvas = canvas;
    this.ctx = canvas.getContext("2d");
    this.video = video;
    this.needRectSync = true;
    this.sizeChanged = true;
    this.renderDirty = true;
    this.lastPausedDraw = false;
    this.startRender();

    const markDirty = () => {
      this.needRectSync = true;
      this.renderDirty = true;
      this.wakeLoop();
    };
    const onSeeked = () => {
      this.pendingSeekRelocate = true;
      this.renderDirty = true;
      this.lastPausedDraw = false;
      this.wakeLoop();
    };
    const onPlayWake = () => {
      this.renderDirty = true;
      this.lastPausedDraw = false;
      this.wakeLoop();
    };
    const onLoadedMeta = () => {
      this.needRectSync = true;
      this.sizeChanged = true;
      this.renderDirty = true;
      this.lastPausedDraw = false;
      this.wakeLoop();
    };
    const onVisibility = () => {
      if (document.hidden) {
        if (this.rafId) {
          cancelAnimationFrame(this.rafId);
          this.rafId = 0;
        }
        this.lastRafMs = 0;
      } else {
        this.renderDirty = true;
        this.lastPausedDraw = false;
        this.wakeLoop();
      }
    };

    if (typeof ResizeObserver !== "undefined") {
      this.rectRO = new ResizeObserver(markDirty);
      this.rectRO.observe(video);
    }
    video.addEventListener("loadedmetadata", onLoadedMeta);
    video.addEventListener("loadeddata", onPlayWake);
    video.addEventListener("play", onPlayWake);
    video.addEventListener("playing", onPlayWake);
    video.addEventListener("seeked", onSeeked);
    window.addEventListener("resize", markDirty);
    document.addEventListener("fullscreenchange", markDirty);
    document.addEventListener("visibilitychange", onVisibility);
    this.cleanupListeners = () => {
      video.removeEventListener("loadedmetadata", onLoadedMeta);
      video.removeEventListener("loadeddata", onPlayWake);
      video.removeEventListener("play", onPlayWake);
      video.removeEventListener("playing", onPlayWake);
      video.removeEventListener("seeked", onSeeked);
      window.removeEventListener("resize", markDirty);
      document.removeEventListener("fullscreenchange", markDirty);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }

  private cleanupAttach(): void {
    if (this.rectRO) {
      this.rectRO.disconnect();
      this.rectRO = null;
    }
    if (this.cleanupListeners) {
      this.cleanupListeners();
      this.cleanupListeners = null;
    }
  }

  /** 切集/换条目：清洗换行符后整体重置（位图随 active 回收）。 */
  loadItems(items: DanmakuItem[]): void {
    const sanitized = items
      .map((item) => {
        if (item.text.indexOf("\n") === -1 && item.text.indexOf("\r") === -1) return item;
        return {
          ...item,
          text: item.text
            .replace(/\r\n|\n\r|\n|\r/g, " ")
            .trim(),
        };
      })
      .filter((item) => item.text.length > 0);
    this.items = ensureAscending(sanitized);
    this.resetRenderState();
    this.smoothTime = -1;
    this.lastRafMs = 0;
    this.frameSmoother.reset();
    this.renderDirty = true;
    if (this.enabled && this.canvas && this.video) {
      this.startRender();
    }
  }

  /** 时间轴校正：正数 = 弹幕提前出现。 */
  setTimeOffset(sec: number): void {
    const raw = Number(sec);
    const v = Number.isFinite(raw) ? Math.max(-30, Math.min(30, Math.round(raw * 10) / 10)) : 0;
    if (v === this.timeOffset) return;
    this.timeOffset = v;
    this.pendingOffsetRelocate = true;
    this.renderDirty = true;
    this.wakeLoop();
  }

  getTimeOffset(): number {
    return this.timeOffset;
  }

  setStyle(patch: Partial<DanmakuStyle>): void {
    this.style = sanitizeDanmakuStyle(patch, this.style);
    this.renderDirty = true;
    this.wakeLoop();
  }

  getStyle(): DanmakuStyle {
    return { ...this.style };
  }

  setMaxScreen(n: number): void {
    const v = Number(n);
    this.maxScreen = Number.isFinite(v) ? Math.max(0, Math.round(v)) : 0;
  }

  setEnabled(on: boolean): void {
    this.enabled = on;
    if (on) {
      this.needRectSync = true;
      this.renderDirty = true;
      this.lastPausedDraw = false;
      this.startRender();
    } else {
      this.stopRender();
    }
  }

  /** seek 后重置（无鬼影）。 */
  onSeek(t: number): void {
    this.relocateCursor(t, this.fontSizeForLanes());
  }

  detach(): void {
    this.stopRender();
    this.cleanupAttach();
    for (const c of this.canvasPool) {
      c.width = 0;
      c.height = 0;
    }
    this.canvasPool.length = 0;
    this.smoothTime = -1;
    this.lastRafMs = 0;
    this.frameSmoother.reset();
    this.canvas = null;
    this.ctx = null;
    this.video = null;
  }

  /* ── 字体度量与离屏位图 ── */

  private currentFont(fontSize: number): string {
    return `${this.style.bold ? "bold " : ""}${Math.round(fontSize * 10) / 10}px "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC", sans-serif`;
  }

  private styleSignature(): string {
    return `${this.style.bold}|${this.style.fontScale}|${this.style.outline}|${this.style.shadow}|${this.style.scrollDuration}|${this.style.displayArea}|${this.maxScreen}`;
  }

  private getMeasureCtx(font: string): CanvasRenderingContext2D | null {
    if (!this.measureCtx && typeof document !== "undefined") {
      const c = document.createElement("canvas");
      c.width = 1;
      c.height = 1;
      this.measureCtx = c.getContext("2d");
    }
    if (!this.measureCtx) return this.ctx;
    if (this.measureFont !== font) {
      this.measureCtx.font = font;
      this.measureFont = font;
    }
    return this.measureCtx;
  }

  /** 精确测量单条弹幕真实包围盒（杜绝粗体/中文标点/Emoji/大描边右侧与底边被裁）。 */
  private measureGlyphBox(text: string, fontSize: number): {
    w: number;
    h: number;
    leftOver: number;
    ascent: number;
  } {
    const font = this.currentFont(fontSize);
    const mc = this.getMeasureCtx(font);
    if (!mc) {
      return {
        w: Math.max(1, Math.ceil(text.length * fontSize)),
        h: Math.ceil(fontSize * 1.4),
        leftOver: 0,
        ascent: Math.ceil(fontSize * 0.9),
      };
    }
    if (mc === this.ctx) mc.font = font;
    const m = mc.measureText(text);
    const leftOver = Math.max(0, Math.ceil(m.actualBoundingBoxLeft || 0));
    const rightSpan = Math.ceil(Math.max(m.width || 0, m.actualBoundingBoxRight || 0));
    const w = Math.max(1, leftOver + rightSpan + 2);
    const ascent = Math.ceil(m.actualBoundingBoxAscent || fontSize * 0.88);
    const descent = Math.ceil(m.actualBoundingBoxDescent || fontSize * 0.3);
    const h = Math.max(Math.ceil(fontSize * 1.38), ascent + descent + 4);
    return { w, h, leftOver, ascent };
  }

  /** 外部布局旋转/尺寸突变时立即同步弹幕画布与轨道尺寸（含暂停态）。 */
  syncRectNow(): void {
    this.needRectSync = true;
    this.renderDirty = true;
    this.render();
  }

  private syncCanvasRect(): boolean {
    if (!this.canvas || !this.video) return false;
    const r = this.video.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const isPseudoRotated = Boolean(this.canvas.closest(".is-pseudo-landscape"));
    const isMobilePlayer = Boolean(this.canvas.closest(".is-mobile-player"));
    const host = this.canvas.offsetParent as HTMLElement | null;
    const hostMetrics = host
      ? (() => {
          const hr = host.getBoundingClientRect();
          return {
            left: hr.left,
            top: hr.top,
            right: hr.right,
            clientLeft: host.clientLeft,
            clientTop: host.clientTop,
          };
        })()
      : null;
    const local = computeDanmakuLocalRect(r, hostMetrics, isPseudoRotated, {
      videoWidth: this.video.videoWidth || 0,
      videoHeight: this.video.videoHeight || 0,
      constrainPortraitLetterbox: isMobilePlayer && this.video.dataset.panscan !== "1",
    });
    if (local.width < 2 || local.height < 2) return false;
    const dpr = window.devicePixelRatio || 1;
    const w = Math.round(local.width * dpr);
    const h = Math.round(local.height * dpr);
    if (this.canvas.width !== w || this.canvas.height !== h) {
      this.canvas.width = w;
      this.canvas.height = h;
      this.sizeChanged = true;
      this.renderDirty = true;
      this.appliedSignature = null;
    }
    this.canvas.style.left = local.left + "px";
    this.canvas.style.top = local.top + "px";
    this.canvas.style.width = local.width + "px";
    this.canvas.style.height = local.height + "px";
    this.ctx?.setTransform(dpr, 0, 0, dpr, 0, 0);
    return true;
  }

  /** 「会不会撞」判定（对 MSE 轻微回抖免疫，过期/未来异常槽位自动释放）。 */
  private slotCollides(s: LaneSlot, now: number, cw: number, newW: number, dur: number, fix: boolean): boolean {
    if (!Number.isFinite(s.time) || !Number.isFinite(dur) || dur <= 0) return false;
    // 若槽位记录的时间远大于当前播放时间（异常残留），直接视为空闲释放
    if (s.time > now + 0.5) return false;
    const dt = Math.max(0, now - s.time);
    if (fix) return dt < dur;
    if (dt >= dur) return false;
    const slotTotal = cw + s.width;
    if (s.width > (slotTotal * dt) / dur) return true;
    const slotLeftTime = dur - dt;
    const newArrivalTime = (dur * cw) / (cw + newW);
    return slotLeftTime > newArrivalTime;
  }

  private allocLane(pool: Array<LaneSlot | null>, now: number, cw: number, w: number, dur: number, fix: boolean): number {
    for (let i = 0; i < pool.length; i++) {
      const s = pool[i];
      if (!s || !this.slotCollides(s, now, cw, w, dur, fix)) {
        pool[i] = { time: now, width: w };
        return i;
      }
    }
    return -1;
  }

  private resetLanes(): void {
    this.laneScroll = new Array(this.laneCount).fill(null);
    this.laneTop = new Array(this.laneCount).fill(null);
    this.laneBottom = new Array(this.laneCount).fill(null);
  }

  private ensureLanes(n: number): boolean {
    if (this.laneCount === n) return false;
    this.laneCount = n;
    this.resetLanes();
    return true;
  }

  /** seek / 首次加载 / 尺寸或样式变化时的二分定位 + 在飞弹幕回填。 */
  private relocateCursor(t: number, fontSize: number): void {
    this.clearActiveMap();
    this.pending = [];
    this.resetLanes();
    this.recentTexts.clear();
    this.cursor = binsearchTimes(this.items, t);
    for (let i = this.cursor - 1; i >= 0 && t - this.items[i].time <= DUP_TEXT_SEC; i--) {
      this.recentTexts.set(this.items[i].text, this.items[i].time);
    }
    this.seedInFlight(t, fontSize);
    this.renderDirty = true;
  }

  /** 把在 t 时刻仍应在画面上的弹幕放回 active（使用当帧真实 fontSize 精确测量，不再按默认 10px 裁字）。 */
  private seedInFlight(t: number, fontSize: number): void {
    if (!this.ctx || !this.canvas) return;
    const st = this.style;
    const lookBack = Math.max(st.scrollDuration, Math.max(3, st.scrollDuration * 0.6));
    const dprNow = window.devicePixelRatio || 1;
    const cw = this.canvas.width / dprNow;
    const cap = this.maxScreen > 0 ? Math.min(this.maxScreen, MAX_ACTIVE_HARD_CAP) : MAX_ACTIVE_HARD_CAP;
    const startIdx = Math.max(0, binsearchTimes(this.items, Math.max(0, t - lookBack)) - 1);
    const endIdx = binsearchTimes(this.items, t);
    for (let i = startIdx; i < endIdx && i < this.items.length; i++) {
      const d = this.items[i];
      if (this.active.size >= cap) break;
      const isBottom = d.type === 4;
      const isFix = isBottom || d.type === 5;
      const dur = isFix ? Math.max(3, st.scrollDuration * 0.6) : st.scrollDuration;
      const age = t - d.time;
      if (age < 0 || age >= dur) continue;
      const box = this.measureGlyphBox(d.text, fontSize);
      const pool = isBottom ? this.laneBottom : isFix ? this.laneTop : this.laneScroll;
      const lane = this.allocLane(pool, d.time, cw, box.w, dur, isFix);
      if (lane < 0) continue;
      const dim = { w: box.w, bw: 0, bh: 0, pad: 0 };
      const color = "#" + (d.color & 0xffffff).toString(16).padStart(6, "0");
      const cvs = this.createCommentBitmap(d.text, color, fontSize, box, dim);
      this.active.set(i, { appear: d.time, lane, w: dim.w, fix: isFix, cvs, bw: dim.bw, bh: dim.bh, pad: dim.pad });
    }
  }

  private fontSizeForLanes(): number {
    const canvas = this.canvas;
    if (!canvas || !this.video) return 24;
    const dprNow = window.devicePixelRatio || 1;
    const cw = canvas.width / dprNow;
    const ch = canvas.height / dprNow;
    let fontBaseH = ch;
    if (this.video.videoWidth > 0 && this.video.videoHeight > 0) {
      const pictureH = cw / (this.video.videoWidth / this.video.videoHeight);
      if (pictureH < fontBaseH) fontBaseH = pictureH;
    }
    const baseFont = Math.max(14, Math.min(48, fontBaseH * DEFAULT_DANMAKU_STYLE.fontScale));
    const userScale = this.style.fontScale / DEFAULT_DANMAKU_STYLE.fontScale;
    return Math.max(10, baseFont * userScale);
  }

  private resetRenderState(): void {
    this.clearActiveMap();
    this.pending = [];
    this.cursor = 0;
    this.recentTexts.clear();
    this.resetLanes();
    this.lastTime = -1;
    this.renderDirty = true;
    this.lastPausedDraw = false;
    if (this.ctx && this.canvas) this.ctx.clearRect(0, 0, this.canvas.width, this.canvas.height);
  }

  private startRender(): void {
    if (this.rafId || !this.enabled) return;
    if (typeof document !== "undefined" && document.hidden) return;
    const loop = () => {
      this.rafId = 0;
      if (!this.enabled || (typeof document !== "undefined" && document.hidden)) return;
      this.render();
      // 暂停且已完成当前帧绘制、没有待同步尺寸/脏标记时自动休眠，0% 空转消耗；play/seek/resize 立刻唤醒
      const video = this.video;
      const shouldSleep =
        !video ||
        !video.isConnected ||
        (video.paused && this.lastPausedDraw && !this.renderDirty && !this.needRectSync);
      if (!shouldSleep && this.enabled) {
        this.rafId = requestAnimationFrame(loop);
      }
    };
    this.rafId = requestAnimationFrame(loop);
  }

  private stopRender(): void {
    if (this.rafId) {
      cancelAnimationFrame(this.rafId);
      this.rafId = 0;
    }
    this.resetRenderState();
  }

  /** 离屏位图预渲染：按真实包围盒建画布，alphabetic 基线精确居中落笔，绝不裁切文字边缘。 */
  private createCommentBitmap(
    text: string,
    color: string,
    fontSize: number,
    box: { w: number; h: number; leftOver: number; ascent: number },
    out: { w: number; bw: number; bh: number; pad: number },
  ): HTMLCanvasElement {
    const st = this.style;
    const sw = st.outline > 0 ? Math.max(1, fontSize * 0.045 * st.outline) : 0;
    const blur = st.shadow > 0 ? fontSize * 0.06 * st.shadow : 0;
    const pad = Math.ceil(sw + blur + fontSize * 0.22 + 2);
    const bw = box.w + pad * 2;
    const bh = box.h + pad * 2;
    const dpr = window.devicePixelRatio || 1;
    const cwPx = Math.max(1, Math.round(bw * dpr));
    const chPx = Math.max(1, Math.round(bh * dpr));
    const cvs = this.acquireCanvas(cwPx, chPx);
    const c = cvs.getContext("2d");
    if (c) {
      c.setTransform(dpr, 0, 0, dpr, 0, 0);
      c.clearRect(0, 0, bw, bh);
      c.shadowColor = "transparent";
      c.shadowBlur = 0;
      c.font = this.currentFont(fontSize);
      c.textBaseline = "alphabetic";
      const drawX = pad + box.leftOver + 1;
      const drawY = pad + box.ascent + 2;
      if (blur > 0) {
        c.shadowColor = "rgba(0,0,0,0.9)";
        c.shadowBlur = blur;
      }
      if (sw > 0) {
        c.lineJoin = "round";
        c.lineWidth = sw;
        c.strokeStyle = "rgba(0,0,0,0.95)";
        c.strokeText(text, drawX, drawY);
      }
      c.fillStyle = color;
      c.fillText(text, drawX, drawY);
    }
    out.w = box.w;
    out.bw = bw;
    out.bh = bh;
    out.pad = pad;
    return cvs;
  }

  /** 尝试为单条弹幕分配轨道并加入 active；成功返回 true。 */
  private tryEmitItem(
    idx: number,
    t: number,
    cw: number,
    fontSize: number,
    fixDuration: number,
  ): boolean {
    const d = this.items[idx];
    if (!d) return true;
    const isBottom = d.type === 4;
    const isFix = isBottom || d.type === 5;
    const dur = isFix ? fixDuration : this.style.scrollDuration;
    const box = this.measureGlyphBox(d.text, fontSize);
    const pool = isBottom ? this.laneBottom : isFix ? this.laneTop : this.laneScroll;
    const lane = this.allocLane(pool, t, cw, box.w, dur, isFix);
    if (lane < 0) return false;
    const dim = { w: box.w, bw: 0, bh: 0, pad: 0 };
    const color = "#" + (d.color & 0xffffff).toString(16).padStart(6, "0");
    const cvs = this.createCommentBitmap(d.text, color, fontSize, box, dim);
    this.active.set(idx, { appear: t, lane, w: dim.w, fix: isFix, cvs, bw: dim.bw, bh: dim.bh, pad: dim.pad });
    this.recentTexts.set(d.text, d.time);
    return true;
  }

  private render(): void {
    const ctx = this.ctx;
    const canvas = this.canvas;
    const video = this.video;
    if (!ctx || !canvas || !this.enabled) return;
    if (!video || !video.isConnected) return;

    if (this.needRectSync) {
      if (!this.syncCanvasRect()) {
        // 暂未拿到有效尺寸时保留 needRectSync，下一帧立即重试
        this.needRectSync = true;
        return;
      }
      this.needRectSync = false;
    }

    const dprNow = window.devicePixelRatio || 1;
    const cw = canvas.width / dprNow;
    const ch = canvas.height / dprNow;
    if (cw < 2 || ch < 2) return;
    const rawCur = video.currentTime;
    if (!Number.isFinite(rawCur)) return;
    const t = rawCur + this.timeOffset;
    const st = this.style;
    const fixDuration = Math.max(3, st.scrollDuration * 0.6);

    const tChanged = t !== this.lastTime;
    const paused = video.paused;
    const needDraw = tChanged || this.renderDirty || !this.lastPausedDraw;
    if (!needDraw) return;
    this.lastPausedDraw = paused;

    let autoK = 1;
    if (st.autoScale) {
      const dur = st.scrollDuration;
      const busy = this.laneScroll.reduce<number>(
        (s, l) => s + (l && t - l.time < dur ? 1 : 0), 0,
      );
      const occ = busy / Math.max(1, this.laneScroll.length);
      const target = occ <= 0.4 ? 1 : Math.max(0.6, 1 - (occ - 0.4) * (0.4 / 0.6));
      this.autoScaleK = this.autoScaleK < 0 ? target : this.autoScaleK + (target - this.autoScaleK) * 0.15;
      autoK = this.autoScaleK;
    } else if (this.autoScaleK >= 0) {
      this.autoScaleK = -1;
    }
    let fontBaseH = ch;
    if (video.videoWidth > 0 && video.videoHeight > 0) {
      const pictureH = cw / (video.videoWidth / video.videoHeight);
      if (pictureH < fontBaseH) fontBaseH = pictureH;
    }
    const baseFont = Math.max(14, Math.min(48, fontBaseH * DEFAULT_DANMAKU_STYLE.fontScale));
    const userScale = st.fontScale / DEFAULT_DANMAKU_STYLE.fontScale;
    const fontSize = Math.max(10, baseFont * userScale * autoK);
    const laneFontH = baseFont * userScale;
    const laneH = Math.max(22, ch * LANE_RATIO, laneFontH * 1.18);
    const usableH = ch * st.displayArea;
    const n = Math.max(6, Math.floor(usableH / laneH));

    // 何时整体重建：首次加载/续播(lastTime<0) / 尺寸与DPR变更 / seek / 样式变化 / 轨道数变化 / 偏移变化
    let needRelocate = false;
    if (this.lastTime < 0) {
      needRelocate = true;
    }
    if (this.sizeChanged) {
      this.sizeChanged = false;
      needRelocate = true;
    }
    if (this.pendingOffsetRelocate) {
      this.pendingOffsetRelocate = false;
      needRelocate = true;
    }
    if (this.pendingSeekRelocate) {
      this.pendingSeekRelocate = false;
      needRelocate = true;
    }
    if (this.lastTime >= 0 && (t < this.lastTime - BACKWARD_RELOCATE_SEC || t > this.lastTime + LANE_GRACE_SEC)) {
      needRelocate = true;
    }
    const sig = this.styleSignature();
    if (this.appliedSignature === null || sig !== this.appliedSignature) {
      this.appliedSignature = sig;
      needRelocate = true;
    }
    if (this.ensureLanes(n)) needRelocate = true;
    if (needRelocate) {
      this.relocateCursor(t, fontSize);
      this.smoothTime = t;
      this.lastRafMs = 0;
      this.frameSmoother.reset();
    }
    this.lastTime = t;

    const nowMs = typeof performance !== "undefined" ? performance.now() : Date.now();
    if (paused) {
      this.smoothTime = t;
      this.lastRafMs = 0;
    } else if (this.smoothTime < 0 || Math.abs(t - this.smoothTime) > 1.2) {
      this.smoothTime = t;
      this.lastRafMs = nowMs;
    } else {
      const smoothedMs = this.lastRafMs > 0 ? this.frameSmoother.smooth(nowMs - this.lastRafMs) : 0;
      const rate = Number.isFinite(video.playbackRate) && video.playbackRate > 0 ? video.playbackRate : 1;
      const drift = t - this.smoothTime;
      const driftFactor = Math.abs(drift) > 0.35 ? 1 + Math.max(-0.8, Math.min(0.8, drift)) * 0.04 : 1;
      this.smoothTime += (Math.min(250, smoothedMs) / 1000) * rate * driftFactor;
      this.lastRafMs = nowMs;
    }
    const drawTime = paused ? t : this.smoothTime;

    ctx.setTransform(dprNow, 0, 0, dprNow, 0, 0);
    ctx.clearRect(0, 0, cw, ch);

    const cap = this.maxScreen > 0 ? Math.min(this.maxScreen, MAX_ACTIVE_HARD_CAP) : MAX_ACTIVE_HARD_CAP;
    if (this.recentTexts.size > RECENT_TEXTS_MAX) this.recentTexts.clear();

    // ① 先排空待发缓冲（宽限内轨道空出即立即发射，超时丢弃）
    if (this.pending.length > 0) {
      const nextPending: number[] = [];
      for (let k = 0; k < this.pending.length; k++) {
        const idx = this.pending[k];
        const d = this.items[idx];
        if (!d || t - d.time > LANE_GRACE_SEC) continue;
        if (this.active.size >= cap) {
          nextPending.push(idx);
          continue;
        }
        if (!this.tryEmitItem(idx, t, cw, fontSize, fixDuration)) {
          nextPending.push(idx);
        }
      }
      this.pending = nextPending;
    }

    // ② 推进主游标：单条弹幕轨道暂满只进 pending 缓冲，绝不 break 阻塞后续其他轨道/类型弹幕
    while (this.cursor < this.items.length && this.items[this.cursor].time <= t) {
      const i = this.cursor;
      const d = this.items[i];
      if (t - d.time > LANE_GRACE_SEC) {
        this.cursor++;
        continue;
      }
      const lastT = this.recentTexts.get(d.text);
      if (lastT !== undefined && Math.abs(d.time - lastT) <= DUP_TEXT_SEC) {
        this.cursor++;
        continue;
      }
      if (this.active.size >= cap) {
        this.cursor++;
        continue;
      }
      if (!this.tryEmitItem(i, t, cw, fontSize, fixDuration)) {
        if (this.pending.length < PENDING_QUEUE_MAX) {
          this.pending.push(i);
        }
      }
      this.cursor++;
    }

    // ③ 绘制活跃弹幕（容忍 MSE 轻微时间回抖，避免刚发射弹幕被误删；过期弹幕画布归还对象池）
    for (const [i, a] of this.active) {
      const d = this.items[i];
      if (!d || a.cvs.width <= 0 || a.cvs.height <= 0) {
        this.releaseCanvas(a.cvs);
        this.active.delete(i);
        continue;
      }
      const dur = a.fix ? fixDuration : st.scrollDuration;
      const rawElapsed = drawTime - a.appear;
      if (rawElapsed >= dur || rawElapsed < BACKWARD_JITTER_DELETE_SEC) {
        this.releaseCanvas(a.cvs);
        this.active.delete(i);
        continue;
      }
      const elapsed = Math.max(0, rawElapsed);
      let alpha = st.opacity;
      if (a.fix) {
        const y = d.type === 5 ? 6 + a.lane * laneH : ch - 6 - (a.lane + 1) * laneH;
        if (elapsed < 0.2) alpha = (elapsed / 0.2) * st.opacity;
        else if (elapsed > dur - 0.3) alpha = Math.max(0, (dur - elapsed) / 0.3) * st.opacity;
        ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
        const maxW = Math.max(120, cw - 16);
        const scale = a.w > maxW ? maxW / a.w : 1;
        const drawW = a.bw * scale;
        const drawH = a.bh * scale;
        const x = (cw - a.w * scale) / 2 - a.pad * scale;
        ctx.drawImage(a.cvs, x, y - a.pad * scale, drawW, drawH);
      } else {
        const x = cw - (elapsed / dur) * (cw + a.w);
        const y = 6 + a.lane * laneH;
        ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
        ctx.drawImage(a.cvs, x - a.pad, y - a.pad, a.bw, a.bh);
      }
    }
    ctx.globalAlpha = 1;
    this.renderDirty = false;
  }
}
