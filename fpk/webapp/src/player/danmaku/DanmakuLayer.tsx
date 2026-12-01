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
  /** [lc-2580] 设置面板开关（受控）。不传则用内部状态（默认收起）。 */
  panelOpen?: boolean;
  onPanelClose?: () => void;
}

const TYPE_LABELS: Record<number, string> = {
  4: "底部",
  5: "顶部",
};

export function DanmakuLayer({ stageRef, getTime, guid, enabled, onToggleEnabled, maxScreen = 0, panelOpen: panelOpenProp, onPanelClose }: DanmakuLayerProps) {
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
  /* [lc-2580] 面板默认**收起**。
     原来默认展开（panelOpen 初值 true），进播放页就有一块 300×~400 的深色面板
     压在画面右下角 —— 用户截图里那个大面板挡住小半个画面，第一观感就是
     「播放器不对」。B站 也没有常驻设置面板：默认只有画面 + 控件条，
     设置要点按钮才出来。这里保持一致：需要调弹幕时点底栏「弹幕」按钮。
     受控模式下由 props.panelOpen 决定。 */
  const [panelOpenLocal, setPanelOpenLocal] = useState(false);
  const panelOpen = panelOpenProp ?? panelOpenLocal;
  const closePanel = () => {
    if (onPanelClose) onPanelClose();
    else setPanelOpenLocal(false);
  };
  const [offset, setOffset] = useState(() => serviceRef.current?.getOffset() ?? 0);

  /* [lc-2579] enabled 的最新值给挂载 effect 的 interval 用（那里是闭包，
     直接读 props.enabled 会拿到首次渲染的旧值）。必须在挂载 effect 之前声明。 */
  const enabledRef = useRef(enabled);
  useEffect(() => {
    enabledRef.current = enabled;
  }, [enabled]);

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
      /* [lc-2579] 一次装全量，**不再分段喂**。
         原实现：这里 loadItems(全量)，然后 rAF 里 feed() 又 loadItems(窗口内几条)。
         loadItems 会 resetRenderState（清 active、cursor 归零），于是：
           · 每次跨 60s 窗口，正在飞的弹幕全部凭空消失（闪烁）；
           · 播放位置落进没有弹幕的窗口时，items 被换成空数组，整段画不出东西
             —— 实测 878s 处采样零像素，根因就是这个，不是 canvas 坐标问题。
         引擎内部本来就有 cursor 二分定位 + 同屏硬顶 200 + 位图按需生成，
         一次装全量（单集几百到一两万条）没有任何性能问题。 */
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
    eng.setTimeOffset(svc.getOffset());
    engineRef.current = eng;
    /* [lc-2579] 这里**不再**跑第二个 rAF 驱动 feed()。
       引擎自己 internal rAF 读 video.currentTime 渲染（见 DanmakuEngine.render），
       外层再 feed/loadItems 只会把引擎状态重置掉。 */
    return () => {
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
        const eng = engineRef.current;
        if (!eng) return true;
        eng.attach(canvas, video);
        /* [lc-2579] attach 后补三件事，缺一个都会「数据有了但画不出」：
           ① 渲染启停跟随当前开关（attach 不再硬置 enabled=true）；
           ② 弹幕可能先于 video 到达（load 比 attach 快）→ 把已装的全量补进去；
           ③ 把已持久化的时间轴校正量交给引擎。 */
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
    /* [lc-2579] 过滤即时生效且不重发请求：filterItems 在 bridge 返回的**原始**
       条目上重跑。原实现走 load(force:true) 会重新打一次后端接口，
       而且 LRU 里存的是已过滤结果，二次过滤会把之前屏蔽的永久丢掉。 */
    const raw = serviceRef.current?.rawAll ?? [];
    serviceRef.current?.applyFilterTo(raw);
    const next2 = serviceRef.current?.all ?? [];
    setCount(next2.length);
    engineRef.current?.loadItems(next2);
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
            <button type="button" className="dm-btn" style={{ marginLeft: "auto" }} onClick={closePanel}>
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
          {/* [lc-2607] 原来「屏蔽底部 / 屏蔽顶部 / 校正」挤在同一个 .dm-row 里，
              300 宽下面板放不下，「校正」标签被迫竖排断开（用户截图）。
              拆成两行：屏蔽一组、校正单独一行。 */}
          <div className="dm-row">
            <span>屏蔽</span>
            {[4, 5].map((t) => (
              <button
                key={t}
                type="button"
                className={`dm-btn${getFilter().blockTypes.includes(t) ? " blocked" : ""}`}
                onClick={() => toggleType(t)}
              >
                {TYPE_LABELS[t]}
              </button>
            ))}
          </div>
          <div className="dm-row">
            <label className="dm-slider">
              <span>校正</span>
              <input
                type="range" min={-30} max={30} step={1}
                value={offset}
                onChange={(e) => {
                  const v = Number(e.target.value);
                  setOffset(v);
                  serviceRef.current?.setOffset(v);
                  // [lc-2579] 真正生效：把校正量交给渲染核（改播放时间轴 → 弹幕时间轴的映射）
                  engineRef.current?.setTimeOffset(v);
                }}
              />
              <span className="dm-count">{offset > 0 ? `+${offset}s` : `${offset}s`}</span>
            </label>
          </div>

          {meta && (
            <>
              {/* [lc-2607] 来源行拆成两行：
                  ① 原来「来源：X · 标题（相似度 N%）」是用中点拼接的一长串，
                     既违反「不用中点做分隔符」的规范，也会把「清除匹配」按钮挤出面板。
                  ② 现在来源单独一行小字，标题 + 相似度一行，按钮独占一行靠右。 */}
              <div className="dm-row dm-meta">
                <span className="dm-count">来源 {meta.source ?? "—"}</span>
              </div>
              <div className="dm-row">
                <span className="dm-meta-title">
                  {meta.matchedTitle ?? meta.searchTitle}
                  {meta.sim != null ? `（相似度 ${Math.round(Number(meta.sim) * 100)}%）` : ""}
                </span>
              </div>
              <div className="dm-row dm-meta-actions">
                <button
                  type="button"
                  className="dm-btn"
                  onClick={() => void serviceRef.current?.clearMatch().then(() => setMeta(null))}
                >
                  清除匹配
                </button>
              </div>
            </>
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
