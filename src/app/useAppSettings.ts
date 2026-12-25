/* 桌面端前端设置、主题、透明度与窗口视觉能力独立管理 Hook（从 App.tsx 抽离）。 */
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type MouseEvent } from "react";
import { invoke } from "@tauri-apps/api/core";
import { useLiquidThemeReveal } from "../components/liquid-theme";
import {
  isMeshBgPatch,
  loadMeshBgPrefs,
  mergeMeshBgPrefs,
  prefsToSettingsPatch,
  saveMeshBgPrefs,
  stripMeshBgKeys,
} from "../lib/meshBackground";
import { setHdStills4kEnabled } from "../lib/images";
import { prefersReducedMotion } from "../lib/motion";
import { DEFAULT_SETTINGS, readThemeSoundPrefs, writeThemeSoundPrefs } from "../lib/settings";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "../lib/theme";
import { computeUiAlpha } from "../lib/uiOpacity";
import type { AppSettings } from "../types";

/** 启动页取值归一：历史配置里的 "continue"（已移除）及任何未知值一律回落到首页。 */
export function normalizeLaunchPage(v: unknown): AppSettings["launchPage"] {
  return v === "discover" ? "discover" : "home";
}

export function useAppSettings(view: string, page: string) {
  const [theme, setTheme] = useState<"light" | "dark">(readStoredTheme);

  useEffect(() => {
    applyThemeToDocument(theme);
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      /* 隐私模式：忽略 */
    }
    invoke("set_acrylic_tint", { light: theme === "light" }).catch(() => {});
  }, [theme]);

  const [settings, setSettings] = useState<AppSettings>(() => {
    let cached: Partial<AppSettings> = {};
    try {
      const raw = localStorage.getItem("fntv-settings");
      if (raw) cached = JSON.parse(raw) as Partial<AppSettings>;
    } catch {
      /* 损坏就当没有 */
    }
    return {
      ...DEFAULT_SETTINGS,
      ...cached,
      launchPage: normalizeLaunchPage(cached.launchPage),
      playerSkin: "clear",
      ...readThemeSoundPrefs(),
      ...prefsToSettingsPatch(loadMeshBgPrefs()),
    };
  });

  const settingsRef = useRef(settings);
  settingsRef.current = settings;

  // 性能模式与 4K 剧照全局开关同步
  useEffect(() => {
    document.documentElement.classList.toggle("perf", settings.perfMode);
    setHdStills4kEnabled(!!settings.hdStills4k);
  }, [settings.perfMode, settings.hdStills4k]);

  // 界面透明度首帧锁定
  useLayoutEffect(() => {
    const { surface, sidebar } = computeUiAlpha();
    const root = document.documentElement;
    root.style.setProperty("--ui-surface-alpha", `${surface}%`);
    root.style.setProperty("--ui-sidebar-alpha", `${sidebar}%`);
  }, []);

  // 跨设备 DWM 视觉能力自适配
  useEffect(() => {
    let alive = true;
    invoke<{ systemRoundCorner?: boolean; systemBackdrop?: boolean }>("get_window_visual_caps")
      .then((caps) => {
        if (!alive || !caps) return;
        const root = document.documentElement;
        const hasRound = !!caps.systemRoundCorner;
        const hasBackdrop = !!caps.systemBackdrop;
        root.dataset.sysRound = hasRound ? "1" : "0";
        root.dataset.sysBackdrop = hasBackdrop ? "1" : "0";
        if (!hasBackdrop) {
          root.style.setProperty("--ui-surface-alpha", "100%");
          root.style.setProperty("--ui-sidebar-alpha", "100%");
        }
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, []);

  // 启动时拉一次真实配置校准本地镜像
  useEffect(() => {
    invoke<AppSettings>("get_settings")
      .then((s) => {
        if (!s) return;
        const next = { ...s, launchPage: normalizeLaunchPage(s.launchPage) };
        setSettings((prev) => ({ ...prev, ...next }));
        try {
          localStorage.setItem("fntv-settings", JSON.stringify(next));
        } catch {
          /* ignore */
        }
      })
      .catch(() => {});
  }, []);

  const patchSettings = useCallback(async (patch: Partial<AppSettings>) => {
    setSettings((prev) => ({ ...prev, ...patch }));
    if (patch.themeSound !== undefined || patch.themeSoundVolume !== undefined) {
      writeThemeSoundPrefs(patch);
      const rest = { ...patch };
      delete rest.themeSound;
      delete rest.themeSoundVolume;
      if (!Object.keys(rest).length) return;
      patch = rest;
    }
    if (isMeshBgPatch(patch)) {
      saveMeshBgPrefs(mergeMeshBgPrefs(loadMeshBgPrefs(), patch));
      const rest = stripMeshBgKeys(patch);
      if (!Object.keys(rest).length) return;
      patch = rest;
    }
    try {
      const saved = await invoke<AppSettings>("set_settings", { arg: patch });
      const next = { ...saved, launchPage: normalizeLaunchPage(saved.launchPage) };
      setSettings((prev) => ({
        ...prev,
        ...next,
        themeSound: prev.themeSound,
        themeSoundVolume: prev.themeSoundVolume,
      }));
      try {
        localStorage.setItem("fntv-settings", JSON.stringify(next));
      } catch {
        /* ignore */
      }
    } catch {
      invoke<AppSettings>("get_settings")
        .then(
          (s) =>
            s &&
            setSettings((prev) => ({
              ...prev,
              ...s,
              themeSound: prev.themeSound,
              themeSoundVolume: prev.themeSoundVolume,
            })),
        )
        .catch(() => {});
    }
  }, []);

  const liquid = useLiquidThemeReveal({
    theme,
    onChange: setTheme,
    applyDomTheme: applyThemeToDocument,
    backing: { light: "#eef0f5", dark: "#12141a" },
    instant: settings.perfMode || prefersReducedMotion(),
    audioEnabled: settings.themeSound,
    audioVolume: settings.themeSoundVolume,
  });

  const liquidToggleRef = useRef(liquid.toggle);
  liquidToggleRef.current = liquid.toggle;
  const liquidCancelRef = useRef(liquid.cancel);
  liquidCancelRef.current = liquid.cancel;

  const toggleTheme = useCallback((e: MouseEvent<HTMLButtonElement>) => {
    liquidToggleRef.current(e);
  }, []);

  // 切视图/页面时中断液体揭示，不跨视图残留
  useEffect(() => {
    liquidCancelRef.current();
  }, [view, page]);

  return {
    theme,
    setTheme,
    settings,
    settingsRef,
    patchSettings,
    toggleTheme,
  };
}
