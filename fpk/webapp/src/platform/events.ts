// platform/events.ts —— 桌面 listen/emit 的网页端替代（计划书 §4.1 platform/events）。
//
// 网页端没有 Rust 主进程的事件源，本模块提供进程内 EventBus：
//   · 组件里 `listen<T>("watch-progress", cb)` 原样可用（返回 unlisten 函数）；
//   · 播放器/页面用 emitLocal 驱动（如进度上报后的「继续观看」刷新信号）。
// 桌面上由 Rust emit 的事件（watch-progress / history-recorded / mpv-load 等）在
// 网页端改由各写入方在本地 emit，事件名与载荷形状保持一致。

type Handler = (event: { payload: any }) => void;

const handlers = new Map<string, Set<Handler>>();

export function onLocal(event: string, cb: Handler): () => void {
  let set = handlers.get(event);
  if (!set) {
    set = new Set();
    handlers.set(event, set);
  }
  set.add(cb);
  return () => {
    set!.delete(cb);
  };
}

export function emitLocal(event: string, payload?: any): void {
  const set = handlers.get(event);
  if (!set) return;
  for (const cb of Array.from(set)) {
    try {
      cb({ payload });
    } catch (e) {
      console.error(`[events] handler error for ${event}:`, e);
    }
  }
}

// listen 对齐 Tauri 形状：返回 Promise<unlisten>。
export function listen<T = any>(event: string, cb: (e: { payload: T }) => void): Promise<() => void> {
  const un = onLocal(event, cb as Handler);
  return Promise.resolve(un);
}

// once：一次性监听。
export function once<T = any>(event: string, cb: (e: { payload: T }) => void): Promise<() => void> {
  const un = onLocal(event, (e) => {
    un();
    cb(e);
  });
  return Promise.resolve(un);
}

// emit 别名（桌面拷贝组件里的 `emit` 调用形态兼容）
export function emit(event: string, payload?: any): void {
  emitLocal(event, payload);
}
