// player/components/MpvMenuPopup.tsx —— 1:1 复刻 modernz.lua:4725-5204 透明悬浮（clear）浅灰纱底弹窗框架。
// 真源规格：
//   · 材质：#C9CDD3 @ 60%（rgba(201,205,211,0.60)，modernz.lua:1499-1507），无描边（edge=0），柔和阴影；
//   · 文字：clear 皮肤一律浅黑色 #10141C（ASS 1C1410），无描边无阴影，连右侧 meta 也同色保证可读性（lc-2328, L4725-4758）；
//   · 几何：radius=24px, pad=7px, row_r=17px, row_h=32px（封面模式 46px，缩略图 60×33.75 圆角 6px）, header_h=32px,
//           w=200~440px, fs=14px, meta_fs=12.5px, title_fs=12.5px, glyph=16px, icon=18px (L3504, L3671-3673, L4794)；
//   · 定位：锚定按钮上方 10px（L4902），底部带透明连接桥覆盖按钮间距防 hover 断层（L3076-3080）；
//   · 详情折行（lc-2366, L4797-4826, L5121-5133）：过长 meta 值折行且统一左对齐；
//   · 支持键盘 ↑/↓/←/→/Enter/Esc 导航（L4526-4553）。

import { useEffect, useLayoutEffect, useRef, useState } from "react";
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

export function MpvMenuPopup({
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
  const [size, setSize] = useState<{ w: number; h: number }>({ w: 260, h: 240 });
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

  useLayoutEffect(() => {
    const el = popupRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    if (r.width > 0 && r.height > 0) {
      setSize((prev) =>
        Math.abs(prev.w - r.width) < 1 && Math.abs(prev.h - r.height) < 1
          ? prev
          : { w: r.width, h: r.height },
      );
    }
  }, [menu.kind, menu.arg, data.items.length, currentSpeed]);

  // 键盘导航（modernz.lua:4526-4544）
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

  const activateItem = (item: MpvMenuItem) => {
    if (item.disabled) return;
    if (item.submenu) {
      onPushSubmenu(item.submenu, item.submenuArg);
      return;
    }
    if (!item.keepOpen) onClose();
    item.action?.();
  };

  // 计算坐标（对齐 modernz.lua:4827-4905）
  const marginX = 20;
  const maxW = Math.min(440, Math.max(220, containerW - 24));
  let left: number;
  let top: number;
  let originX = "50%";
  let originY = "100%";
  let bridgeHeight = 0;

  if (menu.at) {
    // 右键菜单：按指针所在象限展开，不超过底栏上方（modernz.lua:4833-4846, 4888-4895）
    const floorY = Math.max(120, containerH - 110);
    const goLeft = menu.at.x + size.w > containerW - 12;
    const goUp = menu.at.y + size.h > floorY;
    left = Math.max(12, Math.min(containerW - 12 - size.w, goLeft ? menu.at.x - size.w : menu.at.x));
    top = goUp
      ? Math.max(12, Math.min(floorY - size.h, menu.at.y - size.h))
      : Math.max(12, Math.min(floorY - size.h, menu.at.y));
    originX = goLeft ? "100%" : "0%";
    originY = goUp ? "100%" : "0%";
  } else {
    // 按钮悬停弹窗：居中于按钮上方，底部落于进度条面板顶部上 10px（modernz.lua:4864-4903）
    const panelTopY = Math.max(120, containerH - 110); // panel_h(90) + panel_margin(20) = 110
    const anchorTopY = Math.min(menu.anchorY, panelTopY);
    left = Math.max(marginX, Math.min(containerW - marginX - size.w, menu.anchorX - size.w / 2));
    top = Math.max(12, anchorTopY - 10 - size.h);
    const oxPx = Math.max(24, Math.min(size.w - 24, menu.anchorX - left));
    originX = `${Math.round(oxPx)}px`;
    originY = "100%";
    // 连接桥：封住弹窗底边到锚点按钮顶边之间的缝隙（modernz.lua:3078）
    bridgeHeight = Math.max(14, menu.anchorY - (top + size.h) + 6);
  }

  const maxListHeight = data.unlimitedRows
    ? Math.max(160, containerH - 156)
    : (data.coversMode ? 46 : 32) * 9 + 4; // modernz.conf:398 menu_max_items=9

  return (
    <div
      ref={popupRef}
      className={`mpv-menu-popup${data.isDetail ? " is-detail" : ""}${menu.kind === "speed-slider" ? " is-speed" : ""}`}
      data-mpv-menu={menu.kind}
      role="menu"
      style={{
        left: `${Math.round(left)}px`,
        top: `${Math.round(top)}px`,
        maxWidth: `${Math.round(maxW)}px`,
        transformOrigin: `${originX} ${originY}`,
      }}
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
          className={`mpv-menu-inner ${menu.dir > 0 ? "slide-fwd" : "slide-back"}`}
          key={`${menu.kind}:${menu.arg ?? ""}`}
        >
          {/* 标题栏 / 子菜单返回行（modernz.lua:5026-5044） */}
          {(data.title || menu.stack.length > 0) && (
            <div className="mpv-menu-header">
              {menu.stack.length > 0 ? (
                <button
                  type="button"
                  className="mpv-menu-back-row"
                  onClick={onPopSubmenu}
                >
                  <MpvIcon name="back" size={14} className="mpv-menu-back-icon" />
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
                      <MpvIcon name="chevron" size={12} />
                    </button>
                  )}
                </>
              )}
            </div>
          )}

          {/* 手动搜索弹幕专用输入栏 */}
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

          {/* 列表区（modernz.lua:5049-5138） */}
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
                      item.disabled ? "is-disabled" : "",
                      hoverIdx === idx ? "is-kb-hover" : "",
                    ]
                      .filter(Boolean)
                      .join(" ")}
                    onMouseEnter={() => setHoverIdx(idx)}
                    onClick={() => activateItem(item)}
                  >
                    {/* 左侧指示：封面缩略图 / 图标 / 勾选 */}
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

                    {/* 主标签 */}
                    <span className="mpv-menu-label">{item.label}</span>

                    {/* 右侧 meta / 勾选（图标模式） / 子菜单箭头 */}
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
                        <MpvIcon name="chevron" size={12} />
                      </span>
                    )}
                  </button>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {/* 底部透明连接桥：避免指针从按钮向弹窗移动经过 10px 缝隙时意外关闭（modernz.lua:3078） */}
      {!menu.at && bridgeHeight > 0 && (
        <div
          className="mpv-menu-bridge"
          style={{ height: `${Math.round(bridgeHeight)}px` }}
          aria-hidden="true"
        />
      )}
    </div>
  );
}
