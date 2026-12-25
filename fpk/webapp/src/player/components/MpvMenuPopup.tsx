// player/components/MpvMenuPopup.tsx —— 高性能深色微透大尺寸播放器弹窗框架。
// 交互与性能要点：
//   · 定位在 useLayoutEffect 内直接写入 DOM style，不触发 setSize 二次 React 重渲染，横切按钮一帧到位零跳动；
//   · 进入子菜单或主动点击交互后进入驻留态（menu.sticky），鼠标移出弹窗绝不自动消失；
//   · 同一菜单栈切入较短子菜单时记忆父菜单高度下限（上限 340px），防止弹窗顶部骤然下坠把按钮甩离鼠标；
//   · 「弹幕样式」直接走同屏胶囊直控面板（MpvDanmakuStylePanel），告别三级嵌套。

import { memo, useEffect, useLayoutEffect, useRef, useState } from "react";
import { MpvIcon } from "../icons/mpvIcons";
import type { MpvMenuData, MpvMenuItem } from "./MpvMenusContent";
import type { OpenMenuState } from "../hooks/useHoverMenu";
import type { DanmakuController } from "../danmaku/DanmakuLayer";
import { MpvSpeedWheel } from "./MpvSpeedWheel";
import { MpvDanmakuStylePanel } from "./MpvDanmakuStylePanel";
import { MpvSubtitleStylePanel } from "./MpvSubtitleStylePanel";
import { MpvSkipPanel, type MpvSkipPanelProps } from "./MpvSkipPanel";
import type { SubtitleStyle } from "../subtitles/subtitleStyle";

export interface MpvMenuPopupProps {
  menu: OpenMenuState;
  data: MpvMenuData;
  containerW: number;
  containerH: number;
  currentSpeed: number;
  isMobilePlayer?: boolean;
  rotated?: boolean;
  danmakuCtrl?: DanmakuController | null;
  subStyle?: SubtitleStyle;
  subOffsetSec?: number;
  subBurnInActive?: boolean;
  onPatchSubStyle?: (patch: Partial<SubtitleStyle>) => void;
  onResetSubStyle?: () => void;
  onStepSubOffset?: (delta: number | null) => void;
  onPickLocalSub?: () => void;
  skipPanelProps?: Omit<MpvSkipPanelProps, "onPinMenu" | "onToast">;
  searchDefaultText?: string;
  onChangeSpeed: (speed: number) => void;
  onSearchDanmaku?: (keyword: string) => void;
  onPushSubmenu: (kind: OpenMenuState["kind"], arg?: string) => void;
  onPopSubmenu: () => void;
  onPinMenu: () => void;
  onToast: (msg: string) => void;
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
  isMobilePlayer = false,
  rotated = false,
  danmakuCtrl = null,
  subStyle,
  subOffsetSec = 0,
  subBurnInActive = false,
  onPatchSubStyle,
  onResetSubStyle,
  onStepSubOffset,
  onPickLocalSub,
  skipPanelProps,
  searchDefaultText = "",
  onChangeSpeed,
  onSearchDanmaku,
  onPushSubmenu,
  onPopSubmenu,
  onPinMenu,
  onToast,
  onClose,
  onMouseEnter,
  onMouseLeave,
  onDraggingChange,
}: MpvMenuPopupProps) {
  const popupRef = useRef<HTMLDivElement | null>(null);
  const bridgeRef = useRef<HTMLDivElement | null>(null);
  const lastAnchorRef = useRef<string | null>(null);
  const stackMinHeightRef = useRef<number>(0);
  const [hoverIdx, setHoverIdx] = useState<number>(-1);
  const [searchVal, setSearchVal] = useState(searchDefaultText);

  useEffect(() => {
    setHoverIdx(-1);
  }, [menu.kind, menu.arg]);

  // 切到不同底栏按钮或回到根菜单时重置高度下限记忆
  const anchorKey = menu.at ? "context" : String(menu.anchor ?? "");
  if (lastAnchorRef.current !== anchorKey) {
    lastAnchorRef.current = anchorKey;
    stackMinHeightRef.current = 0;
  } else if (menu.stack.length === 0) {
    stackMinHeightRef.current = 0;
  }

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

  const maxW = isMobilePlayer
    ? Math.min(440, Math.max(220, containerW - 20))
    : Math.min(520, Math.max(268, containerW - 24));
  const isDmStyle = menu.kind === "danmaku-style";
  const isSubStyle = menu.kind === "sub-style";
  const isSkipPanel = menu.kind === "skip";
  const isCustomPanel = isDmStyle || isSubStyle || isSkipPanel;

  // 直接在 layout 阶段测量并写入坐标，零 React 二次重渲染、零首帧错位跳动
  useLayoutEffect(() => {
    const el = popupRef.current;
    if (!el) return;

    // 同一菜单栈切入子菜单时保持合理最小高度，防止较短子菜单骤缩把控件甩离鼠标
    if (menu.stack.length > 0 && stackMinHeightRef.current > 0) {
      const capH = isMobilePlayer
        ? Math.max(140, Math.min(280, containerH - 140))
        : Math.max(200, Math.min(340, containerH - 180));
      el.style.minHeight = `${Math.round(Math.min(stackMinHeightRef.current, capH))}px`;
    } else {
      el.style.minHeight = "";
    }

    const w = el.offsetWidth || 280;
    const h = el.offsetHeight || 260;

    if (menu.stack.length === 0) {
      stackMinHeightRef.current = h;
    } else {
      stackMinHeightRef.current = Math.max(stackMinHeightRef.current, Math.min(h, 340));
    }

    const marginX = isMobilePlayer ? 10 : 20;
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
      const panelTopY = isMobilePlayer
        ? Math.max(100, containerH - 94)
        : Math.max(120, containerH - 112);
      const anchorTopY = Math.min(menu.anchorY, panelTopY);
      const minTop = isMobilePlayer ? 8 : 12;
      const gapY = isMobilePlayer ? 8 : 12;
      left = Math.max(marginX, Math.min(containerW - marginX - w, menu.anchorX - w / 2));
      top = Math.max(minTop, anchorTopY - gapY - h);
      const oxPx = Math.max(24, Math.min(w - 24, menu.anchorX - left));
      originX = `${Math.round(oxPx)}px`;
      originY = "100%";
      bridgeH = isMobilePlayer ? 0 : Math.max(16, menu.anchorY - (top + h) + 8);
    }

    el.style.left = `${Math.round(left)}px`;
    el.style.top = `${Math.round(top)}px`;
    el.style.transformOrigin = `${originX} ${originY}`;
    if (bridgeRef.current) {
      bridgeRef.current.style.height = bridgeH > 0 ? `${Math.round(bridgeH)}px` : "0px";
    }
  }, [
    menu.kind,
    menu.arg,
    menu.anchorX,
    menu.anchorY,
    menu.at,
    menu.stack.length,
    data.items.length,
    containerW,
    containerH,
    isMobilePlayer,
  ]);

  const activateItem = (item: MpvMenuItem) => {
    if (item.disabled) return;
    if (item.submenu) {
      onPushSubmenu(item.submenu, item.submenuArg);
      return;
    }
    if (item.keepOpen) {
      onPinMenu();
    } else {
      onClose();
    }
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
      } else if (!isCustomPanel && e.key === "ArrowDown") {
        e.preventDefault();
        setHoverIdx((i) => Math.min(data.items.length - 1, i + 1));
      } else if (!isCustomPanel && e.key === "ArrowUp") {
        e.preventDefault();
        setHoverIdx((i) => Math.max(0, i - 1));
      } else if ((e.key === "ArrowLeft" || e.key === "Backspace") && menu.stack.length > 0) {
        e.preventDefault();
        onPopSubmenu();
      } else if (!isCustomPanel && e.key === "ArrowRight" && hoverIdx >= 0) {
        const it = data.items[hoverIdx];
        if (it?.submenu) {
          e.preventDefault();
          onPushSubmenu(it.submenu, it.submenuArg);
        }
      } else if (!isCustomPanel && e.key === "Enter" && hoverIdx >= 0) {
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
  }, [data.items, hoverIdx, isCustomPanel, menu.stack.length, onClose, onPopSubmenu, onPushSubmenu]);

  const maxListHeight = isMobilePlayer
    ? Math.max(132, Math.min(containerH - 156, (data.coversMode ? 56 : 40) * 8 + 6))
    : data.unlimitedRows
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
      className={`mpv-menu-popup${data.isDetail ? " is-detail" : ""}${menu.kind === "speed-slider" ? " is-speed" : ""}${isCustomPanel ? " is-dm-style" : ""}`}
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
          rotated={rotated}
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
                <>
                  <button type="button" className="mpv-menu-back-row" onClick={onPopSubmenu}>
                    <MpvIcon name="back" size={16} className="mpv-menu-back-icon" />
                    <span className="mpv-menu-heading">{data.title || "返回"}</span>
                  </button>
                  {menu.sticky && (
                    <button
                      type="button"
                      className="mpv-menu-close-btn"
                      aria-label="关闭弹窗"
                      onClick={onClose}
                    >
                      <MpvIcon name="close" size={14} />
                    </button>
                  )}
                </>
              ) : (
                <>
                  <span className="mpv-menu-title">{data.title}</span>
                  <div className="mpv-menu-head-right">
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
                    {menu.sticky && (
                      <button
                        type="button"
                        className="mpv-menu-close-btn"
                        aria-label="关闭弹窗"
                        onClick={onClose}
                      >
                        <MpvIcon name="close" size={14} />
                      </button>
                    )}
                  </div>
                </>
              )}
            </div>
          )}

          {menu.kind === "danmaku-search" && (
            <form
              className="mpv-menu-search-bar"
              onSubmit={(e) => {
                e.preventDefault();
                onPinMenu();
                onSearchDanmaku?.(searchVal);
              }}
            >
              <input
                type="text"
                className="mpv-menu-search-input"
                value={searchVal}
                placeholder="输入片名搜索弹幕源…"
                onFocus={onPinMenu}
                onChange={(e) => setSearchVal(e.target.value)}
                autoFocus
              />
              <button type="submit" className="mpv-menu-search-btn">
                搜索
              </button>
            </form>
          )}

          {isDmStyle ? (
            <MpvDanmakuStylePanel
              ctrl={danmakuCtrl}
              onPushSubmenu={onPushSubmenu}
              onPinMenu={onPinMenu}
              onToast={onToast}
            />
          ) : isSubStyle && subStyle && onPatchSubStyle && onResetSubStyle && onStepSubOffset && onPickLocalSub ? (
            <MpvSubtitleStylePanel
              style={subStyle}
              offsetSec={subOffsetSec}
              burnInActive={subBurnInActive}
              onPatchStyle={onPatchSubStyle}
              onResetStyle={onResetSubStyle}
              onStepOffset={onStepSubOffset}
              onPickLocalSub={onPickLocalSub}
              onPinMenu={onPinMenu}
              onToast={onToast}
            />
          ) : isSkipPanel && skipPanelProps ? (
            <MpvSkipPanel
              {...skipPanelProps}
              onPinMenu={onPinMenu}
              onToast={onToast}
            />
          ) : (
            <div className="mpv-menu-list" style={{ maxHeight: `${maxListHeight}px` }}>
              {data.items.map((item, idx) => {
                const isCover = data.coversMode && item.cover !== undefined;
                const isDetail = !!data.isDetail;
                if (item.notice) {
                  return (
                    <div key={item.id}>
                      {item.sep && <div className="mpv-menu-sep" />}
                      <div className="mpv-menu-notice" role="note">
                        {item.label}
                      </div>
                    </div>
                  );
                }
                return (
                  <div key={item.id}>
                    {item.sep && <div className="mpv-menu-sep" />}
                    <button
                      type="button"
                      role="menuitem"
                      disabled={item.disabled}
                      aria-disabled={item.disabled || item.locked || undefined}
                      className={[
                        "mpv-menu-row",
                        isCover ? "has-cover" : "",
                        isDetail ? "is-detail-row" : "",
                        item.active ? "is-active" : "",
                        item.disabled ? "is-disabled" : "",
                        item.locked ? "is-locked" : "",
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
          )}
        </div>
      )}

      {!menu.at && <div ref={bridgeRef} className="mpv-menu-bridge" aria-hidden="true" />}
    </div>
  );
});
