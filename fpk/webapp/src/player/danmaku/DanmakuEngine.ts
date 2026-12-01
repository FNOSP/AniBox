// player/danmaku/DanmakuEngine.ts —— 弹幕渲染核（计划书 §8.1：danmakuWeb 拆出的
// B站同款 canvas 逐帧重绘引擎）。
//
// 拆耦合对照（§8.2 清单）：
//   拆除：飞牛页面 DOM 探测（.xgplayer 选择器 / pickVideo / 控制栏注入 / fetch 钩子）、
//         electron shim 数据通道、面板 DOM 结构（换 React 设置面板）
//   保留：canvas 逐帧重绘渲染核（滚动/顶部/底部、防碰撞、DPR 适配）、样式旋钮体系、
//         切集去重、B站同款防碰撞（照 npm Danmaku v2 的 willCollide 语义）
//
// 与原实现的差异：video 元素由外部（DanmakuLayer）显式注入，不再自动探测；
// 驱动 = 外部 onTimeUpdate（两引擎统一走 MediaEngine 事件，§8.1 引擎无关）；
// canvas 由外部容器持有（React ref），不再挂 body。
//
// 机制照抄 danmakuWeb.ts（源头注释保留）：
//   · 离屏位图预渲染（createCommentBitmap）—— strokeText/shadowBlur 每条只付一次；
//   · 轨道按「会不会撞」释放（slotCollides / allocLane）—— 吞吐比「播完才释放」高一个量级；
//   · seek/样式热切换 = clear + resetLanes + 二分定位（relocateCursor）；
//   · 游标只前进 + 2s 轨道宽限 + ±1s 同文本去重 + 同屏硬顶 200。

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
const LANE_GRACE_SEC = 2.0;
const DUP_TEXT_SEC = 1.0;
const RECENT_TEXTS_MAX = 2048;
const RECT_SYNC_EVERY = 30;

/** 抄 utils.js:binsearch：返回首条 time > key 的下标。 */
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
  private video: HTMLVideoElement | null = null;
  private rafId = 0;
  private items: DanmakuItem[] = [];
  private style: DanmakuStyle = { ...DEFAULT_DANMAKU_STYLE };
  private maxScreen = 0; // 0 = 不限（渲染层仍受 MAX_ACTIVE_HARD_CAP 硬顶保护）

  // 渲染态（照 danmakuWeb.ts 运行态语义）
  private active = new Map<number, ActiveState>();
  private cursor = 0;
  private recentTexts = new Map<string, number>();
  private laneScroll: Array<LaneSlot | null> = [];
  private laneTop: Array<LaneSlot | null> = [];
  private laneBottom: Array<LaneSlot | null> = [];
  private laneCount = 0;
  private lastTime = -1;
  private renderDirty = true;
  private lastPausedDraw = false;
  private ctxFont = "";
  private appliedSignature: string | null = null;
  private autoScaleK = -1;
  private needRectSync = true;
  private rectTicks = 0;
  private rectRO: ResizeObserver | null = null;
  private rectROTarget: HTMLVideoElement | null = null;
  private enabled = true;
  private lastRectHost: HTMLElement | null = null;
  /** [lc-2579] 时间轴校正（秒）。正数 = 弹幕提前出现。在 render 里把
   *  video.currentTime 折算成「弹幕时间轴」再和 item.time 比对；
   *  原来这个值只被 DanmakuService.feed() 用来算分段窗口下标、
   *  从没改过 item.time，等于滑块完全无效。 */
  private timeOffset = 0;
  private pendingOffsetRelocate = false;

  /** 外部驱动入口：引擎在 rAF 里读 video.currentTime（对齐原实现，暂停跳帧省电）。 */
  attach(canvas: HTMLCanvasElement, video: HTMLVideoElement): void {
    // [lc-2579] 重复 attach 必须先拆旧的，否则 RO 泄漏、旧 video 上的监听残留
    if (this.rectRO) {
      this.rectRO.disconnect();
      this.rectRO = null;
    }
    this.canvas = canvas;
    this.ctx = canvas.getContext("2d");
    this.video = video;
    // [lc-2579] 不再硬置 enabled=true —— 用户关了弹幕时 attach 不该把它打开
    this.needRectSync = true;
    this.renderDirty = true;
    this.startRender();
    if (typeof ResizeObserver !== "undefined") {
      this.rectRO = new ResizeObserver(() => {
        this.needRectSync = true;
        this.renderDirty = true;
      });
      this.rectRO.observe(video);
      this.rectROTarget = video;
    }
  }

  /** 切集/换条目：整体重置（位图随 active 回收）。 */
  loadItems(items: DanmakuItem[]): void {
    this.items = ensureAscending(items.slice());
    this.resetRenderState();
    this.renderDirty = true;
  }

  /* [lc-2579] 分段喂已移除（见 DanmakuService 同名注释）：一次装全量即可。
     loadItems 保留作为唯一入口，切集/清匹配都走它（语义 = 整体重置）。 */

  /** [lc-2579] 时间轴校正：正数 = 弹幕提前出现。 */
  setTimeOffset(sec: number): void {
    const v = Math.max(-30, Math.min(30, Math.round(sec)));
    if (v === this.timeOffset) return;
    this.timeOffset = v;
    this.pendingOffsetRelocate = true;
    this.renderDirty = true;
  }

  getTimeOffset(): number {
    return this.timeOffset;
  }

  setStyle(patch: Partial<DanmakuStyle>): void {
    this.style = { ...this.style, ...patch };
    this.renderDirty = true;
  }

  getStyle(): DanmakuStyle {
    return { ...this.style };
  }

  setMaxScreen(n: number): void {
    this.maxScreen = Math.max(0, Math.round(n));
  }

  setEnabled(on: boolean): void {
    this.enabled = on;
    // [lc-2579] 显示与否只由 React 的 inline style 控制（单一来源），
    // 这里不再写 canvas.style.display —— 否则 React 重渲染覆盖回来时会打架。
    if (on) this.startRender();
    else this.stopRender();
  }

  /** seek 后重置（§8.4 验收：无鬼影）。 */
  onSeek(t: number): void {
    this.relocateCursor(t);
  }

  detach(): void {
    this.stopRender();
    this.rectRO?.disconnect();
    this.rectRO = null;
    this.rectROTarget = null;
    this.canvas = null;
    this.ctx = null;
    this.video = null;
  }

  /* ── 渲染核心（机制照抄 danmakuWeb.ts，注释保留出处） ── */

  private currentFont(fontSize: number): string {
    return `${this.style.bold ? "bold " : ""}${fontSize}px "Microsoft YaHei", "PingFang SC", sans-serif`;
  }

  private styleSignature(): string {
    return `${this.style.bold}|${this.style.fontScale}|${this.style.outline}|${this.style.shadow}|${this.style.scrollDuration}|${this.style.displayArea}|${this.maxScreen}`;
  }

  private applyFont(font: string): void {
    if (!this.ctx || this.ctxFont === font) return;
    this.ctx.font = font;
    this.ctxFont = font;
  }

  private syncCanvasRect(): boolean {
    if (!this.canvas || !this.video) return false;
    const r = this.video.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const dpr = window.devicePixelRatio || 1;
    const w = Math.round(r.width * dpr);
    const h = Math.round(r.height * dpr);
    if (this.canvas.width !== w || this.canvas.height !== h) {
      this.canvas.width = w;
      this.canvas.height = h;
      this.renderDirty = true;
      this.ctxFont = "";
      this.appliedSignature = null; // 尺寸/dpr 变了 → 位图全部作废
    }
    /* [lc-2579] left/top 必须换算成**相对 canvas 定位祖先**的偏移。
       原实现直接写 video 的 viewport 坐标（r.left/r.top），只在「canvas 的
       offsetParent 恰好位于视口原点」时才正确。实际：
         · 弹幕层从 .player-stage 内部挪到 .player-stage-wrap 下（ArtPlayer 会清空
           stage 的 innerHTML，canvas 放里面会被删），wrap 有自己的原点；
         · 播放页上方有 52px 顶栏让位、左侧还有返回键。
       不换算时 canvas 整体偏移一个「页面偏移量」，弹幕画到画面外。 */
    let offX = 0;
    let offY = 0;
    const host = this.canvas.offsetParent as HTMLElement | null;
    if (host) {
      const hr = host.getBoundingClientRect();
      // 定位从 padding box 起算，所以要加上边框宽度（clientLeft/clientTop）
      offX = hr.left + host.clientLeft;
      offY = hr.top + host.clientTop;
    }
    this.canvas.style.left = r.left - offX + "px";
    this.canvas.style.top = r.top - offY + "px";
    this.canvas.style.width = r.width + "px";
    this.canvas.style.height = r.height + "px";
    this.ctx?.setTransform(dpr, 0, 0, dpr, 0, 0);
    return true;
  }

  /** 抄 internal/allocate.js:willCollide（「会不会撞」判定）。 */
  private slotCollides(s: LaneSlot, now: number, cw: number, newW: number, dur: number, fix: boolean): boolean {
    if (fix) return now - s.time < dur;
    const slotTotal = cw + s.width;
    if (s.width > (slotTotal * (now - s.time)) / dur) return true;
    const slotLeftTime = dur + s.time - now;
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

  /** 抄 internal/seek.js：clear + resetLanes + 二分定位（seek 与样式热切换共用）。
   *  [lc-2579] 回填「在飞弹幕」：原实现只二分定位游标，seek 之后画面全空，
   *  要等新弹幕陆续到点才有内容 —— 打开播放器/拖动进度条时表现为 0.5~2 秒空白
   *  （实测 seek 到 100s 首帧绘制 0 次）。现在按剩余飞行时间把尚未飞完的弹幕
   *  放回 active，位置随时长自然过渡，视觉连续。 */
  private relocateCursor(t: number): void {
    this.active.clear();
    this.resetLanes();
    this.recentTexts.clear();
    this.cursor = binsearchTimes(this.items, t);
    for (let i = this.cursor - 1; i >= 0 && t - this.items[i].time <= DUP_TEXT_SEC; i--) {
      this.recentTexts.set(this.items[i].text, this.items[i].time);
    }
    this.seedInFlight(t);
    this.renderDirty = true;
  }

  /** [lc-2579] 把在 t 时刻仍应在画面上的弹幕放回 active（seek 回填，最多回看 8s）。 */
  private seedInFlight(t: number): void {
    if (!this.ctx || !this.canvas) return;
    const st = this.style;
    const lookBack = Math.max(st.scrollDuration, Math.max(3, st.scrollDuration * 0.6));
    const dprNow = window.devicePixelRatio || 1;
    const cw = this.canvas.width / dprNow; // 碰撞判定的画布宽度，必须真实
    // 从 t 往前抓一段，遇到明显早于飞行窗口的条目就停
    const startIdx = Math.max(0, binsearchTimes(this.items, Math.max(0, t - lookBack)) - 1);
    const endIdx = binsearchTimes(this.items, t);
    for (let i = startIdx; i < endIdx && i < this.items.length; i++) {
      const d = this.items[i];
      if (this.active.size >= MAX_ACTIVE_HARD_CAP) break;
      const isBottom = d.type === 4;
      const isFix = isBottom || d.type === 5;
      const dur = isFix ? Math.max(3, st.scrollDuration * 0.6) : st.scrollDuration;
      const age = t - d.time;
      if (age < 0 || age >= dur) continue; // 已飞完/还没到
      const w = Math.max(1, Math.ceil(this.ctx.measureText(d.text).width));
      const lane = this.allocLane(isBottom ? this.laneBottom : isFix ? this.laneTop : this.laneScroll, t, cw, w, dur, isFix);
      if (lane < 0) continue;
      /* 修正轨道槽的时间戳：allocLane 记的是「现在」(t)，但回填的这条其实已经
         飞了 age 秒。不改的话后续同一轨道的弹幕会以为它刚出发 → 误判碰撞被拒。 */
      const pool = isBottom ? this.laneBottom : isFix ? this.laneTop : this.laneScroll;
      if (pool[lane]) pool[lane]!.time = d.time;
      const dim = { bw: 0, bh: 0, pad: 0 };
      const color = "#" + (d.color & 0xffffff).toString(16).padStart(6, "0");
      const baseFont = this.fontSizeForLanes();
      const cvs = this.createCommentBitmap(d.text, color, baseFont, w, dim);
      // appear 回推，令 elapsed 恰好等于 age → 位置与「没 seek 过」一致
      this.active.set(i, { appear: d.time, lane, w, fix: isFix, cvs, bw: dim.bw, bh: dim.bh, pad: dim.pad });
    }
  }

  /** [lc-2579] 供 seedInFlight 用的字号（与 render 里的推导保持一致，不引入密度系数）。 */
  private fontSizeForLanes(): number {
    const canvas = this.canvas;
    if (!canvas || !this.video) return 20;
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
    this.active.clear();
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
    const loop = () => {
      this.rafId = requestAnimationFrame(loop);
      this.render();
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

  /** 抄 engine/canvas.js:createCommentCanvas —— 离屏位图预渲染。 */
  private createCommentBitmap(
    text: string,
    color: string,
    fontSize: number,
    textW: number,
    out: { bw: number; bh: number; pad: number },
  ): HTMLCanvasElement {
    const st = this.style;
    const sw = st.outline > 0 ? Math.max(1, fontSize * 0.04 * st.outline) : 0;
    const blur = st.shadow > 0 ? fontSize * 0.06 * st.shadow : 0;
    const pad = Math.ceil(sw + blur + fontSize * 0.28);
    const bw = textW + pad * 2;
    const bh = Math.ceil(fontSize * 1.3) + pad * 2;
    const dpr = window.devicePixelRatio || 1;
    const cvs = document.createElement("canvas");
    cvs.width = Math.max(1, Math.round(bw * dpr));
    cvs.height = Math.max(1, Math.round(bh * dpr));
    const c = cvs.getContext("2d");
    if (c) {
      c.scale(dpr, dpr);
      c.font = this.currentFont(fontSize);
      c.textBaseline = "top";
      if (blur > 0) {
        c.shadowColor = "rgba(0,0,0,0.9)";
        c.shadowBlur = blur;
      }
      if (sw > 0) {
        c.lineJoin = "round";
        c.lineWidth = sw;
        c.strokeStyle = "rgba(0,0,0,0.95)";
        c.strokeText(text, pad, pad);
      }
      c.fillStyle = color;
      c.fillText(text, pad, pad);
    }
    out.bw = bw;
    out.bh = bh;
    out.pad = pad;
    return cvs;
  }

  private render(): void {
    const ctx = this.ctx;
    const canvas = this.canvas;
    const video = this.video;
    if (!ctx || !canvas || !this.enabled) return;
    if (!video || !video.isConnected) return;

    if (this.needRectSync || ++this.rectTicks >= RECT_SYNC_EVERY) {
      this.rectTicks = 0;
      this.needRectSync = false;
      if (!this.syncCanvasRect()) return;
    }

    const dprNow = window.devicePixelRatio || 1;
    const cw = canvas.width / dprNow;
    const ch = canvas.height / dprNow;
    /* [lc-2579] 弹幕时间轴 = 播放时间 + 校正量（正数 → 弹幕提前出现）。
       校正量变化要重建游标（二分定位），见下面 needRelocate 分支。 */
    const t = video.currentTime + this.timeOffset;
    const st = this.style;
    const fixDuration = Math.max(3, st.scrollDuration * 0.6);

    /* 暂停跳帧（进度/尺寸/样式都没变时画面静止，省电）。
       [lc-2579] 修两个问题：
         · 原代码在同步后立刻把 renderDirty 清 false，但后面 relocateCursor / 样式
           变化都发生在清之后 → 暂停中 seek 到新位置时，第一帧被判定为「不用重画」，
           画面停在旧内容的残留或全空白（实测 seek 到 40s 后采样 0 像素）。
         · 判定本身要用「本次是否已有新时间」而不是只信 renderDirty 标志。 */
    const tChanged = t !== this.lastTime;
    const paused = video.paused;
    const needDraw = tChanged || this.renderDirty || !this.lastPausedDraw;
    if (!needDraw) return;
    this.lastPausedDraw = paused;

    // 字号（照 danmakuWeb：floor 兜底 → 滑块倍数 → 密度系数；轨道高度用设定字号防振荡）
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
    const laneH = Math.max(20, ch * LANE_RATIO, laneFontH * 1.08);
    const usableH = ch * st.displayArea;
    const n = Math.max(6, Math.floor(usableH / laneH));

    // 何时整体重建（seek / 样式变化 / 轨道数变化 / 校正量变化）
    let needRelocate = false;
    if (this.pendingOffsetRelocate) {
      this.pendingOffsetRelocate = false;
      needRelocate = true;
    }
    if (this.lastTime >= 0 && (t < this.lastTime - 0.5 || t > this.lastTime + 1.5)) {
      needRelocate = true; // 任意方向 seek → 二分定位
    } else {
      const sig = this.styleSignature();
      if (this.appliedSignature === null) this.appliedSignature = sig;
      else if (sig !== this.appliedSignature) {
        this.appliedSignature = sig;
        needRelocate = true;
      }
    }
    if (this.ensureLanes(n)) needRelocate = true;
    if (needRelocate) this.relocateCursor(t);
    this.lastTime = t;

    ctx.clearRect(0, 0, cw, ch);

    const cap = this.maxScreen > 0 ? Math.min(this.maxScreen, MAX_ACTIVE_HARD_CAP) : MAX_ACTIVE_HARD_CAP;
    if (this.recentTexts.size > RECENT_TEXTS_MAX) this.recentTexts.clear();
    this.applyFont(this.currentFont(fontSize));

    // ① 激活到点的弹幕（游标只前进；轨道满宽限等待；超宽限/重复文本丢弃）
    while (this.cursor < this.items.length && this.items[this.cursor].time <= t) {
      const i = this.cursor;
      const d = this.items[i];
      const lastT = this.recentTexts.get(d.text);
      if (lastT !== undefined && Math.abs(d.time - lastT) <= DUP_TEXT_SEC) {
        this.cursor++;
        continue;
      }
      if (this.active.size >= cap) break;
      const isBottom = d.type === 4;
      const isFix = isBottom || d.type === 5;
      const dur = isFix ? fixDuration : st.scrollDuration;
      const w = Math.max(1, Math.ceil(ctx.measureText(d.text).width));
      const lane = this.allocLane(isBottom ? this.laneBottom : isFix ? this.laneTop : this.laneScroll, t, cw, w, dur, isFix);
      if (lane >= 0) {
        const dim = { bw: 0, bh: 0, pad: 0 };
        const color = "#" + (d.color & 0xffffff).toString(16).padStart(6, "0");
        const cvs = this.createCommentBitmap(d.text, color, fontSize, w, dim);
        this.active.set(i, { appear: t, lane, w, fix: isFix, cvs, bw: dim.bw, bh: dim.bh, pad: dim.pad });
        this.recentTexts.set(d.text, d.time);
        this.cursor++;
      } else if (t - d.time > LANE_GRACE_SEC) {
        this.cursor++;
      } else {
        break; // 刚到点，等下一帧（FIFO）
      }
    }

    // ② 绘制活跃弹幕（逐帧只剩 drawImage；顶部固定从顶数、底部固定锚底）
    for (const [i, a] of this.active) {
      const d = this.items[i];
      const dur = a.fix ? fixDuration : st.scrollDuration;
      const elapsed = t - a.appear;
      if (elapsed >= dur || elapsed < 0) {
        this.active.delete(i);
        continue;
      }
      let x: number;
      let y: number;
      let alpha = st.opacity;
      if (a.fix) {
        y = d.type === 5 ? 6 + a.lane * laneH : ch - 6 - (a.lane + 1) * laneH;
        x = (cw - a.w) / 2;
        if (elapsed < 0.2) alpha = (elapsed / 0.2) * st.opacity;
        else if (elapsed > dur - 0.3) alpha = Math.max(0, (dur - elapsed) / 0.3) * st.opacity;
      } else {
        x = cw - (elapsed / dur) * (cw + a.w);
        y = 6 + a.lane * laneH;
      }
      ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
      // 舞台已 setTransform(dpr)，传 CSS 像素宽高
      ctx.drawImage(a.cvs, x - a.pad, y - a.pad, a.bw, a.bh);
    }
    ctx.globalAlpha = 1;
    // 这一帧已经画完，脏标记使命结束（下一次需要重画时由时间/尺寸/样式变化重新置位）
    this.renderDirty = false;
  }
}
