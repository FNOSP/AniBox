/* 发现页顶部右侧的盲盒卡包入口卡片：
   还原 random-pack-main 的镀铝复合膜补充包造型（热压锯齿 + 激光 V 型易撕缺口 + 3D 悬停反光），
   点击后弹出全屏拆包舞台，从用户媒体库中随机抽取 5 张电影/剧集盲盒卡。 */
import { useRef, type CSSProperties, type MouseEvent } from "react";
import { Sparkles as IcoSparkles } from "lucide-react";
import { PACK_COPY, type PackTheme } from "./packThemes";

export function BlindBoxPackTile({
  theme,
  unwatchedCount,
  totalCount,
  loading,
  onOpen,
}: {
  theme: PackTheme;
  unwatchedCount: number;
  totalCount: number;
  loading: boolean;
  onOpen: () => void;
}) {
  const tileRef = useRef<HTMLButtonElement | null>(null);

  const handleMouseMove = (e: MouseEvent<HTMLButtonElement>) => {
    const el = tileRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const nx = ((e.clientX - rect.left) / Math.max(1, rect.width)) * 2 - 1;
    const ny = ((e.clientY - rect.top) / Math.max(1, rect.height)) * 2 - 1;
    el.style.setProperty("--tile-ry", `${(nx * 14).toFixed(2)}deg`);
    el.style.setProperty("--tile-rx", `${(-ny * 10).toFixed(2)}deg`);
    el.style.setProperty("--glint-x", `${(-nx * 2.2).toFixed(2)}`);
  };

  const handleMouseLeave = () => {
    const el = tileRef.current;
    if (!el) return;
    el.style.setProperty("--tile-ry", "0deg");
    el.style.setProperty("--tile-rx", "0deg");
    el.style.setProperty("--glint-x", "0");
  };

  const countLabel = loading
    ? "同步片库…"
    : unwatchedCount > 0
      ? `待看 ${unwatchedCount}`
      : totalCount > 0
        ? `片库 ${totalCount}`
        : "片库盲盒";

  const tileStyle = {
    "--pack-color": theme.color,
    "--pack-highlight": theme.highlight,
    "--pack-shadow": theme.shadow,
  } as CSSProperties;

  return (
    <button
      ref={tileRef}
      type="button"
      className="bbox-tile"
      style={tileStyle}
      onMouseMove={handleMouseMove}
      onMouseLeave={handleMouseLeave}
      onClick={onOpen}
      aria-label="打开片库盲盒卡包，随机抽取 5 部电影或剧集"
    >
      <i className="bbox-tile-aura" aria-hidden="true" />

      <div className="bbox-tile-head">
        <span className="bbox-tile-kicker">片库盲盒</span>
        <span className="bbox-tile-count">{countLabel}</span>
      </div>

      <div className="bbox-mini-stage" aria-hidden="true">
        <div className="bbox-mini-pack">
          <div className="bbox-mini-face">
            <span className="bbox-tear-label">{PACK_COPY.tearHint}</span>
            <i className="bbox-tear-guide" />

            <div className="bbox-pouch-foil-frame">
              <div className="bbox-pouch-header">
                <b className="bbox-brand-mark">{PACK_COPY.logo}</b>
                <span className="bbox-edition-tag">{theme.code}</span>
              </div>
              <i className="bbox-pouch-halo-ring" />
              <div className="bbox-pouch-emblem">
                <svg viewBox="0 0 80 80" fill="none" aria-hidden="true">
                  <circle cx="40" cy="40" r="30" stroke="currentColor" strokeOpacity="0.28" strokeWidth="1.2" strokeDasharray="3 3" />
                  <path
                    d="M40 12 L46.5 33.5 L68 40 L46.5 46.5 L40 68 L33.5 46.5 L12 40 L33.5 33.5 Z"
                    fill="currentColor"
                    fillOpacity="0.2"
                    stroke="currentColor"
                    strokeWidth="1.8"
                    strokeLinejoin="round"
                  />
                  <circle cx="40" cy="40" r="7" fill="currentColor" fillOpacity="0.92" />
                </svg>
              </div>
            </div>

            <div className="bbox-pouch-footer">
              <div className="bbox-pouch-foot-row">
                <span className="bbox-pack-foot">{PACK_COPY.footerLeft}</span>
                <span className="bbox-pack-foot">5 CARDS</span>
              </div>
              <span className="bbox-pack-micro-spec">{PACK_COPY.microSpec}</span>
            </div>
          </div>
        </div>
      </div>

      <div className="bbox-tile-foot">
        <span className="bbox-tile-cta">
          <IcoSparkles size={13} />
          拆一包
        </span>
      </div>
    </button>
  );
}
