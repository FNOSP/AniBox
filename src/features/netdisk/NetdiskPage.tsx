/** [lc-2588] 网盘页（整页容器）。
 *
 *  [lc-2589] 版式改回**我们自己的横向 tab**（用户明确要求「按我们之前那种横向tab」）。
 *
 *  参考 AniBox 既有页面（`page-head` + `libf-bar`）的做法，而不是照搬截图里那种
 *  「左侧竖排边栏 + 顶部下划线 tab」：
 *    · 顶部：圆形返回 + 标题 + 右侧「添加网盘」
 *    · 横向胶囊行：每个盘一枚胶囊（圆点表示登录态），收藏的目录也在同一行
 *    · 下面：工具栏（返回/刷新/收藏入库/筛选/排序/视图）+ 面包屑 + 文件列表
 *
 *  这样与「媒体库 / JavHub / 发现页」的视觉语言一致 —— 用户要的是 AniBox 里
 *  长出来的一个页面，不是把别人的 UI 贴进来。
 */
import "../../styles/64-netdisk.css";
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Plus } from "@/components/icons";
import { NetdiskBrowser } from "./NetdiskBrowser";
import { NetdiskLoginModal } from "./NetdiskLoginModal";
import { invalidateLibIndexCache } from "../../hooks/useLibIndex";
import { notifyLibraryChanged } from "../../lib/cloudLibrary";
import {
  listMediaServerAccounts,
  listProviders,
  listWebdavAccounts,
  logout,
  type MediaServerAccount,
  type ProviderInfo,
  type WebdavAccount,
} from "./api";

/** 横向 tab 的一项 = 一个可浏览来源（盘 / WebDAV / 媒体服务器 / 收藏目录）。 */
export type NetdiskTab = {
  key: string;
  title: string;
  subtitle: string;
  sourceId: string;
  path: string;
  kind: "drive" | "favorite";
  provider: string;
  fid?: string;
};

export function NetdiskPage({ onBack }: { onBack: () => void }) {
  const [providers, setProviders] = useState<ProviderInfo[]>([]);
  const [webdav, setWebdav] = useState<WebdavAccount[]>([]);
  const [mediaServers, setMediaServers] = useState<MediaServerAccount[]>([]);
  const [loginOpen, setLoginOpen] = useState(false);
  const [toast, setToast] = useState("");
  const [favorites, setFavorites] = useState<{ provider: string; fid: string; name: string }[]>([]);
  const [activeKey, setActiveKey] = useState("");

  const reload = useCallback(async () => {
    const [p, w, m, f] = await Promise.all([
      listProviders().catch(() => [] as ProviderInfo[]),
      listWebdavAccounts().catch(() => [] as WebdavAccount[]),
      listMediaServerAccounts().catch(() => [] as MediaServerAccount[]),
      invoke<{ provider: string; fid: string; name: string }[]>("cloud_library_favorites").catch(() => []),
    ]);
    setProviders(p);
    setWebdav(w);
    setMediaServers(m);
    setFavorites(Array.isArray(f) ? f : []);
  }, []);

  useEffect(() => {
    void reload();
  }, [reload]);

  // toast 自动消失
  useEffect(() => {
    if (!toast) return;
    const t = window.setTimeout(() => setToast(""), 2600);
    return () => window.clearTimeout(t);
  }, [toast]);

  /** 横向 tab = **只有已登录的来源**（用户明确要求：「这一条是用来显示已经登录的对应平台的」）。
   *
   *  [lc-2590] 收藏目录**不能**进这条 tab 行 —— 上一版把「安装教程」「Q 欺诈游戏（2026）全26集」
   *  也塞进来，两个后果：① 这一行的语义从「已登录平台」变成了「一切可浏览的东西」；
   *  ② 收藏是「某个平台里的某个目录」，跟平台不是同一层级，摆在一排就是层级错乱。
   *  收藏目录改为在对应平台的浏览区内展示（见 NetdiskBrowser 的收藏标记），不进这里。
   */
  const tabs: NetdiskTab[] = (() => {
    const out: NetdiskTab[] = [];
    for (const p of providers) {
      if (!p.logged) continue;
      out.push({
        key: `drive:${p.id}`,
        title: p.label,
        subtitle: p.userName || "已登录",
        sourceId: p.id,
        path: "",
        kind: "drive",
        provider: p.id,
      });
    }
    for (const a of webdav) {
      out.push({
        key: `drive:webdav:${a.id}`,
        title: a.name,
        subtitle: "WebDAV",
        sourceId: `webdav:${a.id}`,
        path: "",
        kind: "drive",
        provider: "webdav",
      });
    }
    for (const m of mediaServers) {
      out.push({
        key: `drive:${m.kind}:${m.id}`,
        title: m.name,
        subtitle: m.label,
        sourceId: `${m.kind}:${m.id}`,
        path: "",
        kind: "drive",
        provider: m.kind,
      });
    }
    return out;
  })();

  // [lc-2589] 有 tab 但没选中 → 自动选第一个（用户报障：账号在但右侧空白）
  useEffect(() => {
    if (activeKey) return;
    if (tabs[0]) setActiveKey(tabs[0].key);
  }, [activeKey, tabs]);

  const onLogout = async (sourceId: string) => {
    try {
      if (sourceId.startsWith("webdav:")) {
        const id = sourceId.slice("webdav:".length);
        await invoke("webdav_account_del", { id });
      } else if (sourceId.startsWith("emby:") || sourceId.startsWith("jellyfin:")) {
        const id = sourceId.slice(sourceId.indexOf(":") + 1);
        await invoke("media_server_del", { id });
      } else {
        await logout(sourceId);
      }
      setActiveKey("");
      await reload();
      invalidateLibIndexCache();
      notifyLibraryChanged();
      setToast("已断开");
    } catch (e) {
      setToast(String(e));
    }
  };

  return (
    <main className="content lib-root nd-page">
      {/* 页头：与库页/发现页同构（圆形返回 + 标题 + 右侧动作） */}
      <div className="page-head">
        <button className="back" onClick={onBack} title="返回首页">
          ‹
        </button>
        <h3>网盘</h3>
        <button className="nd-add-btn" onClick={() => setLoginOpen(true)}>
          <Plus size={14} strokeWidth={2} /> 添加网盘
        </button>
      </div>

      {/* 横向 tab：每个来源一枚胶囊；收藏的目录带 ★ */}
      {tabs.length > 0 ? (
        <div className="libf-bar nd-tabs-bar">
          {tabs.map((t) => (
            <button
              key={t.key}
              type="button"
              className={`libf-open${t.key === activeKey ? " on" : ""}`}
              onClick={() => setActiveKey(t.key)}
              title={t.subtitle ? `${t.title}（${t.subtitle}）` : t.title}
            >
              {t.kind === "favorite" && <span className="nd-tab-star">★</span>}
              {t.title}
            </button>
          ))}
        </div>
      ) : (
        <div className="nd-no-source">
          <p>还没有接入网盘</p>
          <button className="nd-btn nd-btn-primary" onClick={() => setLoginOpen(true)}>
            <Plus size={15} /> 添加网盘账号
          </button>
        </div>
      )}

      {tabs.length > 0 && (
        <NetdiskBrowser
          favorites={favorites}
          providers={providers}
          webdav={webdav}
          mediaServers={mediaServers}
          onLogin={() => setLoginOpen(true)}
          onToast={setToast}
          onLogout={(s) => void onLogout(s)}
          externalSide={tabs}
          externalActiveKey={activeKey}
          onActiveKey={setActiveKey}
        />
      )}

      {toast && <div className="nd-toast">{toast}</div>}
      {loginOpen && (
        <NetdiskLoginModal
          providers={providers}
          onClose={() => setLoginOpen(false)}
          onChanged={() => {
            void reload();
            setActiveKey("");
            invalidateLibIndexCache();
            notifyLibraryChanged();
          }}
        />
      )}
    </main>
  );
}
