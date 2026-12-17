/* 卡片悬浮操作栏通用 Portal 下拉菜单：
 * - 通过 createPortal 挂到 document.body，彻底规避卡片 .poster-box overflow:hidden 裁切；
 * - 按触发按钮坐标自动定位（默认右缘对齐向下展开，底部空间不足自动向上翻转，左右防溢出）；
 * - 统一走项目 01-tokens.css 设计变量与 Apple Spring 动效。 */
import {
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type MouseEvent,
  type ReactNode,
  type RefObject,
} from "react";
import { createPortal } from "react-dom";

export type CardMenuItem =
  | {
      type: "divider";
      key: string;
    }
  | {
      type?: "item";
      key: string;
      label: string;
      icon?: ReactNode;
      danger?: boolean;
      disabled?: boolean;
      onClick: () => void;
    };

export function CardActionMenu({
  open,
  anchorRef,
  items,
  onClose,
}: {
  open: boolean;
  anchorRef: RefObject<HTMLElement | null>;
  items: CardMenuItem[];
  onClose: () => void;
}) {
  const menuRef = useRef<HTMLDivElement | null>(null);
  const [pos, setPos] = useState<{ top: number; left: number; origin: "top" | "bottom" } | null>(
    null,
  );

  // 计算浮层屏幕坐标：默认锚定在按钮正下方右对齐，底部空间不足自动翻转到上方
  useLayoutEffect(() => {
    if (!open) {
      setPos(null);
      return;
    }
    const update = () => {
      const anchor = anchorRef.current;
      const menu = menuRef.current;
      if (!anchor) return;
      const z =
        parseFloat(getComputedStyle(document.documentElement).getPropertyValue("--ui-zoom")) ||
        parseFloat((getComputedStyle(document.documentElement) as any).zoom || "1") ||
        1;
      const rect = anchor.getBoundingClientRect();
      const rLeft = rect.left / z;
      const rRight = rect.right / z;
      const rTop = rect.top / z;
      const rBottom = rect.bottom / z;
      const mw = menu?.offsetWidth || 184;
      const mh = menu?.offsetHeight || 180;
      const vw = window.innerWidth / z;
      const vh = window.innerHeight / z;
      const gap = 6;
      const pad = 10;

      let left = rRight - mw;
      if (left < pad) left = Math.max(pad, rLeft);
      if (left + mw > vw - pad) left = Math.max(pad, vw - mw - pad);

      const spaceBelow = vh - rBottom - gap - pad;
      const spaceAbove = rTop - gap - pad;
      const openUp = spaceBelow < mh && spaceAbove > spaceBelow;
      const top = openUp
        ? Math.max(pad, rTop - mh - gap)
        : Math.min(vh - mh - pad, rBottom + gap);

      setPos({ top, left, origin: openUp ? "bottom" : "top" });
    };

    update();
    const raf = window.requestAnimationFrame(update);
    return () => window.cancelAnimationFrame(raf);
  }, [open, anchorRef, items.length]);

  // 外部点击 / ESC / 窗口滚动或缩放自动收起
  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: globalThis.MouseEvent) => {
      const target = e.target as Node | null;
      if (!target) return;
      if (menuRef.current?.contains(target)) return;
      if (anchorRef.current?.contains(target)) return;
      onClose();
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    const onScrollOrResize = () => onClose();

    document.addEventListener("mousedown", onPointerDown, true);
    document.addEventListener("keydown", onKeyDown);
    window.addEventListener("scroll", onScrollOrResize, true);
    window.addEventListener("resize", onScrollOrResize);
    return () => {
      document.removeEventListener("mousedown", onPointerDown, true);
      document.removeEventListener("keydown", onKeyDown);
      window.removeEventListener("scroll", onScrollOrResize, true);
      window.removeEventListener("resize", onScrollOrResize);
    };
  }, [open, anchorRef, onClose]);

  if (!open || items.length === 0) return null;

  const stop = (e: MouseEvent) => {
    e.stopPropagation();
    e.preventDefault();
  };

  return createPortal(
    <div
      ref={menuRef}
      className={`cam-menu${pos?.origin === "bottom" ? " is-up" : ""}`}
      role="menu"
      style={
        pos
          ? { top: `${pos.top}px`, left: `${pos.left}px`, visibility: "visible" }
          : { top: "-9999px", left: "-9999px", visibility: "hidden" }
      }
      onClick={stop}
      onMouseDown={(e) => e.stopPropagation()}
    >
      {items.map((it) => {
        if (it.type === "divider") {
          return <div key={it.key} className="cam-divider" role="separator" />;
        }
        return (
          <button
            key={it.key}
            type="button"
            role="menuitem"
            className={`cam-item${it.danger ? " is-danger" : ""}`}
            disabled={it.disabled}
            onClick={(e) => {
              stop(e);
              if (it.disabled) return;
              onClose();
              it.onClick();
            }}
          >
            {it.icon && <span className="cam-ico">{it.icon}</span>}
            <span className="cam-label">{it.label}</span>
          </button>
        );
      })}
    </div>,
    document.body,
  );
}
