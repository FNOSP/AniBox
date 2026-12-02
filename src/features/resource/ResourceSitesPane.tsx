/** [lc-2629] 「资源站点」tab：93 个资源站的分类导航（合并自 BoxPlayer 的「分享 → 资源网站」）。
 *
 *  [lc-2631] **站点改为软件内打开**（用户明确要求「不要开新窗口」）。
 *
 *  实现方式：主窗内 `add_child` 一个**原生子 webview**（Tauri 2 unstable API），由 Rust
 *  `resource_site_open` 创建/复用。与 BoxPlayer 的 Electron `<webview>` 是同一个思路。
 *  为什么不是 `<iframe>`（实测 2026-12-02）：
 *    · 93 个站点里 3 个带硬性禁嵌头（`panyq.com` CSP `frame-ancestors 'none'`、
 *      `pan.qianfan.app` `X-Frame-Options: deny`、`4kvm.net` `SAMEORIGIN`）→ iframe 白屏；
 *    · 另有 36 个站点 curl 下失败但浏览器能开（WAF 按 UA/JS 挑战拦），iframe 也悬。
 *  原生子 webview 在站点看来就是正常浏览器，且能过这类挑战（实测能开 haisou.cc 等）。
 *
 *  布局约定（关键）：子 webview 由 OS 绘制在 WebView2 **之上**，所以我们在页面上
 *  只能放一个**空占位盒子**，把它的 `getBoundingClientRect()` 交给 Rust 去定位。
 *  占位盒子里不能放任何要显示的内容（会被盖住）。
 *  需要跟随的场景：窗口 resize、侧栏折叠、切 tab —— 全部走 ResizeObserver + 主动同步。
 *
 *  工具栏（后退/前进/刷新/关闭）画在**占位盒上方**的独立条里，因为子 webview 会盖住
 *  占位盒内部的一切。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { ArrowLeft, ArrowRight, ExternalLink, Loader2, RefreshCw, RotateCw, X } from "lucide-react";
import {
  closeSiteInline,
  loadSites,
  openSite,
  openSiteInline,
  refreshSites,
  siteNav,
  syncSiteBounds,
} from "./api";
import type { ResourceSite, ResourceSiteGroup } from "./types";
import { siteGroupColor } from "./types";

type Props = {
  onToast: (msg: string) => void;
};

/** 正在内嵌查看的站点。 */
type ActiveSite = { title: string; url: string };

export function ResourceSitesPane({ onToast }: Props) {
  const [groups, setGroups] = useState<ResourceSiteGroup[]>([]);
  const [sites, setSites] = useState<ResourceSite[]>([]);
  const [active, setActive] = useState("all");
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [filter, setFilter] = useState("");
  const [viewing, setViewing] = useState<ActiveSite | null>(null);
  const [navBusy, setNavBusy] = useState(false);

  /** 子 webview 的占位盒：它的 rect 就是子 webview 的位置（见文件头注释）。 */
  const slotRef = useRef<HTMLDivElement | null>(null);

  /** [lc-2631] onToast 用 ref 存：它是父组件每渲染都新建的函数，直接进 effect 依赖
   *  会让「打开站点」的 effect 在父组件任何重渲染时重跑 —— 表现是站点被反复 navigate
   *  （用户正在站点里滚动/输入就被打断），StrictMode 下更会双发。
   *  这条必须声明在所有用到它的 effect/callback 之前。 */
  const toastRef = useRef(onToast);
  toastRef.current = onToast;

  const apply = useCallback((g: ResourceSiteGroup[], s: ResourceSite[]) => {
    setGroups(g);
    setSites(s);
  }, []);

  useEffect(() => {
    let alive = true;
    void loadSites()
      .then((p) => {
        if (alive) apply(p.groups, p.sites);
      })
      .catch((e) => toastRef.current(String(e).replace(/^Error:\s*/, "") || "站点表加载失败"))
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [apply]);

  const refresh = useCallback(async () => {
    setRefreshing(true);
    try {
      const p = await refreshSites();
      apply(p.groups, p.sites);
      toastRef.current(`已更新，共 ${p.sites.length} 个站点`);
    } catch (e) {
      toastRef.current(`更新失败（保留现有列表）：${String(e).replace(/^Error:\s*/, "")}`);
    } finally {
      setRefreshing(false);
    }
  }, [apply]);

  const visible = useMemo(() => {
    const kw = filter.trim().toLowerCase();
    return sites.filter((s) => {
      if (active !== "all" && s.group !== active) return false;
      if (!kw) return true;
      return s.title.toLowerCase().includes(kw) || (s.tip ?? "").toLowerCase().includes(kw);
    });
  }, [sites, active, filter]);

  const grouped = useMemo(() => {
    const order = groups.map((g) => g.group);
    const rank = (g?: string) => {
      const i = order.indexOf(g ?? "");
      return i < 0 ? order.length : i;
    };
    const buckets = new Map<string, ResourceSite[]>();
    for (const s of visible) {
      const k = s.group ?? "";
      if (!buckets.has(k)) buckets.set(k, []);
      buckets.get(k)!.push(s);
    }
    return [...buckets.entries()].sort((a, b) => rank(a[0]) - rank(b[0]));
  }, [visible, groups]);

  const titleOf = (groupKey: string) =>
    groups.find((g) => g.group === groupKey)?.title ?? groupKey ?? "未分组";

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

  /** 打开站点（软件内）。 */
  const open = useCallback(
    async (site: ResourceSite) => {
      setViewing({ title: site.title, url: site.url });
    },
    [],
  );

  // viewing 变化 → 等占位盒渲染出来后再让 Rust 建/挪子 webview
  // 依赖只有 viewing?.url：同一站点重渲染不重开；换站点才重新定位/导航。
  const viewingUrl = viewing?.url ?? "";
  useEffect(() => {
    if (!viewingUrl) return;
    let cancelled = false;
    // 两帧：第一帧占位盒完成布局，第二帧 rect 才是最终值（侧栏转场会改宽度）
    const raf1 = requestAnimationFrame(() => {
      const raf2 = requestAnimationFrame(async () => {
        if (cancelled) return;
        const el = slotRef.current;
        if (!el) return;
        const r = el.getBoundingClientRect();
        try {
          await openSiteInline(viewingUrl, { x: r.left, y: r.top, width: r.width, height: r.height });
        } catch (e) {
          if (cancelled) return;
          toastRef.current(`内嵌打开失败：${String(e).replace(/^Error:\s*/, "")}`);
          // 降级：至少让用户能打开（独立窗口），而不是点了没反应
          try {
            await openSite(viewingUrl, viewing?.title ?? viewingUrl);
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
  }, [viewingUrl, viewing?.title]);

  // 窗口 resize / 侧栏折叠 / 布局变化 → 同步位置。
  // 依赖 viewingUrl 而不是 viewing 对象（对象每次渲染都是新引用）。
  useEffect(() => {
    if (!viewingUrl) return;
    const el = slotRef.current;
    if (!el) return;
    let pending = false;
    const flush = () => {
      // 一帧合并：resize 事件密集触发时不要每次都发 IPC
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
  }, [viewingUrl, syncBounds]);

  const close = useCallback(async () => {
    setViewing(null);
    try {
      await closeSiteInline();
    } catch {
      /* 忽略：已经没了 */
    }
  }, []);

  // 组件卸载（切 tab / 离开页面）→ 关掉子 webview，否则它会一直浮在界面上
  useEffect(() => {
    return () => {
      void closeSiteInline().catch(() => {});
    };
  }, []);

  const doNav = useCallback(
    async (action: "back" | "forward" | "reload") => {
      setNavBusy(true);
      try {
        await siteNav(action);
      } catch (e) {
        toastRef.current(String(e).replace(/^Error:\s*/, "") || "导航失败");
      } finally {
        window.setTimeout(() => setNavBusy(false), 400);
      }
    },
    [],
  );

  if (loading) {
    return (
      <div className="rs-loading">
        <Loader2 size={22} className="rs-spin" />
        <p>正在读取资源站点…</p>
      </div>
    );
  }

  // ── 内嵌视图 ──
  if (viewing) {
    return (
      <div className="rss-pane rss-viewing">
        {/* [lc-2632] 工具条与网盘页 `.nd-toolbar` / 详情页 `.dseg` 同一套规格：
            32px 圆形/方形按钮、1px 线、无外框；当前站点名走主色文字而不是胶囊标签。 */}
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
            <strong title={viewing.title}>{viewing.title}</strong>
            <span title={viewing.url}>{hostOf(viewing.url)}</span>
          </div>
          <div className="rss-vend">
            <button
              type="button"
              className="nd-icon-btn"
              title="在系统浏览器打开"
              onClick={() => void openSite(viewing.url, viewing.title).catch(() => toastRef.current("打开失败"))}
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

  // ── 站点列表 ──
  return (
    <div className="rss-pane">
      <div className="rss-bar">
        <div className="rss-filters">
          <button
            type="button"
            className={`rs-chip${active === "all" ? " on" : ""}`}
            onClick={() => setActive("all")}
          >
            全部 <em>{sites.length}</em>
          </button>
          {groups
            .filter((g) => g.count > 0)
            .map((g) => (
              <button
                key={g.group}
                type="button"
                className={`rs-chip${active === g.group ? " on" : ""}`}
                onClick={() => setActive(g.group)}
              >
                {g.title} <em>{g.count}</em>
              </button>
            ))}
        </div>
        <div className="rss-tools">
          <input
            className="rss-filter"
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
            placeholder="筛选站点"
            spellCheck={false}
            aria-label="筛选资源站点"
          />
          <button
            type="button"
            className="rss-refresh"
            onClick={() => void refresh()}
            disabled={refreshing}
            title="从上游重新拉取站点表"
          >
            {refreshing ? <Loader2 size={14} className="rs-spin" /> : <RotateCw size={14} />}
            刷新列表
          </button>
        </div>
      </div>

      <div className="rss-body">
        {grouped.length === 0 && <div className="rs-empty">没有匹配的站点</div>}
        {grouped.map(([groupKey, items]) => (
          <section className="rss-group" key={groupKey || "nogroup"}>
            <header className="rss-group-head">
              <h4>{titleOf(groupKey)}</h4>
              <em>{items.length}</em>
            </header>
            <div className="rss-grid">
              {items.map((s) => (
                <button
                  type="button"
                  className="rss-card"
                  key={`${s.group}:${s.url}`}
                  style={{ ["--sg" as string]: siteGroupColor(s.group) }}
                  onClick={() => void open(s)}
                  title={s.url}
                >
                  <span className="rss-card-top">
                    <strong>{s.title}</strong>
                    <ExternalLink size={13} strokeWidth={1.9} className="rss-card-ico" />
                  </span>
                  {s.tip ? <span className="rss-card-tip">{s.tip}</span> : <span className="rss-card-tip rss-card-host">{hostOf(s.url)}</span>}
                </button>
              ))}
            </div>
          </section>
        ))}
      </div>
    </div>
  );
}

function hostOf(url: string): string {
  try {
    return new URL(url).host.replace(/^www\./, "");
  } catch {
    return url;
  }
}
