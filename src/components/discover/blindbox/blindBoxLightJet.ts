import {
  clamp,
  JET_ORIGIN_Y,
  JET_SPAN,
  JET_TIP,
  lightenHex,
  RAINBOW_PALETTE,
  rand,
  RIBBON_COUNT,
  SpringValue,
  TEAR_BASE_Y,
  TEAR_MAX_Y,
  type StagePhase,
} from "./blindBoxStageTypes";

/** 32 道矢量彩虹流光 SVG 渲染与步进子系统（从 BlindBoxStageEngine 拆出）。 */
export class BlindBoxLightJet {
  private el: SVGSVGElement;
  private prefersReducedMotion: boolean;
  private isCoarsePointer: boolean;
  private jetStep: number;

  private edges: { ox: number; x: number; ux: number; uy: number; phase: number; r: number }[] = [];
  private ribbons: {
    midX: number;
    gradX: number;
    r: number;
    maxLen: number;
    color: string;
    active: boolean;
    len: number;
    growth: SpringValue;
  }[] = [];
  private motes: {
    el: SVGCircleElement;
    bandIdx: number;
    u: number;
    v: number;
    speed: number;
    radius: number;
  }[] = [];
  private bandPaths: SVGPathElement[] = [];
  private seamPaths: SVGPathElement[] = [];
  private fadeStops: SVGStopElement[] = [];

  private reach = 0;
  private startY = 62.5;
  private radius0 = 45;
  public drained = false;

  constructor(el: SVGSVGElement, prefersReducedMotion: boolean, isCoarsePointer: boolean) {
    this.el = el;
    this.prefersReducedMotion = prefersReducedMotion;
    this.isCoarsePointer = isCoarsePointer;
    this.jetStep = isCoarsePointer ? 3.5 : 2.5;
  }

  public init(packWidth: number, packHeight: number) {
    this.drained = false;
    const colorOffset = Math.floor(rand(0, 7));
    const unit = packWidth / 100;
    this.startY = 62.5 + (((TEAR_MAX_Y - TEAR_BASE_Y) / 100) * packHeight) / unit;
    this.radius0 = JET_ORIGIN_Y - this.startY;

    this.edges = Array.from({ length: RIBBON_COUNT + 1 }, (_, j) => {
      const ox = 3 + (94 * j) / RIBBON_COUNT;
      const x = 50 + ((ox - 50) * this.radius0) / 45;
      const angle = Math.atan2(x - 50, this.radius0) + rand(-0.012, 0.012);
      return {
        ox,
        x,
        ux: Math.sin(angle),
        uy: -Math.cos(angle),
        phase: j * 0.35 + rand(-0.1, 0.1),
        r: Math.hypot(x - 50, this.radius0),
      };
    });

    this.ribbons = Array.from({ length: RIBBON_COUNT }, (_, j) => {
      const r = (this.edges[j].r + this.edges[j + 1].r) / 2;
      return {
        midX: (this.edges[j].ox + this.edges[j + 1].ox) / 2,
        gradX: (this.edges[j].x + this.edges[j + 1].x) / 2,
        r,
        maxLen: 0,
        color: RAINBOW_PALETTE[(j + colorOffset) % 7],
        active: false,
        len: 0,
        growth: new SpringValue(0, 0.4, this.prefersReducedMotion ? 0 : 0.3),
      };
    });

    this.el.innerHTML = `<defs>
      <radialGradient id="bboxJetMote"><stop offset=".2" stop-color="#fff"/><stop offset=".45" stop-color="#fff" stop-opacity=".55"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient>
      ${this.ribbons
        .map((b, j) => {
          const ux = (this.edges[j].ux + this.edges[j + 1].ux) / 2;
          const uy = (this.edges[j].uy + this.edges[j + 1].uy) / 2;
          const hotDist = 26 + this.startY - 62.5;
          return `<linearGradient id="bboxJb${j}" gradientUnits="userSpaceOnUse" x1="${b.gradX.toFixed(2)}" y1="${this.startY}" x2="${(b.gradX + ux * hotDist).toFixed(2)}" y2="${(this.startY + uy * hotDist).toFixed(2)}"><stop stop-color="${lightenHex(b.color, 0.7)}"/><stop offset="1" stop-color="${b.color}"/></linearGradient>`;
        })
        .join("")}
      <radialGradient id="bboxJetFadeGrad" gradientUnits="userSpaceOnUse" cx="50" cy="${this.startY + this.radius0}" r="${JET_SPAN}">
        <stop stop-color="#fff" stop-opacity="0"/><stop stop-color="#fff"/><stop stop-color="#fff"/><stop stop-color="#fff" stop-opacity="0"/>
      </radialGradient>
      <mask id="bboxJetFadeMask" maskUnits="userSpaceOnUse"><rect fill="url(#bboxJetFadeGrad)"/></mask>
      <filter id="bboxJetBloom" filterUnits="userSpaceOnUse"><feGaussianBlur stdDeviation="2.4"/><feMerge><feMergeNode/><feMergeNode in="SourceGraphic"/></feMerge></filter>
    </defs>
    <g${this.isCoarsePointer ? "" : ' filter="url(#bboxJetBloom)"'}>
      <g${this.isCoarsePointer ? "" : ' mask="url(#bboxJetFadeMask)"'}>
        ${this.ribbons.map((_, j) => `<path class="bbox-jet-band" fill="url(#bboxJb${j})"/>`).join("")}
        ${this.isCoarsePointer ? "" : `<g fill="none" stroke="#fff" stroke-opacity=".68" stroke-width=".4">${'<path class="bbox-jet-seam"/>'.repeat(RIBBON_COUNT + 1)}</g>`}
        ${'<circle class="bbox-jet-spark" fill="url(#bboxJetMote)"/>'.repeat(10)}
      </g>
    </g>`;

    this.bandPaths = [...this.el.querySelectorAll<SVGPathElement>(".bbox-jet-band")];
    this.seamPaths = [...this.el.querySelectorAll<SVGPathElement>(".bbox-jet-seam")];
    this.fadeStops = [...this.el.querySelectorAll<SVGStopElement>("#bboxJetFadeGrad stop")];
    this.motes = [...this.el.querySelectorAll<SVGCircleElement>(".bbox-jet-spark")].map((el) => ({
      el,
      bandIdx: -1,
      u: Math.random(),
      v: rand(0.2, 0.8),
      speed: rand(0.3, 0.5),
      radius: rand(1.6, 3.0),
    }));

    this.fitBounds(packWidth, packHeight);
  }

  public fitBounds(packWidth: number, packHeight: number) {
    const unit = packWidth / 100;
    const topRoom =
      2.5 + (window.innerHeight / 2 - packHeight * (0.5 - TEAR_BASE_Y / 100)) / unit;
    const halfSpanW = Math.min(window.innerWidth / 2 / unit, topRoom * 1.2 + 60) + 20;
    this.reach = this.prefersReducedMotion
      ? 45 + topRoom * 0.6
      : (45 + topRoom) * Math.hypot(47 / 45, 1) + JET_TIP + 20;
    for (const b of this.ribbons) b.maxLen = this.reach - b.r;

    const bbox = {
      x: 50 - halfSpanW,
      y: 32.5 - topRoom,
      width: 2 * halfSpanW,
      height: topRoom + 60,
    };
    for (const el of this.el.querySelectorAll(
      "#bboxJetFadeMask, #bboxJetFadeMask rect, #bboxJetBloom",
    )) {
      for (const [k, val] of Object.entries(bbox)) el.setAttribute(k, val.toFixed(1));
    }
  }

  public getGrowthSprings(): SpringValue[] {
    return this.ribbons.map((r) => r.growth);
  }

  public kickActive(dv: number) {
    for (const b of this.ribbons) {
      if (b.active) b.growth.v += dv;
    }
  }

  public step(
    dt: number,
    ctx: {
      clockSec: number;
      openedAtSec: number;
      stageState: StagePhase;
      tearDir: number;
      tearP: number;
      packWidth: number;
      packHeight: number;
      anchorY: number;
      anchorRz: number;
    },
  ) {
    if (!this.ribbons.length) return;
    const animT = this.prefersReducedMotion ? 0 : ctx.clockSec;
    const tipX = ctx.tearDir > 0 ? ctx.tearP * 100 : 100 - ctx.tearP * 100;
    const sway = Math.sin(animT * 0.9) * 1.5;
    const released =
      !this.prefersReducedMotion && (ctx.stageState === "open" || ctx.stageState === "spread");
    const elapsed = ctx.clockSec - ctx.openedAtSec;
    const unit = ctx.packWidth / 100;
    const rzRad = (ctx.anchorRz * Math.PI) / 180;
    const screenRoof =
      60 +
      ((-window.innerHeight / 2 - ctx.anchorY) / Math.cos(rzRad) +
        ctx.packHeight * (0.5 - TEAR_BASE_Y / 100)) /
        unit;

    const fullThrow =
      ((this.startY + this.radius0 - screenRoof) * this.ribbons[0].r) / this.radius0 + JET_TIP + 20;
    const farDist = released
      ? this.reach + (fullThrow - this.reach) * (1 - Math.pow(1 - Math.min(1, elapsed / 0.5), 2))
      : this.reach;
    const tailDist =
      this.radius0 -
      5 +
      (released
        ? (fullThrow + 21 - this.radius0) * Math.pow(clamp((elapsed - 0.35) / 0.55, 0, 1), 2)
        : 0);
    const waveCarry = released ? (45 * elapsed * elapsed) / (elapsed + 0.25) : 0;

    for (const b of this.ribbons) {
      if (
        ctx.stageState === "idle" &&
        ctx.tearP > 0 &&
        (ctx.tearDir > 0 ? b.midX < tipX : b.midX > tipX)
      ) {
        b.active = true;
      }
      b.growth.to = b.active ? 1 : 0;
      b.len = b.maxLen * Math.max(0, b.growth.x) + farDist - this.reach;
    }

    if (!this.isCoarsePointer) {
      [tailDist - 16, tailDist, farDist - JET_TIP, farDist].forEach((val, idx) => {
        this.fadeStops[idx]?.setAttribute(
          "offset",
          clamp(Math.min(val, farDist) / JET_SPAN, 0, 1).toFixed(4),
        );
      });
    }

    const pointAlongEdge = (edgeIdx: number, dist: number) => {
      const e = this.edges[edgeIdx];
      const k = Math.min(1, dist / 90);
      const wave =
        (0.4 + 2 * k) * Math.sin(((dist - waveCarry) / 22 - animT * 1.4) * Math.PI * 2 + e.phase) +
        sway * k;
      return [e.x + e.ux * dist - e.uy * wave, this.startY + e.uy * dist + e.ux * wave];
    };

    const leadPad = this.isCoarsePointer ? 0 : 20;
    const maxSide = window.innerWidth / 2 / unit + 14;
    const snap = (n: number) => Math.round(n * 20) / 20;

    const sampledEdges = this.edges.map((e, j) => {
      const stopLimit =
        Math.min(
          (this.startY - screenRoof) / -e.uy,
          (maxSide - Math.abs(e.x - 50)) / Math.abs(e.ux),
        ) + 24;
      const len = Math.min(
        Math.max(this.ribbons[j - 1]?.len || 0, this.ribbons[j]?.len || 0),
        stopLimit,
      );
      const iStart = Math.max(0, Math.floor((tailDist - leadPad - e.r) / this.jetStep));
      const pts: string[] = [];
      if (len > iStart * this.jetStep) {
        for (let i = iStart; ; i++) {
          const d = Math.min(i * this.jetStep, len);
          const [px, py] = pointAlongEdge(j, d);
          pts.push(`${snap(px)} ${snap(py)}`);
          if (d >= len) break;
        }
      }
      return { iStart, pts };
    });

    const slicePts = (edgeObj: { iStart: number; pts: string[] }, len: number) =>
      edgeObj.pts.slice(0, Math.max(0, Math.ceil(len / this.jetStep) - edgeObj.iStart + 1));

    this.ribbons.forEach((b, j) => {
      const leftPts = slicePts(sampledEdges[j], b.len);
      const rightPts = slicePts(sampledEdges[j + 1], b.len);
      this.bandPaths[j]?.setAttribute(
        "d",
        leftPts.length > 1 && rightPts.length > 1
          ? `M${leftPts.join("L")}L${rightPts.slice().reverse().join("L")}Z`
          : "",
      );
    });

    this.seamPaths.forEach((el, j) => {
      el.setAttribute(
        "d",
        sampledEdges[j].pts.length > 1 ? `M${sampledEdges[j].pts.join("L")}` : "",
      );
    });

    this.drained = released && elapsed > 0.92;

    const activeIndices = this.ribbons.flatMap((b, j) => (b.active ? [j] : []));
    for (const m of this.motes) {
      if (!this.prefersReducedMotion) m.u += dt * m.speed;
      if (m.u > 1 || !this.ribbons[m.bandIdx]?.active) {
        if (m.u > 1) m.u -= 1;
        if (!activeIndices.length) {
          m.el.setAttribute("opacity", "0");
          continue;
        }
        m.bandIdx = activeIndices[Math.floor(rand(0, activeIndices.length))];
      }
      const len = this.ribbons[m.bandIdx].len;
      const d0 = Math.max(0, tailDist - this.edges[m.bandIdx].r);
      const dist = d0 + m.u * (len - d0);
      const [x1, y1] = pointAlongEdge(m.bandIdx, dist);
      const [x2, y2] = pointAlongEdge(m.bandIdx + 1, dist);
      m.el.setAttribute("cx", (x1 + (x2 - x1) * m.v).toFixed(2));
      m.el.setAttribute("cy", (y1 + (y2 - y1) * m.v).toFixed(2));
      m.el.setAttribute("r", (m.radius * (0.6 + m.u * 0.7)).toFixed(2));
      m.el.setAttribute("opacity", (Math.sin(Math.PI * m.u) * Math.min(1, len / 20)).toFixed(2));
    }
  }

  public destroy() {
    this.el.innerHTML = "";
    this.edges = [];
    this.ribbons = [];
    this.bandPaths = [];
    this.seamPaths = [];
    this.fadeStops = [];
    this.motes = [];
  }
}
