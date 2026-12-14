import "../../../src/styles/60-blindbox-pack.css";
import { PACK_THEMES, type PackTheme } from "../../../src/components/discover/blindbox/packThemes";
import { createMeshGradient, type MeshGradientLayer } from "../../../src/components/discover/blindbox/meshGradient";
import { createOrbFace } from "../../../src/components/discover/blindbox/orbFace";

declare global {
  interface Window {
    AniBoxBridge?: {
      onOpen?: () => void;
      onCycleTheme?: () => void;
    };
    __aniboxUpdateTile?: (payload: {
      themeCode?: string;
      unwatchedCount?: number;
      totalCount?: number;
      isDark?: boolean;
    }) => void;
  }
}

function mixWithWhite(hex: string, ratio: number): string {
  const m = /^#?([\da-f]{6})$/i.exec(hex.trim());
  if (!m) return hex;
  const n = parseInt(m[1], 16);
  const mix = (c: number) => Math.round(c + (255 - c) * ratio);
  const r = mix((n >> 16) & 255);
  const g = mix((n >> 8) & 255);
  const b = mix(n & 255);
  return `#${((r << 16) | (g << 8) | b).toString(16).padStart(6, "0")}`;
}

function themePalette(theme: PackTheme): string[] {
  return [
    mixWithWhite(theme.highlight, 0.18),
    mixWithWhite(theme.color, 0.52),
    mixWithWhite(theme.highlight, 0.34),
    mixWithWhite(theme.color, 0.64),
  ];
}

const polyFromPoints = (pts: number[][]) =>
  `polygon(${pts.map(([x, y]) => `${(+x).toFixed(2)}% ${(+y).toFixed(2)}%`).join(",")})`;
const mirrorPointsX = (pts: number[][]) => pts.map(([x, y]) => [100 - x, y]);

/** 为入口小包也装上原版 18 片圆润 3D 侧边厚度切片（.bbox-gusset-slice），彻底告别纸片感 */
function buildMiniGussets(packEl: HTMLElement) {
  for (const sideSign of [-1, 1]) {
    for (const angleDeg of [80, 60, 40, 20, 0, -20, -40, -60, -80]) {
      const rad = (angleDeg * Math.PI) / 180;
      const depthRatio = (1 - Math.sin(rad)) / 2;
      const baseW = 3;
      const bulgeW = 4 * Math.cos(rad);
      const el = document.createElement("i");
      const curve = Array.from({ length: 13 }, (_, i) => [
        ((baseW + bulgeW * Math.pow(Math.sin((Math.PI * i) / 12), 0.8)) / (baseW + bulgeW)) * 100,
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
      packEl.appendChild(el);
    }
  }
}

const tileEl = document.getElementById("tile") as HTMLDivElement;
const bgCanvas = document.getElementById("bgCanvas") as HTMLCanvasElement;
const miniPack = document.getElementById("miniPack") as HTMLDivElement;
const orbEl = document.getElementById("orb") as HTMLDivElement;
const editionTag = document.getElementById("editionTag") as HTMLSpanElement;
const countPill = document.getElementById("countPill") as HTMLSpanElement;
const subText = document.getElementById("subText") as HTMLParagraphElement;
const paletteBtn = document.getElementById("paletteBtn") as HTMLButtonElement;

buildMiniGussets(miniPack);

let currentTheme: PackTheme = PACK_THEMES[0];
const mesh: MeshGradientLayer = createMeshGradient(bgCanvas, themePalette(currentTheme));
createOrbFace(orbEl, miniPack, { reducedMotion: false, continuousPose: true });

function applyState(payload: {
  themeCode?: string;
  unwatchedCount?: number;
  totalCount?: number;
  isDark?: boolean;
}) {
  if (typeof payload.isDark === "boolean") {
    document.documentElement.setAttribute("data-theme", payload.isDark ? "dark" : "light");
  }
  const found = PACK_THEMES.find((t) => t.code === payload.themeCode) ?? currentTheme;
  currentTheme = found;
  tileEl.style.setProperty("--pack-color", found.color);
  tileEl.style.setProperty("--pack-highlight", found.highlight);
  tileEl.style.setProperty("--pack-shadow", found.shadow);
  editionTag.textContent = found.code;
  subText.textContent = `${found.name} ${found.code}  5 张典藏卡`;
  mesh.setPalette(themePalette(found));

  const unwatched = payload.unwatchedCount ?? 0;
  const total = payload.totalCount ?? 0;
  countPill.textContent = unwatched > 0 ? `待看 ${unwatched}` : total > 0 ? `片库 ${total}` : "热门池";
}

window.__aniboxUpdateTile = applyState;

paletteBtn.addEventListener("click", (e) => {
  e.stopPropagation();
  window.AniBoxBridge?.onCycleTheme?.();
});

tileEl.addEventListener("click", () => {
  window.AniBoxBridge?.onOpen?.();
});
