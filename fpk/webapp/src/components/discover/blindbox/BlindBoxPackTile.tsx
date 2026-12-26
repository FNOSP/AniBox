/* 发现页顶部右侧的盲盒卡包入口卡片：
   还原 random-pack-main 的镀铝复合膜补充包造型（热压锯齿 + 激光 V 型易撕缺口 + 3D 悬停反光），
   点击后弹出全屏拆包舞台，从用户媒体库中随机抽取 5 张电影/剧集盲盒卡。
   卡包中央是与全屏舞台同一个活体角色（官网 .bbox-orb 那 6 层 webp），
   卡片底色跟着卡包主题色动态取色，不再写死白/深两套。 */
import { useEffect, useRef, useState, type CSSProperties, type MouseEvent } from "react";
import { Sparkles as IcoSparkles } from "@/components/icons";
import { PACK_COPY, type PackTheme } from "./packThemes";
import { createOrbFace, type OrbFaceController } from "./orbFace";
import { createMeshGradient, type MeshGradientLayer } from "./meshGradient";
import orbBodySrc from "../../../assets/box-emblem/body.webp";
import orbEye0Src from "../../../assets/box-emblem/eye0.webp";
import orbEye1Src from "../../../assets/box-emblem/eye1.webp";
import orbMouthSrc from "../../../assets/box-emblem/mouth.webp";
import orbOuchSrc from "../../../assets/box-emblem/ouch.webp";
import orbSweatSrc from "../../../assets/box-emblem/sweat.webp";

/* 从主题色派生一个 4 色板：都是主色的低饱和浅化版本。
   入口卡片背板原先是固定白/深两套，改成跟主题走之后，
   换卡包主题时整块展台的氛围色会跟着变；但底色必须保持浅（深色主题另说），
   所以不能把 #1e38dc 这种原色直接铺满，要往白色混。
   两个参数控制混白比例，深色主题下由 CSS 的 .bbox-tile-fluid 蒙版再压暗。 */
function mixWithWhite(hex: string, ratio: number): string {
  const m = /^#?([\da-f]{6})$/i.exec(hex.trim());
  if (!m) return hex;
  const n = parseInt(m[1], 16);
  const mix = (c: number) => Math.round(c + (255 - c) * ratio);
  const r = mix((n >> 16) & 255);
  const g = mix((n >> 8) & 255);
  const b = mix(n & 255);
  return `#${((r << 16) | (g << 8) | b).toString(16).padStart(6, "0")}`;
}

function themePalette(theme: PackTheme): string[] {
  /* 混白比例要能"看得出主题色"又不失浅底可读性。
     实测 0.72 几乎和白底一样（#1e38dc → 极浅蓝），改到 0.42~0.62 这一档，
     既保留主题辨识度，也不会让卡片变成深色块压住中央卡包。 */
  return [
    mixWithWhite(theme.highlight, 0.18),
    mixWithWhite(theme.color, 0.52),
    mixWithWhite(theme.highlight, 0.34),
    mixWithWhite(theme.color, 0.64),
  ];
}

export function BlindBoxPackTile({
  active = true,
  theme,
  unwatchedCount,
  totalCount,
  loading,
  onOpen,
}: {
  active?: boolean;
  theme: PackTheme;
  unwatchedCount: number;
  totalCount: number;
  loading: boolean;
  onOpen: () => void;
}) {
  const tileRef = useRef<HTMLButtonElement | null>(null);
  const bgCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const meshRef = useRef<MeshGradientLayer | null>(null);
  const orbFaceRef = useRef<OrbFaceController | null>(null);
  const [inViewport, setInViewport] = useState(true);
  const running = active && inViewport;

  // 仅当卡片位于可视区域内且 Tab 激活未被拆包弹窗遮挡时才运行 WebGL2 与表情动画
  useEffect(() => {
    const el = tileRef.current;
    if (!el || typeof IntersectionObserver === "undefined") return;
    const io = new IntersectionObserver(
      (entries) => {
        const hit = entries[0];
        if (hit) setInViewport(hit.isIntersecting);
      },
      { threshold: 0.05 },
    );
    io.observe(el);
    return () => io.disconnect();
  }, []);

  /* WebGL 流动背景：与全屏舞台同一套 shader，色板取当前主题色。
     首次挂载建一次，后续主题变化只换色板不重建上下文。 */
  useEffect(() => {
    if (!bgCanvasRef.current) return;
    const mesh = createMeshGradient(bgCanvasRef.current, themePalette(theme));
    mesh.setActive?.(running);
    meshRef.current = mesh;
    return () => {
      mesh.destroy();
      meshRef.current = null;
      orbFaceRef.current?.destroy();
      orbFaceRef.current = null;
    };
    // 只在挂载/卸载时建销毁；色板变化由下面那个 effect 处理
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    meshRef.current?.setPalette(themePalette(theme));
  }, [theme]);

  /* 活体角色：和全屏舞台同一个控制器，读 pack 元素的 transform 取倾角 */
  useEffect(() => {
    const tile = tileRef.current;
    if (!tile) return;
    const orbEl = tile.querySelector<HTMLElement>(".bbox-orb");
    const packEl = tile.querySelector<HTMLElement>(".bbox-mini-pack");
    if (!orbEl || !packEl) return;
    const ctrl = createOrbFace(orbEl, packEl, {
      reducedMotion: window.matchMedia("(prefers-reduced-motion: reduce)").matches,
    });
    ctrl.setActive?.(running);
    orbFaceRef.current = ctrl;
    return () => {
      ctrl.destroy();
      orbFaceRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    meshRef.current?.setActive?.(running);
    orbFaceRef.current?.setActive?.(running);
  }, [running]);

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
      {/* 主题色流动背景（与全屏舞台同一套 WebGL shader），衬在整张卡片最底层 */}
      <div className="bbox-tile-fluid" aria-hidden="true">
        <canvas className="bbox-tile-fluid-canvas" ref={bgCanvasRef} />
      </div>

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
              {/* 卡包中央活体角色（与全屏舞台同一套 6 层 webp + orbFace 驱动） */}
              <div className="bbox-pouch-emblem">
                <div className="bbox-orb">
                  <div className="bbox-orb-body-wrap">
                    <img className="bbox-orb-shade" src={orbBodySrc} alt="" aria-hidden="true" />
                    <img className="bbox-orb-body" src={orbBodySrc} alt="" aria-hidden="true" />
                  </div>
                  <i className="bbox-orb-eye" style={{ left: "33.05%", top: "45.52%", width: "13.91%" }}>
                    <img className="bbox-orb-pupil" src={orbEye0Src} alt="" aria-hidden="true" />
                  </i>
                  <i className="bbox-orb-eye" style={{ left: "52.94%", top: "42.95%", width: "14.37%" }}>
                    <img className="bbox-orb-pupil" src={orbEye1Src} alt="" aria-hidden="true" />
                  </i>
                  <img
                    className="bbox-orb-smile"
                    style={{ left: "45.79%", top: "55.74%", width: "10%" }}
                    src={orbMouthSrc}
                    alt=""
                    aria-hidden="true"
                  />
                  <img
                    className="bbox-orb-ouch"
                    style={{ left: "34.01%", top: "44.62%", width: "32.03%" }}
                    src={orbOuchSrc}
                    alt=""
                    aria-hidden="true"
                  />
                  <img
                    className="bbox-orb-drip"
                    style={{ left: "60.12%", top: "29.9%", width: "14.84%" }}
                    src={orbSweatSrc}
                    alt=""
                    aria-hidden="true"
                  />
                </div>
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
