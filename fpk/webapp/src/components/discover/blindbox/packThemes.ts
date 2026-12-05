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
  edgeColor: string;
  textColor: string;
  windowBg: string;
};

export const RARITY_VISUALS: Record<BlindBoxRarity, RarityVisual> = {
  n: {
    rank: 1,
    aura: "rgba(206, 214, 226, 0.34)",
    shockColor: "#e8edf5",
    peekName: "片库常规",
    frameBg: "linear-gradient(155deg, #e6eaf0 0%, #c8d0da 48%, #9aa6b4 100%)",
    edgeColor: "#8b96a4",
    textColor: "#ffffff",
    windowBg: "linear-gradient(175deg, #2a3038 0%, #171b21 100%)",
  },
  r: {
    rank: 2,
    aura: "#cfd8e4",
    shockColor: "#dbe4f0",
    peekName: "银闪",
    frameBg: "linear-gradient(155deg, #dfe6ef 0%, #aab6c6 46%, #7d8a9c 100%)",
    edgeColor: "#6f7d90",
    textColor: "#ffffff",
    windowBg: "linear-gradient(175deg, #262c36 0%, #14181f 100%)",
  },
  sr: {
    rank: 3,
    aura: "#6f7bff",
    shockColor: "#8f9bff",
    peekName: "蓝紫微光",
    frameBg: "linear-gradient(155deg, #4a4fd8 0%, #2b2a86 48%, #14123f 100%)",
    edgeColor: "#1b1660",
    textColor: "#ffffff",
    windowBg: "linear-gradient(175deg, #1a1d5c 0%, #0a0a28 100%)",
  },
  ssr: {
    rank: 4,
    aura: "#ffc02e",
    shockColor: "#ffd454",
    peekName: "金色烫印",
    frameBg:
      "linear-gradient(155deg, #ffe9a8 0%, #e0a83a 30%, #fff3cc 52%, #c98a22 76%, #f2ce78 100%)",
    edgeColor: "#8c5e14",
    textColor: "#fff6d8",
    windowBg: "linear-gradient(165deg, #3f2410 0%, #1c0e06 100%)",
  },
  ur: {
    rank: 5,
    aura: "#ff5cd6",
    shockColor: "#ff7ae6",
    peekName: "全息虹彩",
    frameBg:
      "linear-gradient(135deg, #2a2440 0%, #4b3a78 26%, #1d1a30 50%, #36517a 74%, #191627 100%)",
    edgeColor: "#d4af5a",
    textColor: "#fff5d6",
    windowBg: "linear-gradient(165deg, #12101f 0%, #2a1d48 52%, #0a0812 100%)",
  },
  hidden: {
    rank: 6,
    /* 隐藏款：玄黑底 + 香槟金点缀。棕色皮革底（旧的 #2b1a12 → #7a4020）
       是暖浊色，与边框彩虹流光互相削弱，观感廉价；玄黑才让流光「亮得出来」。 */
    aura: "#ffb347",
    shockColor: "#ffd27a",
    peekName: "秘藏编号款",
    frameBg:
      "linear-gradient(148deg, #17151c 0%, #2b2733 22%, #0c0b10 46%, #332c26 68%, #12100f 100%)",
    edgeColor: "#d9a95c",
    textColor: "#ffe9c4",
    windowBg: "linear-gradient(168deg, #0e0d12 0%, #241f1c 54%, #08070a 100%)",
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
