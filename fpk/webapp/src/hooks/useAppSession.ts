// hooks/useAppSession.ts —— 应用认证会话、媒体库元数据汇总、免责声明与启动更新检测。

import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { getLiveVersion } from "../platform/api-app";
import type { GatewayIdentity } from "../components/shell/LoginGate";
import {
  readAckedDisclaimerVersion,
  shouldShowDisclaimerForVersion,
  writeAckedDisclaimerVersion,
} from "../components/disclaimer/disclaimerAck";
import { classifyError, userFacingError } from "../lib/errors";
import { syncServerInstallId } from "../lib/installReset";
import { showAppToast } from "../lib/metaApply";
import { checkWebUpdate, isWebVersionIgnored, type WebUpdateResult } from "../lib/webUpdate";
import type { Lib } from "../types";

export function useAppSession({
  onInstallReset,
}: {
  onInstallReset: () => void;
}) {
  const [booting, setBooting] = useState(true);
  const [sessionOk, setSessionOk] = useState(false);
  const [needLogin, setNeedLogin] = useState(false);
  const [gatewayUser, setGatewayUser] = useState<GatewayIdentity | null>(null);
  const [loginErr, setLoginErr] = useState("");
  const [username, setUsername] = useState("");
  const [server, setServer] = useState("");
  const [libs, setLibs] = useState<Lib[]>([]);
  const [sum, setSum] = useState<Record<string, number>>({});
  const [favTotal, setFavTotal] = useState<number | null>(null);
  const [webUpdateInfo, setWebUpdateInfo] = useState<WebUpdateResult | null>(null);
  const [disclaimerOpen, setDisclaimerOpen] = useState(false);

  const webUpdateCheckedRef = useRef(false);
  const disclaimerVerRef = useRef("");
  const probeInFlightRef = useRef<Promise<boolean> | null>(null);
  const onInstallResetRef = useRef(onInstallReset);
  onInstallResetRef.current = onInstallReset;

  const probeSession = useCallback(async () => {
    if (probeInFlightRef.current) return probeInFlightRef.current;
    const run = (async () => {
      try {
        const v = await invoke<any>("probe_session");
        const gw: GatewayIdentity | null = v?.gateway && typeof v.gateway === "object" ? v.gateway : null;
        if (gw) {
          setGatewayUser(gw);
          if (gw.username) setUsername((prev) => prev || String(gw.username));
        }
        const data = v?.data ?? (v && !("mediaAuthed" in v) ? v : null);
        const mediaAuthed =
          typeof v?.mediaAuthed === "boolean"
            ? v.mediaAuthed
            : !!(data && (data.username || data.guid || data.user));

        if (syncServerInstallId(v?.installId, mediaAuthed)) {
          onInstallResetRef.current();
        }

        if (mediaAuthed) {
          setSessionOk(true);
          setUsername(String(data?.username ?? gw?.username ?? ""));
          setNeedLogin(false);
          setLoginErr("");
          setBooting(false);
          return true;
        }

        setSessionOk(false);
        setLibs([]);
        setNeedLogin(true);
        setBooting(false);
        return false;
      } catch (ex) {
        const raw = ex instanceof Error ? ex.message : String(ex ?? "");
        const isNetErr = !raw || /failed to fetch|networkerror|load failed|network request failed/i.test(raw);
        const msg = isNetErr ? "无法连接 AniBox 服务，请检查网络或应用运行状态" : raw;
        setLoginErr(msg);
        showAppToast(isNetErr ? "无法连接 AniBox 服务" : msg);
        setSessionOk(false);
        setNeedLogin(true);
        setBooting(false);
        return false;
      }
    })();
    probeInFlightRef.current = run;
    try {
      return await run;
    } finally {
      probeInFlightRef.current = null;
    }
  }, []);

  useEffect(() => {
    const sp = new URLSearchParams(location.search);
    const errParam = sp.get("oauth_err");
    if (errParam) {
      setLoginErr(errParam);
      try {
        history.replaceState(null, "", location.pathname);
      } catch {
        /* ignore */
      }
    }
    void probeSession();
  }, [probeSession]);

  const handleLogout = useCallback(async () => {
    try {
      await invoke("webapp_logout");
    } catch {
      /* ignore */
    }
    setSessionOk(false);
    setLibs([]);
    setLoginErr("");
    setNeedLogin(true);
  }, []);

  const reportErr = useCallback(
    (raw: unknown, context?: string) => {
      const kind = classifyError(raw);
      if (kind === "auth-expired") {
        void probeSession().then((ok) => {
          if (!ok) setNeedLogin(true);
        });
        return;
      }
      const msg = userFacingError(raw);
      showAppToast(context ? `${context}：${msg}` : msg);
    },
    [probeSession],
  );

  const loadLibs = useCallback(async (): Promise<Lib[]> => {
    const data = await invoke<any>("get_media_libs");
    const arr = Array.isArray(data) ? data : (data?.data ?? []);
    const list = Array.isArray(arr) ? arr : [];
    setLibs(list);
    return list;
  }, []);

  const refreshFavTotal = useCallback(() => {
    invoke<any>("get_favorites_list", { page: 1 })
      .then((v) => {
        const d = v?.data ?? v;
        setFavTotal(typeof d?.total === "number" ? d.total : 0);
      })
      .catch(() => {});
  }, []);

  const refreshSidebarCounts = useCallback(() => {
    if (!sessionOk) return;
    invoke<any>("get_media_sum")
      .then((v) => {
        const d = v?.data ?? v;
        if (d && typeof d === "object") setSum(d);
      })
      .catch(() => {});
    refreshFavTotal();
  }, [sessionOk, refreshFavTotal]);

  useEffect(() => {
    if (!sessionOk) return;
    let alive = true;
    loadLibs().catch((e) => reportErr(e, "加载媒体库失败"));
    invoke<Record<string, number>>("get_media_sum")
      .then((v) => {
        if (!alive) return;
        const d = (v as any)?.data ?? v;
        setSum(d && typeof d === "object" ? d : {});
      })
      .catch(() => {});
    refreshFavTotal();
    fetch("/app/anibox/api/status", { credentials: "include" })
      .then((r) => r.json())
      .then((j) => {
        if (!alive) return;
        const up = String(j?.upstream ?? "");
        if (up) setServer(up.replace(/^https?:\/\//, "").replace(/\/$/, ""));
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [sessionOk, loadLibs, reportErr, refreshFavTotal]);

  useEffect(() => {
    const onFav = () => refreshFavTotal();
    window.addEventListener("anibox-favorites-changed", onFav);
    return () => window.removeEventListener("anibox-favorites-changed", onFav);
  }, [refreshFavTotal]);

  // 免责声明：仅在 sessionOk 就绪后按「首次安装 / 版本更新」判定
  const disclaimerScopeKey = gatewayUser?.uid || username || "default";
  useEffect(() => {
    if (!sessionOk) {
      setDisclaimerOpen(false);
      return;
    }
    let alive = true;
    void getLiveVersion().then((ver) => {
      if (!alive || !ver) return;
      const acked = readAckedDisclaimerVersion(disclaimerScopeKey);
      if (shouldShowDisclaimerForVersion(ver, acked)) {
        disclaimerVerRef.current = ver;
        setDisclaimerOpen(true);
      } else {
        setDisclaimerOpen(false);
      }
    });
    return () => {
      alive = false;
    };
  }, [sessionOk, disclaimerScopeKey]);

  const handleDisclaimerAgree = useCallback(() => {
    if (disclaimerVerRef.current) {
      writeAckedDisclaimerVersion(disclaimerVerRef.current, disclaimerScopeKey);
    }
    setDisclaimerOpen(false);
  }, [disclaimerScopeKey]);

  const handleDisclaimerExit = useCallback(() => {
    setDisclaimerOpen(false);
    try {
      window.close();
    } catch {
      /* ignore */
    }
    location.replace("/");
  }, []);

  // 启动静默检查更新（CNB 优先 → 官网 → GitHub 兜底，6 小时缓存）
  useEffect(() => {
    if (!sessionOk || webUpdateCheckedRef.current) return;
    let alive = true;
    const timer = window.setTimeout(() => {
      if (!alive || webUpdateCheckedRef.current) return;
      // 在真正发起检查时才置位，避免 React 严格模式或快速重渲染提前清掉定时器导致自动更新提示永久失效
      webUpdateCheckedRef.current = true;
      void getLiveVersion()
        .then((ver) => checkWebUpdate(false, ver))
        .then((res) => {
          if (!alive) return;
          if (res.hasUpdate && res.downloadUrl && !isWebVersionIgnored(res.latestVersion)) {
            setWebUpdateInfo(res);
          }
        })
        .catch(() => {});
    }, 2500);
    return () => {
      alive = false;
      window.clearTimeout(timer);
    };
  }, [sessionOk]);

  return {
    booting,
    sessionOk,
    needLogin,
    gatewayUser,
    loginErr,
    username,
    server,
    libs,
    sum,
    favTotal,
    webUpdateInfo,
    setWebUpdateInfo,
    disclaimerOpen,
    handleDisclaimerAgree,
    handleDisclaimerExit,
    probeSession,
    handleLogout,
    reportErr,
    loadLibs,
    refreshSidebarCounts,
  };
}
