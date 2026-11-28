// player/danmaku/DanmakuLayer.tsx —— 弹幕 React 组件层（计划书 §8.1）：
// canvas 叠播放区上层、控件条下层；设置面板（React 版，设置项定义照 danmakuWeb 原样保留）。
// HlsEngine 与 WasmEngine 都走 MediaEngine.onTimeUpdate 驱动 —— 两模式弹幕行为 100% 一致（§8.1）。
import { useEffect, useRef, useState } from "react";
import { DanmakuEngine, DEFAULT_DANMAKU_STYLE, type DanmakuStyle } from "./DanmakuEngine";
import { DanmakuService } from "./DanmakuService";

export interface DanmakuLayerProps {
  /** 播放区容器（canvas 绝对定位铺满它；z 高于 video、低于控件条）。 */
  stageRef: React.RefObject<HTMLElement | null>;
  /** 引擎时间源：每帧回调 (position, duration, paused)。 */
  getTime: () => { position: number; duration: number; paused: boolean };
  guid: string;
  /** 弹幕总开关（PlayerPage 的 dmOn；持久化由 DanmakuToggle 负责，本层只跟随）。 */
  enabled: boolean;
  /** 面板内总开关的切换回调（同步 PlayerPage dmOn + 持久化）。 */
  onToggleEnabled?: () => void;
  /** 后端同屏上限（biliDanmakuMaxScreen）。 */
  maxScreen?: number;
}

const TYPE_LABELS: Record<number, string> = {
  4: "底部",
  5: "顶部",
};

export function DanmakuLayer({ stageRef, getTime, guid, enabled, onToggleEnabled, maxScreen = 0 }: DanmakuLayerProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const engineRef = useRef<DanmakuEngine | null>(null);
  const serviceRef = useRef<DanmakuService | null>(null);
  const rafRef = useRef(0);
  const [style, setStyle] = useState<DanmakuStyle>(() => ({
    ...DEFAULT_DANMAKU_STYLE,
    ...DanmakuService.loadStyle(),
  }));
  const [meta, setMeta] = useState<any>(null);
  const [count, setCount] = useState(0);
  const [error, setError] = useState("");
  // 面板随弹幕开关直接显示（danmakuWeb 原语义「点按钮即达样式面板」；可收起）
  const [panelOpen, setPanelOpen] = useState(true);
  const [offset, setOffset] = useState(() => serviceRef.current?.getOffset() ?? 0);

  // 引擎/服务单例
  useEffect(() => {
    const svc = new DanmakuService();
    serviceRef.current = svc;
    (window as any).__dmDebug = { svcCreated: true, at: Date.now() }; // 观测点（照 __fntvAutoK 惯例）
    svc.onLoaded = (items, m) => {
      (window as any).__dmDebug = { loaded: true, len: items.length, at: Date.now() };
      setMeta(m);
      setCount(items.length);
      setError("");
      engineRef.current?.loadItems(items);
    };
    svc.onError = (e) => {
      (window as any).__dmDebug = { loaded: false, error: String(e), at: Date.now() };
      setError(e);
    };
    svc.onMaxScreen = (n) => engineRef.current?.setMaxScreen(n || maxScreen);
    const eng = new DanmakuEngine();
    eng.setMaxScreen(maxScreen);
    eng.setStyle(style);
    engineRef.current = eng;
    // 渲染循环：读外部时间源，分段喂 + seek 检测
    let lastPos = -1;
    const loop = () => {
      rafRef.current = requestAnimationFrame(loop);
      const { position, paused } = getTime();
      if (Math.abs(position - lastPos) > 1.5) eng.onSeek(position); // seek 无鬼影
      lastPos = position;
      if (!paused) {
        const seg = svc.feed(position);
        if (seg) eng.loadItems(seg.items);
      }
    };
    rafRef.current = requestAnimationFrame(loop);
    return () => {
      cancelAnimationFrame(rafRef.current);
      eng.detach();
      engineRef.current = null;
      serviceRef.current = null;
    };
  }, [guid]); // eslint-disable-line react-hooks/exhaustive-deps

  // canvas 挂到 stage（video 元素由 PlayerPage 通过 stage.dataset 传入——
  // 这里直接扫 stage 里的 video，两引擎都适用）
  useEffect(() => {
    const stage = stageRef.current;
    const canvas = canvasRef.current;
    if (!stage || !canvas) return;
    const tryAttach = () => {
      const video = stage.querySelector("video") ?? (stage.querySelector("canvas.wp-wasm-host canvas") as HTMLVideoElement | null);
      if (video) {
        engineRef.current?.attach(canvas, video);
        return true;
      }
      return false;
    };
    if (!tryAttach()) {
      const iv = window.setInterval(() => {
        if (tryAttach()) window.clearInterval(iv);
      }, 300);
      return () => window.clearInterval(iv);
    }
  }, [stageRef]);

  // 拉弹幕
  useEffect(() => {
    (window as any).__dmLoadEffect = { enabled, at: Date.now() };
    if (!guid || !enabled) return;
    void serviceRef.current?.load(guid);
  }, [guid, enabled]);

  // 样式即时生效 + 持久化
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
    // 过滤已加载条目：重载当前窗口
    void serviceRef.current?.load(guid, { force: true });
  };
  const getFilter = () => serviceRef.current?.getFilter() ?? { blacklist: [], blockTypes: [] };

  return (
    <>
      <canvas
        ref={canvasRef}
        className="dm-canvas"
        style={{ display: enabled ? "block" : "none", pointerEvents: "none" }}
      />
      {panelOpen && (
        <div className="dm-panel" onClick={(e) => e.stopPropagation()}>
          <div className="dm-row dm-switch-row">
            <span>弹幕设置</span>
            <button type="button" className="dm-btn" style={{ marginLeft: "auto" }} onClick={() => setPanelOpen(false)}>
              收起
            </button>
          </div>
          <div className="dm-row dm-switch-row">
            <span>弹幕</span>
            <button
              type="button"
              className={`dm-switch${enabled ? " on" : ""}`}
              onClick={() => onToggleEnabled?.()}
              aria-label="弹幕开关"
            />
            <span className="dm-count">{count > 0 ? `${count} 条` : error || "未匹配"}</span>
          </div>

          <div className="dm-row">
            <label className="dm-slider">
              <span>字号</span>
              <input
                type="range" min={50} max={180} step={5}
                value={Math.round((style.fontScale / DEFAULT_DANMAKU_STYLE.fontScale) * 100)}
                onChange={(e) => patchStyle({ fontScale: DEFAULT_DANMAKU_STYLE.fontScale * (Number(e.target.value) / 100) })}
              />
            </label>
          </div>
          <div className="dm-row">
            <label className="dm-slider">
              <span>滚动时长</span>
              <input
                type="range" min={4} max={16} step={1}
                value={style.scrollDuration}
                onChange={(e) => patchStyle({ scrollDuration: Number(e.target.value) })}
              />
            </label>
          </div>
          <div className="dm-row">
            <label className="dm-slider">
              <span>不透明度</span>
              <input
                type="range" min={30} max={100} step={5}
                value={Math.round(style.opacity * 100)}
                onChange={(e) => patchStyle({ opacity: Number(e.target.value) / 100 })}
              />
            </label>
          </div>
          <div className="dm-row">
            <label className="dm-slider">
              <span>显示范围</span>
              <input
                type="range" min={30} max={100} step={5}
                value={Math.round(style.displayArea * 100)}
                onChange={(e) => patchStyle({ displayArea: Number(e.target.value) / 100 })}
              />
            </label>
          </div>
          <div className="dm-row">
            <label className="dm-check">
              <input
                type="checkbox"
                checked={style.autoScale}
                onChange={(e) => patchStyle({ autoScale: e.target.checked })}
              />
              <span>密度自适应</span>
            </label>
            <button type="button" className="dm-btn" onClick={() => setStyle({ ...DEFAULT_DANMAKU_STYLE })}>
              恢复默认
            </button>
          </div>
          <div className="dm-row">
            {[4, 5].map((t) => (
              <button
                key={t}
                type="button"
                className={`dm-btn${getFilter().blockTypes.includes(t) ? " blocked" : ""}`}
                onClick={() => toggleType(t)}
              >
                屏蔽{TYPE_LABELS[t]}
              </button>
            ))}
            <label className="dm-slider" style={{ flex: 1 }}>
              <span>校正</span>
              <input
                type="range" min={-30} max={30} step={1}
                value={offset}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  setOffset(v);
                  serviceRef.current?.setOffset(v);
                }}
              />
              <span className="dm-count">{offset > 0 ? `+${offset}s` : `${offset}s`}</span>
            </label>
          </div>

          {meta && (
            <div className="dm-row dm-meta">
              <span className="dm-count">
                来源：{meta.source ?? "—"} · {meta.matchedTitle ?? meta.searchTitle}
                {meta.sim != null ? `（相似度 ${Math.round(Number(meta.sim) * 100)}%）` : ""}
              </span>
              <button
                type="button"
                className="dm-btn"
                onClick={() => void serviceRef.current?.clearMatch().then(() => setMeta(null))}
              >
                清除匹配
              </button>
            </div>
          )}
        </div>
      )}
    </>
  );
}

/** 播放页底栏的「弹幕」开关按钮（面板入口）。 */
export function DanmakuToggle({ onToggle, active }: { onToggle: () => void; active: boolean }) {
  return (
    <button
      type="button"
      className={`wp-btn dm-toggle${active ? " on" : ""}`}
      onClick={onToggle}
      title="弹幕设置"
    >
      弹幕
    </button>
  );
}
