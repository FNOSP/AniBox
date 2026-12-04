// player/danmaku/DanmakuLayer.tsx —— 弹幕 React 组件层（Emby 深色毛玻璃统一视觉）。
// canvas 叠播放区上层、OSD 控件下层；设置面板与音轨/字幕/设置采用完全一致的深色毛玻璃体系。

import { useEffect, useRef, useState } from "react";
import { X } from "lucide-react";
import { DanmakuEngine, DEFAULT_DANMAKU_STYLE, type DanmakuStyle } from "./DanmakuEngine";
import { DanmakuService } from "./DanmakuService";

export interface DanmakuLayerProps {
  stageRef: React.RefObject<HTMLElement | null>;
  getTime: () => { position: number; duration: number; paused: boolean };
  guid: string;
  enabled: boolean;
  onToggleEnabled?: () => void;
  maxScreen?: number;
  panelOpen?: boolean;
  onPanelClose?: () => void;
}

const TYPE_LABELS: Record<number, string> = {
  4: "底部弹幕",
  5: "顶部弹幕",
};

export function DanmakuLayer({
  stageRef,
  guid,
  enabled,
  onToggleEnabled,
  maxScreen = 0,
  panelOpen: panelOpenProp,
  onPanelClose,
}: DanmakuLayerProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const engineRef = useRef<DanmakuEngine | null>(null);
  const serviceRef = useRef<DanmakuService | null>(null);
  const [style, setStyle] = useState<DanmakuStyle>(() => ({
    ...DEFAULT_DANMAKU_STYLE,
    ...DanmakuService.loadStyle(),
  }));
  const [meta, setMeta] = useState<any>(null);
  const [count, setCount] = useState(0);
  const [error, setError] = useState("");
  const [panelOpenLocal, setPanelOpenLocal] = useState(false);
  const panelOpen = panelOpenProp ?? panelOpenLocal;
  const closePanel = () => {
    if (onPanelClose) onPanelClose();
    else setPanelOpenLocal(false);
  };
  const [offset, setOffset] = useState(() => serviceRef.current?.getOffset() ?? 0);

  const enabledRef = useRef(enabled);
  useEffect(() => {
    enabledRef.current = enabled;
  }, [enabled]);

  useEffect(() => {
    const svc = new DanmakuService();
    serviceRef.current = svc;
    svc.onLoaded = (items, m) => {
      setMeta(m);
      setCount(items.length);
      setError("");
      engineRef.current?.loadItems(items);
    };
    svc.onError = (e) => {
      setError(e);
    };
    svc.onMaxScreen = (n) => engineRef.current?.setMaxScreen(n || maxScreen);
    const eng = new DanmakuEngine();
    eng.setMaxScreen(maxScreen);
    eng.setStyle(style);
    eng.setTimeOffset(svc.getOffset());
    engineRef.current = eng;
    return () => {
      eng.detach();
      engineRef.current = null;
      serviceRef.current = null;
    };
  }, [guid]); // eslint-disable-line react-hooks/exhaustive-deps

  useEffect(() => {
    const stage = stageRef.current;
    const canvas = canvasRef.current;
    if (!stage || !canvas) return;
    const tryAttach = () => {
      const video =
        stage.querySelector("video") ??
        (stage.querySelector("canvas.wp-wasm-host canvas") as HTMLVideoElement | null);
      if (video) {
        const eng = engineRef.current;
        if (!eng) return true;
        eng.attach(canvas, video);
        eng.setEnabled(enabledRef.current);
        const svc = serviceRef.current;
        if (svc && svc.count > 0) eng.loadItems(svc.all);
        eng.setTimeOffset(svc?.getOffset() ?? 0);
        return true;
      }
      return false;
    };
    if (!tryAttach()) {
      const iv = window.setInterval(() => {
        if (tryAttach()) window.clearInterval(iv);
      }, 250);
      return () => window.clearInterval(iv);
    }
  }, [stageRef, guid]);

  useEffect(() => {
    if (!guid || !enabled) return;
    void serviceRef.current?.load(guid);
  }, [guid, enabled]);

  useEffect(() => {
    engineRef.current?.setStyle(style);
    DanmakuService.saveStyle(style as unknown as Record<string, unknown>);
  }, [style]);

  useEffect(() => {
    engineRef.current?.setEnabled(enabled);
  }, [enabled]);

  const patchStyle = (patch: Partial<DanmakuStyle>) => setStyle((s) => ({ ...s, ...patch }));
  const toggleType = (t: number) => {
    const cur = serviceRef.current?.getFilter() ?? { blacklist: [], blockTypes: [] };
    const has = cur.blockTypes.includes(t);
    const next = has ? cur.blockTypes.filter((x) => x !== t) : [...cur.blockTypes, t];
    serviceRef.current?.setFilter(cur.blacklist, next);
    const raw = serviceRef.current?.rawAll ?? [];
    serviceRef.current?.applyFilterTo(raw);
    const next2 = serviceRef.current?.all ?? [];
    setCount(next2.length);
    engineRef.current?.loadItems(next2);
  };
  const getFilter = () => serviceRef.current?.getFilter() ?? { blacklist: [], blockTypes: [] };

  const fontPct = Math.round((style.fontScale / DEFAULT_DANMAKU_STYLE.fontScale) * 100);

  return (
    <>
      <canvas
        ref={canvasRef}
        className="emby-dm-canvas"
        style={{ display: enabled ? "block" : "none", pointerEvents: "none" }}
      />
      {panelOpen && (
        <div
          className="emby-popover emby-dm-popover"
          role="dialog"
          aria-label="弹幕设置"
          onClick={(e) => e.stopPropagation()}
        >
          <div className="emby-pop-head">
            <span>弹幕</span>
            <button type="button" className="emby-pop-close" onClick={closePanel} aria-label="关闭">
              <X size={16} />
            </button>
          </div>

          <div className="emby-dm-body">
            <div className="emby-dm-row">
              <span className="emby-dm-label">显示弹幕</span>
              <span className="emby-dm-badge">{count > 0 ? `${count} 条` : error || "未匹配"}</span>
              <button
                type="button"
                className={`emby-switch${enabled ? " on" : ""}`}
                onClick={() => onToggleEnabled?.()}
                aria-label="显示弹幕"
              />
            </div>

            <label className="emby-slider-row">
              <span>字号</span>
              <input
                type="range"
                min={50}
                max={180}
                step={5}
                value={fontPct}
                onChange={(e) =>
                  patchStyle({ fontScale: DEFAULT_DANMAKU_STYLE.fontScale * (Number(e.target.value) / 100) })
                }
              />
              <span className="emby-slider-val">{fontPct}%</span>
            </label>

            <label className="emby-slider-row">
              <span>速度</span>
              <input
                type="range"
                min={4}
                max={16}
                step={1}
                value={style.scrollDuration}
                onChange={(e) => patchStyle({ scrollDuration: Number(e.target.value) })}
              />
              <span className="emby-slider-val">{style.scrollDuration}s</span>
            </label>

            <label className="emby-slider-row">
              <span>不透明度</span>
              <input
                type="range"
                min={30}
                max={100}
                step={5}
                value={Math.round(style.opacity * 100)}
                onChange={(e) => patchStyle({ opacity: Number(e.target.value) / 100 })}
              />
              <span className="emby-slider-val">{Math.round(style.opacity * 100)}%</span>
            </label>

            <label className="emby-slider-row">
              <span>显示区域</span>
              <input
                type="range"
                min={30}
                max={100}
                step={5}
                value={Math.round(style.displayArea * 100)}
                onChange={(e) => patchStyle({ displayArea: Number(e.target.value) / 100 })}
              />
              <span className="emby-slider-val">{Math.round(style.displayArea * 100)}%</span>
            </label>

            <div className="emby-dm-row">
              <label className="emby-dm-check">
                <input
                  type="checkbox"
                  checked={style.autoScale}
                  onChange={(e) => patchStyle({ autoScale: e.target.checked })}
                />
                <span>密度自适应</span>
              </label>
              <button
                type="button"
                className="emby-chip-btn"
                onClick={() => setStyle({ ...DEFAULT_DANMAKU_STYLE })}
              >
                恢复默认
              </button>
            </div>

            <div className="emby-dm-row">
              <span className="emby-dm-sub">屏蔽类型</span>
              <div className="emby-dm-chips">
                {[4, 5].map((t) => (
                  <button
                    key={t}
                    type="button"
                    className={`emby-chip-btn${getFilter().blockTypes.includes(t) ? " on" : ""}`}
                    onClick={() => toggleType(t)}
                  >
                    {TYPE_LABELS[t]}
                  </button>
                ))}
              </div>
            </div>

            <label className="emby-slider-row">
              <span>时间校正</span>
              <input
                type="range"
                min={-30}
                max={30}
                step={1}
                value={offset}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  setOffset(v);
                  serviceRef.current?.setOffset(v);
                  engineRef.current?.setTimeOffset(v);
                }}
              />
              <span className="emby-slider-val">{offset > 0 ? `+${offset}s` : `${offset}s`}</span>
            </label>

            {meta && (
              <div className="emby-dm-meta">
                <div className="emby-dm-meta-src">来源 {meta.source ?? "未知"}</div>
                <div className="emby-dm-meta-title">
                  {meta.matchedTitle ?? meta.searchTitle}
                  {meta.sim != null ? `（相似度 ${Math.round(Number(meta.sim) * 100)}%）` : ""}
                </div>
                <button
                  type="button"
                  className="emby-chip-btn"
                  onClick={() => void serviceRef.current?.clearMatch().then(() => setMeta(null))}
                >
                  清除匹配
                </button>
              </div>
            )}
          </div>
        </div>
      )}
    </>
  );
}
