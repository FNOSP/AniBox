/* 独立背景层宿主：将 useWindowActive 与 mpv-integrated-phase 活跃态感知下沉至此，
 * 窗口失焦/获焦仅重渲染 MeshBackdrop 本身，不再引发整个 App 树级联重渲染。 */
import { memo, useEffect, useState } from "react";
import { listen } from "@tauri-apps/api/event";
import {
  MeshBackdrop,
  MESH_DEFAULT_COLORS,
  MESH_DEFAULT_PRESET,
} from "../components/background";
import { useWindowActive } from "../hooks/useWindowActive";
import type { AppSettings } from "../types";

export const AppBackdropLayer = memo(function AppBackdropLayer({
  settings,
  theme,
  view,
}: {
  settings: AppSettings;
  theme: "light" | "dark";
  view: string;
}) {
  const [mpvPlaying, setMpvPlaying] = useState(false);

  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<{ phase?: string }>("mpv-integrated-phase", (ev) => {
      if (!alive) return;
      setMpvPlaying(ev.payload?.phase === "playing");
    })
      .then((f) => {
        if (alive) un = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      un?.();
    };
  }, []);

  const winActive = useWindowActive(mpvPlaying);

  return (
    <MeshBackdrop
      enabled={!!settings.meshBgEnabled}
      preset={settings.meshBgPreset ?? MESH_DEFAULT_PRESET}
      customColors={settings.meshBgColors ?? [...MESH_DEFAULT_COLORS]}
      speed={settings.meshBgSpeed ?? 0.6}
      opacity={settings.meshBgOpacity ?? 35}
      theme={theme}
      disabled={settings.perfMode}
      paused={
        !winActive ||
        view === "person" ||
        (view === "detail" && (settings.detailStyle ?? "polaris") === "polaris")
      }
    />
  );
});
