/* 更新运行时调度器（单一真相状态机）：
   负责协调「启动/定时检查更新」「稍后提醒 → 后台静默下载安装包」「下载完成自动弹出安装更新页」
   以及「下一版发布时淘汰旧版状态、避免设置页与后台重复下载」的完整闭环。 */
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import type { UpdateCheckResult, UpdateDownloadResult, UpdateProgress } from "../types";
import { asText } from "./update";

export type UpdateProgressView = {
  percent: number;
  message: string;
  speed: number;
};

export type DownloadedInstaller = UpdateDownloadResult & {
  version: string;
};

export type UpdateRuntimeState = {
  checkInfo: UpdateCheckResult | null;
  phase: "idle" | "downloading" | "ready" | "error";
  downloadingVersion: string;
  background: boolean;
  downloaded: DownloadedInstaller | null;
  progress: UpdateProgressView | null;
  error: string;
};

export type UpdateReadyHandler = (info: UpdateCheckResult, downloaded: UpdateDownloadResult) => void;

export type UpdateManagerDeps = {
  download: (version: string) => Promise<UpdateDownloadResult>;
  cancel: () => Promise<void>;
  subscribeProgress?: (cb: (p: UpdateProgressView) => void) => () => void;
};

function normVersion(v: string | undefined | null): string {
  return (v ?? "").trim().replace(/^v/i, "");
}

function sameVersion(a: string | undefined | null, b: string | undefined | null): boolean {
  const na = normVersion(a);
  const nb = normVersion(b);
  return Boolean(na && nb && na === nb);
}

function parseProgressPayload(raw: unknown): UpdateProgressView {
  const p = (raw ?? {}) as Partial<UpdateProgress> & Record<string, unknown>;
  let percent = Number(p.percent);
  if (!Number.isFinite(percent)) {
    const loaded = Number(p.loaded);
    const total = Number(p.total);
    percent = Number.isFinite(loaded) && Number.isFinite(total) && total > 0 ? (loaded / total) * 100 : 0;
  }
  percent = Math.max(0, Math.min(100, percent));
  const speed = Number(p.speed);
  return {
    percent,
    message: asText(p.message ?? p.phase),
    speed: Number.isFinite(speed) && speed > 0 ? speed : 0,
  };
}

export function createUpdateManager(deps: UpdateManagerDeps) {
  let state: UpdateRuntimeState = {
    checkInfo: null,
    phase: "idle",
    downloadingVersion: "",
    background: false,
    downloaded: null,
    progress: null,
    error: "",
  };

  const listeners = new Set<(s: UpdateRuntimeState) => void>();
  const readyListeners = new Set<UpdateReadyHandler>();
  /** 本次运行中被用户主动点击「取消下载」的版本：关窗后不再自动后台下载。 */
  const userCancelledVersions = new Set<string>();
  /** 正在进行的下载 promise（按规范化版本号去重） */
  let inflight: { version: string; gen: number; promise: Promise<UpdateDownloadResult> } | null = null;
  let taskGen = 0;
  let progressListening = false;

  const emit = () => {
    const snap = { ...state };
    listeners.forEach((fn) => fn(snap));
  };

  const setState = (patch: Partial<UpdateRuntimeState>) => {
    state = { ...state, ...patch };
    emit();
  };

  const ensureProgressListener = () => {
    if (progressListening || !deps.subscribeProgress) return;
    progressListening = true;
    deps.subscribeProgress((prog) => {
      if (state.phase !== "downloading") return;
      setState({ progress: prog });
    });
  };

  const getState = (): UpdateRuntimeState => ({ ...state });

  const subscribe = (fn: (s: UpdateRuntimeState) => void): (() => void) => {
    ensureProgressListener();
    listeners.add(fn);
    return () => {
      listeners.delete(fn);
    };
  };

  const onBackgroundReady = (fn: UpdateReadyHandler): (() => void) => {
    readyListeners.add(fn);
    return () => {
      readyListeners.delete(fn);
    };
  };

  /** 同步 update_check 的最新结果：
   *  - 若下一版已发布，淘汰旧版本已下载状态；若旧版本正在下载，主动中断；
   *  - 若后端命中最新版的本地完整缓存（cachedDownload），直接置为 ready。 */
  const syncFromCheck = (info: UpdateCheckResult) => {
    ensureProgressListener();
    const latest = normVersion(info.latestVersion);

    if (!info.hasUpdate || !latest) {
      if (inflight) {
        taskGen += 1;
        inflight = null;
        void deps.cancel().catch(() => {});
      }
      setState({
        checkInfo: info,
        phase: "idle",
        downloadingVersion: "",
        background: false,
        downloaded: null,
        progress: null,
        error: "",
      });
      return;
    }

    // 如果正在下载的是更旧版本，立即作废并取消它
    if (inflight && !sameVersion(inflight.version, latest)) {
      taskGen += 1;
      inflight = null;
      void deps.cancel().catch(() => {});
    }

    // 后端返回了已校验就绪的最新版安装包
    if (info.updateType === "full" && info.cachedDownload?.path) {
      setState({
        checkInfo: info,
        phase: "ready",
        downloadingVersion: "",
        background: false,
        downloaded: {
          version: latest,
          path: info.cachedDownload.path,
          size: info.cachedDownload.size,
        },
        progress: { percent: 100, message: "安装包已就绪", speed: 0 },
        error: "",
      });
      return;
    }

    // 保留同版本正在进行中的下载或已就绪态；若版本变了则清理旧版本态
    const keepDownloaded =
      state.downloaded && sameVersion(state.downloaded.version, latest) ? state.downloaded : null;
    const keepInflight = inflight && sameVersion(inflight.version, latest);

    setState({
      checkInfo: info,
      phase: keepDownloaded ? "ready" : keepInflight ? "downloading" : "idle",
      downloadingVersion: keepInflight ? latest : "",
      background: keepInflight ? state.background : false,
      downloaded: keepDownloaded,
      progress: keepDownloaded
        ? { percent: 100, message: "安装包已就绪", speed: 0 }
        : keepInflight
          ? state.progress
          : null,
      error: keepInflight ? state.error : "",
    });
  };

  /** 启动全量安装包下载（支持前台与后台模式；同版本自动去重复用）。 */
  const startDownload = (
    info: UpdateCheckResult,
    opts?: { background?: boolean },
  ): Promise<UpdateDownloadResult> => {
    ensureProgressListener();
    const targetVer = normVersion(info.latestVersion);
    const isBg = Boolean(opts?.background);

    if (!targetVer) {
      return Promise.reject(new Error("缺少目标版本号"));
    }

    // 1) 同版本已下载完成：直接返回
    if (state.downloaded && sameVersion(state.downloaded.version, targetVer)) {
      return Promise.resolve({
        path: state.downloaded.path,
        size: state.downloaded.size,
      });
    }

    // 2) 同版本正在下载中：复用同一个进行中任务（前台点击转前台，不打断进度）
    if (inflight && sameVersion(inflight.version, targetVer)) {
      setState({
        checkInfo: info,
        background: isBg ? state.background : false,
        error: "",
      });
      return inflight.promise;
    }

    // 3) 正在下载旧版本：作废并取消旧任务，准备下载新版
    if (inflight && !sameVersion(inflight.version, targetVer)) {
      void deps.cancel().catch(() => {});
    }

    // 前台主动开始下载时，清除该版本的手动取消标记
    if (!isBg) {
      userCancelledVersions.delete(targetVer);
    }

    const myGen = ++taskGen;
    setState({
      checkInfo: info,
      phase: "downloading",
      downloadingVersion: targetVer,
      background: isBg,
      downloaded: null,
      progress: { percent: 0, message: "准备下载…", speed: 0 },
      error: "",
    });

    const promise = deps
      .download(info.latestVersion)
      .then((res) => {
        // 已被更新版本或取消动作替代：忽略过期结果
        if (myGen !== taskGen) {
          return res;
        }
        const wasBg = state.background;
        const latestInfo = state.checkInfo && sameVersion(state.checkInfo.latestVersion, targetVer)
          ? state.checkInfo
          : info;
        inflight = null;
        setState({
          checkInfo: { ...latestInfo, cachedDownload: res },
          phase: "ready",
          downloadingVersion: "",
          background: false,
          downloaded: { version: targetVer, path: res.path, size: res.size },
          progress: { percent: 100, message: "安装包已就绪", speed: 0 },
          error: "",
        });
        if (wasBg) {
          readyListeners.forEach((fn) => fn(latestInfo, res));
        }
        return res;
      })
      .catch((err) => {
        if (myGen !== taskGen) {
          throw err;
        }
        const wasBg = state.background;
        const userCancelled = userCancelledVersions.has(targetVer);
        inflight = null;
        setState({
          phase: wasBg || userCancelled ? "idle" : "error",
          downloadingVersion: "",
          background: false,
          progress: null,
          error: wasBg || userCancelled ? "" : String(err),
        });
        throw err;
      });

    inflight = { version: targetVer, gen: myGen, promise };
    return promise;
  };

  /** 将当前进行中的下载转为后台模式（用户下载中途点「稍后提醒」关闭弹窗时调用）。 */
  const moveToBackground = (info: UpdateCheckResult) => {
    const targetVer = normVersion(info.latestVersion);
    if (inflight && sameVersion(inflight.version, targetVer)) {
      setState({ checkInfo: info, background: true });
    }
  };

  /** 用户在更新提示弹窗点击「稍后提醒」：
   *  - 若为全量更新、尚未下载完成且非用户主动取消，则自动在后台静默下载安装包；
   *  - 若已在下载中，则平滑转入后台继续下载；
   *  - 下载完成后自动通过 `onBackgroundReady` 触发弹出安装更新页面。 */
  const deferAndBackgroundDownload = (info: UpdateCheckResult): boolean => {
    const targetVer = normVersion(info.latestVersion);
    if (!info.hasUpdate || !targetVer || info.updateType !== "full") {
      return false;
    }
    if (userCancelledVersions.has(targetVer)) {
      return false;
    }
    if (state.downloaded && sameVersion(state.downloaded.version, targetVer)) {
      return false;
    }
    if (inflight && sameVersion(inflight.version, targetVer)) {
      moveToBackground(info);
      return true;
    }
    void startDownload(info, { background: true }).catch(() => {
      /* 后台静默下载失败不打扰用户（断点已保留，后续重试或下次检查再续传） */
    });
    return true;
  };

  /** 用户主动点击「取消下载」：记录取消意愿并调用后端取消。 */
  const cancelDownload = async (version?: string): Promise<void> => {
    const targetVer = normVersion(version ?? state.downloadingVersion ?? state.checkInfo?.latestVersion);
    if (targetVer) {
      userCancelledVersions.add(targetVer);
    }
    taskGen += 1;
    inflight = null;
    setState({
      phase: "idle",
      downloadingVersion: "",
      background: false,
      progress: null,
      error: "",
    });
    await deps.cancel();
  };

  const isUserCancelled = (version: string): boolean => userCancelledVersions.has(normVersion(version));

  return {
    getState,
    subscribe,
    onBackgroundReady,
    syncFromCheck,
    startDownload,
    moveToBackground,
    deferAndBackgroundDownload,
    cancelDownload,
    isUserCancelled,
  };
}

/** 桌面端默认全局更新调度器单例 */
export const updateManager = createUpdateManager({
  download: (version) => invoke<UpdateDownloadResult>("update_download", { version }),
  cancel: () => invoke<void>("update_cancel"),
  subscribeProgress: (cb) => {
    let disposed = false;
    const unlistenPromise = listen("update-progress", (e) => {
      if (!disposed) cb(parseProgressPayload(e.payload));
    });
    return () => {
      disposed = true;
      unlistenPromise.then((f) => f()).catch(() => {});
    };
  },
});
