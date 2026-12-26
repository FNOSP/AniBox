// player/danmaku/DanmakuLayer.tsx —— 弹幕画布层 + 命令式控制器（供 mpv 风格 MpvMenuPopup 统一操控）。
// 画布与控制面板解耦：画布只负责叠放渲染；所有 UI 菜单严格走 mpv clear 浅灰纱底弹窗，不再自带第二套样式弹层。

import { memo, useEffect, useRef, useState } from "react";
import { DanmakuEngine, DEFAULT_DANMAKU_STYLE, sanitizeDanmakuStyle, type DanmakuStyle } from "./DanmakuEngine";
import { DanmakuService, type DanmakuMeta, type FilterConfig } from "./DanmakuService";

export interface DanmakuCandidate {
  title: string;
  bvid: string;
  author?: string;
  duration?: string;
  source?: string;
}

export interface DanmakuControllerState {
  style: DanmakuStyle;
  filter: FilterConfig;
  offsetSec: number;
  count: number;
  meta: DanmakuMeta | null;
  error: string;
  loading: boolean;
  candidates: DanmakuCandidate[];
  searching: boolean;
  searchKeyword: string;
  searchError: string;
}

export interface DanmakuControllerActions {
  patchStyle: (patch: Partial<DanmakuStyle>) => void;
  resetStyle: () => void;
  toggleBlockKey: (key: "scroll" | "top" | "bottom" | "color" | "clear") => void;
  stepOffset: (deltaSec: number | null) => number;
  reload: () => void;
  clearMatch: () => void;
  search: (keyword: string) => Promise<void>;
  pick: (bvid: string, ep?: number) => Promise<void>;
}

export interface DanmakuController {
  state: DanmakuControllerState;
  actions: DanmakuControllerActions;
}

export interface DanmakuLayerProps {
  stageRef: React.RefObject<HTMLElement | null>;
  guid: string;
  enabled: boolean;
  /** 伪横屏/全屏布局变化标识，变更后立刻重对齐弹幕画布 */
  layoutKey?: string;
  maxScreen?: number;
  mediaMeta?: {
    title?: string;
    ep?: number;
    season?: number;
    isMovie?: boolean;
  };
  onControllerChange?: (ctrl: DanmakuController) => void;
}

export const DanmakuLayer = memo(function DanmakuLayer({
  stageRef,
  guid,
  enabled,
  layoutKey = "",
  maxScreen = 0,
  mediaMeta,
  onControllerChange,
}: DanmakuLayerProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const engineRef = useRef<DanmakuEngine | null>(null);
  const serviceRef = useRef<DanmakuService | null>(null);
  const [style, setStyle] = useState<DanmakuStyle>(() =>
    sanitizeDanmakuStyle(DanmakuService.loadStyle() as Partial<Record<keyof DanmakuStyle, unknown>>),
  );
  const [filter, setFilter] = useState<FilterConfig>({ blacklist: [], blockTypes: [], blockColor: false });
  const [offsetSec, setOffsetSec] = useState(0);
  const [meta, setMeta] = useState<DanmakuMeta | null>(null);
  const [count, setCount] = useState(0);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(false);
  const [candidates, setCandidates] = useState<DanmakuCandidate[]>([]);
  const [searching, setSearching] = useState(false);
  const [searchKeyword, setSearchKeyword] = useState("");
  const [searchError, setSearchError] = useState("");

  const enabledRef = useRef(enabled);
  useEffect(() => {
    enabledRef.current = enabled;
  }, [enabled]);

  useEffect(() => {
    let alive = true;
    const svc = new DanmakuService();
    serviceRef.current = svc;
    setFilter(svc.getFilter());
    setOffsetSec(svc.getOffset());
    setMeta(null);
    setCount(0);
    setError("");
    setCandidates([]);
    setSearchKeyword("");
    setSearchError("");
    if (mediaMeta) {
      svc.setContextMeta(mediaMeta);
    }

    const eng = new DanmakuEngine();
    eng.setMaxScreen(maxScreen);
    eng.setStyle(style);
    eng.setTimeOffset(svc.getOffset());
    engineRef.current = eng;

    // 绑定本地 alive 守卫与当前 eng 引用：彻底杜绝慢网切集时旧集弹幕延迟返回污染新集引擎
    svc.onLoaded = (items, m) => {
      if (!alive || engineRef.current !== eng) return;
      setMeta(m);
      setCount(items.length);
      setError("");
      setLoading(false);
      eng.loadItems(items);
    };
    svc.onError = (e) => {
      if (!alive || serviceRef.current !== svc) return;
      setError(e);
      setLoading(false);
    };
    svc.onMaxScreen = (n) => {
      if (!alive || engineRef.current !== eng) return;
      eng.setMaxScreen(n || maxScreen);
    };

    return () => {
      alive = false;
      svc.onLoaded = undefined;
      svc.onError = undefined;
      svc.onMaxScreen = undefined;
      eng.detach();
      if (engineRef.current === eng) engineRef.current = null;
      if (serviceRef.current === svc) serviceRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [guid]);

  useEffect(() => {
    const stage = stageRef.current;
    const canvas = canvasRef.current;
    if (!stage || !canvas) return;
    let attachedVideo: HTMLVideoElement | null = null;
    const tryAttach = () => {
      const video =
        stage.querySelector("video") ??
        (stage.querySelector("canvas.wp-wasm-host canvas") as HTMLVideoElement | null);
      if (video && video !== attachedVideo) {
        const eng = engineRef.current;
        if (!eng) return true;
        attachedVideo = video;
        eng.attach(canvas, video);
        eng.setEnabled(enabledRef.current);
        const svc = serviceRef.current;
        if (svc && svc.count > 0) eng.loadItems(svc.all);
        eng.setTimeOffset(svc?.getOffset() ?? 0);
        return true;
      }
      return !!attachedVideo && attachedVideo.isConnected;
    };
    tryAttach();
    const iv = window.setInterval(() => {
      if (tryAttach()) window.clearInterval(iv);
    }, 250);
    let mo: MutationObserver | null = null;
    if (typeof MutationObserver !== "undefined") {
      mo = new MutationObserver(() => {
        const cur = stage.querySelector("video");
        if (!attachedVideo || !attachedVideo.isConnected || (cur && cur !== attachedVideo)) {
          attachedVideo = null;
          tryAttach();
        }
      });
      mo.observe(stage, { childList: true, subtree: true });
    }
    return () => {
      window.clearInterval(iv);
      mo?.disconnect();
    };
  }, [stageRef, guid]);

  useEffect(() => {
    if (mediaMeta) {
      serviceRef.current?.setContextMeta(mediaMeta);
    }
  }, [mediaMeta?.title, mediaMeta?.ep, mediaMeta?.season, mediaMeta?.isMovie]);

  useEffect(() => {
    if (!guid || !enabled) return;
    let alive = true;
    const svc = serviceRef.current;
    setLoading(true);
    void svc?.load(guid).finally(() => {
      if (alive && serviceRef.current === svc) setLoading(false);
    });
    return () => {
      alive = false;
    };
  }, [guid, enabled]);

  useEffect(() => {
    engineRef.current?.setStyle(style);
    DanmakuService.saveStyle(style as unknown as Record<string, unknown>);
  }, [style]);

  useEffect(() => {
    engineRef.current?.setEnabled(enabled);
  }, [enabled]);

  // 全屏或伪横屏布局切换后立刻在下一动画帧与稳定帧重同步画布尺寸与坐标（避免等待 30 帧节流窗口）
  useEffect(() => {
    const raf = window.requestAnimationFrame(() => {
      engineRef.current?.syncRectNow();
    });
    const t = window.setTimeout(() => {
      engineRef.current?.syncRectNow();
    }, 160);
    return () => {
      window.cancelAnimationFrame(raf);
      window.clearTimeout(t);
    };
  }, [layoutKey]);

  const actionsRef = useRef<DanmakuControllerActions>({
    patchStyle: () => {},
    resetStyle: () => {},
    toggleBlockKey: () => {},
    stepOffset: () => 0,
    reload: () => {},
    clearMatch: () => {},
    search: async () => {},
    pick: async () => {},
  });

  actionsRef.current = {
    patchStyle: (patch) => setStyle((s) => sanitizeDanmakuStyle(patch, s)),
    resetStyle: () => setStyle({ ...DEFAULT_DANMAKU_STYLE }),
    toggleBlockKey: (key) => {
      const svc = serviceRef.current;
      if (!svc) return;
      const cur = svc.getFilter();
      let nextTypes = cur.blockTypes.slice();
      let nextColor = !!cur.blockColor;
      if (key === "clear") {
        nextTypes = [];
        nextColor = false;
      } else if (key === "color") {
        nextColor = !nextColor;
      } else if (key === "scroll") {
        const hasScroll = nextTypes.includes(1) || nextTypes.includes(2) || nextTypes.includes(3);
        nextTypes = hasScroll
          ? nextTypes.filter((t) => t !== 1 && t !== 2 && t !== 3)
          : [...nextTypes, 1, 2, 3];
      } else if (key === "top") {
        nextTypes = nextTypes.includes(5) ? nextTypes.filter((t) => t !== 5) : [...nextTypes, 5];
      } else if (key === "bottom") {
        nextTypes = nextTypes.includes(4) ? nextTypes.filter((t) => t !== 4) : [...nextTypes, 4];
      }
      svc.setFilter(cur.blacklist, nextTypes, nextColor);
      svc.applyFilterTo(svc.rawAll);
      setFilter(svc.getFilter());
      setCount(svc.all.length);
      engineRef.current?.loadItems(svc.all);
    },
    stepOffset: (deltaSec) => {
      const svc = serviceRef.current;
      const cur = svc?.getOffset() ?? 0;
      const next = deltaSec === null ? 0 : Math.round((cur + deltaSec) * 10) / 10;
      svc?.setOffset(next);
      engineRef.current?.setTimeOffset(next);
      setOffsetSec(next);
      return next;
    },
    reload: () => {
      if (!guid) return;
      setLoading(true);
      void serviceRef.current?.load(guid, { force: true }).finally(() => setLoading(false));
    },
    clearMatch: () => {
      void serviceRef.current?.clearMatch();
    },
    search: async (keyword) => {
      const q = keyword.trim();
      setSearchKeyword(q);
      setSearchError("");
      if (!q || !serviceRef.current) {
        setCandidates([]);
        return;
      }
      setSearching(true);
      try {
        const list = await serviceRef.current.searchCandidates(q);
        setCandidates(
          list.slice(0, 18).map((c: any) => {
            const rawSrc = c?.source ? String(c.source) : "";
            const source = rawSrc === "video" ? "B站" : rawSrc || undefined;
            return {
              title: String(c?.title ?? c?.name ?? c?.bvid ?? ""),
              bvid: String(c?.bvid ?? c?.id ?? ""),
              author: c?.author ? String(c.author) : undefined,
              duration: c?.duration ? String(c.duration) : undefined,
              source,
            };
          }),
        );
      } catch (e: any) {
        setCandidates([]);
        setSearchError(String(e?.message ?? e));
      } finally {
        setSearching(false);
      }
    },
    pick: async (bvid, ep) => {
      if (!bvid || !serviceRef.current) return;
      setLoading(true);
      try {
        await serviceRef.current.pick(bvid, ep);
      } finally {
        setLoading(false);
      }
    },
  };

  useEffect(() => {
    onControllerChange?.({
      state: { style, filter, offsetSec, count, meta, error, loading, candidates, searching, searchKeyword, searchError },
      actions: actionsRef.current,
    });
  }, [style, filter, offsetSec, count, meta, error, loading, candidates, searching, searchKeyword, searchError, onControllerChange]);

  return (
    <canvas
      ref={canvasRef}
      className="mpv-dm-canvas"
      style={{ display: enabled ? "block" : "none", pointerEvents: "none" }}
    />
  );
});
