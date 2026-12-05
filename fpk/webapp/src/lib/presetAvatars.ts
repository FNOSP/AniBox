/* 社区内置头像清单（Fluent 3D 表情，全员可选；静态随包分发，零网络依赖）。 */
import rawList from "../data/fluent3d-faces.json";

export type PresetAvatar = {
  key: string;
  name: string;
  glyph: string;
  subgroup: string;
  zh: string;
};

export const PRESET_AVATARS: PresetAvatar[] = rawList as PresetAvatar[];

const PRESET_KEY_SET = new Set(PRESET_AVATARS.map((item) => item.key));

/** 中文分类列表（按清单出现顺序去重） */
export const PRESET_AVATAR_GROUPS: string[] = Array.from(
  new Set(PRESET_AVATARS.map((item) => item.zh).filter(Boolean)),
);

/* [lc-2568] 用 Vite base 前缀：生产挂在 /app/fntvplus/web/ 下，
   写死 `/avatars/...`（根路径）在生产环境 404（实测）。 */
const AVATAR_BASE = `${import.meta.env.BASE_URL}avatars/fluent3d/`;

export function presetAvatarUrl(key: string): string {
  return `${AVATAR_BASE}${key}.webp`;
}

/** 将服务端返回的 avatarKey（形如 "preset:robot"）解析为本地内置图片 URL；非内置或非法返回空串。 */
export function resolvePresetAvatarUrl(avatarKey?: string): string {
  if (!avatarKey || !avatarKey.startsWith("preset:")) return "";
  const key = avatarKey.slice(7);
  return PRESET_KEY_SET.has(key) ? presetAvatarUrl(key) : "";
}
