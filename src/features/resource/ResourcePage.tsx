/** [lc-2629] 资源页（整页容器）：两个 tab 合并自 BoxPlayer 的「搜索 → 搜索全网」与「分享 → 资源网站」。
 *
 *  为什么合并成一页：两件事是同一个需求的两半 —— 「找资源」先用聚合搜索直接出网盘链接，
 *  搜不到再自己去资源站点翻。上游把它们放在两个顶级 tab（搜索 / 分享）里，用户得来回切；
 *  合成一页两个分段控件，路径更短。
 *
 *  [lc-2632] 版式**完全对齐项目既有页面**（JavHub / 媒体库 / 网盘页同一套）：
 *   · 第一行 `page-head`：圆形返回 ‹ + 标题 + 右侧动作；
 *   · 第二行 `libf-bar` + `libf-open` 胶囊：页面级切换（资源搜索 / 资源站点）。
 *     不再自造 `.rs-tabs` 圆角底容器 —— 那套在项目里没有先例，视觉上与整窗割裂。
 */
import "../../styles/16-detail-kazumi.css";
import "../../styles/65-resource.css";
import "../../styles/64-netdisk.css";
import { useState } from "react";
import { Globe2, Search } from "@/components/icons";
import { ResourceSearchPane } from "./ResourceSearchPane";
import { ResourceSitesPane } from "./ResourceSitesPane";

type Tab = "search" | "sites";

const TABS: { key: Tab; label: string; icon: typeof Search }[] = [
  { key: "search", label: "资源搜索", icon: Search },
  { key: "sites", label: "资源站点", icon: Globe2 },
];

export function ResourcePage({ onBack, initialQuery = "" }: { onBack?: () => void; initialQuery?: string }) {
  const [tab, setTab] = useState<Tab>("search");
  const [toast, setToast] = useState("");

  function notify(msg: string) {
    setToast(msg);
    window.setTimeout(() => setToast((t) => (t === msg ? "" : t)), 2400);
  }

  return (
    <main className="content lib-root rs-page">
      <div className="page-head">
        <button className="back" onClick={onBack} title="返回首页">
          ‹
        </button>
        <h3>资源</h3>
      </div>

      {/* 页面级切换用 `.dseg`（详情页同款下划线 tab）—— 与下面的分组筛选胶囊
          （`.libf-open`）形成**两级视觉**：下划线=换页，胶囊=筛选。
          上一版两级都用胶囊，两排一模一样的控件分不出层级。 */}
      <nav className="dseg rs-seg" role="tablist" aria-label="资源模块">
        {TABS.map(({ key, label, icon: Ico }) => (
          <button
            key={key}
            type="button"
            role="tab"
            aria-selected={tab === key}
            className={`dseg-btn${tab === key ? " active" : ""}`}
            onClick={() => setTab(key)}
          >
            <Ico size={14} strokeWidth={2} />
            {label}
          </button>
        ))}
      </nav>

      {tab === "search" ? (
        <ResourceSearchPane initialQuery={initialQuery} onToast={notify} />
      ) : (
        <ResourceSitesPane onToast={notify} />
      )}

      {toast && <div className="nd-toast">{toast}</div>}
    </main>
  );
}
