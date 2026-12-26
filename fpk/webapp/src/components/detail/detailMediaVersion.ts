// components/detail/detailMediaVersion.ts —— 选集展示偏好与多版本（多文件）标签/体积/默认选择纯模块。

import type { MediaVersion } from "../../types";

export type EpLabelMode = "num" | "ep";
export const EP_LABEL_KEY = "fntv-ep-label-mode";
export const EP_LABEL_MODES: { key: EpLabelMode; label: string; hint: string }[] = [
  { key: "num", label: "1 2 3", hint: "纯数字集号（1 2 3）" },
  { key: "ep", label: "第N集", hint: "第 N 集" },
];

export function readEpLabelMode(): EpLabelMode {
  try {
    const v = localStorage.getItem(EP_LABEL_KEY);
    if (v === "num" || v === "ep") return v;
    if (v === "sxe") return "ep";
  } catch {
    /* ignore */
  }
  return "ep";
}

export type EpViewMode = "list" | "grid";
export const EP_VIEW_KEY = "fntv-ep-view-mode";

export function readEpViewMode(): EpViewMode {
  try {
    return localStorage.getItem(EP_VIEW_KEY) === "grid" ? "grid" : "list";
  } catch {
    return "list";
  }
}

const MEDIA_VERSION_KEY_PREFIX = "fntv-media-version:";

export function readMediaVersion(guid: string): string {
  try {
    return localStorage.getItem(MEDIA_VERSION_KEY_PREFIX + guid)?.trim() ?? "";
  } catch {
    return "";
  }
}

export function saveMediaVersion(guid: string, mediaGuid: string): void {
  try {
    if (guid && mediaGuid) localStorage.setItem(MEDIA_VERSION_KEY_PREFIX + guid, mediaGuid);
  } catch {
    /* ignore */
  }
}

export function stripExt(name: string): string {
  const base = String(name ?? "").trim().split(/[\\/]/).pop() ?? "";
  return base.replace(/\.[A-Za-z0-9]{1,5}$/, "").trim();
}

export function versionLabel(v: MediaVersion): string {
  const res = String(v.resolution_type ?? "").trim().toUpperCase();
  const colorRaw = String(v.color_range_type ?? "").trim();
  const color = colorRaw === "DolbyVision" ? "杜比视界" : colorRaw;
  const primary = [res, color].filter(Boolean).join(" ").trim();
  if (primary) return primary;

  const h = Number(v.height ?? 0);
  const spec = [
    h > 0 ? `${h}P` : "",
    String(v.codec_name ?? "").trim(),
    Number(v.bit_depth ?? 0) > 0 ? `${v.bit_depth}bit` : "",
  ]
    .filter(Boolean)
    .join(" ");
  if (spec) return spec;

  const title = String(v.title ?? "").trim();
  if (title) return title;

  const file = stripExt(String(v.file_name ?? ""));
  return file || "默认版本";
}

export function versionLabels(versions: MediaVersion[]): string[] {
  const base = versions.map((v) => versionLabel(v));
  const count = new Map<string, number>();
  for (const b of base) count.set(b, (count.get(b) ?? 0) + 1);

  const withFile = base.map((b, i) => {
    if ((count.get(b) ?? 0) <= 1) return b;
    const file = stripExt(String(versions[i]?.file_name ?? ""));
    return file ? `${b} · ${file}` : b;
  });
  const count2 = new Map<string, number>();
  for (const b of withFile) count2.set(b, (count2.get(b) ?? 0) + 1);
  return withFile.map((b, i) => ((count2.get(b) ?? 0) > 1 ? `${b} · ${i + 1}` : b));
}

export function versionMeta(v: MediaVersion): string {
  const codec = String(v.codec_name ?? "").trim();
  const depth = Number(v.bit_depth ?? 0);
  const rawSize = Number(v.file_size ?? 0);
  const bps = Number(v.bps ?? 0);
  const dur = Number(v.duration ?? 0);
  const bytes = rawSize > 0 ? rawSize : bps > 0 && dur > 0 ? (bps * dur) / 8 : 0;
  const size =
    bytes >= 1024 ** 3
      ? `${(bytes / 1024 ** 3).toFixed(1)} GB`
      : bytes >= 1024 ** 2
        ? `${Math.round(bytes / 1024 ** 2)} MB`
        : "";
  return [size, codec, depth > 0 ? `${depth}bit` : ""].filter(Boolean).join(" · ");
}

export function chooseMediaVersion(guid: string, versions: MediaVersion[], serverSelected?: string): string {
  const remembered = readMediaVersion(guid);
  if (remembered && versions.some((v) => v.media_guid === remembered)) return remembered;
  if (serverSelected && versions.some((v) => v.media_guid === serverSelected)) return serverSelected;
  return versions[0]?.media_guid ?? "";
}
