/* 播放桥接与全局更新/关闭询问独立 Hook（从 App.tsx 抽离并修复 12h 复查与 listen 竞态 Bug）。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { DUR, prefersReducedMotion } from "../lib/motion";
import { ALLOW_SELF_UPDATE } from "../lib/storeEdition";
import { normalizeCheck } from "../lib/update";
import { updateManager } from "../lib/updateManager";
import type { PlayTarget, UpdateCheckResult, UpdateDownloadResult } from "../types";

/** 监听播放器底栏清晰度/版本切换事件，并提供带定时器防串清的 play() 入口。 */
export function usePlaybackBridge(
  guest: boolean,
  onRequireGuestLogin: () => void,
) {
  const [playMsg, setPlayMsg] = useState("");
  const playMsgTimerRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (playMsgTimerRef.current !== null) {
        window.clearTimeout(playMsgTimerRef.current);
      }
    };
  }, []);

  useEffect(() => {
    let alive = true;
    let unQuality: (() => void) | undefined;
    let unVersion: (() => void) | undefined;

    listen<{ height?: number }>("anibox-quality-switch", (e) => {
      if (!alive) return;
      const h = typeof e.payload?.height === "number" ? e.payload.height : 0;
      console.info("[quality] 收到切换请求 height=" + h);
      invoke("apply_quality_switch", { height: h }).catch((err) => {
        console.error("[quality] 切换清晰度失败:", err);
      });
    })
      .then((f) => {
        if (alive) unQuality = f;
        else f();
      })
      .catch((e) => console.error("[quality] 监听注册失败:", e));

    listen<{ media_guid?: string }>("anibox-version-switch", (e) => {
      if (!alive) return;
      const mg = typeof e.payload?.media_guid === "string" ? e.payload.media_guid.trim() : "";
      if (!mg) return;
      console.info("[version] 收到切换版本请求 media_guid=" + mg);
      invoke("apply_version_switch", { mediaGuid: mg }).catch((err) => {
        console.error("[version] 切换版本失败:", err);
      });
    })
      .then((f) => {
        if (alive) unVersion = f;
        else f();
      })
      .catch((e) => console.error("[version] 监听注册失败:", e));

    return () => {
      alive = false;
      unQuality?.();
      unVersion?.();
    };
  }, []);

  const showPlayMsg = useCallback((msg: string, durationMs: number) => {
    if (playMsgTimerRef.current !== null) {
      window.clearTimeout(playMsgTimerRef.current);
      playMsgTimerRef.current = null;
    }
    setPlayMsg(msg);
    if (msg) {
      playMsgTimerRef.current = window.setTimeout(() => {
        playMsgTimerRef.current = null;
        setPlayMsg("");
      }, durationMs);
    }
  }, []);

  const play = useCallback(
    (t: PlayTarget) => {
      const needsFnSession = !t.guid.startsWith("fncloud:") && !t.guid.startsWith("fnemby:");
      if (guest && needsFnSession) {
        onRequireGuestLogin();
        return;
      }
      showPlayMsg("", 0);
      invoke("play_item", { guid: t.guid, fromStart: t.fromStart ?? false })
        .then(() => {
          showPlayMsg(`已在独立播放器窗口打开${t.title ? `：${t.title}` : ""}`, 4000);
        })
        .catch((e) => {
          showPlayMsg(`播放失败：${String(e)}`, 6000);
        });
    },
    [guest, onRequireGuestLogin, showPlayMsg],
  );

  return { playMsg, play };
}

/** 启动自动检查更新 + 12 小时常驻复查（修复切页销毁 interval 且无法重启的 Bug）。 */
export function useAutoUpdateCheck({
  booting,
  view,
  disclaimerOpen,
  updateRemindOff,
}: {
  booting: boolean;
  view: string;
  disclaimerOpen: boolean;
  updateRemindOff?: boolean;
}) {
  const [updatePrompt, setUpdatePrompt] = useState<{
    info: UpdateCheckResult;
    downloaded?: UpdateDownloadResult | null;
  } | null>(null);
  const promptedVersions = useRef<Set<string>>(new Set());
  const readyPromptedVersions = useRef<Set<string>>(new Set());

  // 用稳定布尔值替代 view，避免切换普通视图时销毁 12 小时复查 interval
  const readyForUpdate = !booting && view !== "login" && !disclaimerOpen;

  useEffect(() => {
    if (!ALLOW_SELF_UPDATE || !readyForUpdate || updateRemindOff === true) return;
    let alive = true;
    let firstTimer: number | null = null;
    let repeatTimer: number | null = null;

    const runCheck = () =>
      invoke<unknown>("update_check")
        .then((raw) => {
          if (!alive) return;
          const r = normalizeCheck(raw);
          updateManager.syncFromCheck(r);
          if (!r.hasUpdate || !r.latestVersion) return;
          if (promptedVersions.current.has(r.latestVersion)) return;
          promptedVersions.current.add(r.latestVersion);
          if (r.updateType === "full" && r.cachedDownload?.path) {
            readyPromptedVersions.current.add(r.latestVersion);
            setUpdatePrompt({ info: r, downloaded: r.cachedDownload });
          } else {
            setUpdatePrompt({ info: r });
          }
        })
        .catch(() => {
          /* 静默：更新检查失败不打扰用户 */
        });

    firstTimer = window.setTimeout(() => {
      firstTimer = null;
      if (!alive) return;
      void runCheck();
      repeatTimer = window.setInterval(() => void runCheck(), 12 * 3600 * 1000);
    }, 5000);

    return () => {
      alive = false;
      if (firstTimer !== null) window.clearTimeout(firstTimer);
      if (repeatTimer !== null) window.clearInterval(repeatTimer);
    };
  }, [readyForUpdate, updateRemindOff]);

  useEffect(() => {
    if (!ALLOW_SELF_UPDATE) return;
    return updateManager.onBackgroundReady((info, downloaded) => {
      if (updateRemindOff === true) return;
      const ver = info.latestVersion;
      if (!ver || readyPromptedVersions.current.has(ver)) return;
      readyPromptedVersions.current.add(ver);
      promptedVersions.current.add(ver);
      setUpdatePrompt({ info, downloaded });
    });
  }, [updateRemindOff]);

  useEffect(() => {
    if (!import.meta.env.DEV || !ALLOW_SELF_UPDATE) return;
    const openRealUpdate = (version = "4.5.0", type: "full" | "hotfix" = "full") => {
      const info: UpdateCheckResult = {
        hasUpdate: true,
        currentVersion: "4.6.0",
        latestVersion: version,
        updateType: type,
        notes:
          "## 模拟更新推送测试\n\n" +
          "- 点击「**稍后提醒**」后，应用将在后台自动静默下载真实安装包；\n" +
          "- 后台下载完成后，将自动弹出「**新版本已就绪**」安装更新页面；\n" +
          "- 下载新版本或升级重启后，旧版本安装包会自动清理。",
        publishedAt: "2026-11-28",
        downloadUrl: "",
        patchUrl: "",
        htmlUrl: "https://github.com/FNOSP/AniBox/releases",
        source: "自建镜像（模拟触发）",
      };
      readyPromptedVersions.current.delete(version);
      updateManager.syncFromCheck(info);
      setUpdatePrompt({ info });
    };
    window.__aniboxRealUpdate = openRealUpdate;
    return () => {
      if (window.__aniboxRealUpdate === openRealUpdate) delete window.__aniboxRealUpdate;
    };
  }, []);

  return { updatePrompt, setUpdatePrompt };
}

/** 关闭窗口询问与淡出退出逻辑（带 StrictMode listen 竞态防护）。 */
export function useCloseAsk() {
  const [closeAsk, setCloseAsk] = useState(false);
  const [rememberClose, setRememberClose] = useState(false);
  const [appExiting, setAppExiting] = useState(false);

  useEffect(() => {
    if (closeAsk) setRememberClose(false);
  }, [closeAsk]);

  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen("close-ask", () => {
      if (alive) setCloseAsk(true);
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

  const exitWithFade = useCallback(() => {
    const done = () => invoke("resolve_close", { action: "exit" }).catch(() => {});
    if (prefersReducedMotion()) {
      done();
      return;
    }
    setAppExiting(true);
    window.setTimeout(done, DUR.tap);
  }, []);

  return {
    closeAsk,
    setCloseAsk,
    rememberClose,
    setRememberClose,
    appExiting,
    exitWithFade,
  };
}
