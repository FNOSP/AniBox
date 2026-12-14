import "../../../src/styles/60-blindbox-pack.css";
import { BlindBoxStageEngine, type StageUiSnapshot } from "../../../src/components/discover/blindbox/BlindBoxStageEngine";
import { createMeshGradient } from "../../../src/components/discover/blindbox/meshGradient";
import { createOrbFace } from "../../../src/components/discover/blindbox/orbFace";
import { PACK_THEMES, type PackTheme } from "../../../src/components/discover/blindbox/packThemes";
import { createBlindBoxSound } from "../../../src/lib/blindBoxSound";
import type { BlindBoxPackRoll } from "../../../src/lib/blindBoxDraw";

declare global {
  interface Window {
    AniBoxBridge?: {
      onSwitchMode?: (mode: string) => void;
      onAgain?: (nextThemeCode: string) => void;
      onOpenDetail?: (key: string) => void;
      onClose?: () => void;
      onThemeChange?: (themeCode: string) => void;
      onStageReady?: () => void;
    };
    __aniboxDealPack?: (payload: {
      roll: BlindBoxPackRoll;
      themeCode?: string;
      mode?: string;
      safeTopPx?: number;
      safeBottomPx?: number;
    }) => void;
    __aniboxClearZoom?: () => boolean;
  }
}

const modalRoot = document.getElementById("modalRoot") as HTMLDivElement;
const fluidCanvas = document.getElementById("fluidCanvas") as HTMLCanvasElement;
const stageEl = document.getElementById("stage") as HTMLElement;
const sceneEl = document.getElementById("scene") as HTMLDivElement;
const packEl = document.getElementById("pack") as HTMLDivElement;
const packAuraEl = document.getElementById("packAura") as HTMLElement;
const tearFlapEl = document.getElementById("tearFlap") as HTMLDivElement;
const grabZoneEl = document.getElementById("grabZone") as HTMLButtonElement;
const groundShadowEl = document.getElementById("groundShadow") as HTMLElement;
const lightJetEl = document.getElementById("lightJet") as unknown as SVGSVGElement;
const jetAnchorEl = document.getElementById("jetAnchor") as HTMLDivElement;
const confettiCanvas = document.getElementById("confettiCanvas") as HTMLCanvasElement;
const bodyLipEl = document.getElementById("bodyLip") as HTMLElement;
const editionTagEl = document.getElementById("editionTag") as HTMLSpanElement;
const orbEl = document.getElementById("orb") as HTMLElement;

const pullBannerEl = document.getElementById("pullBanner") as HTMLDivElement;
const bannerKickerEl = document.getElementById("bannerKicker") as HTMLSpanElement;
const bannerTitleEl = document.getElementById("bannerTitle") as HTMLElement;
const hintTextEl = document.getElementById("hintText") as HTMLParagraphElement;
const dockEl = document.getElementById("dock") as HTMLElement;

const modeBtns: Record<string, HTMLButtonElement> = {
  unwatched: document.getElementById("modeUnwatched") as HTMLButtonElement,
  mixed: document.getElementById("modeMixed") as HTMLButtonElement,
  trending: document.getElementById("modeTrending") as HTMLButtonElement,
};
const muteBtn = document.getElementById("muteBtn") as HTMLButtonElement;
const icoVolOn = document.getElementById("icoVolOn") as HTMLElement;
const icoVolOff = document.getElementById("icoVolOff") as HTMLElement;
const closeBtn = document.getElementById("closeBtn") as HTMLButtonElement;

const sound = createBlindBoxSound();
createMeshGradient(fluidCanvas);

let currentUi: StageUiSnapshot | null = null;
let currentMode = "unwatched";

function updateMuteIcons() {
  icoVolOn.hidden = sound.isMuted;
  icoVolOff.hidden = !sound.isMuted;
}
updateMuteIcons();

function setModeActive(mode: string) {
  currentMode = mode;
  for (const [k, btn] of Object.entries(modeBtns)) {
    btn.classList.toggle("on", k === mode);
  }
}

function renderDock(snap: StageUiSnapshot) {
  if (snap.banner) {
    pullBannerEl.hidden = false;
    bannerKickerEl.textContent = snap.banner.kicker;
    bannerTitleEl.textContent = snap.banner.title;
  } else {
    pullBannerEl.hidden = true;
  }

  hintTextEl.textContent = snap.zoomedEntry
    ? `${snap.zoomedEntry.title}  ${snap.zoomedEntry.metaLine}`
    : snap.hint;

  dockEl.innerHTML = "";

  if (snap.zoomedEntry) {
    const openBtn = document.createElement("button");
    openBtn.type = "button";
    openBtn.className = "bbox-dock-btn primary";
    openBtn.textContent = "查看详情";
    openBtn.onclick = () => {
      sound.call("click");
      window.AniBoxBridge?.onOpenDetail?.(snap.zoomedEntry!.key);
    };

    const backBtn = document.createElement("button");
    backBtn.type = "button";
    backBtn.className = "bbox-dock-btn secondary";
    backBtn.textContent = "返回卡组";
    backBtn.onclick = () => {
      sound.call("click");
      engine.clearZoom();
    };
    dockEl.append(openBtn, backBtn);
  } else if (snap.phase === "enter" || snap.phase === "idle") {
    const shakeBtn = document.createElement("button");
    shakeBtn.type = "button";
    shakeBtn.className = "bbox-dock-btn secondary";
    shakeBtn.textContent = "摇包验包";
    shakeBtn.onclick = () => engine.shakePackPeek();
    dockEl.append(shakeBtn);
  } else if (snap.phase === "spread") {
    if (snap.unrevealedCount > 0) {
      const flipBtn = document.createElement("button");
      flipBtn.type = "button";
      flipBtn.className = "bbox-dock-btn primary";
      flipBtn.textContent = `一键翻开 (${snap.unrevealedCount})`;
      flipBtn.onclick = () => engine.flipAllRemaining();
      dockEl.append(flipBtn);
    }
    const againBtn = document.createElement("button");
    againBtn.type = "button";
    againBtn.className = `bbox-dock-btn ${snap.unrevealedCount === 0 ? "primary" : "secondary"}`;
    againBtn.textContent = "再来一包";
    againBtn.onclick = () => {
      sound.call("click");
      const candidates = PACK_THEMES.filter((t) => t !== snap.theme);
      const nextTheme = candidates[Math.floor(Math.random() * candidates.length)] ?? PACK_THEMES[0];
      window.AniBoxBridge?.onAgain?.(nextTheme.code);
    };
    dockEl.append(againBtn);
  }
}

const engine = new BlindBoxStageEngine(
  {
    stageEl,
    sceneEl,
    packEl,
    packAuraEl,
    tearFlapEl,
    grabZoneEl,
    groundShadowEl,
    lightJetEl,
    jetAnchorEl,
    confettiCanvas,
    bodyLipEl,
    editionTagEl,
  },
  sound,
  (snap) => {
    currentUi = snap;
    renderDock(snap);
    window.AniBoxBridge?.onThemeChange?.(snap.theme.code);
  },
  PACK_THEMES[0],
);

createOrbFace(orbEl, packEl, { reducedMotion: false, continuousPose: true });

for (const [m, btn] of Object.entries(modeBtns)) {
  btn.addEventListener("click", () => {
    if (m === currentMode) return;
    sound.call("click");
    setModeActive(m);
    window.AniBoxBridge?.onSwitchMode?.(m);
  });
}

muteBtn.addEventListener("click", () => {
  sound.toggleMute();
  updateMuteIcons();
});

closeBtn.addEventListener("click", () => {
  sound.call("click");
  window.AniBoxBridge?.onClose?.();
});

window.__aniboxDealPack = (payload) => {
  if (typeof payload.safeTopPx === "number") {
    modalRoot.style.setProperty("--safe-top", `${payload.safeTopPx}px`);
  }
  if (typeof payload.safeBottomPx === "number") {
    modalRoot.style.setProperty("--safe-bottom", `${payload.safeBottomPx}px`);
  }
  if (payload.mode) setModeActive(payload.mode);
  const theme: PackTheme | undefined = PACK_THEMES.find((t) => t.code === payload.themeCode);
  engine.startFreshPack(payload.roll, theme);
};

window.__aniboxClearZoom = () => {
  if (currentUi?.zoomedEntry) {
    engine.clearZoom();
    return true;
  }
  return false;
};

window.AniBoxBridge?.onStageReady?.();
