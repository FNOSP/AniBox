/** [lc-2588] 网盘页（整页容器）。
 *
 *  布局照截图：顶部「网盘文件 / 快捷方式」两个 tab、左侧边栏（收藏夹/放映室/…/盘）、
 *  右侧工具栏 + 文件列表。
 *
 *  为什么保留「快捷方式」tab：截图里有它，而且它承载的是「收藏的目录」这条独立路径
 *  （与盘内浏览分开，像书签）。这一版先做成「切到收藏视图」，不做成空壳。
 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { NetdiskBrowser, NetdiskSidebar } from "./NetdiskBrowser";
import { NetdiskLoginModal } from "./NetdiskLoginModal";
import {
  listMediaServerAccounts,
  listProviders,
  listWebdavAccounts,
  logout,
  type MediaServerAccount,
  type ProviderInfo,
  type WebdavAccount,
} from "./api";

/** 侧栏条目（与 NetdiskBrowser 内部同名类型保持一致；这里只用于传给 Sidebar） */
type SideEntry = {
  key: string;
  title: string;
  subtitle: string;
  sourceId: string;
  path: string;
  kind: "drive" | "favorite";
  logged: boolean;
  fid?: string;
  provider: string;
};

export function NetdiskPage({
  onBack,
  onOpenLibrary,
}: {
  onBack: () => void;
  onOpenLibrary: (provider: string, label: string, rootName?: string) => void;
}) {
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

  /** 与 NetdiskBrowser 用同一套 key 规则拼侧栏，保证两边选中态一致。 */
  const side: SideEntry[] = (() => {
    const out: SideEntry[] = [];
    for (const p of providers) {
      if (!p.logged) continue;
      out.push({
        key: `drive:${p.id}`,
        title: p.label,
        subtitle: p.userName || "已登录",
        sourceId: p.id,
        path: "",
        kind: "drive",
        logged: true,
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
        logged: true,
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
        logged: true,
        provider: m.kind,
      });
    }
    for (const f of favorites) {
      out.push({
        key: `fav:${f.provider}:${f.fid}`,
        title: f.name || f.fid,
        subtitle: f.provider,
        sourceId: f.provider,
        path: f.fid,
        kind: "favorite",
        logged: true,
        fid: f.fid,
        provider: f.provider,
      });
    }
    return out;
  })();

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
      await reload();
      setToast("已断开");
    } catch (e) {
      setToast(String(e));
    }
  };

  return (
    <main className="content lib-root nd-page">
      <div className="nd-tabs">
        <button className="nd-back" onClick={onBack} title="返回首页">
          ‹
        </button>
        <button className="nd-tab on">网盘文件</button>
      </div>
      <div className="nd-layout">
        <NetdiskSidebar
          side={side}
          activeKey={activeKey}
          onPick={setActiveKey}
          onLogin={() => setLoginOpen(true)}
          onLogout={(s) => void onLogout(s)}
        />
        <NetdiskBrowser
          providers={providers}
          webdav={webdav}
          mediaServers={mediaServers}
          onLogin={() => setLoginOpen(true)}
          onOpenLibrary={onOpenLibrary}
          onToast={setToast}
          externalActiveKey={activeKey}
          onActiveKey={setActiveKey}
          externalSide={side}
        />
      </div>
      {toast && <div className="nd-toast">{toast}</div>}
      {loginOpen && (
        <NetdiskLoginModal
          providers={providers}
          onClose={() => setLoginOpen(false)}
          onChanged={() => void reload()}
        />
      )}
    </main>
  );
}
