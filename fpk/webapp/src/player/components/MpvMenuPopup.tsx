// player/components/MpvMenuPopup.tsx —— 高性能不透明深色大尺寸播放器弹窗框架。
// 性能要点：
//   · 定位在 useLayoutEffect 内直接写入 DOM style，不触发 setSize 二次 React 重渲染，横切按钮一帧到位零跳动；
//   · 仅首次打开播入场动效、仅进退子菜单播滑动动效，底栏按钮间横切直接原地替换，无闪跳与 DOM 销毁抖动；
//   · 底部透明连接桥覆盖按钮间距，防止移向弹窗途中 hover 断层。

import { memo, useEffect, useLayoutEffect, useRef, useState } from "react";
import { MpvIcon } from "../icons/mpvIcons";
import type { MpvMenuData, MpvMenuItem } from "./MpvMenusContent";
import type { OpenMenuState } from "../hooks/useHoverMenu";
import { MpvSpeedWheel } from "./MpvSpeedWheel";

export interface MpvMenuPopupProps {
  menu: OpenMenuState;
  data: MpvMenuData;
  containerW: number;
  containerH: number;
  currentSpeed: number;
  searchDefaultText?: string;
  onChangeSpeed: (speed: number) => void;
  onSearchDanmaku?: (keyword: string) => void;
  onPushSubmenu: (kind: OpenMenuState["kind"], arg?: string) => void;
  onPopSubmenu: () => void;
  onClose: () => void;
  onMouseEnter: () => void;
  onMouseLeave: () => void;
  onDraggingChange: (dragging: boolean) => void;
}

export const MpvMenuPopup = memo(function MpvMenuPopup({
  menu,
  data,
  containerW,
  containerH,
  currentSpeed,
  searchDefaultText = "",
  onChangeSpeed,
  onSearchDanmaku,
  onPushSubmenu,
  onPopSubmenu,
  onClose,
  onMouseEnter,
  onMouseLeave,
  onDraggingChange,
}: MpvMenuPopupProps) {
  const popupRef = useRef<HTMLDivElement | null>(null);
  const bridgeRef = useRef<HTMLDivElement | null>(null);
  const [hoverIdx, setHoverIdx] = useState<number>(-1);
  const [searchVal, setSearchVal] = useState(searchDefaultText);

  useEffect(() => {
    setHoverIdx(-1);
  }, [menu.kind, menu.arg]);

  const autoSearchedRef = useRef<string>("");
  useEffect(() => {
    if (menu.kind === "danmaku-search") {
      setSearchVal(searchDefaultText);
      const q = searchDefaultText.trim();
      if (q && autoSearchedRef.current !== q) {
        autoSearchedRef.current = q;
        onSearchDanmaku?.(q);
      }
    } else {
      autoSearchedRef.current = "";
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [menu.kind, searchDefaultText]);

  const maxW = Math.min(520, Math.max(268, containerW - 24));

  // 直接在 layout 阶段测量并写入坐标，零 React 二次重渲染、零首帧错位跳动
  useLayoutEffect(() => {
    const el = popupRef.current;
    if (!el) return;
    const w = el.offsetWidth || 280;
    const h = el.offsetHeight || 260;
    const marginX = 20;

    let left: number;
    let top: number;
    let originX = "50%";
    let originY = "100%";
    let bridgeH = 0;

    if (menu.at) {
      const floorY = Math.max(120, containerH - 110);
      const goLeft = menu.at.x + w > containerW - 12;
      const goUp = menu.at.y + h > floorY;
      left = Math.max(12, Math.min(containerW - 12 - w, goLeft ? menu.at.x - w : menu.at.x));
      top = goUp
        ? Math.max(12, Math.min(floorY - h, menu.at.y - h))
        : Math.max(12, Math.min(floorY - h, menu.at.y));
      originX = goLeft ? "100%" : "0%";
      originY = goUp ? "100%" : "0%";
    } else {
      const panelTopY = Math.max(120, containerH - 112);
      const anchorTopY = Math.min(menu.anchorY, panelTopY);
      left = Math.max(marginX, Math.min(containerW - marginX - w, menu.anchorX - w / 2));
      top = Math.max(12, anchorTopY - 12 - h);
      const oxPx = Math.max(24, Math.min(w - 24, menu.anchorX - left));
      originX = `${Math.round(oxPx)}px`;
      originY = "100%";
      bridgeH = Math.max(16, menu.anchorY - (top + h) + 8);
    }

    el.style.left = `${Math.round(left)}px`;
    el.style.top = `${Math.round(top)}px`;
    el.style.transformOrigin = `${originX} ${originY}`;
    if (bridgeRef.current) {
      bridgeRef.current.style.height = bridgeH > 0 ? `${Math.round(bridgeH)}px` : "0px";
    }
  }, [menu.kind, menu.arg, menu.anchorX, menu.anchorY, menu.at, data.items.length, containerW, containerH]);

  const activateItem = (item: MpvMenuItem) => {
    if (item.disabled) return;
    if (item.submenu) {
      onPushSubmenu(item.submenu, item.submenuArg);
      return;
    }
    if (!item.keepOpen) onClose();
    item.action?.();
  };

  // 键盘导航
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA")) {
        if (e.key === "Escape") {
          e.preventDefault();
          onClose();
        }
        return;
      }
      if (e.key === "Escape") {
        e.preventDefault();
        e.stopPropagation();
        onClose();
      } else if (e.key === "ArrowDown") {
        e.preventDefault();
        setHoverIdx((i) => Math.min(data.items.length - 1, i + 1));
      } else if (e.key === "ArrowUp") {
        e.preventDefault();
        setHoverIdx((i) => Math.max(0, i - 1));
      } else if ((e.key === "ArrowLeft" || e.key === "Backspace") && menu.stack.length > 0) {
        e.preventDefault();
        onPopSubmenu();
      } else if (e.key === "ArrowRight" && hoverIdx >= 0) {
        const it = data.items[hoverIdx];
        if (it?.submenu) {
          e.preventDefault();
          onPushSubmenu(it.submenu, it.submenuArg);
        }
      } else if (e.key === "Enter" && hoverIdx >= 0) {
        const it = data.items[hoverIdx];
        if (it) {
          e.preventDefault();
          activateItem(it);
        }
      }
    };
    window.addEventListener("keydown", onKeyDown, true);
    return () => window.removeEventListener("keydown", onKeyDown, true);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [data.items, hoverIdx, menu.stack.length, onClose, onPopSubmenu, onPushSubmenu]);

  const maxListHeight = data.unlimitedRows
    ? Math.max(200, containerH - 168)
    : Math.min(Math.max(200, containerH - 180), (data.coversMode ? 58 : 40) * 9 + 6);

  const innerSlideClass =
    menu.transition === "sub-fwd"
      ? "mpv-menu-inner slide-fwd"
      : menu.transition === "sub-back"
        ? "mpv-menu-inner slide-back"
        : "mpv-menu-inner";

  return (
    <div
      ref={popupRef}
      className={`mpv-menu-popup${data.isDetail ? " is-detail" : ""}${menu.kind === "speed-slider" ? " is-speed" : ""}`}
      data-mpv-menu={menu.kind}
      role="menu"
      style={{ maxWidth: `${Math.round(maxW)}px` }}
      onMouseEnter={onMouseEnter}
      onMouseLeave={onMouseLeave}
      onClick={(e) => e.stopPropagation()}
      onContextMenu={(e) => e.stopPropagation()}
    >
      {menu.kind === "speed-slider" ? (
        <MpvSpeedWheel
          currentSpeed={currentSpeed}
          onChangeSpeed={onChangeSpeed}
          onDraggingChange={onDraggingChange}
        />
      ) : (
        <div
          className={innerSlideClass}
          key={menu.transition === "sub-fwd" || menu.transition === "sub-back" ? `${menu.kind}:${menu.arg ?? ""}` : "root"}
        >
          {(data.title || menu.stack.length > 0) && (
            <div className="mpv-menu-header">
              {menu.stack.length > 0 ? (
                <button type="button" className="mpv-menu-back-row" onClick={onPopSubmenu}>
                  <MpvIcon name="back" size={16} className="mpv-menu-back-icon" />
                  <span className="mpv-menu-heading">{data.title || "返回"}</span>
                </button>
              ) : (
                <>
                  <span className="mpv-menu-title">{data.title}</span>
                  {data.headerLink && (
                    <button
                      type="button"
                      className="mpv-menu-header-link"
                      onClick={() => onPushSubmenu(data.headerLink!.submenu, data.headerLink!.arg)}
                    >
                      <span>{data.headerLink.label}</span>
                      <MpvIcon name="chevron" size={13} />
                    </button>
                  )}
                </>
              )}
            </div>
          )}

          {menu.kind === "danmaku-search" && (
            <form
              className="mpv-menu-search-bar"
              onSubmit={(e) => {
                e.preventDefault();
                onSearchDanmaku?.(searchVal);
              }}
            >
              <input
                type="text"
                className="mpv-menu-search-input"
                value={searchVal}
                placeholder="输入片名搜索弹幕源…"
                onChange={(e) => setSearchVal(e.target.value)}
                autoFocus
              />
              <button type="submit" className="mpv-menu-search-btn">
                搜索
              </button>
            </form>
          )}

          <div className="mpv-menu-list" style={{ maxHeight: `${maxListHeight}px` }}>
            {data.items.map((item, idx) => {
              const isCover = data.coversMode && item.cover !== undefined;
              const isDetail = !!data.isDetail;
              return (
                <div key={item.id}>
                  {item.sep && <div className="mpv-menu-sep" />}
                  <button
                    type="button"
                    role="menuitem"
                    disabled={item.disabled}
                    className={[
                      "mpv-menu-row",
                      isCover ? "has-cover" : "",
                      isDetail ? "is-detail-row" : "",
                      item.active ? "is-active" : "",
                      item.disabled ? "is-disabled" : "",
                      hoverIdx === idx ? "is-kb-hover" : "",
                    ]
                      .filter(Boolean)
                      .join(" ")}
                    onMouseEnter={() => setHoverIdx(idx)}
                    onClick={() => activateItem(item)}
                  >
                    {isCover ? (
                      <span className="mpv-menu-cover">
                        {item.cover ? <img src={item.cover} alt="" loading="lazy" /> : null}
                      </span>
                    ) : data.iconsMode ? (
                      <span className="mpv-menu-lead-icon">
                        {item.icon ? <MpvIcon name={item.icon} size={18} /> : null}
                      </span>
                    ) : !isDetail ? (
                      <span className="mpv-menu-check-slot">
                        {item.active ? <MpvIcon name="check" size={16} /> : null}
                      </span>
                    ) : null}

                    <span className="mpv-menu-label">{item.label}</span>

                    {item.meta && (
                      <span className={`mpv-menu-meta${isDetail ? " is-detail-val" : ""}`}>
                        {item.meta}
                      </span>
                    )}
                    {data.iconsMode && item.active && !isCover && (
                      <span className="mpv-menu-trail-check">
                        <MpvIcon name="check" size={16} />
                      </span>
                    )}
                    {item.submenu && (
                      <span className="mpv-menu-chevron">
                        <MpvIcon name="chevron" size={13} />
                      </span>
                    )}
                  </button>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {!menu.at && <div ref={bridgeRef} className="mpv-menu-bridge" aria-hidden="true" />}
    </div>
  );
});
