// platform/settingsClient.ts —— 设置数据访问层（服务端持久化 + localStorage 镜像 + 并发合并缓存）。
// 职责：收敛所有 settings:* / get_settings / set_settings / save_config 读写，
// 避免多组件并发调用 settings:get-* 时重复发出多份 /app/anibox/api/settings 请求。

import { apiGet, apiPost } from "./http";

const LS_SETTINGS_KEY = "fntv:webapp-settings";
const SETTINGS_CACHE_TTL_MS = 5000;

// settings:set-<后缀> → 服务端 config 键名（照 shim/electron.js SETTINGS_KEY_MAP）
const SETTINGS_KEY_MAP: Record<string, string> = {
  "bangumi-token": "bangumiToken",
  "bangumi-sync-enabled": "bangumiSyncEnabled",
  "bangumi-sync-threshold": "bangumiSyncThreshold",
  "tmdb-key": "tmdbApiKey",
  "tmdb-direct": "tmdbDirect",
  "custom-proxy": "customProxy",
  "wheel-hscroll": "wheelHScroll",
  "hide-play": "hideOriginalPlayButton",
  "carousel-logo": "carouselLogoEnabled",
  "detail-boxless": "detailBoxless",
  "nas-proxy": "nasProxyEnabled",
  "download-proxy": "downloadProxyEnabled",
  "system-page-url": "systemPageUrl",
  "smart-skip-enabled": "smartSkipEnabled",
  "dandanplay-credentials": "dandanplayCredentials",
  "dandanplay-enabled": "dandanplayEnabled",
  "exit-mode": "exitMode",
  "custom-version": "customVersion",
  "debug-enabled": "debugEnabled",
  "debug-components": "debugComponents",
  "danmu-api": "danmuApi",
  "hot-source": "hotSource",
};

let cachedSettings: Record<string, unknown> | null = null;
let cachedAt = 0;
let inflightFetch: Promise<Record<string, unknown>> | null = null;

export function settingKey(suffix: string): string {
  return SETTINGS_KEY_MAP[suffix] || suffix.replace(/-([a-z])/g, (_, c) => c.toUpperCase());
}

export function loadLocalSettings(): Record<string, unknown> {
  try {
    return JSON.parse(localStorage.getItem(LS_SETTINGS_KEY) || "{}");
  } catch {
    return {};
  }
}

export function saveLocalSettings(s: Record<string, unknown>): void {
  try {
    localStorage.setItem(LS_SETTINGS_KEY, JSON.stringify(s));
  } catch {
    /* 隐私模式忽略 */
  }
}

export function invalidateSettingsCache(): void {
  cachedSettings = null;
  cachedAt = 0;
}

export async function getSettings(force = false): Promise<any> {
  const now = Date.now();
  if (!force && cachedSettings && now - cachedAt < SETTINGS_CACHE_TTL_MS) {
    return { ...cachedSettings };
  }
  if (!force && inflightFetch) {
    const res = await inflightFetch;
    return { ...res };
  }
  const task = apiGet("/app/anibox/api/settings")
    .then((res) => {
      if (res && typeof res === "object") {
        cachedSettings = res as Record<string, unknown>;
        cachedAt = Date.now();
        return cachedSettings;
      }
      return loadLocalSettings();
    })
    .catch(() => loadLocalSettings())
    .finally(() => {
      if (inflightFetch === task) inflightFetch = null;
    });
  inflightFetch = task;
  const res = await task;
  return { ...res };
}

export async function patchRemoteSettings(patch: Record<string, unknown>): Promise<any> {
  const r = await apiPost("/app/anibox/api/settings", patch);
  const local = loadLocalSettings();
  Object.assign(local, patch);
  saveLocalSettings(local);
  if (r && typeof r === "object" && !("ok" in r && (r as any).ok === false)) {
    cachedSettings = { ...(cachedSettings ?? local), ...(r as Record<string, unknown>), ...patch };
    cachedAt = Date.now();
  } else {
    invalidateSettingsCache();
  }
  return r;
}

/** 处理全部 settings 相关命令；未命中返回 handled: false。 */
export async function handleSettingsCmd(
  cmd: string,
  args: any,
  rest: any[],
): Promise<{ handled: boolean; value?: any }> {
  if (cmd === "get_settings") {
    return { handled: true, value: await getSettings(true) };
  }
  if (cmd === "set_settings") {
    const patch = args?.arg ?? args ?? {};
    return { handled: true, value: await patchRemoteSettings(patch) };
  }
  if (cmd === "save_config") {
    const patch = args?.arg ?? args?.cfg ?? args ?? {};
    return { handled: true, value: await patchRemoteSettings(patch) };
  }
  if (cmd === "settings:get") {
    return { handled: true, value: await getSettings() };
  }
  if (cmd === "get-config" || cmd === "get-play-button-config") {
    return { handled: true, value: await getSettings().catch(() => ({})) };
  }
  if (cmd.startsWith("settings:set-")) {
    const suffix = cmd.replace("settings:set-", "");
    const argv = rest.length > 0 ? [args, ...rest] : Array.isArray(args) ? args : [args];
    if (cmd === "settings:set-custom-proxy") {
      return {
        handled: true,
        value: await patchRemoteSettings({
          customProxyEnabled: !!argv[0],
          customProxy: typeof argv[1] === "string" ? argv[1].trim() : "",
        }),
      };
    }
    if (cmd === "settings:set-tmdb-direct") {
      const a = argv[0] ?? {};
      return {
        handled: true,
        value: await patchRemoteSettings({
          tmdbDirectConnect: !!a.enabled,
          tmdbDirectIp: a.ip || null,
        }),
      };
    }
    if (cmd === "settings:set-dandanplay-credentials") {
      const a = argv[0] ?? {};
      return {
        handled: true,
        value: await patchRemoteSettings({
          dandanplayAppId: String(a.appId ?? "").trim(),
          dandanplayAppSecret: String(a.appSecret ?? "").trim(),
        }),
      };
    }
    if (cmd === "settings:set-bili-danmaku-style") {
      const a = argv[0] ?? {};
      return {
        handled: true,
        value: await patchRemoteSettings({
          biliDanmakuBlockTypes: Array.isArray(a.blockTypes) ? a.blockTypes : [],
          biliDanmakuBlacklist: typeof a.blacklist === "string" ? a.blacklist : "",
        }),
      };
    }
    if (cmd === "settings:set-danmu-api") {
      const a = argv[0] ?? {};
      const base = String(a.base ?? "").trim().replace(/\/+$/, "");
      const v = await patchRemoteSettings({
        danmuApiEnabled: !!a.enabled,
        danmuApiBase: base,
      });
      if (a.enabled && base && !/^https?:\/\/.+/i.test(base)) {
        return {
          handled: true,
          value: { ok: false, error: "地址格式应为 http://IP:端口（如 http://192.168.1.10:9321）" },
        };
      }
      return { handled: true, value: v };
    }
    const key = settingKey(suffix);
    const value = argv[0];
    return { handled: true, value: await patchRemoteSettings({ [key]: value }) };
  }
  if (cmd.startsWith("settings:get-")) {
    if (cmd === "settings:get-custom-proxy") {
      const s = await getSettings();
      const raw = s ? s.customProxy : undefined;
      const u = typeof raw === "string" ? raw.trim() : "";
      return {
        handled: true,
        value: {
          enabled: !!(s && s.customProxyEnabled) && !!u,
          proxyUrl: u,
          dirty: raw != null && typeof raw !== "string",
        },
      };
    }
    if (cmd === "settings:get-bili-danmaku-blocktypes-file") {
      const s = await getSettings();
      return {
        handled: true,
        value: {
          blockTypes: Array.isArray(s && s.biliDanmakuBlockTypes) ? s.biliDanmakuBlockTypes : [],
        },
      };
    }
    const key = settingKey(cmd.replace("settings:get-", ""));
    const s = await getSettings().catch(() => loadLocalSettings());
    return {
      handled: true,
      value: s && s[key] !== undefined ? s[key] : loadLocalSettings()[key],
    };
  }
  if (cmd === "trakt:set-scrobble-enabled") {
    return {
      handled: true,
      value: await patchRemoteSettings({ traktScrobbleEnabled: Array.isArray(args) ? args[0] : args }),
    };
  }
  if (cmd === "trakt:get-scrobble-enabled") {
    const s = await getSettings();
    return { handled: true, value: !!s?.traktScrobbleEnabled };
  }
  return { handled: false };
}
