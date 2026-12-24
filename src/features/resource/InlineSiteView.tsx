/** [lc-2633] 软件内嵌网页视图（原生子 webview 的 React 壳）：工具条 + 空占位盒。
 *
 *  从 ResourceSitesPane 抽出来（[lc-2631] 首版写死在「资源站点」tab 里），现在两处共用：
 *   · 「资源站点」tab —— 点站点卡片；
 *   · 「资源搜索」tab —— 点搜索结果里的 http(s) 分享链接
 *     （用户要求「搜索出来也能在软件浏览器里打开，不要弹外置浏览器」）。
 *
 *  ⚠️ 后端只有一个**单例**子 webview（label = `resource-site`），所以同一时刻只能挂载
 *  一个本组件。当前两个 tab 是互斥渲染（ResourcePage 用三元切换），切 tab 会卸载上一个、
 *  卸载即关闭，满足单例约束。若将来要同时挂，必须先改后端支持多实例（不同 label）。
 *
 *  几何契约（不可忘）：子 webview 由 OS 绘制在 WebView2 **之上**，本组件只提供一个
 *  **空占位盒**，把它的 `getBoundingClientRect()` 交给 Rust 定位。占位盒内不能有
 *  需要显示的内容（会被整块盖住），也不能有 padding/margin（rect 会与实际绘制区错位）。
 *
 *  为什么要原生子 webview 而不是 `<iframe>`（2026-12-02 实测）：93 个资源站里 3 个带
 *  硬性禁嵌头（CSP frame-ancestors 'none' / X-Frame-Options: deny），另有 36 个按
 *  UA/JS 挑战拦 curl 但正常浏览器能开 —— iframe 会白屏，子 webview 在站点看来就是正常浏览器。
 */
import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, ArrowRight, ExternalLink, RefreshCw, X } from "@/components/icons";
import { closeSiteInline, openSite, openSiteInline, siteNav, syncSiteBounds } from "./api";
import { linkHost } from "./types";

type Props = {
  /** 工具条上显示的标题（搜索结果用 note，站点用站点名）。 */
  title: string;
  /** 要加载的 http(s) 地址。 */
  url: string;
  /** 关闭（返回列表）。父组件负责把自身状态置空。 */
  onClose: () => void;
  onToast: (msg: string) => void;
};

export function InlineSiteView({ title, url, onClose, onToast }: Props) {
  /** 子 webview 的占位盒：它的 rect 就是子 webview 的位置。 */
  const slotRef = useRef<HTMLDivElement | null>(null);
  const [navBusy, setNavBusy] = useState(false);

  /** onToast 是父组件每渲染都新建的函数，直接进 effect 依赖会让「打开」effect 在父组件
   *  任何重渲染时重跑 —— 表现是页面被反复 navigate（用户正在滚动/输入就被打断）。
   *  用 ref 切出去；这条必须声明在所有用到它的 effect/callback 之前。 */
  const toastRef = useRef(onToast);
  toastRef.current = onToast;

  // url 变化 → 等占位盒布局完成后再让 Rust 建/挪/导航子 webview。
  // 依赖两个字符串（不是对象），父组件重渲染不会误触发。
  useEffect(() => {
    if (!url) return;
    let cancelled = false;
    // 两帧：第一帧占位盒完成布局，第二帧 rect 才是最终值（侧栏转场/父容器动画会改宽高）
    const raf1 = requestAnimationFrame(() => {
      const raf2 = requestAnimationFrame(async () => {
        if (cancelled) return;
        const el = slotRef.current;
        if (!el) return;
        const r = el.getBoundingClientRect();
        try {
          await openSiteInline(url, { x: r.left, y: r.top, width: r.width, height: r.height });
        } catch (e) {
          if (cancelled) return;
          toastRef.current(`内嵌打开失败：${String(e).replace(/^Error:\s*/, "")}`);
          // 降级：至少让用户能打开（独立窗口），而不是点了没反应
          try {
            await openSite(url, title);
          } catch {
            /* 两条路都失败就只留 toast */
          }
        }
      });
      void raf2;
    });
    return () => {
      cancelled = true;
      cancelAnimationFrame(raf1);
    };
  }, [url, title]);

  /** 把占位盒的当前 rect 同步给子 webview（不存在则忽略）。 */
  const syncBounds = useCallback(async () => {
    const el = slotRef.current;
    if (!el) return;
    const r = el.getBoundingClientRect();
    try {
      await syncSiteBounds({ x: r.left, y: r.top, width: r.width, height: r.height });
    } catch {
      /* 视图已关闭时忽略 */
    }
  }, []);

  // 窗口 resize / 侧栏折叠 / 布局变化 → 同步位置（一帧合并，避免 resize 时密集 IPC）
  useEffect(() => {
    const el = slotRef.current;
    if (!el) return;
    let pending = false;
    const flush = () => {
      if (pending) return;
      pending = true;
      requestAnimationFrame(() => {
        pending = false;
        void syncBounds();
      });
    };
    const ro = new ResizeObserver(flush);
    ro.observe(el);
    window.addEventListener("resize", flush);
    return () => {
      ro.disconnect();
      window.removeEventListener("resize", flush);
    };
  }, [syncBounds]);

  // 卸载（切 tab / 离开页面）→ 关掉子 webview，否则它会一直浮在界面上
  useEffect(() => {
    return () => {
      void closeSiteInline().catch(() => {});
    };
  }, []);

  const close = useCallback(async () => {
    // 先让子 webview 缩走再撤 UI，否则会有一帧「列表被盖住」
    try {
      await closeSiteInline();
    } catch {
      /* 忽略：已经没了 */
    }
    onClose();
  }, [onClose]);

  const doNav = useCallback(async (action: "back" | "forward" | "reload") => {
    setNavBusy(true);
    try {
      await siteNav(action);
    } catch (e) {
      toastRef.current(String(e).replace(/^Error:\s*/, "") || "导航失败");
    } finally {
      window.setTimeout(() => setNavBusy(false), 400);
    }
  }, []);

  return (
    <div className="rss-viewing">
      {/* 工具条与网盘页 `.nd-toolbar` / 详情页 `.dseg` 同一套规格：32px 按钮、1px 线、
          无外框；站点名走主色文字而不是胶囊标签。 */}
      <div className="rss-viewbar">
        <div className="rss-vnav">
          <button type="button" className="nd-icon-btn" title="后退" onClick={() => void doNav("back")} disabled={navBusy}>
            <ArrowLeft size={15} strokeWidth={2} />
          </button>
          <button type="button" className="nd-icon-btn" title="前进" onClick={() => void doNav("forward")} disabled={navBusy}>
            <ArrowRight size={15} strokeWidth={2} />
          </button>
          <button type="button" className="nd-icon-btn" title="刷新" onClick={() => void doNav("reload")} disabled={navBusy}>
            <RefreshCw size={14} strokeWidth={2} />
          </button>
        </div>
        <div className="rss-vmeta">
          <strong title={title}>{title}</strong>
          <span title={url}>{linkHost(url)}</span>
        </div>
        <div className="rss-vend">
          <button
            type="button"
            className="nd-icon-btn"
            title="在系统浏览器打开"
            onClick={() => void openSite(url, title).catch(() => toastRef.current("打开失败"))}
          >
            <ExternalLink size={14} strokeWidth={1.9} />
          </button>
          <button type="button" className="nd-icon-btn rss-vclose" title="关闭" onClick={() => void close()}>
            <X size={15} strokeWidth={2.2} />
          </button>
        </div>
      </div>
      {/* 空占位盒：子 webview 由 OS 画在它上面（内部不能放可见内容） */}
      <div className="rss-view-slot" ref={slotRef} aria-hidden="true" />
    </div>
  );
}
