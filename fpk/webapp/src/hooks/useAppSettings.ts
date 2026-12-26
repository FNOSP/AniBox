// hooks/useAppSettings.ts —— 全局主题、设置持久化、大屏缩放、性能模式与动态海报环境光管理。
// 关键性能隔离：动态海报环境光（ambientTint）通过 ref + 命令式回调采样，
// 轮播每 7s 换图时 0 次触发 WebApp 根组件重渲染；同步写入 html.perf 使性能模式 CSS 降级真正生效。

import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { applyAmbientTintToDocument, sampleAmbientRgb } from "../lib/ambientTint";
import { setHdStills4kEnabled } from "../lib/images";
import { DEFAULT_SETTINGS } from "../lib/settings";
import { applyThemeToDocument, readStoredTheme, THEME_STORAGE_KEY } from "../lib/theme";
import { computeUiAlpha } from "../lib/uiOpacity";
import type { AppSettings } from "../types";
import type { WebView } from "../App";

const UI_SCALE_PICKED_KEY = "fntv-ui-scale-picked";

function migrateUiScale(s: Partial<AppSettings>): Partial<AppSettings> {
  let picked = false;
  try {
    picked = localStorage.getItem(UI_SCALE_PICKED_KEY) === "1";
  } catch {
    /* ignore */
  }
  if (!picked && (s.uiScale === undefined || Number(s.uiScale) === 1)) {
    return { ...s, uiScale: DEFAULT_SETTINGS.uiScale };
  }
  return s;
}

export function useAppSettings({
  sessionOk,
  view,
  inPlayer,
}: {
  sessionOk: boolean;
  view: WebView;
  inPlayer: boolean;
}) {
  const [theme, setTheme] = useState<"light" | "dark">(readStoredTheme);
  useEffect(() => {
    applyThemeToDocument(theme);
    try {
      localStorage.setItem(THEME_STORAGE_KEY, theme);
    } catch {
      /* ignore */
    }
  }, [theme]);

  useLayoutEffect(() => {
    const { surface, sidebar } = computeUiAlpha();
    const root = document.documentElement;
    root.style.setProperty("--ui-surface-alpha", `${surface}%`);
    root.style.setProperty("--ui-sidebar-alpha", `${sidebar}%`);
  }, []);

  const [settings, setSettings] = useState<AppSettings>(() => {
    let cached: Partial<AppSettings> = {};
    try {
      const raw = localStorage.getItem("fntv-settings");
      if (raw) cached = JSON.parse(raw) as Partial<AppSettings>;
    } catch {
      /* ignore */
    }
    return { ...DEFAULT_SETTINGS, ...migrateUiScale(cached) };
  });

  // 同步写入 html.perf：激活全部 CSS 性能模式降级规则（关闭重度 backdrop-filter 与背景呼吸动画）
  useLayoutEffect(() => {
    document.documentElement.classList.toggle("perf", !!settings.perfMode);
  }, [settings.perfMode]);

  useEffect(() => {
    setHdStills4kEnabled(!!settings.hdStills4k);
  }, [settings.hdStills4k]);

  // 动态海报环境光：全命令式调度，绝不经由 React state 引发 WebApp 整树重渲染
  const homeHeroSrcRef = useRef<string | null>(null);
  const detailHeroSrcRef = useRef<string | null>(null);
  const ambientSeqRef = useRef(0);
  const ambientConfigRef = useRef({
    detailStyle: settings.detailStyle ?? "polaris",
    perfMode: !!settings.perfMode,
    view,
  });
  ambientConfigRef.current = {
    detailStyle: settings.detailStyle ?? "polaris",
    perfMode: !!settings.perfMode,
    view,
  };

  const syncAmbient = useCallback(() => {
    const { detailStyle, perfMode, view: curView } = ambientConfigRef.current;
    const enabled = detailStyle === "polaris" && !perfMode;
    const seq = ++ambientSeqRef.current;
    if (!enabled) {
      applyAmbientTintToDocument(null);
      return;
    }
    const targetSrc =
      curView === "detail"
        ? detailHeroSrcRef.current
        : curView === "home"
          ? homeHeroSrcRef.current
          : null;
    if (!targetSrc) {
      applyAmbientTintToDocument(null);
      return;
    }
    void sampleAmbientRgb(targetSrc).then((rgb) => {
      if (ambientSeqRef.current === seq) applyAmbientTintToDocument(rgb);
    });
  }, []);

  useEffect(() => {
    syncAmbient();
  }, [settings.detailStyle, settings.perfMode, view, syncAmbient]);

  const onHomeHeroSrc = useCallback(
    (src: string | null) => {
      if (homeHeroSrcRef.current === src) return;
      homeHeroSrcRef.current = src;
      if (ambientConfigRef.current.view === "home") syncAmbient();
    },
    [syncAmbient],
  );

  const onDetailAmbientSrc = useCallback(
    (src: string | null) => {
      if (detailHeroSrcRef.current === src) return;
      detailHeroSrcRef.current = src;
      if (ambientConfigRef.current.view === "detail") syncAmbient();
    },
    [syncAmbient],
  );

  useEffect(() => {
    if (!sessionOk) return;
    let alive = true;
    invoke<AppSettings>("get_settings")
      .then((s) => {
        if (!alive || !s) return;
        const next = migrateUiScale({
          ...s,
          launchPage: s.launchPage === "discover" ? "discover" : "home",
        }) as AppSettings;
        setSettings((prev) => ({ ...prev, ...next }));
        try {
          localStorage.setItem("fntv-settings", JSON.stringify(next));
        } catch {
          /* ignore */
        }
        if (next.uiScale !== s.uiScale) {
          invoke("set_settings", { arg: { uiScale: next.uiScale } }).catch(() => {});
        }
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [sessionOk]);

  // 仅在跨过 768px 断点时更新 compact 状态，避免窗口拖拽期间逐像素触发 React 重渲染
  const [isCompactViewport, setIsCompactViewport] = useState<boolean>(() =>
    typeof window !== "undefined" ? window.innerWidth <= 768 : false,
  );
  useEffect(() => {
    const mq = window.matchMedia?.("(max-width: 768px)");
    const syncViewport = () => {
      const compact = mq ? mq.matches : window.innerWidth <= 768;
      setIsCompactViewport((prev) => (prev === compact ? prev : compact));
    };
    syncViewport();
    if (mq?.addEventListener) {
      mq.addEventListener("change", syncViewport);
      return () => mq.removeEventListener("change", syncViewport);
    }
    window.addEventListener("resize", syncViewport);
    return () => window.removeEventListener("resize", syncViewport);
  }, []);

  const uiScale = settings.uiScale;
  useLayoutEffect(() => {
    const root = document.documentElement;
    const z = inPlayer || isCompactViewport ? 1 : Number(uiScale);
    if (Number.isFinite(z) && z > 1 && z <= 1.5) {
      root.style.zoom = String(z);
      root.style.setProperty("--ui-zoom", String(z));
    } else {
      root.style.removeProperty("zoom");
      root.style.setProperty("--ui-zoom", "1");
    }
  }, [uiScale, inPlayer, isCompactViewport]);

  const patchSettings = useCallback(async (patch: Partial<AppSettings>) => {
    if (patch.uiScale !== undefined) {
      try {
        localStorage.setItem(UI_SCALE_PICKED_KEY, "1");
      } catch {
        /* ignore */
      }
    }
    setSettings((prev) => ({ ...prev, ...patch }));
    try {
      const saved = await invoke<AppSettings>("set_settings", { arg: patch });
      setSettings((prev) => ({ ...prev, ...saved }));
      try {
        localStorage.setItem("fntv-settings", JSON.stringify(saved));
      } catch {
        /* ignore */
      }
    } catch {
      invoke<AppSettings>("get_settings")
        .then((s) => s && setSettings((prev) => ({ ...prev, ...s })))
        .catch(() => {});
    }
  }, []);

  const resetLocalAppearance = useCallback(() => {
    setSettings({ ...DEFAULT_SETTINGS });
    setTheme("light");
  }, []);

  const toggleTheme = useCallback(() => {
    setTheme((t) => (t === "dark" ? "light" : "dark"));
  }, []);

  return {
    theme,
    setTheme,
    toggleTheme,
    settings,
    patchSettings,
    resetLocalAppearance,
    onHomeHeroSrc,
    onDetailAmbientSrc,
  };
}
