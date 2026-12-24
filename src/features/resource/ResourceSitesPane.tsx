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
import { ExternalLink, Loader2, RotateCw } from "@/components/icons";
import { loadSites, refreshSites } from "./api";
import { InlineSiteView } from "./InlineSiteView";
import type { ResourceSite, ResourceSiteGroup } from "./types";
import { linkHost, siteGroupColor } from "./types";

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

  /** [lc-2631] onToast 用 ref 存：它是父组件每渲染都新建的函数，直接进 effect 依赖
   *  会让 init effect 在父组件任何重渲染时重跑。 */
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

  /** 打开站点（软件内，`InlineSiteView` 负责建/复用子 webview）。 */
  const open = useCallback(async (site: ResourceSite) => {
    setViewing({ title: site.title, url: site.url });
  }, []);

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
      <div className="rss-pane">
        <InlineSiteView
          title={viewing.title}
          url={viewing.url}
          onClose={() => setViewing(null)}
          onToast={onToast}
        />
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
                  {s.tip ? <span className="rss-card-tip">{s.tip}</span> : <span className="rss-card-tip rss-card-host">{linkHost(s.url)}</span>}
                </button>
              ))}
            </div>
          </section>
        ))}
      </div>
    </div>
  );
}
