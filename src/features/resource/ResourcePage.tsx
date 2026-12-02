/** [lc-2629] 资源页（整页容器）：两个 tab 合并自 BoxPlayer 的「搜索 → 搜索全网」与「分享 → 资源网站」。
 *
 *  为什么合并成一页：两件事是同一个需求的两半 —— 「找资源」先用聚合搜索直接出网盘链接，
 *  搜不到再自己去资源站点翻。上游把它们放在两个顶级 tab（搜索 / 分享）里，用户得来回切；
 *  合成一页两个分段控件，路径更短。
 *
 *  版式复用本项目既有语言（`page-head` + 胶囊筛选行 + 卡片），不贴上游的 Arco 风。
 */
import { useState } from "react";
import { Globe2, Search } from "lucide-react";
import { ResourceSearchPane } from "./ResourceSearchPane";
import { ResourceSitesPane } from "./ResourceSitesPane";

type Tab = "search" | "sites";

export function ResourcePage({ onBack, initialQuery = "" }: { onBack?: () => void; initialQuery?: string }) {
  const [tab, setTab] = useState<Tab>("search");
  const [toast, setToast] = useState("");

  function notify(msg: string) {
    setToast(msg);
    window.setTimeout(() => setToast((t) => (t === msg ? "" : t)), 2400);
  }

  return (
    <main className="content lib-root rs-page">
      <div className="page-head rs-head">
        <button className="back" onClick={onBack} title="返回首页">
          ‹
        </button>
        <h3>资源</h3>
        <div className="rs-tabs" role="tablist" aria-label="资源模块">
          <button
            type="button"
            role="tab"
            aria-selected={tab === "search"}
            className={`rs-tab${tab === "search" ? " on" : ""}`}
            onClick={() => setTab("search")}
          >
            <Search size={14} strokeWidth={2} />
            资源搜索
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={tab === "sites"}
            className={`rs-tab${tab === "sites" ? " on" : ""}`}
            onClick={() => setTab("sites")}
          >
            <Globe2 size={14} strokeWidth={2} />
            资源站点
          </button>
        </div>
      </div>

      {tab === "search" ? (
        <ResourceSearchPane initialQuery={initialQuery} onToast={notify} />
      ) : (
        <ResourceSitesPane onToast={notify} />
      )}

      {toast && <div className="nd-toast">{toast}</div>}
    </main>
  );
}
