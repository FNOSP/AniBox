/* [lc-1810/1811] 多云盘资源库面板（主协调器）：5 家网盘 + WebDAV + Emby/Jellyfin 统一接入。
   子视图已拆至 cloudTypes.ts / CloudAuthForms.tsx / CloudFileListView.tsx。 */
import "../../styles/46-cloud115.css";
import "../../styles/10-login.css";
import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { LogOut as IcoLogoutL } from "@/components/icons";
import { ALLOW_JAVHUB } from "../../lib/storeEdition";
import { invalidateLibIndexCache } from "../../hooks/useLibIndex";
import { notifyLibraryChanged } from "../../lib/cloudLibrary";
import { useCloudQrLogin } from "../../hooks/useCloudQrLogin";
import {
  CloudQrLoginBox,
  MediaServerAccountManager,
  WebdavAccountManager,
} from "./CloudAuthForms";
import { CloudFileBrowser, CloudInlineLibraryView } from "./CloudFileListView";
import {
  SERVER_HLS,
  type CloudLibItem,
  type Crumb,
  type Entry,
  type LibGroup,
  type LibResp,
  type ListResp,
  type MediaEntry,
  type MediaServerAccount,
  type MediaServerForm,
  type ProviderInfo,
  type ScanResp,
  type WebdavAccount,
  type WebdavForm,
} from "./cloudTypes";

export function CloudPanel({
  onBack,
  onOpenLibrary,
}: {
  onBack: () => void;
  onOpenLibrary?: (provider: string, label: string) => void;
}) {
  const [providers, setProviders] = useState<ProviderInfo[]>([]);
  const [active, setActive] = useState("webdav");
  const [crumbs, setCrumbs] = useState<Crumb[]>([{ fid: "", name: "根目录" }]);
  const [items, setItems] = useState<Entry[]>([]);
  const [cursor, setCursor] = useState("");
  const [loading, setLoading] = useState(false);
  const [err, setErr] = useState("");
  const [mode, setMode] = useState("");
  const [ffmpegOk, setFfmpegOk] = useState<boolean | null>(null);
  const [renaming, setRenaming] = useState<{ id: string; value: string } | null>(null);
  const [wdAccounts, setWdAccounts] = useState<WebdavAccount[]>([]);
  const [wdActive, setWdActive] = useState<string | null>(null);
  const [wdForm, setWdForm] = useState<WebdavForm | null>(null);
  const [msAccounts, setMsAccounts] = useState<MediaServerAccount[]>([]);
  const [msActive, setMsActive] = useState<string | null>(null);
  const [msForm, setMsForm] = useState<MediaServerForm | null>(null);
  const [libNote, setLibNote] = useState("");
  const [libBusy, setLibBusy] = useState(false);
  const [libView, setLibView] = useState(false);
  const [libGroups, setLibGroups] = useState<LibGroup[] | null>(null);
  const [scanResumable, setScanResumable] = useState(false);
  const [favoritedFolders, setFavoritedFolders] = useState<Set<string>>(new Set());
  const alive = useRef(true);

  const cur = providers.find((p) => p.id === active);
  const isWebdav = active === "webdav";
  const isMediaServer = active === "emby" || active === "jellyfin";
  const logged = isWebdav ? !!wdActive : isMediaServer ? !!msActive : !!cur?.logged;

  const refreshProviders = useCallback(async (): Promise<ProviderInfo[]> => {
    const r = await invoke<ProviderInfo[]>("cloud_providers");
    if (alive.current) setProviders(r);
    return r;
  }, []);

  const loadList = useCallback(
    async (fid: string, cur_: string, replace: boolean, provider: string) => {
      setLoading(true);
      setErr("");
      try {
        const r = await invoke<ListResp>("cloud_list", {
          provider,
          fid: fid || null,
          cursor: cur_ || null,
        });
        if (!alive.current) return;
        setItems((prev) => (replace ? r.items : [...prev, ...r.items]));
        setCursor(r.nextCursor || "");
      } catch (e) {
        if (alive.current) setErr(String(e));
      } finally {
        if (alive.current) setLoading(false);
      }
    },
    [],
  );

  const loadWebdav = useCallback(async (accountId: string, path: string, replace: boolean) => {
    setLoading(true);
    setErr("");
    try {
      const r = await invoke<ListResp>("webdav_list", { accountId, path: path || null });
      if (!alive.current) return;
      setItems((prev) => (replace ? r.items : [...prev, ...r.items]));
      setCursor(r.nextCursor || "");
    } catch (e) {
      if (alive.current) setErr(String(e));
    } finally {
      if (alive.current) setLoading(false);
    }
  }, []);

  const loadWdAccounts = useCallback(async () => {
    try {
      const r = await invoke<WebdavAccount[]>("webdav_accounts");
      if (alive.current) setWdAccounts(r);
      return r;
    } catch {
      return [];
    }
  }, []);

  const loadMsAccounts = useCallback(async () => {
    try {
      const r = await invoke<MediaServerAccount[]>("media_server_accounts");
      if (alive.current) setMsAccounts(r);
      return r;
    } catch {
      return [];
    }
  }, []);

  const loadMsViews = useCallback(async (accountId: string) => {
    setLoading(true);
    setErr("");
    try {
      const r = await invoke<ListResp>("media_server_views", { id: accountId });
      if (!alive.current) return;
      setItems(r.items);
      setCursor(r.nextCursor || "");
    } catch (e) {
      if (alive.current) setErr(String(e));
    } finally {
      if (alive.current) setLoading(false);
    }
  }, []);

  const loadMsList = useCallback(async (accountId: string, parentId: string, itemType: string) => {
    setLoading(true);
    setErr("");
    try {
      const r = await invoke<ListResp>("media_server_list", {
        id: accountId,
        parentId: parentId || null,
        itemType: itemType || null,
      });
      if (!alive.current) return;
      setItems(r.items);
      setCursor(r.nextCursor || "");
    } catch (e) {
      if (alive.current) setErr(String(e));
    } finally {
      if (alive.current) setLoading(false);
    }
  }, []);

  const qrLogin = useCloudQrLogin(async (provider) => {
    await refreshProviders();
    if (!alive.current) return;
    setLoading(true);
    for (let attempt = 0; attempt < 3; attempt += 1) {
      if (attempt > 0) {
        await new Promise<void>((r) => window.setTimeout(r, attempt === 1 ? 600 : 1200));
      }
      if (!alive.current) return;
      try {
        const r = await invoke<ListResp>("cloud_list", { provider, fid: null, cursor: null });
        if (!alive.current) return;
        setItems(r.items);
        setCursor(r.nextCursor || "");
        setErr("");
        setLoading(false);
        return;
      } catch (e) {
        if (attempt === 2 && alive.current) {
          setLoading(false);
          setErr(
            `已登录成功，但读取目录失败：${String(e)}（凭据可能还在生效中，重进「云盘接入」页可重试）`,
          );
        }
      }
    }
  });

  const startQr = useCallback(
    (provider: string) => {
      setErr("");
      void qrLogin.start(provider);
    },
    [qrLogin.start],
  );

  useEffect(() => {
    alive.current = true;
    refreshProviders()
      .then((list) => {
        if (!alive.current) return;
        const firstLogged = list.find((p) => p.logged);
        if (!firstLogged) return;
        setActive(firstLogged.id);
        void loadList("", "", true, firstLogged.id);
      })
      .catch((e) => alive.current && setErr(String(e)));
    void loadWdAccounts();
    void loadMsAccounts();
    invoke<{ available: boolean }>("cloud_ffmpeg_available")
      .then((r) => alive.current && setFfmpegOk(r.available))
      .catch(() => alive.current && setFfmpegOk(false));
    return () => {
      alive.current = false;
      qrLogin.stop();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const switchProvider = (id: string) => {
    if (id === active) return;
    qrLogin.stop();
    setActive(id);
    setErr("");
    setItems([]);
    setCursor("");
    setMode("");
    setLibNote("");
    setLibView(false);
    setLibGroups(null);
    setScanResumable(false);
    setCrumbs([{ fid: "", name: "根目录" }]);
    setRenaming(null);
    if (id === "webdav") {
      if (wdActive) void loadWebdav(wdActive, "", true);
      return;
    }
    if (id === "emby" || id === "jellyfin") {
      const mine = msAccounts.filter((a) => a.kind === id);
      const pick = mine[0]?.id ?? null;
      setMsActive(pick);
      if (pick) void loadMsViews(pick);
      return;
    }
    const p = providers.find((x) => x.id === id);
    if (p?.logged) void loadList("", "", true, id);
    else void startQr(id);
  };

  const openDir = (e: Entry) => {
    const nav = e.navId ?? e.fileId;
    setCrumbs((prev) => [...prev, { fid: nav, name: e.name }]);
    setRenaming(null);
    if (isWebdav) void loadWebdav(wdActive!, e.path || nav, true);
    else if (isMediaServer) {
      const me = e as MediaEntry;
      void loadMsList(msActive!, nav, me.itemType ?? "");
    } else void loadList(nav, "", true, active);
  };

  const jumpCrumb = (i: number) => {
    const next = crumbs.slice(0, i + 1);
    setCrumbs(next);
    setRenaming(null);
    const target = next[next.length - 1];
    if (isWebdav) void loadWebdav(wdActive!, target.fid, true);
    else if (isMediaServer) {
      if (target.fid) void loadMsList(msActive!, target.fid, "");
      else void loadMsViews(msActive!);
    } else void loadList(target.fid, "", true, active);
  };

  const play = async (e: Entry) => {
    setErr("");
    try {
      if (isWebdav) {
        await invoke("webdav_play", { accountId: wdActive, url: e.fileId, name: e.name });
      } else if (isMediaServer) {
        await invoke("media_server_play", { id: msActive, itemId: e.fileId, name: e.name });
      } else {
        await invoke("cloud_play", {
          provider: active,
          fileId: e.fileId,
          name: e.name,
          mode: mode || null,
        });
      }
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const logout = async () => {
    qrLogin.stop();
    if (isWebdav) {
      setWdActive(null);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      return;
    }
    if (isMediaServer) {
      setMsActive(null);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      return;
    }
    await invoke("cloud_logout", { provider: active }).catch(() => {});
    await refreshProviders();
    invalidateLibIndexCache();
    notifyLibraryChanged();
    setItems([]);
    setCrumbs([{ fid: "", name: "根目录" }]);
    void startQr(active);
  };

  const submitRename = async (e: Entry) => {
    if (!renaming || !renaming.value.trim() || renaming.value === e.name) {
      setRenaming(null);
      return;
    }
    setErr("");
    try {
      await invoke("cloud_rename", {
        provider: active,
        fileId: e.fileId,
        newName: renaming.value.trim(),
      });
      setItems((prev) =>
        prev.map((it) => (it.fileId === e.fileId ? { ...it, name: renaming.value.trim() } : it)),
      );
      setRenaming(null);
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const addWdAccount = async () => {
    if (!wdForm) return;
    setErr("");
    try {
      await invoke("webdav_account_add", {
        name: wdForm.name,
        url: wdForm.url,
        username: wdForm.user,
        password: wdForm.pass,
      });
      setWdForm(null);
      const list = await loadWdAccounts();
      if (list.length) {
        setWdActive(list[list.length - 1].id);
        void loadWebdav(list[list.length - 1].id, "", true);
      }
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const delWdAccount = async (id: string) => {
    await invoke("webdav_account_del", { id }).catch(() => {});
    const list = await loadWdAccounts();
    invalidateLibIndexCache();
    notifyLibraryChanged();
    if (wdActive === id) {
      setWdActive(list.length ? list[0].id : null);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      if (list.length) void loadWebdav(list[0].id, "", true);
    }
  };

  const connectMsAccount = async (id: string) => {
    setMsActive(id);
    setCrumbs([{ fid: "", name: "根目录" }]);
    await loadMsViews(id);
  };

  const addMsAccount = async () => {
    if (!msForm) return;
    setErr("");
    try {
      const r = await invoke<{ id: string }>("media_server_login", {
        kind: msForm.kind,
        name: msForm.name,
        url: msForm.url,
        username: msForm.user,
        password: msForm.pass,
        insecure: msForm.insecure,
      });
      setMsForm(null);
      await loadMsAccounts();
      invalidateLibIndexCache();
      notifyLibraryChanged();
      if (r?.id) await connectMsAccount(r.id);
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const delMsAccount = async (id: string) => {
    await invoke("media_server_del", { id }).catch(() => {});
    const list = await loadMsAccounts();
    invalidateLibIndexCache();
    notifyLibraryChanged();
    if (msActive === id) {
      const mine = list.filter((a) => a.kind === active);
      const pick = mine[0]?.id ?? null;
      setMsActive(pick);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      if (pick) void loadMsViews(pick);
    }
  };

  const openLibView = useCallback(async () => {
    setErr("");
    const providerId = isWebdav ? `webdav:${wdActive}` : active;
    if (onOpenLibrary) {
      const label =
        providers.find((p) => p.id === active)?.label ||
        wdAccounts.find((a) => a.id === wdActive)?.name ||
        active;
      onOpenLibrary(providerId, label);
      return;
    }
    try {
      const r = await invoke<LibResp>("cloud_library_items", { provider: providerId });
      const meta = r.meta || {};
      const gmap = new Map<string, LibGroup>();
      for (const it of r.items) {
        const media = it.kind === "movie" ? "movie" : "tv";
        const nk = it.title.replace(/[ ._-～~·　]/g, "").toLowerCase();
        const key = `${media}|${nk}`;
        const g = gmap.get(key) || {
          key,
          title: meta[key]?.title || it.title,
          year: meta[key]?.year || it.year,
          meta: meta[key],
          files: [],
        };
        g.files.push(it);
        gmap.set(key, g);
      }
      const groups = [...gmap.values()].map((g) => ({
        ...g,
        files: [...g.files].sort((a, b) =>
          a.kind === "episode"
            ? a.season - b.season || a.episode - b.episode
            : a.title.localeCompare(b.title),
        ),
      }));
      groups.sort((a, b) => a.title.localeCompare(b.title, "zh"));
      setLibGroups(groups);
      setLibView(true);
    } catch (e) {
      setErr(String(e));
    }
  }, [active, isWebdav, wdActive, onOpenLibrary, providers, wdAccounts]);

  const playLib = async (f: CloudLibItem) => {
    setErr("");
    try {
      if (isWebdav) {
        await invoke("webdav_play", { accountId: wdActive, url: f.fileId, name: f.name });
      } else {
        await invoke("cloud_play", {
          provider: active,
          fileId: f.fileId,
          name: f.name,
          mode: mode || null,
        });
      }
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const pickWdAccount = (id: string) => {
    setWdActive(id);
    setCrumbs([{ fid: "", name: "根目录" }]);
    void loadWebdav(id, "", true);
  };

  const addRootAndScan = async () => {
    if (isMediaServer || libBusy) return;
    const last = crumbs[crumbs.length - 1];
    if (!last?.fid) {
      setErr("请先进入要收藏的目录（根目录不能直接收藏）");
      return;
    }
    const providerId = isWebdav ? `webdav:${wdActive}` : active;
    setLibBusy(true);
    setLibNote("正在扫描入库…");
    setErr("");
    try {
      const r = await invoke<{
        ok: boolean;
        favorited: boolean;
        scan?: ScanResp;
        scrape?: { matched: number; unmatched: string[] } | null;
      }>("cloud_library_favorite_folder", {
        provider: providerId,
        fid: last.fid,
        name: last.name,
        favorite: true,
      });
      if (alive.current) {
        setFavoritedFolders((prev) => new Set(prev).add(`${providerId}|${last.fid}`));
      }
      const scan = r.scan;
      if (scan) {
        setScanResumable(!!scan.resumable);
        const scrapeNote = r.scrape
          ? `，TMDB 匹配 ${r.scrape.matched} 条${r.scrape.unmatched.length ? `（未匹配 ${r.scrape.unmatched.length}）` : ""}`
          : "";
        setLibNote(
          `已入库 ${scan.count} 项（电影 ${scan.movies} / 剧集文件 ${scan.episodes}）${scrapeNote}` +
            (ALLOW_JAVHUB && scan.jav > 0 ? `，JAV 识别 ${scan.jav} 条（侧边栏 JavHub 查看）` : "") +
            (scan.resumable ? "；没扫完，再点一次「继续扫描」接着跑" : ""),
        );
      } else {
        setLibNote("已收藏入库");
      }
    } catch (ex) {
      setLibNote("");
      setErr(String(ex));
    } finally {
      if (alive.current) setLibBusy(false);
    }
  };

  const curFolderFavorited = (() => {
    const last = crumbs[crumbs.length - 1];
    if (!last?.fid) return false;
    const providerId = isWebdav ? `webdav:${wdActive}` : active;
    return favoritedFolders.has(`${providerId}|${last.fid}`);
  })();

  useEffect(() => {
    if (isMediaServer) return;
    let mine = true;
    invoke<{ provider: string; fid: string; name: string }[]>("cloud_library_favorites")
      .then((rows) => {
        if (!mine) return;
        setFavoritedFolders(new Set(rows.map((r) => `${r.provider}|${r.fid}`)));
      })
      .catch(() => {});
    return () => {
      mine = false;
    };
  }, [isMediaServer, active]);

  const showServerHls = !isWebdav && !isMediaServer && SERVER_HLS.has(active);
  const showLocalHls = !showServerHls && !isMediaServer && ffmpegOk === true && active !== "115";

  const handleBack = () => {
    const d = document as Document & { startViewTransition?: (cb: () => void) => unknown };
    const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (!d.startViewTransition || reduced) {
      onBack();
      return;
    }
    d.startViewTransition(() => {
      flushSync(() => onBack());
    });
  };

  return (
    <main className="content lib-root cloud-page">
      <div className="page-head">
        <button className="back" title="返回" onClick={handleBack}>
          ‹
        </button>
        <h3 className="c115-title">云盘接入</h3>
      </div>

      <div className="libf-bar">
        <button
          type="button"
          className={`libf-open${wdActive && isWebdav ? " on" : ""}`}
          onClick={() => switchProvider("webdav")}
        >
          WebDAV
          <span className={`c115-dot${wdActive ? " ok" : ""}`} title={wdActive ? "已连接" : "未连接"} />
        </button>
        {(["emby", "jellyfin"] as const).map((k) => {
          const mine = msAccounts.filter((a) => a.kind === k);
          const on = active === k && !!msActive;
          return (
            <button
              key={k}
              type="button"
              className={`libf-open${on ? " on" : ""}`}
              onClick={() => switchProvider(k)}
              title={mine.length ? `已配置 ${mine.length} 个账号` : "未配置，点击添加"}
            >
              {k === "emby" ? "Emby" : "Jellyfin"}
              <span
                className={`c115-dot${mine.length > 0 ? " ok" : ""}`}
                title={mine.length > 0 ? "已配置" : "未配置"}
              />
            </button>
          );
        })}
        {providers.map((p) => (
          <button
            key={p.id}
            type="button"
            className={`libf-open${!isWebdav && active === p.id ? " on" : ""}`}
            onClick={() => switchProvider(p.id)}
            title={p.logged ? `已登录${p.userName ? `：${p.userName}` : ""}` : "未登录，点击扫码"}
          >
            {p.label}
            <span className={`c115-dot${p.logged ? " ok" : ""}`} title={p.logged ? "已登录" : "未登录"} />
          </button>
        ))}
      </div>

      <div
        className="c115-view"
        key={isWebdav ? `wd-${wdActive}` : isMediaServer ? `${active}-${msActive}` : active}
      >
        {logged && (
          <div className="c115-bar">
            {!isWebdav && !isMediaServer && cur && (
              <>
                <span className="c115-user">
                  {cur.userName ? `已登录：${cur.userName}` : "已登录"}
                </span>
                <button
                  className="c115-mini"
                  onClick={() => void logout()}
                  title="退出登录（清除本机凭据）"
                >
                  <IcoLogoutL size={13} strokeWidth={2} /> 退出
                </button>
              </>
            )}
            {isMediaServer && msActive && (
              <>
                <span className="c115-user">
                  {(() => {
                    const a = msAccounts.find((x) => x.id === msActive);
                    return a ? `${a.label} · ${a.name}` : "已连接";
                  })()}
                </span>
                <button
                  className="c115-mini"
                  onClick={() => void logout()}
                  title="断开当前账号（不删除配置）"
                >
                  <IcoLogoutL size={13} strokeWidth={2} /> 断开
                </button>
              </>
            )}
            {isWebdav && wdActive && (
              <button
                className="c115-mini"
                onClick={() => void logout()}
                title="断开当前账号（不删除配置）"
              >
                <IcoLogoutL size={13} strokeWidth={2} /> 断开
              </button>
            )}
            {(showServerHls || showLocalHls) && (
              <div
                className="c115-mode"
                title="直链走本地续签代理（链接过期自动换新，播放不中断）；转码档用于编码不兼容或非会员限速"
              >
                <button
                  type="button"
                  className={`c115-seg${mode === "" ? " on" : ""}`}
                  onClick={() => setMode("")}
                >
                  直链·自动续签
                </button>
                {showServerHls && (
                  <button
                    type="button"
                    className={`c115-seg${mode === "server" ? " on" : ""}`}
                    onClick={() => setMode("server")}
                  >
                    服务端转码
                  </button>
                )}
                {showLocalHls && (
                  <button
                    type="button"
                    className={`c115-seg${mode === "local" ? " on" : ""}`}
                    onClick={() => setMode("local")}
                  >
                    本地转码
                  </button>
                )}
              </div>
            )}
            {!isMediaServer && (
              <button
                className={`c115-mini${curFolderFavorited ? " on" : ""}`}
                disabled={libBusy}
                title={
                  curFolderFavorited
                    ? "已收藏入库 —— 再点是重新扫描这个目录"
                    : "收藏这个目录并入库扫描：识别标题与季集，刮削 TMDB 元数据"
                }
                onClick={() => void addRootAndScan()}
              >
                {libBusy
                  ? "扫描中…"
                  : scanResumable
                    ? "继续扫描"
                    : curFolderFavorited
                      ? "★ 已收藏"
                      : "☆ 收藏并入库"}
              </button>
            )}
            {!isMediaServer && (
              <button
                className="c115-mini"
                title="按标题浏览已入库的影片（带 TMDB 海报、季集结构），点海报进详情页"
                onClick={() => (libView ? setLibView(false) : void openLibView())}
              >
                {libView ? "文件浏览" : "媒体库"}
              </button>
            )}
          </div>
        )}
        {libNote && (
          <p className="c115-dim" style={{ margin: "4px 0 0" }}>
            {libNote}
          </p>
        )}

        {err && <p className="c115-err">{err}</p>}

        {isWebdav && !wdActive && (
          <WebdavAccountManager
            accounts={wdAccounts}
            form={wdForm}
            setForm={setWdForm}
            onPick={pickWdAccount}
            onAdd={addWdAccount}
            onDelete={delWdAccount}
          />
        )}

        {isMediaServer && !msActive && (
          <MediaServerAccountManager
            kind={active === "jellyfin" ? "jellyfin" : "emby"}
            accounts={msAccounts}
            form={msForm}
            setForm={setMsForm}
            onConnect={connectMsAccount}
            onAdd={addMsAccount}
            onDelete={delMsAccount}
          />
        )}

        {providers.length > 0 && !isWebdav && !isMediaServer && !logged && (
          <CloudQrLoginBox
            provider={active}
            image={qrLogin.image}
            message={qrLogin.message}
            phase={qrLogin.phase}
            secondsLeft={qrLogin.secondsLeft}
            onRefreshQr={() => void startQr(active)}
            onCookieSaved={() => void refreshProviders()}
          />
        )}

        {logged && !libView && (
          <CloudFileBrowser
            active={active}
            isWebdav={isWebdav}
            isMediaServer={isMediaServer}
            mode={mode}
            crumbs={crumbs}
            items={items}
            cursor={cursor}
            loading={loading}
            renaming={renaming}
            setRenaming={setRenaming}
            onJumpCrumb={jumpCrumb}
            onOpenDir={openDir}
            onSubmitRename={submitRename}
            onPlay={play}
            onLoadMore={() =>
              void loadList(crumbs[crumbs.length - 1].fid, cursor, false, active)
            }
          />
        )}

        {logged && libView && (
          <CloudInlineLibraryView
            groups={libGroups}
            onExit={() => setLibView(false)}
            onPlayLib={playLib}
          />
        )}
      </div>
    </main>
  );
}
