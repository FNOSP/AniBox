// lib/playerPrefs.ts —— 网页播放器与设置页共用的本地偏好读写单源。
// 键名与默认值 100% 沿用 PlayerPage.tsx 既有 localStorage 约定，两边改动即时互通。

export const PLAYER_PREF_KEYS = {
  autoNext: "fntv:player-auto-next",
  skipEnabled: "fntv:player-skip-enabled",
  autoSkip: "fntv:player-auto-skip",
  skipLead: "fntv:player-skip-lead",
  skipIntroWin: "fntv:player-skip-intro-win",
  skipOutroWin: "fntv:player-skip-outro-win",
  skipManualDur: "fntv:player-skip-manual-dur",
  subScale: "fntv:player-sub-scale",
  subBottom: "fntv:player-sub-bottom",
  formatBadge: "fntv:player-format-badge",
} as const;

export const PLAYER_PREF_BOUNDS = {
  subScale: { def: 1, min: 0.7, max: 1.8, step: 0.05 },
  subBottom: { def: 7, min: 3, max: 30, step: 1 },
} as const;

export function readPrefBool(key: string, def: boolean): boolean {
  try {
    const v = localStorage.getItem(key);
    if (v === "1") return true;
    if (v === "0") return false;
  } catch {
    /* ignore */
  }
  return def;
}

export function readPrefNum(key: string, def: number, min: number, max: number): number {
  try {
    const raw = localStorage.getItem(key);
    if (raw === null || raw === "") return def;
    const v = Number(raw);
    if (Number.isFinite(v) && v >= min && v <= max) return v;
  } catch {
    /* ignore */
  }
  return def;
}

export function writePref(key: string, val: string): void {
  try {
    localStorage.setItem(key, val);
  } catch {
    /* ignore */
  }
}

export function writePrefBool(key: string, val: boolean): void {
  writePref(key, val ? "1" : "0");
}

export function writePrefNum(key: string, val: number, min: number, max: number): number {
  const clamped = Math.min(max, Math.max(min, val));
  writePref(key, String(clamped));
  return clamped;
}

export type PlayerWebPrefs = {
  autoNext: boolean;
  skipEnabled: boolean;
  autoSkip: boolean;
  formatBadge: boolean;
  subScale: number;
  subBottom: number;
};

export function loadPlayerWebPrefs(): PlayerWebPrefs {
  return {
    autoNext: readPrefBool(PLAYER_PREF_KEYS.autoNext, true),
    skipEnabled: readPrefBool(PLAYER_PREF_KEYS.skipEnabled, true),
    autoSkip: readPrefBool(PLAYER_PREF_KEYS.autoSkip, false),
    formatBadge: readPrefBool(PLAYER_PREF_KEYS.formatBadge, true),
    subScale: readPrefNum(
      PLAYER_PREF_KEYS.subScale,
      PLAYER_PREF_BOUNDS.subScale.def,
      PLAYER_PREF_BOUNDS.subScale.min,
      PLAYER_PREF_BOUNDS.subScale.max,
    ),
    subBottom: readPrefNum(
      PLAYER_PREF_KEYS.subBottom,
      PLAYER_PREF_BOUNDS.subBottom.def,
      PLAYER_PREF_BOUNDS.subBottom.min,
      PLAYER_PREF_BOUNDS.subBottom.max,
    ),
  };
}
