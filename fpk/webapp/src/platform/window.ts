// platform/window.ts —— @tauri-apps/api/window 的网页端替代。
// 网页端没有窗口管理器：getCurrentWindow 提供最小 no-op 面，让桌面拷贝组件能 import。
// plugin-opener（TraktConnectModal 里 openUrl）在网页端走新标签页。

export interface WebviewWindowShim {
  setTitle(t: string): Promise<void>;
  close(): Promise<void>;
  hide(): Promise<void>;
  show(): Promise<void>;
  minimize(): Promise<void>;
  isMaximized(): Promise<boolean>;
  onResized(cb?: unknown): Promise<() => void>;
  onDestroyed(cb?: unknown): Promise<() => void>;
  setFullscreen(on: boolean): Promise<void>;
  /** TitleBar 的窗口控制键在网页端为 no-op（浏览器无窗口管理器） */
  toggleMaximize(): Promise<void>;
  startResizeDragging(_dir: string): Promise<void>;
  startDragging(): Promise<void>;
}

function noopUnlisten(): () => void {
  return () => {};
}

export function getCurrentWindow(): WebviewWindowShim {
  return {
    setTitle: async (t: string) => {
      try {
        document.title = t;
      } catch {
        /* ignore */
      }
    },
    close: async () => {
      /* 网页端关窗口 = 关标签页，交给浏览器 */
    },
    hide: async () => {},
    show: async () => {},
    minimize: async () => {},
    isMaximized: async () => false,
    onResized: async () => noopUnlisten(),
    onDestroyed: async () => noopUnlisten(),
    setFullscreen: async () => {},
    toggleMaximize: async () => {},
    startResizeDragging: async () => {},
    startDragging: async () => {},
  };
}

// plugin-opener.openUrl 的网页端等价。
export async function openUrl(url: string): Promise<void> {
  try {
    window.open(url, "_blank", "noopener");
  } catch {
    /* ignore */
  }
}
