// player/hooks/useHoverMenu.ts —— 播放器底栏悬停弹窗状态机（轻量防抖 + 零抖动横切 + 连接桥收起）。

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
}

const HOVER_SWITCH_DELAY_MS = 45;
const CLOSE_DELAY_MS = 220;

export function useHoverMenu(containerRef: React.RefObject<HTMLElement | null>) {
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

  const scheduleClose = useCallback(() => {
    cancelPendingSwitch();
    cancelClose();
    const cur = menuRef.current;
    if (!cur || draggingRef.current) return;
    closeTimerRef.current = window.setTimeout(() => {
      closeTimerRef.current = null;
      if (!draggingRef.current) {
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
      return {
        x: er.left - hr.left + er.width / 2,
        y: er.top - hr.top,
      };
    },
    [containerRef],
  );

  const commitOpenForButton = useCallback(
    (btnId: MpvMenuButtonId, btnEl: HTMLElement | null, isSwitch: boolean) => {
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
      // 点击立即响应；悬停在多个底栏按钮间快速滑过时走 45ms 微防抖，避免途经按钮连环重建弹窗
      if (opts?.toggle) {
        commitOpenForButton(btnId, btnEl, Boolean(cur && !cur.at));
        return;
      }
      const isSwitch = Boolean(cur && !cur.at);
      switchTimerRef.current = window.setTimeout(() => {
        switchTimerRef.current = null;
        commitOpenForButton(btnId, btnEl, isSwitch);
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
        transition: "open",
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
    closeMenu,
    cancelClose,
    scheduleClose,
    setDragging,
    lockQualityMenu,
  };
}
