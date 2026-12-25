import type { BlindBoxCardEntry } from "../../../lib/blindBoxDraw";
import type { PackTheme } from "./packThemes";

export const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v));
export const rand = (min: number, max: number) => min + Math.random() * (max - min);
export const pickOne = <T,>(arr: T[]): T => arr[Math.floor(Math.random() * arr.length)];
export const smoothStep = (a: number, b: number, x: number) => {
  const k = clamp((x - a) / (b - a), 0, 1);
  return k * k * (3 - 2 * k);
};

export class SpringValue {
  x: number;
  to: number;
  v = 0;
  k = 0;
  c = 0;
  constructor(initial = 0, response = 0.5, bounce = 0) {
    this.x = initial;
    this.to = initial;
    this.configure(response, bounce);
  }
  configure(response: number, bounce = 0) {
    const omega = (2 * Math.PI) / response;
    this.k = omega * omega;
    this.c = (4 * Math.PI * (1 - bounce)) / response;
    return this;
  }
  step(dt: number) {
    this.v += (this.k * (this.to - this.x) - this.c * this.v) * dt;
    this.x += this.v * dt;
  }
}

export type SpringGroup<K extends string> = Record<K, SpringValue>;

export function createSpringGroup<K extends string>(
  initObj: Record<K, number>,
  response: number,
  bounce: number,
): SpringGroup<K> {
  const out = {} as SpringGroup<K>;
  for (const k of Object.keys(initObj) as K[]) {
    out[k] = new SpringValue(initObj[k], response, bounce);
  }
  return out;
}

export const polyFromPoints = (pts: number[][]) =>
  `polygon(${pts.map(([x, y]) => `${(+x).toFixed(2)}% ${(+y).toFixed(2)}%`).join(",")})`;
export const mirrorPointsX = (pts: number[][]) => pts.map(([x, y]) => [100 - x, y]);
export const inlineSvgUrl = (inner: string) =>
  `url("data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100' preserveAspectRatio='none'>${inner}</svg>")`;

export const RAINBOW_PALETTE = [
  "#ff3d6e",
  "#ff8a3d",
  "#ffd34d",
  "#4fd9a0",
  "#4fb2ff",
  "#8b6cff",
  "#ff5cc8",
];
export const RIBBON_COUNT = 32;
export const JET_ORIGIN_Y = 107.5;
export const JET_SPAN = 1500;
export const JET_TIP = 36;
export const TEAR_BASE_Y = 10.6;
export const TEAR_SEGMENTS = 96;
export const TEAR_MIN_Y = 8.0;
export const TEAR_MAX_Y = 19.5;
export const ORBIT_DURATION = 1.15;

export const lightenHex = (hex: string, ratio: number) =>
  "#" +
  [1, 3, 5]
    .map((i) =>
      Math.round(parseInt(hex.slice(i, i + 2), 16) * (1 - ratio) + 255 * ratio)
        .toString(16)
        .padStart(2, "0"),
    )
    .join("");

export function escapeHtml(s: string): string {
  return String(s ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}

export function buildCardBackMarkup(): string {
  return (
    `<div class="bbox-card-back" aria-hidden="true">` +
    `<svg class="bbox-card-back-guilloche" viewBox="0 0 200 280" aria-hidden="true">` +
    `<rect x="14" y="14" width="172" height="252" rx="10" fill="none" stroke="currentColor" stroke-opacity="0.26" stroke-width="0.9"/>` +
    `<rect x="20" y="20" width="160" height="240" rx="7" fill="none" stroke="currentColor" stroke-opacity="0.14" stroke-width="0.65" stroke-dasharray="2.5 3"/>` +
    `<path d="M14 34 L34 14 M166 14 L186 34 M14 246 L34 266 M166 266 L186 246" fill="none" stroke="currentColor" stroke-opacity="0.32" stroke-width="0.85"/>` +
    `<circle cx="100" cy="132" r="64" fill="none" stroke="currentColor" stroke-opacity="0.16" stroke-width="0.7"/>` +
    `<circle cx="100" cy="132" r="53" fill="none" stroke="currentColor" stroke-opacity="0.26" stroke-width="0.8" stroke-dasharray="2 3.5"/>` +
    `<ellipse cx="100" cy="132" rx="62" ry="25" transform="rotate(-32 100 132)" fill="none" stroke="currentColor" stroke-opacity="0.22" stroke-width="0.75"/>` +
    `<ellipse cx="100" cy="132" rx="62" ry="25" transform="rotate(32 100 132)" fill="none" stroke="currentColor" stroke-opacity="0.22" stroke-width="0.75"/>` +
    `<path d="M100 62 L110 122 L170 132 L110 142 L100 202 L90 142 L30 132 L90 122 Z" fill="currentColor" fill-opacity="0.07" stroke="currentColor" stroke-opacity="0.36" stroke-width="0.85"/>` +
    `<path d="M100 84 L106 126 L148 132 L106 138 L100 180 L94 138 L52 132 L94 126 Z" fill="none" stroke="currentColor" stroke-opacity="0.28" stroke-width="0.7"/>` +
    `</svg>` +
    `<div class="bbox-card-back-crest"><span class="bbox-card-back-gem">◆</span></div>` +
    `<span class="bbox-card-back-top">ANIBOX · VAULT</span>` +
    `<span class="bbox-card-back-sub">BLIND BOX CARD</span>` +
    `</div>`
  );
}

export function buildMediaCardMarkup(entry: BlindBoxCardEntry): string {
  const edges =
    '<i class="bbox-card-edge"></i><i class="bbox-card-edge"></i><i class="bbox-card-edge"></i>';
  const back = buildCardBackMarkup();
  const posterSrc = entry.posterUrl || "";
  const title = escapeHtml(entry.title);
  const kindLabel = entry.mediaKind === "tv" ? "剧集" : "电影";
  const statusBadge =
    entry.source === "trending"
      ? `<span class="bbox-status-badge trending">热门新剧</span>`
      : entry.watched
        ? `<span class="bbox-status-badge watched">已看</span>`
        : `<span class="bbox-status-badge unwatched">未看</span>`;
  const ratingBadge =
    entry.rating !== null
      ? `<span class="bbox-rating-stamp">★ ${entry.rating.toFixed(1)}</span>`
      : entry.foilVariant
        ? `<span class="bbox-rating-stamp">${escapeHtml(entry.foilVariant.label)}</span>`
        : "";
  const posterHtml = posterSrc
    ? `<img class="bbox-poster-img" src="${escapeHtml(posterSrc)}" alt="${title}" draggable="false" />`
    : `<div class="bbox-poster-fallback"><span>${title.slice(0, 2)}</span></div>`;
  const serialText =
    entry.source === "trending"
      ? "热门榜单 · 未入库"
      : entry.watched
        ? "库内重温"
        : "片库新发现";

  return (
    edges +
    back +
    `<div class="bbox-card-face">` +
    `${statusBadge}${ratingBadge}` +
    `<i class="bbox-card-inner-bevel"></i>` +
    `<div class="bbox-art-window">${posterHtml}<i class="bbox-art-vignette"></i></div>` +
    `<i class="bbox-foil-holo"></i>` +
    `<i class="bbox-foil-glare"></i>` +
    `<i class="bbox-fx-layer"></i>` +
    `<div class="bbox-card-plaque">` +
    `<div class="bbox-card-head-row">` +
    `<b class="bbox-card-title" title="${title}">${title}</b>` +
    `<span class="bbox-card-tag">${kindLabel}</span>` +
    `</div>` +
    `<p class="bbox-card-trait">${escapeHtml(entry.metaLine)}</p>` +
    `<div class="bbox-card-foot-row">` +
    `<span class="bbox-card-serial">${serialText}</span>` +
    `<span class="bbox-card-rarity"><i class="bbox-rarity-gems">${entry.rarityMark}</i> ${entry.rarityLabel}</span>` +
    `</div>` +
    `</div>` +
    `<i class="bbox-foil-clearcoat"></i>` +
    `</div>`
  );
}

export type StagePhase = "enter" | "idle" | "open" | "spread";

export type StageUiSnapshot = {
  phase: StagePhase;
  unrevealedCount: number;
  totalCount: number;
  hint: string;
  banner: { kicker: string; title: string } | null;
  zoomedEntry: BlindBoxCardEntry | null;
  theme: PackTheme;
};

export type StageElements = {
  stageEl: HTMLElement;
  sceneEl: HTMLElement;
  packEl: HTMLElement;
  packAuraEl: HTMLElement;
  tearFlapEl: HTMLElement;
  grabZoneEl: HTMLButtonElement;
  groundShadowEl: HTMLElement;
  lightJetEl: SVGSVGElement;
  jetAnchorEl: HTMLElement;
  confettiCanvas: HTMLCanvasElement;
  bodyLipEl: HTMLElement;
  editionTagEl: HTMLElement;
};

export type CardObj = {
  el: HTMLDivElement;
  entry: BlindBoxCardEntry;
  idx: number;
  slot: number;
  faceEl: HTMLElement;
  phase: "inside" | "ejected" | "orbit" | "fanned";
  revealed: boolean;
  frontShown: boolean;
  flippedAt: number;
  hovered: boolean;
  wasHovered: boolean;
  elevated: boolean;
  hx: number;
  hy: number;
  depthRank: number;
  flip: SpringValue;
  pose: SpringGroup<"x" | "y" | "z" | "rx" | "ry" | "rz" | "s">;
  fan?: { x: number; y: number; z: number; rz: number; s: number };
  orbitStart?: number;
  startX?: number;
  startY?: number;
  ejectVy?: number;
  startRz?: number;
  ringAngle?: number;
  endAngle?: number;
  landAt?: number;
};

export type StripSegment = {
  el: HTMLDivElement;
  frontEl: HTMLElement;
  liningEl: HTMLElement;
  lipEl: HTMLElement;
  frontShade: HTMLElement;
  backShade: HTMLElement;
  locked: boolean;
};

export type SparkEmitOptions = {
  count?: number;
  colors?: string[];
  speedMin?: number;
  speedMax?: number;
  gravity?: number;
  lifeMin?: number;
  lifeMax?: number;
  scaleMin?: number;
  scaleMax?: number;
};

export type ShockRing = {
  x: number;
  y: number;
  r0: number;
  r1: number;
  age: number;
  life: number;
  color: string;
  width: number;
};
