import { RARITY_VISUALS } from "./packThemes";
import {
  clamp,
  pickOne,
  RAINBOW_PALETTE,
  rand,
  type CardObj,
  type ShockRing,
  type SparkEmitOptions,
} from "./blindBoxStageTypes";

/** Canvas 2D 纸屑、撕口火花与翻牌冲击波子系统（从 BlindBoxStageEngine 拆出）。 */
export class BlindBoxParticleSystem {
  private canvas: HTMLCanvasElement;
  private ctx2d: CanvasRenderingContext2D;
  private prefersReducedMotion: boolean;
  private isCoarsePointer: boolean;

  private confettiShapes: Path2D[] = [];
  private starSparkPath: Path2D;
  private confettiBits: Record<string, any>[] = [];
  private sparkParticles: Record<string, any>[] = [];
  private shockRings: ShockRing[] = [];
  private hasActiveConfetti = false;
  private dirty = false;

  constructor(
    canvas: HTMLCanvasElement,
    prefersReducedMotion: boolean,
    isCoarsePointer: boolean,
  ) {
    this.canvas = canvas;
    this.ctx2d = canvas.getContext("2d")!;
    this.prefersReducedMotion = prefersReducedMotion;
    this.isCoarsePointer = isCoarsePointer;

    const c0 = new Path2D();
    c0.arc(0, 0, 4.4, 0, Math.PI * 2);
    const c1 = new Path2D();
    c1.roundRect(-3.4, -6, 6.8, 12, 2);
    const c2 = new Path2D("M0-6 1.3-1.3 6 0 1.3 1.3 0 6-1.3 1.3-6 0-1.3-1.3Z");
    this.confettiShapes = [c0, c1, c2];
    this.starSparkPath = new Path2D("M0-7 1.4-1.4 7 0 1.4 1.4 0 7-1.4 1.4-7 0-1.4-1.4Z");
  }

  public resize() {
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    this.canvas.width = Math.floor(window.innerWidth * dpr);
    this.canvas.height = Math.floor(window.innerHeight * dpr);
  }

  public preloadConfettiPool(isGodPack = false) {
    this.confettiBits = [];
    this.hasActiveConfetti = false;
    const count = this.isCoarsePointer ? 100 : isGodPack ? 220 : 170;
    const colors = isGodPack
      ? ["#ffd454", "#fff4b8", "#ff66dc", "#5ce6ff", "#a288ff", "#ffffff"]
      : [...RAINBOW_PALETTE, "#ffffff"];
    for (let i = 0; i < count; i++) {
      this.confettiBits.push({ shapeIdx: i % 3, color: colors[i % colors.length] });
    }
  }

  public launchConfetti(tearYAt: (lx: number) => number) {
    this.hasActiveConfetti = this.confettiBits.length > 0;
    this.confettiBits.forEach((bit, i) => {
      if (bit.age !== undefined) return;
      const lx = rand(6, 94);
      const termVel = 260 + 400 * Math.pow(Math.random(), 1.5);
      Object.assign(bit, {
        insidePouch: true,
        lx,
        ly: tearYAt(lx) + rand(1, 16),
        lz: rand(4.5, 7.0),
        upSpeed: rand(900, 2550),
        spreadAngle:
          ((lx - 50) / 50 + rand(-0.5, 0.5)) * clamp(window.innerWidth / 1000, 0.5, 1),
        burstSpeed: rand(520, 2650),
        rot: rand(0, 360),
        spin: rand(-700, 700),
        dragCoeff: 2600 / (termVel * termVel),
        flutterAmp: rand(900, 2500),
        driftX: Math.sign(lx - 50) * rand(-180, 880),
        scale: rand(0.9, 1.85),
        phase: rand(0, Math.PI * 2),
        age: i < 48 ? 0 : -rand(0, 0.22),
        x: 0,
        y: 0,
        z: 0,
      });
    });
  }

  public pushShockRings(...rings: ShockRing[]) {
    if (this.prefersReducedMotion) return;
    this.shockRings.push(...rings);
  }

  public emitScreenSparks(sx: number, sy: number, opts: SparkEmitOptions = {}) {
    if (this.prefersReducedMotion) return;
    const {
      count = 12,
      colors = ["#ffffff"],
      speedMin = 120,
      speedMax = 420,
      gravity = 680,
      lifeMin = 0.28,
      lifeMax = 0.62,
      scaleMin = 0.55,
      scaleMax = 1.25,
    } = opts;
    for (let i = 0; i < count; i++) {
      const ang = rand(0, Math.PI * 2);
      const spd = rand(speedMin, speedMax);
      this.sparkParticles.push({
        x: sx,
        y: sy,
        vx: Math.cos(ang) * spd,
        vy: Math.sin(ang) * spd - rand(20, 90),
        gravity,
        age: 0,
        life: rand(lifeMin, lifeMax),
        scale: rand(scaleMin, scaleMax),
        rot: rand(0, Math.PI * 2),
        spin: rand(-8, 8),
        color: pickOne(colors),
      });
    }
  }

  public spawnFlipBurst(
    cardObj: CardObj,
    packWidth: number,
    stageToScreen: (x: number, y: number, z: number) => [number, number, number],
  ) {
    if (this.prefersReducedMotion) return;
    const rarity = cardObj.entry.rarity;
    const vis = RARITY_VISUALS[rarity];
    if (vis.rank <= 1 && !cardObj.entry.foilVariant) return;

    const [sx, sy, persp] = stageToScreen(
      cardObj.pose.x.x,
      cardObj.pose.y.x,
      cardObj.pose.z.x + 24,
    );
    const baseRadius = packWidth * 0.34 * persp;

    if (rarity === "hidden") {
      ["#ff5cd6", "#ffd454", "#5ce6ff"].forEach((col, i) => {
        this.shockRings.push({
          x: sx,
          y: sy,
          r0: baseRadius * 0.35,
          r1: baseRadius * (2.5 + i * 0.45),
          age: -i * 0.055,
          life: 0.58,
          color: col,
          width: 4.5 - i * 0.8,
        });
      });
      this.emitScreenSparks(sx, sy, {
        count: this.isCoarsePointer ? 30 : 52,
        colors: ["#ffd454", "#ff66dc", "#5ce6ff", "#ffffff", "#a98cff"],
        speedMin: 180,
        speedMax: 660,
        gravity: 520,
        lifeMin: 0.42,
        lifeMax: 0.88,
        scaleMin: 0.8,
        scaleMax: 1.65,
      });
    } else if (rarity === "ur") {
      ["#ffd454", "#ffffff"].forEach((col, i) => {
        this.shockRings.push({
          x: sx,
          y: sy,
          r0: baseRadius * 0.35,
          r1: baseRadius * (2.15 + i * 0.35),
          age: -i * 0.05,
          life: 0.5,
          color: col,
          width: 4 - i,
        });
      });
      this.emitScreenSparks(sx, sy, {
        count: this.isCoarsePointer ? 22 : 36,
        colors: ["#ffd454", "#fff3b0", "#ff9e44", "#ffffff"],
        speedMin: 160,
        speedMax: 540,
        gravity: 560,
        lifeMin: 0.36,
        lifeMax: 0.75,
        scaleMin: 0.7,
        scaleMax: 1.45,
      });
    } else {
      const col = vis.shockColor || "#5ce6ff";
      this.shockRings.push({
        x: sx,
        y: sy,
        r0: baseRadius * 0.35,
        r1: baseRadius * 1.75,
        age: 0,
        life: 0.42,
        color: col,
        width: 3,
      });
      this.emitScreenSparks(sx, sy, {
        count: rarity === "sr" || rarity === "ssr" ? 22 : 14,
        colors: [col, "#ffffff"],
        speedMin: 120,
        speedMax: 400,
        gravity: 620,
        lifeMin: 0.3,
        lifeMax: 0.6,
        scaleMin: 0.6,
        scaleMax: 1.2,
      });
    }
  }

  public render(
    dt: number,
    packHeight: number,
    tearYAt: (lx: number) => number,
    packLocalToStage: (lx: number, ly: number, lz: number) => [number, number, number],
  ) {
    const ctx2d = this.ctx2d;
    const canvas = this.canvas;

    if (this.dirty) {
      ctx2d.setTransform(1, 0, 0, 1, 0, 0);
      ctx2d.clearRect(0, 0, canvas.width, canvas.height);
      this.dirty = false;
    }

    const dpr = canvas.width / Math.max(1, window.innerWidth);
    const originX = window.innerWidth / 2;
    const originY = window.innerHeight * 0.4;
    const deg = Math.PI / 180;

    if (this.shockRings.length) {
      ctx2d.setTransform(dpr, 0, 0, dpr, 0, 0);
      this.shockRings = this.shockRings.filter((ring) => {
        ring.age += dt;
        if (ring.age < 0) return true;
        const u = ring.age / ring.life;
        if (u >= 1) return false;
        const ease = 1 - Math.pow(1 - u, 3);
        const r = ring.r0 + (ring.r1 - ring.r0) * ease;
        ctx2d.save();
        ctx2d.globalAlpha = Math.pow(1 - u, 1.6) * 0.9;
        ctx2d.strokeStyle = ring.color;
        ctx2d.lineWidth = Math.max(0.5, ring.width * (1 - u * 0.7));
        ctx2d.beginPath();
        ctx2d.arc(ring.x, ring.y, r, 0, Math.PI * 2);
        ctx2d.stroke();
        ctx2d.restore();
        this.dirty = true;
        return true;
      });
    }

    if (this.sparkParticles.length) {
      ctx2d.setTransform(dpr, 0, 0, dpr, 0, 0);
      this.sparkParticles = this.sparkParticles.filter((sp) => {
        sp.age += dt;
        if (sp.age >= sp.life) return false;
        sp.vy += sp.gravity * dt;
        sp.x += sp.vx * dt;
        sp.y += sp.vy * dt;
        sp.rot += sp.spin * dt;
        const u = sp.age / sp.life;
        const alpha = u < 0.2 ? u / 0.2 : Math.pow(1 - (u - 0.2) / 0.8, 1.4);
        const s = sp.scale * (1 - u * 0.35);
        ctx2d.save();
        ctx2d.translate(sp.x, sp.y);
        ctx2d.rotate(sp.rot);
        ctx2d.scale(s, s);
        ctx2d.globalAlpha = clamp(alpha, 0, 1);
        ctx2d.fillStyle = sp.color;
        ctx2d.fill(this.starSparkPath);
        ctx2d.restore();
        this.dirty = true;
        return true;
      });
    }

    if (this.hasActiveConfetti && this.confettiBits.length) {
      let aliveBits = 0;
      for (const bit of this.confettiBits) {
        if (bit.age === undefined) continue;
        aliveBits++;
        bit.age += dt;
        if (bit.age < 0) continue;

        if (bit.insidePouch) {
          bit.ly -= (bit.upSpeed * dt * 100) / packHeight;
          const [wx, wy, wz] = packLocalToStage(bit.lx, bit.ly, bit.lz);
          bit.x = wx;
          bit.y = wy;
          bit.z = wz;
          if (bit.ly < tearYAt(bit.lx) - 1) {
            bit.insidePouch = false;
            bit.vx = Math.sin(bit.spreadAngle) * bit.burstSpeed + bit.driftX;
            bit.vy = -Math.cos(bit.spreadAngle) * bit.burstSpeed;
            bit.vz = rand(-200, 260);
          }
        } else {
          const speed = Math.hypot(bit.vx, bit.vy, bit.vz);
          const drag = Math.exp(-bit.dragCoeff * speed * dt);
          bit.vx *= drag;
          bit.vy = bit.vy * drag + 1650 * dt;
          bit.vz *= drag;
          bit.x += (bit.vx + Math.sin(bit.age * 7 + bit.phase) * bit.flutterAmp * 0.14) * dt;
          bit.y += bit.vy * dt;
          bit.z += bit.vz * dt;
        }

        bit.rot += bit.spin * dt;
        const persp = 1400 / Math.max(200, 1400 - bit.z);
        const sx = originX + bit.x * persp;
        const sy = originY + (window.innerHeight * 0.1 + bit.y) * persp;
        if (sy > window.innerHeight + 60) {
          bit.age = undefined;
          continue;
        }

        const scale = bit.scale * persp;
        const flipY = Math.cos(bit.age * 9 + bit.phase);
        ctx2d.setTransform(dpr, 0, 0, dpr, 0, 0);
        ctx2d.translate(sx, sy);
        ctx2d.rotate(bit.rot * deg);
        ctx2d.scale(scale, scale * (0.25 + 0.75 * Math.abs(flipY)));
        ctx2d.globalAlpha = clamp(1 - Math.max(0, bit.age - 3.6) / 1.2, 0, 1);
        ctx2d.fillStyle = bit.color;
        ctx2d.fill(this.confettiShapes[bit.shapeIdx]);
        this.dirty = true;
      }
      ctx2d.globalAlpha = 1;
      if (aliveBits === 0) this.hasActiveConfetti = false;
    }
  }

  public destroy() {
    this.confettiBits = [];
    this.sparkParticles = [];
    this.shockRings = [];
    this.hasActiveConfetti = false;
    this.canvas.width = 0;
    this.canvas.height = 0;
  }
}
