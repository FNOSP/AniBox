/* 卡包主题配色与稀有度卡面视觉配置（对照 random-pack-main/src/cards-config.js） */
import type { BlindBoxRarity } from "../../../lib/blindBoxDraw";

export type PackTheme = {
  name: string;
  code: string;
  color: string;
  highlight: string;
  shadow: string;
};

export const PACK_THEMES: PackTheme[] = [
  { name: "COBALT", code: "CBL-01", color: "#1e38dc", highlight: "#7ba2ff", shadow: "#081042" },
  { name: "CRIMSON", code: "CRM-02", color: "#cc292b", highlight: "#ff8566", shadow: "#3d070c" },
  { name: "VIOLET", code: "VLT-03", color: "#5928db", highlight: "#b594ff", shadow: "#180742" },
  { name: "EMERALD", code: "EMR-04", color: "#0b7d5e", highlight: "#63ebb9", shadow: "#04291f" },
  { name: "OBSIDIAN", code: "OBS-05", color: "#1d2336", highlight: "#8a9bc4", shadow: "#070912" },
  { name: "ROSE", code: "RSE-06", color: "#c42b74", highlight: "#ff91c7", shadow: "#3d0823" },
];

export type RarityVisual = {
  rank: number;
  aura: string;
  shockColor: string;
  peekName: string;
  frameBg: string;
  plaqueBg: string;
  edgeColor: string;
  textColor: string;
  windowBg: string;
};

export const RARITY_VISUALS: Record<BlindBoxRarity, RarityVisual> = {
  common: {
    rank: 1,
    aura: "rgba(180, 195, 220, 0.32)",
    shockColor: "#dce6f5",
    peekName: "片库常规盲盒",
    frameBg: "linear-gradient(155deg, #dde7f2 0%, #b3c7de 48%, #7891ad 100%)",
    plaqueBg: "linear-gradient(180deg, rgba(245, 249, 254, 0.95), rgba(225, 234, 245, 0.97))",
    edgeColor: "#647d99",
    textColor: "#14202e",
    windowBg: "linear-gradient(175deg, #273447 0%, #151d2a 100%)",
  },
  rare: {
    rank: 2,
    aura: "#7c6bff",
    shockColor: "#9b8cff",
    peekName: "口碑佳作微光",
    frameBg: "linear-gradient(155deg, #372975 0%, #1b1440 50%, #0e0a24 100%)",
    plaqueBg: "linear-gradient(180deg, rgba(27, 20, 58, 0.94), rgba(15, 11, 34, 0.97))",
    edgeColor: "#110c2b",
    textColor: "#f2efff",
    windowBg: "linear-gradient(175deg, #2d1b70 0%, #12092e 100%)",
  },
  holo: {
    rank: 3,
    aura: "#3ad8ff",
    shockColor: "#5ce6ff",
    peekName: "高分全息虹彩",
    frameBg: "linear-gradient(155deg, #2b3f8c 0%, #152052 48%, #0b102e 100%)",
    plaqueBg: "linear-gradient(180deg, rgba(18, 28, 68, 0.94), rgba(10, 16, 42, 0.97))",
    edgeColor: "#0c1336",
    textColor: "#edf3ff",
    windowBg: "linear-gradient(170deg, #0b133b 0%, #162b78 55%, #070b24 100%)",
  },
  ultra: {
    rank: 4,
    aura: "#ffbe2e",
    shockColor: "#ffd454",
    peekName: "神作金光闪耀",
    frameBg: "linear-gradient(135deg, #fff0ba 0%, #d9a136 28%, #fff7d6 50%, #bd821c 74%, #f5d67f 100%)",
    plaqueBg: "linear-gradient(180deg, rgba(255, 249, 232, 0.95), rgba(244, 228, 188, 0.98))",
    edgeColor: "#8c5e14",
    textColor: "#2e1c00",
    windowBg: "linear-gradient(165deg, #4b2314 0%, #1f0e08 100%)",
  },
  secret: {
    rank: 5,
    aura: "#ff5cd6",
    shockColor: "#ff7ae6",
    peekName: "殿堂秘藏幻彩",
    frameBg: "linear-gradient(135deg, #242033 0%, #40325e 28%, #14121f 52%, #2d3c59 76%, #181526 100%)",
    plaqueBg: "linear-gradient(180deg, rgba(24, 21, 36, 0.95), rgba(14, 12, 23, 0.98))",
    edgeColor: "#d4af5a",
    textColor: "#fff5d6",
    windowBg: "linear-gradient(165deg, #0d0b18 0%, #22163d 52%, #090812 100%)",
  },
};

export const PACK_COPY = {
  logo: "ANIBOX",
  tearHint: "◀ TEAR SEAL ⟶",
  footerLeft: "MEDIA VAULT",
  footerRight: "5 BLIND CARDS",
  microSpec: "UNWATCHED BLIND BOX · RANDOM PICK",
  backHeadline: "随机抽取片库电影与剧集\n发掘尘封未看的宝藏作品",
  backSpec: "ANIBOX FOIL PACK · LIBRARY EDITION",
};
