/** [lc-2629] 「资源站点」tab：93 个资源站的分类导航（合并自 BoxPlayer 的「分享 → 资源网站」）。
 *
 *  对照上游 `ShareSiteRight.vue`：
 *   · 上游用 `<webview partition="site:webview" nodeintegration>` **在应用进程里**加载第三方
 *     站点，并在 `will-navigate` 里正则拦阿里云盘分享链接弹「导入分享」。
 *     我们两点都不照抄：
 *       1) 内嵌加载第三方页面 = 把站点的 JS 放进我们的进程边界，且 WebView2 的 webview
 *          标签在 Tauri 里根本不是同一套 API；
 *       2) 拦截分享链接的前提是「有导入分享命令」—— 我们网盘侧没有转存（见后端头注释），
 *          拦下来也无处可去。
 *     所以这里**只做导航**：点站点 → 内置浏览器窗口（`open_browser_window`，同 label 复用）。
 *   · 上游按 `GroupList` 分 tab + 每组卡片网格；我们的分组一样（搜索/论坛/影视/磁力/导航/文档），
 *     但做成「左侧分组胶囊 + 右侧站点卡片」，与项目其它页（`libf-bar` + 内容区）同构。
 *
 *  站点表来源：优先后端落盘的那份（上次手动刷新），否则内置快照。
 *  手动「刷新列表」= 从上游 gitee 仓库重新拉一次（失败保留现有表，只提示）。
 */
import { useCallback, useEffect, useMemo, useState } from "react";
import { ExternalLink, Loader2, RotateCw } from "lucide-react";
import { loadSites, openSite, refreshSites } from "./api";
import type { ResourceSite, ResourceSiteGroup } from "./types";

type Props = {
  onToast: (msg: string) => void;
};

export function ResourceSitesPane({ onToast }: Props) {
  const [groups, setGroups] = useState<ResourceSiteGroup[]>([]);
  const [sites, setSites] = useState<ResourceSite[]>([]);
  const [active, setActive] = useState("all");
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [filter, setFilter] = useState("");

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
      .catch((e) => onToast(String(e).replace(/^Error:\s*/, "") || "站点表加载失败"))
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [apply, onToast]);

  const refresh = useCallback(async () => {
    setRefreshing(true);
    try {
      const p = await refreshSites();
      apply(p.groups, p.sites);
      onToast(`已更新，共 ${p.sites.length} 个站点`);
    } catch (e) {
      onToast(`更新失败（保留现有列表）：${String(e).replace(/^Error:\s*/, "")}`);
    } finally {
      setRefreshing(false);
    }
  }, [apply, onToast]);

  const visible = useMemo(() => {
    const kw = filter.trim().toLowerCase();
    return sites.filter((s) => {
      if (active !== "all" && s.group !== active) return false;
      if (!kw) return true;
      return s.title.toLowerCase().includes(kw) || (s.tip ?? "").toLowerCase().includes(kw);
    });
  }, [sites, active, filter]);

  const grouped = useMemo(() => {
    // 分组顺序按 groups 表来（all 视图下才不会乱），组内按站点表原序。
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

  async function open(site: ResourceSite) {
    try {
      await openSite(site.url, site.title);
    } catch (e) {
      onToast(String(e).replace(/^Error:\s*/, "") || "打开失败");
    }
  }

  if (loading) {
    return (
      <div className="rs-loading">
        <Loader2 size={22} className="rs-spin" />
        <p>正在读取资源站点…</p>
      </div>
    );
  }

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
                <button type="button" className="rss-card" key={`${s.group}:${s.url}`} onClick={() => void open(s)} title={s.url}>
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
