/* [mesh-bg] 动态底色偏好的持久化（localStorage）+ 与 AppSettings 的合并/拆分。
 *
 * 与 liquid-theme 的音效偏好同一套模式：**纯前端项不进 Rust 白名单**。
 * 走 IPC 的话 set_settings 会把这些键丢掉、返回体再覆盖回旧值 ——
 * 表现就是「开关点了没反应」。
 */

import type { AppSettings } from "../types";
import {
  MESH_DEFAULT_PRESET,
  MESH_DEFAULT_COLORS,
  normalizeMeshColors,
  normalizeMeshOpacity,
  normalizeMeshPreset,
  normalizeMeshSpeed,
} from "../components/background/palette";

const KEY = "anibox.meshBg";

export type MeshBgPrefs = {
  enabled: boolean;
  preset: AppSettings["meshBgPreset"];
  colors: string[];
  speed: number;
  opacity: number;
};

export const DEFAULT_MESH_BG_PREFS: MeshBgPrefs = {
  enabled: false,
  preset: MESH_DEFAULT_PRESET,
  colors: [...MESH_DEFAULT_COLORS],
  speed: 0.6,
  opacity: 35,
};

/** 读偏好：任何脏值都归一，缺键用默认（老用户升级后 = 关闭状态，画面零变化）。 */
export function loadMeshBgPrefs(storage?: Storage): MeshBgPrefs {
  const s = storage ?? (typeof localStorage !== "undefined" ? localStorage : null);
  if (!s) return { ...DEFAULT_MESH_BG_PREFS, colors: [...DEFAULT_MESH_BG_PREFS.colors] };
  try {
    const raw = s.getItem(KEY);
    if (!raw) return { ...DEFAULT_MESH_BG_PREFS, colors: [...DEFAULT_MESH_BG_PREFS.colors] };
    const p = JSON.parse(raw) as Partial<MeshBgPrefs>;
    return {
      enabled: p.enabled === true,
      preset: normalizeMeshPreset(p.preset),
      colors: normalizeMeshColors(p.colors),
      speed: normalizeMeshSpeed(p.speed),
      opacity: normalizeMeshOpacity(p.opacity),
    };
  } catch {
    return { ...DEFAULT_MESH_BG_PREFS, colors: [...DEFAULT_MESH_BG_PREFS.colors] };
  }
}

export function saveMeshBgPrefs(p: MeshBgPrefs, storage?: Storage): void {
  const s = storage ?? (typeof localStorage !== "undefined" ? localStorage : null);
  if (!s) return;
  try {
    s.setItem(
      KEY,
      JSON.stringify({
        enabled: p.enabled === true,
        preset: normalizeMeshPreset(p.preset),
        colors: normalizeMeshColors(p.colors),
        speed: normalizeMeshSpeed(p.speed),
        opacity: normalizeMeshOpacity(p.opacity),
      }),
    );
  } catch {
    /* 隐私模式/配额满：忽略 */
  }
}

/** 偏好的键名集合：patchSettings 用它们判断「这批改动是不是纯前端项」。 */
const PREF_KEYS = ["meshBgEnabled", "meshBgPreset", "meshBgColors", "meshBgSpeed", "meshBgOpacity"] as const;

export function isMeshBgPatch(patch: Partial<AppSettings>): boolean {
  return PREF_KEYS.some((k) => patch[k] !== undefined);
}

/**
 * AppSettings（面板传来的 camelCase 改动）→ MeshBgPrefs（合并当前值）。
 * 只合并出现过的键，未出现的保持 cur。
 */
export function mergeMeshBgPrefs(cur: MeshBgPrefs, patch: Partial<AppSettings>): MeshBgPrefs {
  return {
    enabled: patch.meshBgEnabled ?? cur.enabled,
    preset: patch.meshBgPreset !== undefined ? normalizeMeshPreset(patch.meshBgPreset) : cur.preset,
    colors: patch.meshBgColors !== undefined ? normalizeMeshColors(patch.meshBgColors) : cur.colors,
    speed: patch.meshBgSpeed !== undefined ? normalizeMeshSpeed(patch.meshBgSpeed) : cur.speed,
    opacity: patch.meshBgOpacity !== undefined ? normalizeMeshOpacity(patch.meshBgOpacity) : cur.opacity,
  };
}

/** MeshBgPrefs → AppSettings 镜像（App 的 settings state 与面板共用同一批键）。 */
export function prefsToSettingsPatch(p: MeshBgPrefs): Partial<AppSettings> {
  return {
    meshBgEnabled: p.enabled,
    meshBgPreset: p.preset,
    meshBgColors: p.colors,
    meshBgSpeed: p.speed,
    meshBgOpacity: p.opacity,
  };
}

/** 从 patch 里剥掉 mesh-bg 的键（留给 localStorage，不发给 Rust）。 */
export function stripMeshBgKeys(patch: Partial<AppSettings>): Partial<AppSettings> {
  const out: Partial<AppSettings> = { ...patch };
  for (const k of PREF_KEYS) delete out[k];
  return out;
}
