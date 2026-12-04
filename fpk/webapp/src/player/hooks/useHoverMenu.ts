// player/hooks/useHoverMenu.ts —— 1:1 复刻 modernz.lua:2834-3112 的「悬停即弹 + 300ms 连接桥收起 + 按钮秒切」状态机。
// 真源规则：
//   · skin_menu_buttons（modernz.lua:2954-2971）：danmaku / sub_track / audio_track / shader / speed /
//     chapters / quality / skip / detail / playlist 悬停进入即弹出对应菜单；
//   · 离开「按钮 ∪ 弹窗 ∪ 连接桥」后 300ms 收起；新开窗（含原地刷新）1000ms 内宽限不收起（lc-2040, L3097）；
//   · 移到另一个菜单按钮时直接切换弹窗，锁定新锚点坐标（lc-2025, L4623）；
//   · 拖动倍速轮盘期间不判离场（modernz.lua:3090）；
//   · 清晰度切换后 1.5s 锁定不重弹（lc-2316, L2990, L7636）。

import { useCallback, useEffect, useRef, useState } from "react";

export type MpvMenuKind =
  | "danmaku"
  | "danmaku-search"
  | "danmaku-style"
  | "danmaku-style-field"
  | "danmaku-block"
  | "danmaku-offset"
  | "sub"
  | "audio"
  | "shader"
  | "shader-eq"
  | "shader-transform"
  | "speed-slider"
  | "chapters"
  | "quality"
  | "skip"
  | "skip-marks"
  | "skip-timing"
  | "detail"
  | "playlist"
  | "playlist-seasons"
  | "context";

export type MpvMenuButtonId =
  | "danmaku"
  | "sub_track"
  | "audio_track"
  | "shader"
  | "speed"
  | "chapters"
  | "quality"
  | "skip"
  | "detail"
  | "playlist";

export const SKIN_MENU_BUTTON_KIND: Record<MpvMenuButtonId, MpvMenuKind> = {
  danmaku: "danmaku",
  sub_track: "sub",
  audio_track: "audio",
  shader: "shader",
  speed: "speed-slider",
  chapters: "chapters",
  quality: "quality",
  skip: "skip",
  detail: "detail",
  playlist: "playlist",
};

export interface MenuStackFrame {
  kind: MpvMenuKind;
  arg?: string;
}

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
}

export function useHoverMenu(containerRef: React.RefObject<HTMLElement | null>) {
  const [menu, setMenu] = useState<OpenMenuState | null>(null);
  const closeTimerRef = useRef<number | null>(null);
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

  const closeMenu = useCallback(() => {
    cancelClose();
    setMenu(null);
  }, [cancelClose]);

  const scheduleClose = useCallback(() => {
    cancelClose();
    const cur = menuRef.current;
    if (!cur || draggingRef.current) return;
    // 对齐 modernz.lua:3097 (lc-2040)：300ms 常规收起，新开窗 1000ms 宽限期
    const now = performance.now();
    const delay = Math.max(300, cur.openedAt + 1000 - now);
    closeTimerRef.current = window.setTimeout(() => {
      closeTimerRef.current = null;
      if (!draggingRef.current) {
        setMenu(null);
      }
    }, delay);
  }, [cancelClose]);

  const measureAnchor = useCallback(
    (el: HTMLElement | null): { x: number; y: number } => {
      const host = containerRef.current;
      if (!el || !host) return { x: 240, y: 520 };
      const hr = host.getBoundingClientRect();
      const er = el.getBoundingClientRect();
      return {
        x: er.left - hr.left + er.width / 2,
        y: er.top - hr.top,
      };
    },
    [containerRef],
  );

  const openForButton = useCallback(
    (btnId: MpvMenuButtonId, btnEl: HTMLElement | null, opts?: { toggle?: boolean }) => {
      const kind = SKIN_MENU_BUTTON_KIND[btnId];
      if (!kind) return;
      if (kind === "quality" && performance.now() < qualityLockUntilRef.current) {
        return;
      }
      cancelClose();
      const cur = menuRef.current;
      if (opts?.toggle && cur && cur.anchor === btnId && !cur.at) {
        setMenu(null);
        return;
      }
      if (cur && cur.anchor === btnId && !cur.at && !opts?.toggle) {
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
      });
    },
    [cancelClose, measureAnchor],
  );

  const openContextAt = useCallback(
    (clientX: number, clientY: number) => {
      cancelClose();
      const host = containerRef.current;
      if (!host) return;
      const hr = host.getBoundingClientRect();
      const x = clientX - hr.left;
      const y = clientY - hr.top;
      setMenu({
        kind: "context",
        anchor: null,
        anchorX: x,
        anchorY: y,
        at: { x, y },
        stack: [],
        openedAt: performance.now(),
        dir: 1,
      });
    },
    [cancelClose, containerRef],
  );

  const pushSubmenu = useCallback((kind: MpvMenuKind, arg?: string) => {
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
      };
    });
  }, [cancelClose]);

  const popSubmenu = useCallback(() => {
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
      };
    });
  }, [cancelClose]);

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

  useEffect(() => () => cancelClose(), [cancelClose]);

  return {
    menu,
    openForButton,
    openContextAt,
    pushSubmenu,
    popSubmenu,
    closeMenu,
    cancelClose,
    scheduleClose,
    setDragging,
    lockQualityMenu,
  };
}
