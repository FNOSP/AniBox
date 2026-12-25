/* 拆包舞台物理与渲染引擎（主协调器）
   类型/弹簧/卡片模板已拆至 blindBoxStageTypes.ts；
   32 道彩虹流光已拆至 blindBoxLightJet.ts；
   2D Canvas 纸屑/火花/冲击波已拆至 blindBoxParticles.ts。 */
import type { BlindBoxPackRoll } from "../../../lib/blindBoxDraw";
import type { BlindBoxSoundController } from "../../../lib/blindBoxSound";
import { PACK_COPY, PACK_THEMES, RARITY_VISUALS, type PackTheme } from "./packThemes";
import { BlindBoxLightJet } from "./blindBoxLightJet";
import { BlindBoxParticleSystem } from "./blindBoxParticles";
import {
  buildMediaCardMarkup,
  clamp,
  createSpringGroup,
  inlineSvgUrl,
  mirrorPointsX,
  ORBIT_DURATION,
  pickOne,
  polyFromPoints,
  rand,
  smoothStep,
  SpringValue,
  TEAR_MAX_Y,
  TEAR_MIN_Y,
  TEAR_SEGMENTS,
  type CardObj,
  type StageElements,
  type StagePhase,
  type StageUiSnapshot,
  type StripSegment,
} from "./blindBoxStageTypes";

export type { StagePhase, StageUiSnapshot };

export class BlindBoxStageEngine {
  private els: StageElements;
  private sound: BlindBoxSoundController;
  private onUiChange: (snap: StageUiSnapshot) => void;
  private pouchFaces: HTMLElement[];
  private gussetSlices: { el: HTMLElement; sideSign: number; defaultTop: number }[] = [];
  private stripSegments: StripSegment[] = [];
  private lightJet: BlindBoxLightJet;
  private particles: BlindBoxParticleSystem;

  private prefersReducedMotion = false;
  private isCoarsePointer = false;
  private stripSlices = 12;

  private stageState: StagePhase = "enter";
  private currentTheme: PackTheme = PACK_THEMES[0];
  private currentRoll: BlindBoxPackRoll | null = null;
  private hint = "按住封口横向拖动撕开，或直接点击拆包";
  private banner: { kicker: string; title: string } | null = null;
  private bannerTimer: number | null = null;
  private enterTimer: number | null = null;
  private peekAuraTimer: number | null = null;
  private flipTimers: number[] = [];
  private docVisible = typeof document !== "undefined" ? !document.hidden : true;
  private winFocused =
    typeof document !== "undefined" && typeof document.hasFocus === "function"
      ? document.hasFocus()
      : true;

  private packPose = createSpringGroup({ x: 0, y: 0, rx: 0, ry: 0, rz: 0 }, 0.7, 0.28);
  private tearState = {
    p: new SpringValue(0, 0.1),
    zAngle: new SpringValue(0, 0.28, 0.35),
    xAngle: new SpringValue(0, 0.3, 0.2),
    dir: 1,
    prevP: 0,
  };
  private squeezeSpring = new SpringValue(0, 0.3, 0.45);
  private jetGlowSpring = new SpringValue(0, 0.5);

  private pointer = {
    x: window.innerWidth / 2,
    y: window.innerHeight / 2,
    prevX: window.innerWidth / 2,
    inside: false,
    down: false,
  };

  private dragSession: {
    id: number;
    x0: number;
    y0: number;
    p0: number;
    moved: boolean;
    dy: number;
    steer: number;
  } | null = null;
  private didDragMove = false;
  private packFall: { y: number; v: number } | null = null;
  private stripFlight: {
    x: number;
    y: number;
    vx: number;
    vy: number;
    rz: number;
    vrz: number;
    rx: number;
    vrx: number;
  } | null = null;
  private jetAnchorFrozen = { y: 0, rx: 0, ry: 0, rz: 0, sq: 0 };

  private tearVertices: number[][] = [];
  private curlTightness = 1;

  private cards: CardObj[] = [];
  private zoomedCard: CardObj | null = null;

  private clockSec = 0;
  private lastFrameMs = performance.now();
  private openedAtSec = 0;
  private orbitStartedAt = 0;
  private nextIdleNudgeSec = 4.8;
  private lastShakeAtSec = -2;
  private pointerShakeEnergy = 0;
  private sparkCarry = 0;
  private packWidth = 270;
  private packHeight = 392;

  private rafId = 0;
  private destroyed = false;
  private cleanups: (() => void)[] = [];

  constructor(
    els: StageElements,
    sound: BlindBoxSoundController,
    onUiChange: (snap: StageUiSnapshot) => void,
    initialTheme?: PackTheme,
  ) {
    this.els = els;
    this.sound = sound;
    this.onUiChange = onUiChange;
    this.pouchFaces = [...els.packEl.querySelectorAll<HTMLElement>(":scope > .bbox-pouch-face")];
    if (initialTheme) this.currentTheme = initialTheme;

    this.prefersReducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    this.isCoarsePointer = window.matchMedia("(pointer: coarse)").matches;
    this.stripSlices = this.isCoarsePointer ? 8 : 12;

    this.lightJet = new BlindBoxLightJet(
      els.lightJetEl,
      this.prefersReducedMotion,
      this.isCoarsePointer,
    );
    this.particles = new BlindBoxParticleSystem(
      els.confettiCanvas,
      this.prefersReducedMotion,
      this.isCoarsePointer,
    );

    this.buildGussets();
    this.buildStripSegments();
    this.bindEvents();
    this.measureStage();
    this.syncLoop();
  }

  private canRunLoop(): boolean {
    return !this.destroyed && this.docVisible && this.winFocused;
  }

  private syncLoop() {
    if (this.canRunLoop()) {
      if (!this.rafId) {
        this.lastFrameMs = performance.now();
        this.rafId = requestAnimationFrame(this.tick);
      }
    } else if (this.rafId) {
      cancelAnimationFrame(this.rafId);
      this.rafId = 0;
    }
  }

  private clearFlipTimers() {
    for (const id of this.flipTimers) window.clearTimeout(id);
    this.flipTimers = [];
  }

  private emitUi() {
    const unrevealedCount = this.cards.filter((c) => !c.revealed).length;
    this.onUiChange({
      phase: this.stageState,
      unrevealedCount,
      totalCount: this.cards.length,
      hint: this.hint,
      banner: this.banner,
      zoomedEntry: this.zoomedCard ? this.zoomedCard.entry : null,
      theme: this.currentTheme,
    });
  }

  private buildGussets() {
    for (const sideSign of [-1, 1]) {
      for (const angleDeg of [80, 60, 40, 20, 0, -20, -40, -60, -80]) {
        const rad = (angleDeg * Math.PI) / 180;
        const depthRatio = (1 - Math.sin(rad)) / 2;
        const baseW = 4;
        const bulgeW = 5 * Math.cos(rad);
        const el = document.createElement("i");
        const curve = Array.from({ length: 13 }, (_, i) => [
          ((baseW + bulgeW * Math.pow(Math.sin((Math.PI * i) / 12), 0.8)) / (baseW + bulgeW)) *
            100,
          (i / 12) * 100,
        ]);
        const shape = [[0, 0], ...curve, [0, 100]];
        const mixTone =
          sideSign > 0
            ? `#000 ${(10 + depthRatio * 40).toFixed(0)}%`
            : `#fff ${(45 * (1 - depthRatio)).toFixed(0)}%`;
        const topInset = 11.5 + depthRatio * 13;

        el.className = "bbox-gusset-slice";
        el.style.cssText =
          `${sideSign > 0 ? "left" : "right"}:calc(50% + var(--pack-w)*0.476 - ${baseW}px);` +
          `width:${(baseW + bulgeW).toFixed(2)}px;` +
          `top:${topInset.toFixed(2)}%;bottom:${topInset.toFixed(2)}%;` +
          `transform:translateZ(calc(var(--pack-depth)*${(Math.sin(rad) / 2).toFixed(3)}));` +
          `clip-path:${polyFromPoints(sideSign > 0 ? shape : mirrorPointsX(shape))};` +
          `background:color-mix(in srgb, var(--pack-color), ${mixTone});`;

        this.els.packEl.insertBefore(el, this.els.tearFlapEl);
        this.gussetSlices.push({ el, sideSign, defaultTop: topInset });
      }
    }
  }

  private buildStripSegments() {
    this.stripSegments = Array.from({ length: this.stripSlices }, () => {
      const el = document.createElement("div");
      el.className = "bbox-strip-segment";
      el.hidden = true;
      el.innerHTML =
        `<div class="bbox-pouch-face front"><span class="bbox-tear-label">${PACK_COPY.tearHint}</span><i class="bbox-foil-lip"></i><i class="bbox-curl-shade"></i></div>` +
        `<div class="bbox-pouch-face bbox-foil-lining"><i class="bbox-curl-shade"></i></div>`;
      this.els.tearFlapEl.append(el);
      const frontEl = el.children[0] as HTMLElement;
      const liningEl = el.children[1] as HTMLElement;
      return {
        el,
        frontEl,
        liningEl,
        lipEl: frontEl.querySelector<HTMLElement>(".bbox-foil-lip")!,
        frontShade: frontEl.querySelector<HTMLElement>(".bbox-curl-shade")!,
        backShade: liningEl.querySelector<HTMLElement>(".bbox-curl-shade")!,
        locked: false,
      };
    });
  }

  private randomizeFoilShading(styleTarget: CSSStyleDeclaration) {
    const fmt = (n: number) => n.toFixed(2);
    let streaks = "";
    for (let x = 0; x < 100; ) {
      const w = rand(0.5, 2.5);
      streaks += `<rect x='${fmt(x)}' y='6.8' width='${fmt(w)}' height='${fmt(rand(3.2, 8.4))}' fill='url(%23g)' fill-opacity='${fmt(rand(0.08, 0.42))}'/>`;
      x += w + rand(0, 1.4);
    }
    let foldPath = "M0 93.2V91.6";
    for (let x = 0; x < 100; ) {
      const w = rand(2.5, 6.8);
      const peak = x + w * rand(0.35, 0.65);
      x = Math.min(100, x + w);
      foldPath += `Q${fmt(peak)} ${fmt(rand(86.6, 90.0))} ${fmt(x)} ${fmt(rand(91.1, 91.7))}`;
    }

    styleTarget.setProperty(
      "--foil-shine",
      inlineSvgUrl(
        `<linearGradient id='g' x2='0' y2='1'><stop stop-color='%23fff' stop-opacity='.72'/><stop offset='1' stop-color='%23fff' stop-opacity='0'/></linearGradient>` +
          `<filter id='b'><feGaussianBlur stdDeviation='.28 .5'/></filter><g filter='url(%23b)'>${streaks}</g>`,
      ),
    );
    styleTarget.setProperty(
      "--foil-shade",
      inlineSvgUrl(
        `<filter id='b'><feGaussianBlur stdDeviation='.35 .24'/></filter><path d='${foldPath}V93.2Z' fill-opacity='.11' filter='url(%23b)'/>`,
      ),
    );
  }

  private applyVertexBend(vert: number[], bendOffset: number) {
    vert[5] = bendOffset;
    vert[1] = clamp(vert[2] + bendOffset, TEAR_MIN_Y, TEAR_MAX_Y) + vert[3];
  }

  private generateTearLine() {
    this.curlTightness = rand(0.7, 1.38);
    const slope = rand(-7.0, 7.0);
    const arch = rand(-2.8, 2.8);
    const waveFreq = rand(1.6, 3.4);
    const wavePhase = rand(0, Math.PI * 2);
    const waveAmp = rand(0.3, 1.05);
    const startY = rand(10.6, 13.8);
    let drift = 0;

    this.tearVertices = Array.from({ length: TEAR_SEGMENTS + 1 }, (_, i) => {
      const x = (i / TEAR_SEGMENTS) * 100;
      const normX = x / 50 - 1;
      drift = clamp(
        drift + rand(-0.24, 0.24) + (Math.random() < 0.05 ? rand(-1.4, 1.4) : 0),
        -2.1,
        2.1,
      );
      const px = i > 0 && i < TEAR_SEGMENTS ? x + rand(-0.28, 0.28) : x;
      const baseY =
        startY +
        slope * normX +
        arch * (1 - normX * normX) +
        waveAmp * Math.sin(normX * waveFreq * Math.PI + wavePhase) +
        drift;
      const microTooth = rand(-0.4, 0.4) + (Math.random() < 0.14 ? rand(-1.15, 1.15) : 0);
      const lipWidth = Math.random() < 0.12 ? rand(1.2, 2.05) : rand(0.36, 1.08);
      const v = [px, 0, baseY, microTooth, lipWidth, 0];
      this.applyVertexBend(v, 0);
      return v;
    });
  }

  private tearYAt(xPercent: number): number {
    const f = (clamp(xPercent, 0, 100) / 100) * TEAR_SEGMENTS;
    const idx = Math.min(TEAR_SEGMENTS - 1, Math.floor(f));
    return (
      this.tearVertices[idx][1] +
      (this.tearVertices[idx + 1][1] - this.tearVertices[idx][1]) * (f - idx)
    );
  }

  private steerRemainingTear(steerSlope: number, progress: number, dir: number) {
    const pivotIdx = clamp(
      Math.round((dir > 0 ? progress : 1 - progress) * TEAR_SEGMENTS),
      0,
      TEAR_SEGMENTS,
    );
    for (let i = pivotIdx + dir; i >= 0 && i <= TEAR_SEGMENTS; i += dir) {
      const dist = (Math.abs(i - pivotIdx) * 100) / TEAR_SEGMENTS;
      this.applyVertexBend(this.tearVertices[i], this.tearVertices[pivotIdx][5] + steerSlope * dist);
    }
  }

  private buildLipBand(pts: number[][], dirSign: number) {
    return [...pts, ...pts.slice().reverse().map((q) => [q[0], q[1] + dirSign * q[4]])];
  }

  private measureStage() {
    this.packWidth = this.els.packEl.offsetWidth || 270;
    this.packHeight = this.els.packEl.offsetHeight || 392;
    const dpr = Math.min(this.isCoarsePointer ? 1.5 : 2, window.devicePixelRatio || 1);
    this.els.confettiCanvas.width = Math.floor(window.innerWidth * dpr);
    this.els.confettiCanvas.height = Math.floor(window.innerHeight * dpr);
  }

  private updateTearClips(p: number) {
    const d = this.tearState.dir;
    const tipX = d > 0 ? p * 100 : 100 - p * 100;
    const tipY = this.tearYAt(tipX);
    const tipVert = [tipX, tipY, 0, 0, 0];

    const tornPart = this.tearVertices.filter(([x]) => (d > 0 ? x < tipX : x > tipX));
    const bodyPoly =
      d > 0
        ? [[tipX, 0], [100, 0], [100, 100], [0, 100], ...tornPart, [tipX, tipY]]
        : [[0, 0], [tipX, 0], [tipX, tipY], ...tornPart, [100, 100], [0, 100]];

    this.pouchFaces[0].style.clipPath = polyFromPoints(bodyPoly);
    this.pouchFaces[1].style.clipPath = polyFromPoints(mirrorPointsX(bodyPoly));
    this.els.bodyLipEl.style.clipPath = polyFromPoints(
      this.buildLipBand(d > 0 ? [...tornPart, tipVert] : [tipVert, ...tornPart], 1),
    );

    for (const g of this.gussetSlices) {
      const edgeX = g.sideSign > 0 ? 100 : 0;
      if (d > 0 ? edgeX <= tipX : edgeX >= tipX) {
        g.el.style.top = Math.max(g.defaultTop, this.tearYAt(edgeX) + 1.4).toFixed(2) + "%";
      }
    }

    this.els.tearFlapEl.style.transformOrigin = `${tipX}% ${tipY}%`;
    const sliceW = 100 / this.stripSlices;
    const seamOverlap = 0.25;

    this.stripSegments.forEach((seg, idx) => {
      const lo = d > 0 ? idx * sliceW : Math.max(idx * sliceW, tipX);
      const hi = d > 0 ? Math.min((idx + 1) * sliceW, tipX) : (idx + 1) * sliceW;
      if (hi <= lo) {
        seg.el.hidden = true;
        return;
      }
      seg.el.hidden = false;
      if (!seg.locked) {
        const leftEdge = d < 0 && lo === tipX ? lo : Math.max(0, lo - seamOverlap);
        const rightEdge = d > 0 && hi === tipX ? hi : Math.min(100, hi + seamOverlap);
        const span = [
          [leftEdge, this.tearYAt(leftEdge), 0, 0, 0.8],
          ...this.tearVertices.filter((q) => q[0] > leftEdge && q[0] < rightEdge),
          [rightEdge, this.tearYAt(rightEdge), 0, 0, 0.8],
        ];
        const flapPoly = [[leftEdge, 0], [rightEdge, 0], ...span.slice().reverse()];
        seg.frontEl.style.clipPath = polyFromPoints(flapPoly);
        seg.liningEl.style.clipPath = polyFromPoints(mirrorPointsX(flapPoly));
        seg.lipEl.style.clipPath = polyFromPoints(this.buildLipBand(span, -1));
        seg.locked = d > 0 ? hi < tipX || tipX >= 100 : lo > tipX || tipX <= 0;
      }
    });

    const activeSlice = clamp(
      Math.floor((d > 0 ? tipX - 1e-6 : tipX) / sliceW),
      0,
      this.stripSlices - 1,
    );
    const curlBase = (2.6 + 2.6 * p) * this.curlTightness;
    const flutter = Math.min(1, Math.abs(this.tearState.p.v) * 0.4) * 1.6;
    let matrixChain = "";
    let totalAngle = 0;

    for (let n = 0, k = activeSlice; k >= 0 && k < this.stripSlices; n++, k -= d) {
      const hingePx = (
        ((n ? (d > 0 ? k + 1 : k) * sliceW : tipX) / 100) *
        this.packWidth
      ).toFixed(2);
      const degY =
        d * (curlBase * (0.4 + 0.3 * n) + Math.sin(this.clockSec * 16 + n * 0.9) * flutter);
      const degZ = (d * 0.9 * n) / 4;
      totalAngle += degY;
      matrixChain += `translateX(${hingePx}px) rotateY(${degY.toFixed(2)}deg) rotateZ(${degZ.toFixed(2)}deg) translateX(-${hingePx}px) `;

      const seg = this.stripSegments[k];
      seg.el.style.transform = matrixChain;
      seg.frontShade.style.opacity = Math.min(0.5, Math.abs(totalAngle) / 200).toFixed(2);
      seg.backShade.style.opacity = Math.max(0, 0.34 - Math.abs(totalAngle) / 420).toFixed(2);
    }
  }


  private stageToScreen(x: number, y: number, z = 0): [number, number, number] {
    const persp = 1400 / Math.max(200, 1400 - z);
    return [
      window.innerWidth / 2 + x * persp,
      window.innerHeight * 0.4 + (window.innerHeight * 0.1 + y) * persp,
      persp,
    ];
  }

  private packLocalToStage(lx: number, ly: number, lz: number): [number, number, number] {
    const deg = Math.PI / 180;
    const cx = Math.cos(this.packPose.rx.x * deg),
      sx = Math.sin(this.packPose.rx.x * deg);
    const cy = Math.cos(this.packPose.ry.x * deg),
      sy = Math.sin(this.packPose.ry.x * deg);
    const cz = Math.cos(this.packPose.rz.x * deg),
      sz = Math.sin(this.packPose.rz.x * deg);
    const x0 = ((lx - 50) / 100) * this.packWidth;
    const y0 = ((ly - 50) / 100) * this.packHeight;
    const x1 = x0 * cz - y0 * sz;
    const y1 = x0 * sz + y0 * cz;
    const x2 = x1 * cy + lz * sy;
    const z2 = -x1 * sy + lz * cy;
    return [
      x2 + this.packPose.x.x,
      y1 * cx - z2 * sx + this.packPose.y.x + (this.packFall ? this.packFall.y : 0),
      y1 * sx + z2 * cx,
    ];
  }


  private triggerStageImpact(rarity: string) {
    if (this.prefersReducedMotion) return;
    const cls =
      rarity === "hidden" ? "impact-secret" : rarity === "ur" ? "impact-ultra" : "";
    if (!cls) return;
    this.els.stageEl.classList.remove("impact-ultra", "impact-secret");
    void this.els.stageEl.offsetWidth;
    this.els.stageEl.classList.add(cls);
  }

  private showBanner(kicker: string, title: string, durationMs = 2800) {
    if (this.bannerTimer !== null) window.clearTimeout(this.bannerTimer);
    this.banner = { kicker, title };
    this.emitUi();
    this.bannerTimer = window.setTimeout(() => {
      this.banner = null;
      this.emitUi();
    }, durationMs);
  }

  public startFreshPack(roll: BlindBoxPackRoll, theme?: PackTheme) {
    this.clearFlipTimers();
    for (const c of this.cards) c.el.remove();
    this.cards = [];
    this.zoomedCard = null;
    this.currentRoll = roll;
    this.stageState = "enter";
    this.banner = null;
    if (this.bannerTimer !== null) window.clearTimeout(this.bannerTimer);

    if (theme) {
      this.currentTheme = theme;
    } else {
      const candidates = PACK_THEMES.filter((t) => t !== this.currentTheme);
      this.currentTheme = pickOne(candidates);
    }

    this.els.packEl.style.setProperty("--pack-color", this.currentTheme.color);
    this.els.packEl.style.setProperty("--pack-highlight", this.currentTheme.highlight);
    this.els.packEl.style.setProperty("--pack-shadow", this.currentTheme.shadow);
    this.randomizeFoilShading(this.els.packEl.style);
    this.generateTearLine();

    this.els.packEl.classList.toggle("god-pack", roll.isGodPack);
    this.els.packAuraEl.classList.toggle("god-mode", roll.isGodPack);
    this.els.editionTagEl.textContent = roll.isGodPack
      ? "GOD PACK · HIGH SCORE"
      : `${this.currentTheme.name} · ${this.currentTheme.code}`;

    this.hint = "按住顶部封口横向拖动撕开，或直接点击拆包";

    for (const f of this.pouchFaces) f.style.clipPath = "";
    this.els.bodyLipEl.style.clipPath = "";
    for (const seg of this.stripSegments) {
      seg.el.hidden = true;
      seg.locked = false;
      seg.el.style.transform = "";
    }
    for (const g of this.gussetSlices) g.el.style.top = g.defaultTop + "%";

    this.els.tearFlapEl.className = "bbox-tear-flap";
    this.els.tearFlapEl.style.transform = "";
    this.els.lightJetEl.style.cssText = "";
    this.els.packEl.style.visibility = "";
    this.els.jetAnchorEl.style.visibility = "";
    this.els.packEl.classList.remove("tearing", "wincing", "tugging");
    this.els.sceneEl.classList.remove("flat");

    this.measureStage();
    this.lightJet.init(this.packWidth, this.packHeight);
    if (!this.prefersReducedMotion) {
      this.particles.preloadConfettiPool(roll.isGodPack);
      this.sound.call("packArrive");
    }

    this.els.grabZoneEl.disabled = false;
    this.packFall = null;
    this.stripFlight = null;
    this.dragSession = null;
    this.orbitStartedAt = 0;
    this.tearState.prevP = 0;
    this.tearState.dir = 1;

    for (const s of [
      this.tearState.p,
      this.tearState.zAngle,
      this.tearState.xAngle,
      this.squeezeSpring,
      this.jetGlowSpring,
      ...Object.values(this.packPose),
    ]) {
      s.x = s.to = s.v = 0;
    }
    for (const s of Object.values(this.packPose)) s.configure(0.7, 0.28);

    if (!this.prefersReducedMotion) {
      this.packPose.x.x = window.innerWidth * 0.52;
      this.packPose.y.x = -42;
      this.packPose.ry.x = -190;
      this.packPose.rz.x = 14;
    }

    if (this.enterTimer !== null) window.clearTimeout(this.enterTimer);
    this.enterTimer = window.setTimeout(
      () => {
        this.stageState = "idle";
        this.emitUi();
      },
      this.prefersReducedMotion ? 0 : 720,
    );
    this.emitUi();
  }

  public shakePackPeek() {
    if (
      (this.stageState !== "idle" && this.stageState !== "enter") ||
      this.tearState.p.to > 0.05 ||
      !this.currentRoll
    ) {
      return;
    }
    if (this.clockSec - this.lastShakeAtSec < 0.32) return;
    this.lastShakeAtSec = this.clockSec;

    if (this.stageState === "enter") {
      if (this.enterTimer !== null) window.clearTimeout(this.enterTimer);
      this.stageState = "idle";
    }

    const { maxRank, topRarity, isGodPack } = this.currentRoll;
    const vis = RARITY_VISUALS[topRarity];
    const auraColor = isGodPack ? "rgba(255, 198, 58, 0.78)" : vis.aura;

    this.packPose.rz.v += (Math.random() < 0.5 ? -1 : 1) * (210 + maxRank * 35);
    this.packPose.x.v += (Math.random() < 0.5 ? -1 : 1) * 300;
    this.packPose.y.v -= 170;
    this.squeezeSpring.v += 11;

    this.sound.call("shake", maxRank);

    this.els.packAuraEl.style.setProperty("--peek-aura", auraColor);
    this.els.packAuraEl.classList.add("active");
    if (this.peekAuraTimer !== null) window.clearTimeout(this.peekAuraTimer);
    this.peekAuraTimer = window.setTimeout(() => {
      this.els.packAuraEl.classList.remove("active");
    }, 1350);

    const sparkColor = isGodPack ? "#ffd454" : vis.shockColor;
    for (let i = 0; i < 4; i++) {
      const [wx, wy, wz] = this.packLocalToStage(rand(18, 82), 8, 8);
      const [sx, sy] = this.stageToScreen(wx, wy, wz);
      this.particles.emitScreenSparks(sx, sy, {
        count: 4 + maxRank,
        colors: isGodPack
          ? ["#ffd454", "#ff66dc", "#5ce6ff", "#ffffff"]
          : [sparkColor, "#ffffff"],
        speedMin: 80,
        speedMax: 280 + maxRank * 35,
        gravity: 420,
        lifeMin: 0.3,
        lifeMax: 0.68,
      });
    }

    const label = isGodPack ? "高分全闪气息" : vis.peekName;
    this.hint = `验包感应：封口透出【${label}】`;
    this.emitUi();
  }

  public flipAllRemaining() {
    this.sound.call("click");
    this.clearFlipTimers();
    const pending = this.cards
      .filter((c) => !c.revealed)
      .sort((a, b) => a.entry.rarityRank - b.entry.rarityRank);
    pending.forEach((c, idx) => {
      const id = window.setTimeout(() => {
        if (!this.destroyed && this.cards.includes(c) && !c.revealed) {
          this.flipCard(c);
        }
      }, idx * 145);
      this.flipTimers.push(id);
    });
  }

  public clearZoom() {
    if (!this.zoomedCard) return;
    this.zoomedCard = null;
    this.emitUi();
  }

  private activateTearingFeedback() {
    this.els.packAuraEl.classList.remove("active", "god-mode");
    if (!this.els.packEl.classList.contains("wincing")) this.sound.call("ouch");
    this.els.tearFlapEl.classList.add("visible");
    this.els.packEl.classList.remove("tugging");
    this.els.packEl.classList.add("tearing", "wincing");
  }

  private autoCompleteTear(responseSec: number) {
    this.tearState.p.configure(responseSec);
    this.tearState.p.to = 1;
    this.tearState.zAngle.to = rand(14, 30);
    this.tearState.xAngle.to = -rand(20, 44);
  }

  private triggerPackBurst() {
    if (this.dragSession && this.els.grabZoneEl.hasPointerCapture(this.dragSession.id)) {
      this.els.grabZoneEl.releasePointerCapture(this.dragSession.id);
    }
    this.stageState = "open";
    this.openedAtSec = this.clockSec;
    this.dragSession = null;
    this.els.packAuraEl.classList.remove("active", "god-mode");

    this.tearState.p.x = this.tearState.p.to = 1;
    this.updateTearClips(1);
    this.els.grabZoneEl.disabled = true;

    const isGod = Boolean(this.currentRoll?.isGodPack);
    if (isGod) {
      this.showBanner("HIGH SCORE PACK", "高分神作盲盒包 · 惊喜连发", 3400);
    }

    this.packPose.rx.configure(0.3);
    this.packPose.ry.configure(0.3);
    this.packPose.rx.to = 0;
    this.packPose.ry.to = 0;

    if (this.prefersReducedMotion) {
      this.els.packEl.style.visibility = "hidden";
      this.els.jetAnchorEl.style.visibility = "hidden";
      this.els.tearFlapEl.className = "bbox-tear-flap";
    } else {
      this.stripFlight = {
        x: 0,
        y: 0,
        vx: this.tearState.dir * 245,
        vy: -1880,
        rz: this.tearState.zAngle.x,
        vrz: 520,
        rx: this.tearState.xAngle.x,
        vrx: -320,
      };
      this.packPose.y.v += 320;
      this.packPose.rz.v -= this.tearState.dir * 40;
      this.particles.launchConfetti((lx) => this.tearYAt(lx));

      const [mx, my] = this.stageToScreen(
        this.packPose.x.x,
        this.packPose.y.x - this.packHeight * 0.34,
        20,
      );
      this.particles.pushShockRings(
        {
          x: mx,
          y: my,
          r0: this.packWidth * 0.22,
          r1: this.packWidth * 1.35,
          age: 0,
          life: 0.46,
          color: isGod ? "#ffd454" : "#5ce6ff",
          width: 4.2,
        },
        {
          x: mx,
          y: my,
          r0: this.packWidth * 0.18,
          r1: this.packWidth * 1.65,
          age: -0.05,
          life: 0.52,
          color: "#ff66dc",
          width: 2.8,
        },
      );
      this.particles.emitScreenSparks(mx, my, {
        count: this.isCoarsePointer ? 22 : 38,
        colors: ["#ffd454", "#ffffff", "#5ce6ff", "#ff66dc", "#4fd9a0"],
        speedMin: 180,
        speedMax: 620,
        gravity: 540,
        lifeMin: 0.36,
        lifeMax: 0.78,
        scaleMin: 0.75,
        scaleMax: 1.5,
      });
      this.triggerStageImpact(isGod ? "hidden" : "ur");
    }

    this.spawnPackCards();
    this.sound.call("setRip", 0);
    this.sound.call("burst", isGod);
    if (this.prefersReducedMotion) {
      for (const c of this.cards) this.sound.call("cardLand", c.slot);
    }
    this.hint = "点击或划过卡背翻开盲盒";
    this.emitUi();
  }

  private computeFanSlot(cardObj: CardObj) {
    const total = this.cards.length || 5;
    const offsetIdx = cardObj.slot - (total - 1) / 2;
    const baseW = cardObj.el.offsetWidth || this.packWidth * 0.84;
    const vw = window.innerWidth;
    const vh = window.innerHeight;

    const s = clamp((vw - 64) / (baseW * (1 + Math.max(1, total - 1) * 1.08)), 0.58, 1);
    const scaledW = baseW * s;
    const idealStep =
      total > 1 ? Math.min(scaledW * 1.08, (vw - 48 - scaledW) / (total - 1)) : 0;
    const isTight = total > 1 && idealStep < scaledW;
    const halfEnds = (total - 1) / 2;
    const leanRad = (halfEnds * 7 * Math.PI) / 180;
    const perspBoost = 1400 / (1400 - halfEnds * 40);
    const stepX =
      total <= 1
        ? 0
        : isTight
          ? Math.max(
              6,
              Math.min(
                idealStep,
                (vw / 2 -
                  12 -
                  (scaledW * 0.5 * Math.cos(leanRad) + scaledW * 0.7 * Math.sin(leanRad)) *
                    perspBoost) /
                  (halfEnds * perspBoost),
              ),
            )
          : idealStep;

    return {
      x: offsetIdx * stepX,
      y: -vh * 0.025 + offsetIdx * offsetIdx * (isTight ? 9 : 5) * s,
      z: isTight ? offsetIdx * 40 : 0,
      rz: offsetIdx * (isTight ? 7 : 2),
      s,
    };
  }

  private flipCard(cardObj: CardObj) {
    if (!cardObj || cardObj.revealed) return;
    cardObj.revealed = true;
    cardObj.flippedAt = this.clockSec;
    cardObj.el.classList.remove("unrevealed");
    cardObj.el.classList.add("revealed");

    const { entry } = cardObj;
    const rank = entry.rarityRank;

    cardObj.flip.configure(rank >= 4 ? 0.58 : 0.44, 0.25);
    cardObj.flip.to = 0;

    if (!this.prefersReducedMotion) {
      cardObj.pose.z.v += rank >= 4 ? 540 : 280;
      cardObj.pose.y.v -= rank >= 4 ? 250 : 135;
    } else {
      cardObj.flip.x = 0;
      cardObj.el.classList.add("front-visible");
    }

    this.sound.call("cardFlip", entry.rarity, cardObj.slot);
    this.particles.spawnFlipBurst(cardObj, this.packWidth, (x, y, z) => this.stageToScreen(x, y, z));
    this.triggerStageImpact(entry.rarity);

    if (rank >= 4) {
      this.showBanner(
        entry.rarity === "hidden" ? "HIDDEN RARE HIT" : "UR RARE HIT",
        `${entry.rarity === "hidden" ? "秘藏编号款" : "全息虹彩"} · ${entry.title}`,
      );
    }

    const remaining = this.cards.filter((c) => !c.revealed).length;
    if (remaining === 0) {
      this.hint = "点击任意已翻开的卡牌放大检视并前往详情页";
    }
    this.emitUi();
  }

  private spawnPackCards() {
    this.zoomedCard = null;
    const entries = this.currentRoll?.entries ?? [];
    const maxTearY = Math.max(...this.tearVertices.map((q) => q[1]));

    this.cards = entries.map((entry, idx) => {
      const vis = RARITY_VISUALS[entry.rarity];
      const el = document.createElement("div");
      el.className = `bbox-card rarity-${entry.rarity} unrevealed${entry.foilVariant ? ` variant-${entry.foilVariant.key}` : ""}`;
      el.style.setProperty("--card-frame-bg", vis.frameBg);
        el.style.setProperty("--card-edge-color", vis.edgeColor);
      el.style.setProperty("--card-text-color", vis.textColor);
      el.style.setProperty("--card-window-bg", vis.windowBg);
      el.style.setProperty("--aura-color", vis.aura);
      el.innerHTML = buildMediaCardMarkup(entry);
      el.setAttribute("role", "button");
      el.setAttribute("aria-label", "未翻开的盲盒卡牌，点击翻开。");
      el.style.zIndex = String(entries.length - idx);
      el.tabIndex = 0;

      const cardObj: CardObj = {
        el,
        entry,
        idx,
        slot: entries.length - 1 - idx,
        faceEl: el.querySelector<HTMLElement>(".bbox-card-face")!,
        phase: "inside",
        revealed: false,
        frontShown: false,
        flippedAt: -10,
        hovered: false,
        wasHovered: false,
        elevated: false,
        hx: 0.5,
        hy: 0.5,
        depthRank: idx + 1,
        flip: new SpringValue(180, 0.46, 0.24),
        pose: createSpringGroup(
          {
            x: this.packPose.x.x,
            y: this.packPose.y.x + this.packHeight * ((maxTearY + 39.0) / 100 - 0.5),
            z: 3.5 - idx * 1.75,
            rx: 0,
            ry: 0,
            rz: this.packPose.rz.x,
            s: 0.94,
          },
          0.55,
          0.22,
        ),
      };

      el.addEventListener("click", (e) => {
        if (cardObj.phase !== "fanned") return;
        e.stopPropagation();
        if (!cardObj.revealed) {
          this.flipCard(cardObj);
          return;
        }
        if (this.clockSec - cardObj.flippedAt < 0.24) return;
        this.sound.call("click");
        this.zoomedCard = this.zoomedCard === cardObj ? null : cardObj;
        this.emitUi();
      });

      return cardObj;
    });

    for (const c of this.cards.slice().reverse()) this.els.sceneEl.append(c.el);

    if (this.prefersReducedMotion) {
      for (const c of this.cards) {
        c.phase = "fanned";
        c.fan = this.computeFanSlot(c);
        c.el.classList.add("settled");
        for (const [k, val] of Object.entries(c.fan)) {
          (c.pose as Record<string, SpringValue>)[k].x = (
            c.pose as Record<string, SpringValue>
          )[k].to = val;
        }
      }
    }
  }

  private beginCardOrbit() {
    this.orbitStartedAt = this.clockSec;
    this.els.sceneEl.classList.add("flat");
    this.sound.call("swirl", ORBIT_DURATION);

    for (const c of this.cards) {
      const p = c.pose;
      const f = (c.fan = this.computeFanSlot(c));
      c.phase = "orbit";
      c.orbitStart = this.clockSec + c.idx * 0.03;
      c.startX = p.x.x;
      c.startY = p.y.x;
      c.ejectVy = p.y.v;
      c.startRz = p.rz.x;
      c.ringAngle = (-c.slot * 2 * Math.PI) / Math.max(1, this.cards.length);
      c.endAngle = Math.PI / 2 - (c.slot - (this.cards.length - 1) / 2) * 0.55;
      c.landAt = c.orbitStart + ORBIT_DURATION;
      p.s.to = f.s;
      for (const k of Object.keys(p) as (keyof typeof p)[]) {
        if (k !== "s") p[k].k = p[k].c = p[k].v = 0;
      }
    }
  }

  private stepCardOrbit(c: CardObj) {
    const p = c.pose;
    const f = c.fan!;
    const u = clamp((this.clockSec - c.orbitStart!) / ORBIT_DURATION, 0, 1);
    const easeTurn = 1 - Math.pow(1 - u, 2);
    const blendFan = smoothStep(0.52, 1, u);
    const ringWeight = Math.sin(Math.min(1, u / 0.42) * (Math.PI / 2)) * (1 - blendFan);

    const angle = c.endAngle! + (1 - easeTurn) * (c.ringAngle! - c.endAngle! + Math.PI * 2.5);
    const sinA = Math.sin(angle);
    const cosA = Math.cos(angle);
    const radiusX = Math.min(window.innerWidth * 0.33, 420);
    const decelY =
      c.startY! +
      (c.ejectVy! / 9) * (1 - Math.exp(-9 * Math.max(0, this.clockSec - c.orbitStart!)));
    const centerY = decelY + (-window.innerHeight * 0.025 - decelY) * smoothStep(0, 0.42, u);

    p.x.x = c.startX! * (1 - blendFan) + f.x * blendFan + cosA * radiusX * ringWeight;
    p.y.x = centerY * (1 - blendFan) + f.y * blendFan + sinA * radiusX * 0.2 * ringWeight;
    p.z.x = f.z * blendFan + sinA * 300 * ringWeight;
    p.rz.x = c.startRz! * (1 - blendFan) + f.rz * blendFan - cosA * 8 * ringWeight;
    p.ry.x = -cosA * 26 * ringWeight;
    p.rx.x = 7 * ringWeight;

    if (u === 1) {
      c.phase = "fanned";
      c.el.classList.add("settled");
      for (const k of Object.keys(p) as (keyof typeof p)[]) p[k].configure(0.5, 0.22);
      this.sound.call("cardLand", c.slot);
    }
  }

  private hitTestHoveredCard(): CardObj | null {
    if (this.zoomedCard) {
      const cardW = this.packWidth * 0.84 * 1.38;
      const cardH = cardW * 1.4;
      this.zoomedCard.hx = clamp((this.pointer.x - window.innerWidth / 2) / cardW + 0.5, 0, 1);
      this.zoomedCard.hy = clamp(
        (this.pointer.y - window.innerHeight * 0.46) / cardH + 0.5,
        0,
        1,
      );
      return this.zoomedCard;
    }

    let picked: CardObj | null = null;
    for (const c of this.cards) {
      if (c.phase !== "fanned" || !c.fan) continue;
      const f = c.fan;
      const persp = 1400 / (1400 - f.z);
      const rad = (f.rz * Math.PI) / 180;
      const cos = Math.cos(rad);
      const sin = Math.sin(rad);
      const w = this.packWidth * 0.84 * f.s * persp;
      const h = w * 1.4;
      const dx = this.pointer.x - (window.innerWidth / 2 + f.x * persp);
      const dy =
        this.pointer.y - (window.innerHeight * 0.4 + (window.innerHeight * 0.1 + f.y) * persp);
      const hx = (dx * cos + dy * sin) / w + 0.5;
      const hy = (dy * cos - dx * sin) / h + 0.5;
      if (hx >= 0 && hx <= 1 && hy >= 0 && hy <= 1 && (!picked || f.z >= picked.fan!.z)) {
        picked = c;
        c.hx = hx;
        c.hy = hy;
      }
    }
    return picked;
  }

  private bindEvents() {
    const { grabZoneEl, stageEl } = this.els;

    const onGrabDown = (e: PointerEvent) => {
      this.sound.unlock();
      if (e.button !== 0 || this.dragSession) return;
      if (this.stageState === "enter") {
        if (this.enterTimer !== null) window.clearTimeout(this.enterTimer);
        this.stageState = "idle";
        this.squeezeSpring.v -= 6;
        for (const s of Object.values(this.packPose)) s.configure(0.28, 0.25);
      }
      if (this.stageState !== "idle") return;
      grabZoneEl.setPointerCapture(e.pointerId);
      this.sound.call("grab");
      this.dragSession = {
        id: e.pointerId,
        x0: e.clientX,
        y0: e.clientY,
        p0: this.tearState.p.to,
        moved: false,
        dy: 0,
        steer: 0,
      };
    };

    const onGrabMove = (e: PointerEvent) => {
      if (!this.dragSession || e.pointerId !== this.dragSession.id || this.stageState !== "idle") {
        return;
      }
      if (e.pointerType === "mouse" && !e.buttons) {
        endDrag(e);
        return;
      }
      const dx = e.clientX - this.dragSession.x0;
      let dy = e.clientY - this.dragSession.y0;

      if (!this.dragSession.moved) {
        if (Math.hypot(dx, dy) < 6) return;
        this.dragSession.moved = true;
        this.tearState.p.configure(0.1);
        this.els.packEl.classList.add("tugging");
      }

      if (this.tearState.p.to === 0) {
        this.dragSession.dy = dy;
        if (Math.abs(dx) < 8 || Math.abs(dx) < Math.abs(dy) * 0.5) return;
        this.tearState.dir = dx < 0 ? -1 : 1;
        this.dragSession.y0 = e.clientY;
        dy = 0;
      }

      this.activateTearingFeedback();
      const deltaP =
        (this.dragSession.p0 ? Math.abs(dx) : dx * this.tearState.dir) / (this.packWidth * 0.85);
      this.tearState.p.to = clamp(this.dragSession.p0 + deltaP, this.tearState.p.to, 1);
      this.tearState.zAngle.to = 6 + this.tearState.p.to * 14 + clamp(-dy * 0.16, -6, 22);
      this.tearState.xAngle.to = -(8 + this.tearState.p.to * 22) - clamp(-dy * 0.2, 0, 24);

      const targetSteer =
        clamp(dy / Math.max(60, Math.abs(dx)), -0.7, 0.7) * (this.packWidth / this.packHeight);
      this.dragSession.steer += (targetSteer - this.dragSession.steer) * 0.3;
      this.steerRemainingTear(this.dragSession.steer, this.tearState.p.x, this.tearState.dir);
    };

    const endDrag = (e?: PointerEvent) => {
      if (!this.dragSession || (e && e.pointerId !== this.dragSession.id)) return;
      this.didDragMove = this.dragSession.moved;
      this.dragSession = null;
      if (!this.didDragMove || this.stageState !== "idle") return;

      if (this.tearState.p.to > 0.54) {
        this.autoCompleteTear(0.18);
        return;
      }
      this.sound.call(this.els.packEl.classList.contains("wincing") ? "relief" : "boing");
      this.els.packEl.classList.remove("tearing", "wincing", "tugging");
      this.tearState.zAngle.to = 3 + this.tearState.p.to * 10;
      this.tearState.xAngle.to = -this.tearState.p.to * 14;
    };

    const onGrabClick = (e: MouseEvent) => {
      this.sound.unlock();
      if (this.didDragMove && e.detail) {
        this.didDragMove = false;
        return;
      }
      if (this.stageState !== "idle") return;
      if (!this.tearState.p.to) this.tearState.dir = Math.random() < 0.5 ? -1 : 1;
      this.activateTearingFeedback();
      this.autoCompleteTear(this.tearState.p.to ? 0.18 : 0.46);
    };

    const onStageClick = () => {
      if (this.zoomedCard) {
        this.zoomedCard = null;
        this.emitUi();
      }
    };

    const onPointerMove = (e: PointerEvent) => {
      const vx = Math.abs(e.clientX - this.pointer.prevX);
      this.pointer.prevX = e.clientX;
      this.pointer.x = e.clientX;
      this.pointer.y = e.clientY;
      this.pointer.inside = true;

      if (this.stageState === "idle" && !this.dragSession && this.tearState.p.to === 0) {
        if (vx > 34) {
          this.pointerShakeEnergy += vx;
          if (this.pointerShakeEnergy > 300) {
            this.pointerShakeEnergy = 0;
            this.shakePackPeek();
          }
        }
      }

      if (this.stageState === "spread" && this.pointer.down && !this.zoomedCard) {
        const hit = this.hitTestHoveredCard();
        if (hit && hit.phase === "fanned" && !hit.revealed) {
          this.flipCard(hit);
        }
      }
    };

    const onPointerDown = (e: PointerEvent) => {
      this.pointer.x = e.clientX;
      this.pointer.y = e.clientY;
      this.pointer.prevX = e.clientX;
      this.pointer.inside = true;
      this.pointer.down = true;
    };

    const onPointerUp = () => {
      this.pointer.down = false;
    };

    const onResize = () => {
      if (!window.innerWidth || !window.innerHeight) return;
      this.measureStage();
      this.lightJet.fitBounds(this.packWidth, this.packHeight);
      if (this.stageState === "idle" && this.tearState.p.x > 0) {
        this.updateTearClips(Math.min(1, this.tearState.p.x));
      }
      for (const c of this.cards) {
        if (c.fan) c.fan = this.computeFanSlot(c);
      }
    };

    const onVisibility = () => {
      this.docVisible = !document.hidden;
      this.syncLoop();
    };
    const onFocus = () => {
      this.winFocused = true;
      this.syncLoop();
    };
    const onBlur = () => {
      this.winFocused = false;
      this.pointer.down = false;
      this.syncLoop();
    };

    grabZoneEl.addEventListener("pointerdown", onGrabDown);
    grabZoneEl.addEventListener("pointermove", onGrabMove);
    grabZoneEl.addEventListener("pointerup", endDrag);
    grabZoneEl.addEventListener("pointercancel", endDrag);
    grabZoneEl.addEventListener("lostpointercapture", endDrag);
    grabZoneEl.addEventListener("click", onGrabClick);
    stageEl.addEventListener("click", onStageClick);
    window.addEventListener("pointermove", onPointerMove);
    window.addEventListener("pointerdown", onPointerDown);
    window.addEventListener("pointerup", onPointerUp);
    window.addEventListener("pointercancel", onPointerUp);
    window.addEventListener("resize", onResize);
    document.addEventListener("visibilitychange", onVisibility);
    window.addEventListener("focus", onFocus);
    window.addEventListener("blur", onBlur);

    this.cleanups.push(() => {
      grabZoneEl.removeEventListener("pointerdown", onGrabDown);
      grabZoneEl.removeEventListener("pointermove", onGrabMove);
      grabZoneEl.removeEventListener("pointerup", endDrag);
      grabZoneEl.removeEventListener("pointercancel", endDrag);
      grabZoneEl.removeEventListener("lostpointercapture", endDrag);
      grabZoneEl.removeEventListener("click", onGrabClick);
      stageEl.removeEventListener("click", onStageClick);
      window.removeEventListener("pointermove", onPointerMove);
      window.removeEventListener("pointerdown", onPointerDown);
      window.removeEventListener("pointerup", onPointerUp);
      window.removeEventListener("pointercancel", onPointerUp);
      window.removeEventListener("resize", onResize);
      document.removeEventListener("visibilitychange", onVisibility);
      window.removeEventListener("focus", onFocus);
      window.removeEventListener("blur", onBlur);
    });
  }

  private tick = (nowMs: number) => {
    this.rafId = 0;
    if (!this.canRunLoop()) return;
    const dt = Math.min(0.05, (nowMs - this.lastFrameMs) / 1000);
    this.lastFrameMs = nowMs;
    this.clockSec += dt;
    this.pointerShakeEnergy *= Math.exp(-dt * 4.5);

    const motionScale = this.prefersReducedMotion ? 0 : 1;
    const isBeingTorn = this.els.packEl.classList.contains("tearing");
    const verticalTug =
      motionScale && this.dragSession?.moved && !this.tearState.p.to
        ? Math.sign(this.dragSession.dy) *
          170 *
          (1 - 1 / (1 + Math.abs(this.dragSession.dy) / 170))
        : 0;

    this.squeezeSpring.to = verticalTug
      ? -Math.abs(verticalTug) / 90
      : isBeingTorn && this.stageState === "idle"
        ? motionScale
        : 0;

    if (this.stageState === "enter" || this.stageState === "idle") {
      const dragDamp = this.dragSession?.moved ? 0.25 : 1;
      const tiltFactor = dragDamp * (this.prefersReducedMotion ? 0.5 : 1);
      const nx = this.pointer.inside
        ? clamp((this.pointer.x / window.innerWidth) * 2 - 1, -1, 1)
        : 0;
      const ny = this.pointer.inside
        ? clamp((this.pointer.y / window.innerHeight) * 2 - 1, -1, 1)
        : 0;

      this.packPose.y.to = Math.sin(this.clockSec * 1.4) * 7 * motionScale + verticalTug;
      this.packPose.ry.to = nx * 22 * tiltFactor;
      this.packPose.rx.to = -ny * 16 * tiltFactor - this.squeezeSpring.x * 6;
      this.packPose.rz.to =
        Math.sin(this.clockSec * 0.9) * 1.6 * motionScale -
        (isBeingTorn && this.tearState.p.x > 0
          ? this.tearState.dir * this.tearState.p.x * 3
          : 0);

      if (
        this.stageState === "idle" &&
        !this.dragSession &&
        this.tearState.p.to < 1 &&
        motionScale &&
        this.clockSec > this.nextIdleNudgeSec
      ) {
        this.packPose.rz.v += (Math.random() < 0.5 ? -1 : 1) * 64;
        if (this.tearState.p.to > 0) this.tearState.zAngle.v += 110;
        this.nextIdleNudgeSec = this.clockSec + rand(4.2, 7.0);
      }
    }

    const allSprings: SpringValue[] = [
      ...Object.values(this.packPose),
      this.tearState.p,
      this.tearState.zAngle,
      this.tearState.xAngle,
      this.squeezeSpring,
      this.jetGlowSpring,
      ...this.lightJet.getGrowthSprings(),
      ...this.cards.flatMap((c) => [...Object.values(c.pose), c.flip]),
    ];
    const substeps = Math.max(1, Math.ceil(dt * 240));
    const subDt = dt / substeps;
    for (let s = 0; s < substeps; s++) {
      for (const sp of allSprings) sp.step(subDt);
    }

    if (this.stageState === "idle" && this.tearState.p.x > 0) {
      const p = Math.min(1, this.tearState.p.x);
      const dp = p - this.tearState.prevP;
      this.tearState.prevP = p;

      this.sound.call(
        "setRip",
        dp > 0 ? Math.pow(dp / Math.max(dt, 0.004) / 4, 0.6) : 0,
      );

      if (dp > 0 && motionScale) {
        this.packPose.rz.v += rand(-1, 1) * Math.min(dp, 0.02) * 880;
        this.packPose.y.v += dp * 410;
        this.tearState.zAngle.v += dp * 290;
        this.squeezeSpring.v += dp * 19;
        this.lightJet.kickActive(dp * 6);

        this.sparkCarry += dp * 44;
        const emitCount = Math.min(6, Math.floor(this.sparkCarry));
        if (emitCount > 0) {
          this.sparkCarry -= emitCount;
          const tipX = this.tearState.dir > 0 ? p * 100 : 100 - p * 100;
          const tipY = this.tearYAt(tipX);
          const [wx, wy, wz] = this.packLocalToStage(tipX, tipY, 8);
          const [sx, sy] = this.stageToScreen(wx, wy, wz);
          this.particles.emitScreenSparks(sx, sy, {
            count: emitCount,
            colors: ["#ffffff", "#dce8ff", "#ffd454", "#5ce6ff", "#ff66dc"],
            speedMin: 70,
            speedMax: 250,
            gravity: 640,
            lifeMin: 0.18,
            lifeMax: 0.42,
            scaleMin: 0.45,
            scaleMax: 0.95,
          });
        }
      }

      if (dp > 0 || Math.abs(this.tearState.p.v) > 0.001) {
        this.updateTearClips(p);
      }

      const breeze = this.dragSession
        ? 0
        : motionScale *
          (Math.sin(this.clockSec * 5.3) + Math.sin(this.clockSec * 8.7) * 0.5);
      this.els.tearFlapEl.style.transform = `rotateZ(${(this.tearState.zAngle.x + breeze) * this.tearState.dir}deg) rotateX(${this.tearState.xAngle.x + breeze * 1.5}deg)`;

      if (p > 0.985 && this.tearState.p.to >= 1) {
        this.triggerPackBurst();
      }
    }

    this.jetGlowSpring.to =
      (this.stageState === "idle" && this.tearState.p.x > 0) ||
      ((this.stageState === "open" || this.stageState === "spread") &&
        !this.prefersReducedMotion &&
        !this.lightJet.drained)
        ? 1
        : 0;
    if (this.jetGlowSpring.x > 0.003 || this.jetGlowSpring.to) {
      this.els.lightJetEl.style.opacity = this.jetGlowSpring.x.toFixed(3);
      this.lightJet.step(dt, {
        clockSec: this.clockSec,
        openedAtSec: this.openedAtSec,
        stageState: this.stageState,
        tearDir: this.tearState.dir,
        tearP: this.tearState.p.x,
        packWidth: this.packWidth,
        packHeight: this.packHeight,
        anchorY: this.jetAnchorFrozen.y,
        anchorRz: this.jetAnchorFrozen.rz,
      });
    }

    if (this.stripFlight) {
      this.stripFlight.vy += 2600 * dt;
      this.stripFlight.x += this.stripFlight.vx * dt;
      this.stripFlight.y += this.stripFlight.vy * dt;
      this.stripFlight.rz += this.stripFlight.vrz * dt;
      this.stripFlight.rx += this.stripFlight.vrx * dt;
      this.els.tearFlapEl.style.transform = `translate3d(${this.stripFlight.x}px, ${this.stripFlight.y}px, 0) rotateZ(${this.stripFlight.rz * this.tearState.dir}deg) rotateX(${this.stripFlight.rx}deg)`;
      if (this.clockSec - this.openedAtSec > 1.6) {
        this.stripFlight = null;
        this.els.tearFlapEl.className = "bbox-tear-flap";
      }
    }

    if (
      this.stageState === "open" &&
      !this.packFall &&
      !this.prefersReducedMotion &&
      this.clockSec - this.openedAtSec > 0.02
    ) {
      this.packFall = { y: 0, v: (1500 * this.packHeight) / 420 };
    }
    if (this.packFall && this.packFall.y < window.innerHeight) {
      this.packFall.v += 2800 * dt;
      this.packFall.y += this.packFall.v * dt;
      this.packPose.rz.to = this.tearState.dir * 9;
    }

    if (this.els.packEl.style.visibility !== "hidden") {
      const fallY = this.packFall ? this.packFall.y : 0;
      this.els.packEl.style.transform =
        `translate3d(${this.packPose.x.x}px, ${this.packPose.y.x + fallY}px, 0) ` +
        `rotateX(${this.packPose.rx.x}deg) rotateY(${this.packPose.ry.x}deg) rotateZ(${this.packPose.rz.x}deg) ` +
        `scale3d(${1 + 0.03 * this.squeezeSpring.x}, ${1 - 0.06 * this.squeezeSpring.x}, 1)`;

      if (!this.packFall) {
        this.els.packEl.style.setProperty(
          "--glint-x",
          clamp(-this.packPose.ry.x * 0.12, -1.5, 3).toFixed(2),
        );
        this.els.packEl.style.setProperty(
          "--glint-op",
          clamp(0.8 - this.packPose.ry.x * 0.012, 0.45, 1).toFixed(2),
        );
        this.els.packEl.style.setProperty(
          "--shine-pos",
          clamp(50 + this.packPose.ry.x * 1.2, 20, 80).toFixed(1),
        );
        this.els.packEl.style.setProperty(
          "--shine-op",
          clamp(0.85 + this.packPose.rx.x * 0.015, 0.5, 1).toFixed(2),
        );
      }
      if (fallY > window.innerHeight) this.els.packEl.style.visibility = "hidden";
    }

    if (!this.packFall) {
      this.jetAnchorFrozen = {
        y: this.packPose.y.x,
        rx: this.packPose.rx.x,
        ry: this.packPose.ry.x,
        rz: this.packPose.rz.x,
        sq: this.squeezeSpring.x,
      };
      this.els.jetAnchorEl.style.transform = this.els.packEl.style.transform;
    } else if (
      Math.abs(this.jetAnchorFrozen.rz) +
        Math.abs(this.jetAnchorFrozen.rx) +
        Math.abs(this.jetAnchorFrozen.sq) >
      0.01
    ) {
      const decay = Math.exp(-dt / 0.05);
      this.jetAnchorFrozen.rz *= decay;
      this.jetAnchorFrozen.rx *= decay;
      this.jetAnchorFrozen.ry *= decay;
      this.jetAnchorFrozen.sq *= decay;
      this.els.jetAnchorEl.style.transform =
        `translate3d(${this.packPose.x.x}px, ${this.jetAnchorFrozen.y}px, 0) ` +
        `rotateX(${this.jetAnchorFrozen.rx}deg) rotateY(${this.jetAnchorFrozen.ry}deg) rotateZ(${this.jetAnchorFrozen.rz}deg) ` +
        `scale3d(${1 + 0.03 * this.jetAnchorFrozen.sq}, ${1 - 0.06 * this.jetAnchorFrozen.sq}, 1)`;
    }

    this.els.groundShadowEl.style.transform = `translate3d(${this.packPose.x.x}px, ${this.packHeight / 2 + 26}px, 0) scale(${1 - this.packPose.y.x / 300})`;
    this.els.groundShadowEl.style.opacity = String(
      this.stageState === "enter" || this.stageState === "idle"
        ? clamp(1 - Math.abs(this.packPose.x.x) / 300, 0, 1)
        : this.packFall
          ? clamp(1 - this.packFall.y / 160, 0, 1)
          : 0,
    );

    if (this.stageState === "open" && !this.orbitStartedAt && this.prefersReducedMotion) {
      this.orbitStartedAt = this.clockSec;
      this.els.sceneEl.classList.add("flat");
    }
    if (
      this.stageState === "open" &&
      !this.orbitStartedAt &&
      !this.prefersReducedMotion &&
      this.cards.length &&
      this.cards.every((c) => c.phase === "ejected")
    ) {
      const mouthY =
        this.packPose.y.x +
        (this.packFall ? this.packFall.y : 0) +
        this.packHeight * (Math.max(...this.tearVertices.map((q) => q[1])) / 100 - 0.5);
      const cardHeightApprox = this.packWidth * 1.176;
      if (this.cards.every((c) => c.pose.y.x + cardHeightApprox * 0.36 < mouthY)) {
        this.beginCardOrbit();
      }
    }

    for (const c of this.cards) {
      if (c.phase === "orbit") this.stepCardOrbit(c);
    }

    [...this.cards]
      .sort((a, b) => a.pose.z.x - b.pose.z.x)
      .forEach((c, rankIdx) => {
        c.depthRank = rankIdx + 1;
      });

    const hoveredTarget =
      this.stageState === "spread" && this.pointer.inside ? this.hitTestHoveredCard() : null;

    for (const c of this.cards) {
      const p = c.pose;
      const sinceOpen = this.clockSec - this.openedAtSec;

      if (c.phase === "inside" && !this.prefersReducedMotion && sinceOpen > c.idx * 0.022) {
        c.phase = "ejected";
        p.s.to = 1;
        p.y.k = 0;
        p.y.c = 1.2;
        p.y.v = (-rand(1260, 1450) * this.packHeight) / 420;
      }

      if (!c.frontShown && c.flip.x < 90) {
        c.frontShown = true;
        c.el.classList.add("front-visible");
      }

      if (c.phase === "fanned" && c.fan) {
        const isZoomed = this.zoomedCard === c;
        const active = isZoomed || c === hoveredTarget;
        c.hovered = active;

        if (active !== c.wasHovered) {
          c.wasHovered = active;
          c.el.classList.toggle("hovered", active);
          if (active) {
            if (!c.revealed && c.entry.rarityRank >= 2) {
              this.sound.call("cardTease", c.entry.rarity, c.slot);
            } else {
              this.sound.call("cardHover", c.slot);
            }
          }
        }

        const f = c.fan;
        const idleWave = this.clockSec * 0.8 + c.idx * 1.9;
        const suspenseTremor =
          !c.revealed && active && motionScale && c.entry.rarityRank >= 3
            ? Math.sin(this.clockSec * 44) * (c.entry.rarityRank - 1.5) * 0.55
            : 0;

        if (isZoomed) {
          const cardBaseW = this.packWidth * 0.84;
          const cardBaseH = cardBaseW * 1.4;
          const targetZ = 240;
          const persp = 1400 / (1400 - targetZ);
          const maxScaleW = (window.innerWidth * 0.68) / (cardBaseW * persp);
          const maxScaleH = ((window.innerHeight - 190) * 0.86) / (cardBaseH * persp);
          p.x.to = 0;
          p.y.to = -window.innerHeight * 0.045;
          p.z.to = targetZ;
          p.rz.to = 0;
          p.s.to = clamp(Math.min(1.22, maxScaleW, maxScaleH), 0.72, 1.22);
          p.rx.to = (0.5 - c.hy) * 20;
          p.ry.to = (c.hx - 0.5) * 24;
        } else if (this.zoomedCard) {
          p.x.to = f.x * 1.14;
          p.y.to = f.y + 34;
          p.z.to = -220;
          p.rz.to = f.rz;
          p.s.to = f.s * 0.84;
          p.rx.to = 0;
          p.ry.to = 0;
        } else {
          const tiltSign = c.revealed ? 1 : -1;
          p.x.to = f.x;
          p.s.to = f.s;
          p.y.to = f.y + (active ? -18 : Math.sin(idleWave * 1.2) * 5 * motionScale);
          p.z.to = f.z + (active ? 115 : 0);
          p.rz.to = (active ? f.rz * 0.3 : f.rz) + suspenseTremor;
          p.rx.to = active
            ? (0.5 - c.hy) * 32
            : Math.cos(idleWave * 0.9) * 4 * motionScale;
          p.ry.to = active
            ? (c.hx - 0.5) * 36 * tiltSign
            : Math.sin(idleWave) * 8 * motionScale;
        }
      }

      const isFree = c.phase === "fanned" || c.phase === "orbit";
      const rx = isFree ? p.rx.x - clamp(p.y.v * 0.006, -8, 8) : this.packPose.rx.x;
      const tiltRy = isFree ? p.ry.x + clamp(p.x.v * 0.008, -12, 12) : this.packPose.ry.x;
      const totalRy = tiltRy + c.flip.x;

      c.el.style.transform =
        `translate3d(${p.x.x}px, ${p.y.x}px, ${p.z.x}px) ` +
        `rotateZ(${p.rz.x}deg) rotateX(${rx}deg) rotateY(${totalRy}deg) scale(${p.s.x})`;

      if (isFree && c.fan) {
        c.elevated =
          this.zoomedCard === c ||
          (!this.zoomedCard && (c.hovered || (c.elevated && p.z.x > c.fan.z + 30)));
      }
      c.el.classList.toggle("is-zoomed", this.zoomedCard === c);
      c.el.classList.toggle("is-dimmed", Boolean(this.zoomedCard && this.zoomedCard !== c));
      c.el.style.zIndex = String(
        this.zoomedCard === c
          ? 40
          : this.zoomedCard
            ? 1 + c.idx
            : c.elevated
              ? 15
              : c.phase === "orbit"
                ? c.depthRank
                : this.cards.length - c.idx,
      );

      if (c.phase === "fanned" && c.frontShown) {
        const nx = clamp(tiltRy / 24, -1, 1);
        const ny = clamp(rx / 24, -1, 1);
        c.faceEl.style.setProperty("--px", (50 + nx * 50).toFixed(1));
        c.faceEl.style.setProperty("--py", (50 - ny * 50).toFixed(1));
        c.faceEl.style.setProperty("--hyp", Math.min(1, Math.hypot(nx, ny)).toFixed(3));
      }
    }

    if (
      this.stageState === "open" &&
      this.orbitStartedAt &&
      this.clockSec > this.orbitStartedAt + (this.prefersReducedMotion ? 0.1 : ORBIT_DURATION + 0.2)
    ) {
      this.stageState = "spread";
      this.emitUi();
    }

    this.particles.render(
      dt,
      this.packHeight,
      (lx) => this.tearYAt(lx),
      (lx, ly, lz) => this.packLocalToStage(lx, ly, lz),
    );
    if (this.canRunLoop()) {
      this.rafId = requestAnimationFrame(this.tick);
    }
  };


  public destroy() {
    this.destroyed = true;
    if (this.rafId) {
      cancelAnimationFrame(this.rafId);
      this.rafId = 0;
    }
    this.clearFlipTimers();
    if (this.bannerTimer !== null) window.clearTimeout(this.bannerTimer);
    if (this.enterTimer !== null) window.clearTimeout(this.enterTimer);
    if (this.peekAuraTimer !== null) window.clearTimeout(this.peekAuraTimer);
    for (const fn of this.cleanups) fn();
    this.cleanups = [];
    for (const c of this.cards) c.el.remove();
    this.cards = [];
    for (const g of this.gussetSlices) g.el.remove();
    this.gussetSlices = [];
    for (const seg of this.stripSegments) seg.el.remove();
    this.stripSegments = [];
    this.lightJet.destroy();
    this.particles.destroy();
  }
}