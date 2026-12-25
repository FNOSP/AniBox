/* 软件内一体播放过渡幕独立宿主：避免 mpv-integrated-phase 状态变化触发 App 顶层整树重渲染。 */
import { memo, useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import {
  IntegratedCurtain,
  type IntegratedCurtainPhase,
} from "../components/player/IntegratedCurtain";

export const IntegratedCurtainHost = memo(function IntegratedCurtainHost() {
  const [curtain, setCurtain] = useState<{
    phase: IntegratedCurtainPhase;
    title: string;
  }>({
    phase: "idle",
    title: "",
  });

  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<{ phase?: string; title?: string }>("mpv-integrated-phase", (ev) => {
      if (!alive) return;
      const phase = ev.payload?.phase;
      if (phase === "entering") {
        setCurtain({ phase: "entering", title: String(ev.payload?.title ?? "") });
      } else if (phase === "playing") {
        setCurtain({ phase: "playing", title: "" });
      } else if (phase === "exiting") {
        setCurtain({ phase: "exiting", title: "" });
      } else if (phase === "returned") {
        setCurtain((prev) =>
          prev.phase === "idle" ? prev : { phase: "returned", title: "" },
        );
      } else {
        setCurtain({ phase: "idle", title: "" });
      }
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

  const cancelEnter = useCallback(() => {
    setCurtain((prev) => (prev.phase === "idle" ? prev : { phase: "returned", title: "" }));
    invoke("mpv_integrated_cancel").catch(() => {});
  }, []);

  const finishReturn = useCallback(() => {
    setCurtain((prev) => (prev.phase === "returned" ? { phase: "idle", title: "" } : prev));
  }, []);

  return (
    <IntegratedCurtain
      phase={curtain.phase}
      title={curtain.title}
      onCancel={cancelEnter}
      onReturnComplete={finishReturn}
    />
  );
});
