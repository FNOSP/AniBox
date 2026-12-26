// player/components/MpvTopBar.tsx —— 1:1 复刻 modernz.lua:5570-5669 (glass_window_controls, skin=clear)。
// 真源要点：
//   · 无玻璃底板，仅顶部 3 层渐隐柔糊暗角（modernz.lua:5514-5525，顶边 ~56% 黑、中心 ~48% 黑，y>105 归零）；
//   · 位置 left=8px, top=6px，高 box_h=36px，内边距 pad=3px；
//   · 左上角返回按钮 wc_back（34×30，hover 圆角 15px，图标 menu_back 18px，下方 tooltip「返回」）；
//   · 间距 6px + 剧集标题 windowtitle（#FFFFFF，17px semibold，超出省略截断，modernz.lua:1075, 5624-5653）。

import { memo, useState } from "react";
import { MpvIcon } from "../icons/mpvIcons";

export interface MpvTopBarProps {
  visible: boolean;
  title: string;
  onBack: () => void;
  onHoverChange?: (hovering: boolean) => void;
}

export const MpvTopBar = memo(function MpvTopBar({ visible, title, onBack, onHoverChange }: MpvTopBarProps) {
  const [backHover, setBackHover] = useState(false);

  return (
    <header
      className={`mpv-top-bar${visible ? " visible" : ""}`}
      onMouseEnter={() => onHoverChange?.(true)}
      onMouseLeave={() => {
        setBackHover(false);
        onHoverChange?.(false);
      }}
      onClick={(e) => e.stopPropagation()}
    >
      <div className="mpv-top-left">
        <div className="mpv-top-btn-wrap">
          <button
            type="button"
            className="mpv-top-back-btn"
            onClick={onBack}
            onMouseEnter={() => setBackHover(true)}
            onMouseLeave={() => setBackHover(false)}
            aria-label="返回"
          >
            <MpvIcon name="back" size={18} />
          </button>
          {backHover && visible && (
            <span className="mpv-tooltip mpv-tooltip-below" role="tooltip">
              返回
            </span>
          )}
        </div>
        {title && (
          <div className="mpv-top-title" title={title}>
            {title}
          </div>
        )}
      </div>
    </header>
  );
});
