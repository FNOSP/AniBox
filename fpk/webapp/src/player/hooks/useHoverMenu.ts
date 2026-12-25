// player/hooks/useHoverMenu.ts —— 播放器底栏悬停弹窗状态机（轻量防抖 + 零抖动横切 + 子菜单交互驻留）。
//
// 交互核心：
//   · 纯悬停态（sticky=false）：悬停即弹 + 320ms 缓冲收起，鼠标在底栏按钮间滑过走 45ms 微防抖；
//   · 交互驻留态（sticky=true）：一旦用户点击进入子菜单、返回上级、主动点击打开、或在弹窗内点击 keepOpen
//     选项 / 聚焦输入框，弹窗进入驻留态——即便子菜单变短使鼠标落到弹窗外部，也绝不会自动消失；
//     点击视频空白区、按 Esc、点击终态选项、再次点击当前按钮，或悬停切往另一个底栏按钮时关闭/切换。

import { useCallback, useEffect, useRef, useState } from "react";

export type MpvMenuKind =
  | "danmaku"
  | "danmaku-search"
  | "danmaku-style"
  | "danmaku-style-field"
  | "danmaku-block"
  | "danmaku-offset"
  | "sub"
  | "sub-style"
  | "audio"
  | "speed-slider"
  | "chapters"
  | "quality"
  | "skip"
  | "detail"
  | "playlist"
  | "playlist-seasons"
  | "mobile-more"
  | "context";

export type MpvMenuButtonId =
  | "danmaku"
  | "sub_track"
  | "audio_track"
  | "speed"
  | "chapters"
  | "quality"
  | "skip"
  | "detail"
  | "playlist"
  | "mobile_more";

export const SKIN_MENU_BUTTON_KIND: Record<MpvMenuButtonId, MpvMenuKind> = {
  danmaku: "danmaku",
  sub_track: "sub",
  audio_track: "audio",
  speed: "speed-slider",
  chapters: "chapters",
  quality: "quality",
  skip: "skip",
  detail: "detail",
  playlist: "playlist",
  mobile_more: "mobile-more",
};

export interface MenuStackFrame {
  kind: MpvMenuKind;
  arg?: string;
}

export type MenuTransition = "open" | "switch" | "sub-fwd" | "sub-back";

export interface OpenMenuState {
  kind: MpvMenuKind;
  arg?: string;
  anchor: MpvMenuButtonId | null;
  anchorX: number;
  anchorY: number;
  at?: { x: number; y: number };
  stack: MenuStackFrame[];
  openedAt: number;
  dir: 1 | -1;
  transition: MenuTransition;
  /** 进入子菜单或主动点击交互后置 true：鼠标离开弹窗不自动关闭，避免子菜单变短后点不到。 */
  sticky: boolean;
}

const HOVER_SWITCH_DELAY_MS = 45;
const CLOSE_DELAY_MS = 320;

/** 屏幕坐标点映射到播放器局部坐标（兼容 CSS 90° 顺时针伪横屏）。 */
export function mapScreenPointToLocal(
  clientX: number,
  clientY: number,
  hostRect: { left: number; top: number; right: number },
  rotated: boolean,
): { x: number; y: number } {
  if (rotated) {
    return {
      x: clientY - hostRect.top,
      y: hostRect.right - clientX,
    };
  }
  return {
    x: clientX - hostRect.left,
    y: clientY - hostRect.top,
  };
}

/** 锚点元素屏幕包围盒映射到播放器局部锚点（按钮水平中心、顶部边缘）。 */
export function mapAnchorRectToLocal(
  elRect: { left: number; top: number; right: number; width: number; height: number },
  hostRect: { left: number; top: number; right: number },
  rotated: boolean,
): { x: number; y: number } {
  if (rotated) {
    return {
      x: elRect.top - hostRect.top + elRect.height / 2,
      y: hostRect.right - elRect.right,
    };
  }
  return {
    x: elRect.left - hostRect.left + elRect.width / 2,
    y: elRect.top - hostRect.top,
  };
}

export function useHoverMenu(
  containerRef: React.RefObject<HTMLElement | null>,
  opts?: { rotated?: boolean },
) {
  const rotatedRef = useRef(Boolean(opts?.rotated));
  rotatedRef.current = Boolean(opts?.rotated);
  const [menu, setMenu] = useState<OpenMenuState | null>(null);
  const closeTimerRef = useRef<number | null>(null);
  const switchTimerRef = useRef<number | null>(null);
  const draggingRef = useRef(false);
  const qualityLockUntilRef = useRef(0);
  const menuRef = useRef<OpenMenuState | null>(null);
  menuRef.current = menu;

  const cancelClose = useCallback(() => {
    if (closeTimerRef.current !== null) {
      window.clearTimeout(closeTimerRef.current);
      closeTimerRef.current = null;
    }
  }, []);

  const cancelPendingSwitch = useCallback(() => {
    if (switchTimerRef.current !== null) {
      window.clearTimeout(switchTimerRef.current);
      switchTimerRef.current = null;
    }
  }, []);

  const closeMenu = useCallback(() => {
    cancelPendingSwitch();
    cancelClose();
    setMenu(null);
  }, [cancelPendingSwitch, cancelClose]);

  const pinMenu = useCallback(() => {
    cancelClose();
    setMenu((cur) => (cur && !cur.sticky ? { ...cur, sticky: true } : cur));
  }, [cancelClose]);

  const scheduleClose = useCallback(() => {
    cancelPendingSwitch();
    cancelClose();
    const cur = menuRef.current;
    // 驻留态或拖拽中不因 mouseleave 自动关闭，用户点空白区/按 Esc/切到其他按钮即可关闭
    if (!cur || cur.sticky || draggingRef.current) return;
    closeTimerRef.current = window.setTimeout(() => {
      closeTimerRef.current = null;
      const latest = menuRef.current;
      if (latest && !latest.sticky && !draggingRef.current) {
        setMenu(null);
      }
    }, CLOSE_DELAY_MS);
  }, [cancelPendingSwitch, cancelClose]);

  const measureAnchor = useCallback(
    (el: HTMLElement | null): { x: number; y: number } => {
      const host = containerRef.current;
      if (!el || !host) return { x: 240, y: 520 };
      const hr = host.getBoundingClientRect();
      const er = el.getBoundingClientRect();
      return mapAnchorRectToLocal(er, hr, rotatedRef.current);
    },
    [containerRef],
  );

  const commitOpenForButton = useCallback(
    (btnId: MpvMenuButtonId, btnEl: HTMLElement | null, isSwitch: boolean, sticky = false) => {
      const kind = SKIN_MENU_BUTTON_KIND[btnId];
      if (!kind) return;
      if (kind === "quality" && performance.now() < qualityLockUntilRef.current) {
        return;
      }
      const pt = measureAnchor(btnEl);
      setMenu({
        kind,
        anchor: btnId,
        anchorX: pt.x,
        anchorY: pt.y,
        stack: [],
        openedAt: performance.now(),
        dir: 1,
        transition: isSwitch ? "switch" : "open",
        sticky,
      });
    },
    [measureAnchor],
  );

  const openForButton = useCallback(
    (btnId: MpvMenuButtonId, btnEl: HTMLElement | null, opts?: { toggle?: boolean }) => {
      const kind = SKIN_MENU_BUTTON_KIND[btnId];
      if (!kind) return;
      if (kind === "quality" && performance.now() < qualityLockUntilRef.current) {
        return;
      }
      cancelPendingSwitch();
      cancelClose();
      const cur = menuRef.current;
      if (opts?.toggle && cur && cur.anchor === btnId && !cur.at) {
        setMenu(null);
        return;
      }
      if (cur && cur.anchor === btnId && !cur.at && !opts?.toggle) {
        return;
      }
      // 点击打开立即响应并置为交互驻留态；悬停在底栏按钮间滑过时走 45ms 微防抖
      if (opts?.toggle) {
        commitOpenForButton(btnId, btnEl, Boolean(cur && !cur.at), true);
        return;
      }
      const isSwitch = Boolean(cur && !cur.at);
      switchTimerRef.current = window.setTimeout(() => {
        switchTimerRef.current = null;
        commitOpenForButton(btnId, btnEl, isSwitch, false);
      }, HOVER_SWITCH_DELAY_MS);
    },
    [cancelPendingSwitch, cancelClose, commitOpenForButton],
  );

  const openContextAt = useCallback(
    (clientX: number, clientY: number) => {
      cancelPendingSwitch();
      cancelClose();
      const host = containerRef.current;
      if (!host) return;
      const hr = host.getBoundingClientRect();
      const { x, y } = mapScreenPointToLocal(clientX, clientY, hr, rotatedRef.current);
      setMenu({
        kind: "context",
        anchor: null,
        anchorX: x,
        anchorY: y,
        at: { x, y },
        stack: [],
        openedAt: performance.now(),
        dir: 1,
        transition: "open",
        sticky: true,
      });
    },
    [cancelPendingSwitch, cancelClose, containerRef],
  );

  const pushSubmenu = useCallback(
    (kind: MpvMenuKind, arg?: string) => {
      cancelPendingSwitch();
      cancelClose();
      setMenu((cur) => {
        if (!cur) return cur;
        return {
          ...cur,
          kind,
          arg,
          stack: [...cur.stack, { kind: cur.kind, arg: cur.arg }],
          openedAt: performance.now(),
          dir: 1,
          transition: "sub-fwd",
          // 只要点进子菜单就锁定驻留态，子菜单高度变短使鼠标悬空时也绝不自动关闭
          sticky: true,
        };
      });
    },
    [cancelPendingSwitch, cancelClose],
  );

  const popSubmenu = useCallback(() => {
    cancelPendingSwitch();
    cancelClose();
    setMenu((cur) => {
      if (!cur || cur.stack.length === 0) return cur;
      const nextStack = cur.stack.slice(0, -1);
      const prev = cur.stack[cur.stack.length - 1];
      return {
        ...cur,
        kind: prev.kind,
        arg: prev.arg,
        stack: nextStack,
        openedAt: performance.now(),
        dir: -1,
        transition: "sub-back",
        sticky: true,
      };
    });
  }, [cancelPendingSwitch, cancelClose]);

  const setDragging = useCallback(
    (dragging: boolean) => {
      draggingRef.current = dragging;
      if (dragging) cancelClose();
    },
    [cancelClose],
  );

  const lockQualityMenu = useCallback((ms = 1500) => {
    qualityLockUntilRef.current = performance.now() + ms;
    setMenu((cur) => (cur?.kind === "quality" ? null : cur));
  }, []);

  useEffect(
    () => () => {
      cancelPendingSwitch();
      cancelClose();
    },
    [cancelPendingSwitch, cancelClose],
  );

  return {
    menu,
    openForButton,
    openContextAt,
    pushSubmenu,
    popSubmenu,
    pinMenu,
    closeMenu,
    cancelClose,
    scheduleClose,
    setDragging,
    lockQualityMenu,
  };
}
