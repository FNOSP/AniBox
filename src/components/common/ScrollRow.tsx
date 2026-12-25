/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { memo, type ReactNode, useCallback, useEffect, useRef, useState } from "react";

export const ScrollRow = memo(function ScrollRow({
  children,
  boxClass,
  imgSel = ".poster-box",
  inSec = false,
  center = false,
}: {
  children: ReactNode;
  boxClass?: string;
  /** 量哪个元素的高度作为箭头垂直居中的基准（默认 .poster-box；剧照行传 img 选择器） */
  imgSel?: string;
  /** 这一行嵌在带内边距的卡片里（如 .tmdb-sec）→ 箭头左右内收到 14px，不压卡片边框 */
  inSec?: boolean;
  /** [lc-1714] 首页媒体库行：卡片轨道在容器内水平居中；超宽时照常横向滚动 */
  center?: boolean;
}) {
  const boxRef = useRef<HTMLDivElement | null>(null);
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const [hover, setHover] = useState(false);
  const [atStart, setAtStart] = useState(true);
  const [atEnd, setAtEnd] = useState(true);
  const lastImgHRef = useRef(0);

  /** 仅同步左右边界态（滚动热路径只读几何、不写 style，避免强制同步回流） */
  const syncBounds = useCallback(() => {
    const el = boxRef.current;
    if (!el) return;
    const max = el.scrollWidth - el.clientWidth;
    const nextStart = el.scrollLeft <= 1;
    const nextEnd = max <= 1 || el.scrollLeft >= max - 1;
    setAtStart((prev) => (prev === nextStart ? prev : nextStart));
    setAtEnd((prev) => (prev === nextEnd ? prev : nextEnd));
  }, []);

  /** 仅在容器/轨道尺寸变化时测量图片高度并更新 CSS 变量 */
  const syncLayout = useCallback(() => {
    syncBounds();
    const el = boxRef.current;
    const wrap = wrapRef.current;
    if (!el || !wrap) return;
    const poster = el.querySelector<HTMLElement>(imgSel);
    const imgH = poster && poster.offsetHeight > 0 ? poster.offsetHeight : el.clientHeight;
    if (imgH > 0 && imgH !== lastImgHRef.current) {
      lastImgHRef.current = imgH;
      wrap.style.setProperty("--srow-img-h", `${imgH}px`);
    }
  }, [imgSel, syncBounds]);

  useEffect(() => {
    const el = boxRef.current;
    if (!el) return;
    let rafId = 0;
    const onScroll = () => {
      if (rafId) return;
      rafId = window.requestAnimationFrame(() => {
        rafId = 0;
        syncBounds();
      });
    };
    const onResize = () => {
      if (rafId) return;
      rafId = window.requestAnimationFrame(() => {
        rafId = 0;
        syncLayout();
      });
    };
    syncLayout();
    el.addEventListener("scroll", onScroll, { passive: true });
    let ro: ResizeObserver | null = null;
    if (typeof ResizeObserver !== "undefined") {
      ro = new ResizeObserver(onResize);
      ro.observe(el);
      const firstChild = el.firstElementChild;
      if (firstChild) ro.observe(firstChild);
    }
    window.addEventListener("resize", onResize);
    return () => {
      if (rafId) window.cancelAnimationFrame(rafId);
      el.removeEventListener("scroll", onScroll);
      ro?.disconnect();
      window.removeEventListener("resize", onResize);
    };
  }, [syncBounds, syncLayout]);

  // 卡片列表异步到达或增减时（如继续观看移除/刷新），不拆装监听器，仅单帧刷新边界与箭头基准高度
  useEffect(() => {
    const id = window.requestAnimationFrame(() => syncLayout());
    return () => window.cancelAnimationFrame(id);
  }, [children, syncLayout]);

  const page = (dir: -1 | 1) => {
    const el = boxRef.current;
    if (!el) return;
    const step = Math.max(160, el.clientWidth * 0.9);
    el.scrollBy({ left: dir * step, behavior: "smooth" });
  };

  /* [lc-2403] 与 Polaris 影院详情页同款边缘渐隐方向：仅在还能继续滚的一侧淡出 */
  const fade: "none" | "start" | "end" | "both" =
    atStart && atEnd ? "none" : atStart ? "end" : atEnd ? "start" : "both";

  return (
    <div
      className={`srow${inSec ? " insec" : ""}`}
      ref={wrapRef}
      onMouseEnter={() => setHover(true)}
      onMouseLeave={() => setHover(false)}
    >
      <div
        className={`hscroll${boxClass ? ` ${boxClass}` : ""}${center ? " srow-center" : ""}`}
        data-fade={fade}
        ref={boxRef}
      >
        {center ? <div className="srow-track">{children}</div> : children}
      </div>
      <button
        type="button"
        className={`srow-nav srow-prev${hover && !atStart ? " is-on" : ""}`}
        title="向左翻"
        aria-label="向左翻"
        disabled={atStart}
        onMouseDown={(e) => e.preventDefault()}
        onClick={() => page(-1)}
      >
        <svg
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2.6"
          strokeLinecap="round"
          strokeLinejoin="round"
          aria-hidden="true"
        >
          <polyline points="15 4 7 12 15 20" />
        </svg>
      </button>
      <button
        type="button"
        className={`srow-nav srow-next${hover && !atEnd ? " is-on" : ""}`}
        title="向右翻"
        aria-label="向右翻"
        disabled={atEnd}
        onMouseDown={(e) => e.preventDefault()}
        onClick={() => page(1)}
      >
        <svg
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="2.6"
          strokeLinecap="round"
          strokeLinejoin="round"
          aria-hidden="true"
        >
          <polyline points="9 4 17 12 9 20" />
        </svg>
      </button>
    </div>
  );
});

/** [lc-1414] 头像兜底：**拉不到图就用内置图标**，绝不显示裂图（用户明确要求）。
 *
 *  为什么需要：Bangumi 头像 URL 基本都带 `?r=…&hd=1` 查询串，历史上前端把它编成 %3F、
 *  Rust 侧没还原 → 上游 404 → 整片裂图（根因已单独修）。但上游偶发 404/超时仍可能发生，
 *  所以渲染层也要兜住：onError 后换成图标，并按用户名做**稳定的颜色**（刷新不变）。
 *
 *  用内置图标而不是灰底/首字母：与项目里其它占位（.poster-empty 用 IcoFilmL）同一套语言，
 *  视觉上"这是个占位"比"这是个坏图"清楚。
 */
