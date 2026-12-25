/* [lc-1810/1811] 多云盘资源库面板：5 家网盘 + WebDAV 统一接入。
   · 登录：cloud_qr_start/poll（扫码）；WebDAV 走账号表单（连通性验证后落盘）。
   · 浏览：cloud_list / webdav_list 统一 cursor 分页。
   · 播放三档（LumiPlayer 播放决策对齐）：
     - 直链（默认）：Rust 续签代理 → mpv 拿稳定本地地址（过期自动换链，播放不中断）
     - 服务端转码：115/夸克/阿里（各家 m3u8，CDN 直连）
     - 本地转码：其余家 + 系统检测到 ffmpeg（-c copy remux HLS）
   · 改名：夸克/阿里/115/百度/123（行内编辑，✎ 按钮）。
   · 凭据只落本机（cloud115.json / direct-cloud-auth.json / webdav-accounts.json）。 */
import "../../styles/10-login.css";
import { useCallback, useEffect, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { ALLOW_JAVHUB } from "../../lib/storeEdition";
import { tmdbImg } from "../../lib/images";
import { useCloudQrLogin } from "../../hooks/useCloudQrLogin";
import {
  FileVideo as IcoVideoL,
  Folder as IcoFolderL,
  LogOut as IcoLogoutL,
  Pencil as IcoRenameL,
  Plus as IcoPlusL,
  RefreshCw as IcoRefreshL,
  Trash2 as IcoTrashL,
} from "@/components/icons";
import { PlayGlyph } from "../common/PlayGlyph";

type ProviderInfo = { id: string; label: string; logged: boolean; userName: string };

type Entry = {
  fileId: string;
  navId?: string;
  path?: string;
  name: string;
  isDir: boolean;
  size: number;
  kind: "dir" | "video" | "audio" | "other" | "sub";
};

type ListResp = { items: Entry[]; nextCursor: string; count?: number };
// [lc-1892] 网盘媒体库视图（cloud_library_items 的索引 + 元数据）
type CloudLibItem = {
  fileId: string;
  parent: string;
  name: string;
  size: number;
  kind: "movie" | "episode";
  title: string;
  epTitle: string;
  year: number;
  season: number;
  episode: number;
};
type CloudMeta = { tmdbId: number; mediaType: string; title: string; poster: string; year: number };
type LibResp = { provider: string; scannedAtMs: number; items: CloudLibItem[]; meta: Record<string, CloudMeta> };
type ScanResp = { ok: boolean; count: number; movies: number; episodes: number; jav: number; resumable: boolean };
type LibGroup = { key: string; title: string; year: number; meta?: CloudMeta; files: CloudLibItem[] };
type Crumb = { fid: string; name: string };
type WebdavAccount = { id: string; name: string; url: string; username: string };
/** [lc-2345] Emby / Jellyfin 媒体服务器账号（同一份后端实现，按 kind 区分） */
type MediaServerAccount = {
  id: string;
  kind: "emby" | "jellyfin";
  label: string;
  name: string;
  url: string;
  username: string;
  /** [lc-2345] 跳过 HTTPS 证书校验（自建服务器常用自签证书） */
  insecure?: boolean;
};
/** [lc-2345] 媒体服务器条目：比网盘多两个字段
    - itemType：Series/Season/Episode 要按类型走不同的子接口（剧集→季→集）
    - episodeLabel：S01E02（服务端 Name 常常只有「第 1 集」） */
type MediaEntry = Entry & { itemType?: string; episodeLabel?: string };

/** [lc-1811] 播放档能力矩阵（server=服务端转码；local=本地 ffmpeg）
    [lc-2230] 光鸭无服务端转码（只有签名直链），走直链/本地转码档 */
const SERVER_HLS = new Set(["115", "quark", "aliyun"]);
const RENAMEABLE = new Set(["115", "quark", "aliyun", "baidu", "123", "guangyapan"]);

const fmtSize = (n: number) => {
  if (!n) return "";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${u[i]}`;
};

/** [lc-2232] 百度 Cookie 手工登录（扫码链路上游固定回 310005，改走可验证路径）。
    做法：贴完整 Cookie → 后端调 xpan/nas?method=uinfo 验一次 → 通过才落盘。 */
function CookieLogin({ onSaved }: { onSaved: () => void }) {
  const [open, setOpen] = useState(false);
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState("");
  const [err, setErr] = useState("");

  const submit = async () => {
    if (busy || !text.trim()) return;
    setBusy(true);
    setErr("");
    setMsg("");
    try {
      const r = await invoke<{ ok: boolean; userName: string }>("cloud_login_cookie", {
        provider: "baidu",
        cookies: text,
      });
      setMsg(`登录成功：${r.userName}`);
      setText("");
      setOpen(false);
      onSaved();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  if (!open) {
    return (
      <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
        <button className="c115-mini" onClick={() => setOpen(true)} title="扫码失败时可用浏览器 Cookie 登录">
          改用 Cookie 登录
        </button>
        {msg && <span className="c115-dim">{msg}</span>}
      </div>
    );
  }

  return (
    <div className="c115-wdform" style={{ width: "100%" }}>
      <p className="hint" style={{ margin: 0 }}>
        打开 pan.baidu.com 并登录，按 F12 → Network → 任选一个请求 → 复制请求头里完整的 Cookie 值
      </p>
      <textarea
        className="set-input"
        style={{ minHeight: 76, resize: "vertical", fontFamily: "monospace", fontSize: 12 }}
        placeholder="BDUSS=xxxx; STOKEN=yyyy; ..."
        value={text}
        onChange={(e) => setText(e.target.value)}
        spellCheck={false}
      />
      <div className="c115-wdform-btns">
        <button className="c115-mini" disabled={busy || !text.trim()} onClick={() => void submit()}>
          {busy ? "校验中…" : "校验并保存"}
        </button>
        <button className="c115-mini" onClick={() => { setOpen(false); setErr(""); }}>
          取消
        </button>
      </div>
      {err && <p className="c115-err">{err}</p>}
    </div>
  );
}

export function CloudPanel({
  onBack,
  onOpenLibrary,
}: {
  onBack: () => void;
  /** [lc-2578] 打开「网盘媒体库」独立页。
   *  [lc-2597] **该独立页已下线**：网盘库现在由后端映射成飞牛库形状，直接走首页媒体库条
   *  → LibView → DetailView。本回调保留了签名（不删 API 面），但当前没有调用点传它；
   *  没传时退回本页内联的简易分组视图（仅作保底）。 */
  onOpenLibrary?: (provider: string, label: string) => void;
}) {
  const [providers, setProviders] = useState<ProviderInfo[]>([]);
  const [active, setActive] = useState("webdav"); // [lc-1983] 原生网盘登录入口移除，固定走 WebDAV
  const [crumbs, setCrumbs] = useState<Crumb[]>([{ fid: "", name: "根目录" }]);
  const [items, setItems] = useState<Entry[]>([]);
  const [cursor, setCursor] = useState("");
  const [loading, setLoading] = useState(false);
  const [err, setErr] = useState("");
  const [mode, setMode] = useState(""); // "" 直链(续签) | "server" | "local"
  const [ffmpegOk, setFfmpegOk] = useState<boolean | null>(null);
  // [lc-1811] 改名（行内编辑）
  const [renaming, setRenaming] = useState<{ id: string; value: string } | null>(null);
  // [lc-1811] WebDAV
  const [wdAccounts, setWdAccounts] = useState<WebdavAccount[]>([]);
  const [wdActive, setWdActive] = useState<string | null>(null);
  const [wdForm, setWdForm] = useState<{ name: string; url: string; user: string; pass: string } | null>(null);
  // [lc-2345] Emby / Jellyfin：active 用 "emby" / "jellyfin"，具体连哪个账号由 msActive 决定。
  // 两者共用同一份 UI 与后端，只是 kind 不同 —— 不复制两套表单。
  const [msAccounts, setMsAccounts] = useState<MediaServerAccount[]>([]);
  const [msActive, setMsActive] = useState<string | null>(null);
  const [msForm, setMsForm] = useState<{
    kind: "emby" | "jellyfin";
    name: string;
    url: string;
    user: string;
    pass: string;
    insecure: boolean;
  } | null>(null);
  // [lc-1890] 网盘媒体库：把当前目录加入媒体库并扫描（cloud_library）
  const [libNote, setLibNote] = useState("");
  const [libBusy, setLibBusy] = useState(false);
  // [lc-1892] 媒体库视图：按标题分组的索引 + TMDB 元数据海报
  const [libView, setLibView] = useState(false);
  const [libGroups, setLibGroups] = useState<LibGroup[] | null>(null);
  // [lc-1904] 扫描断点续扫；JAV 条目展示已移交侧边栏 JavHub 页（lc-1907）
  const [scanResumable, setScanResumable] = useState(false);
  /** [lc-2580] 已收藏入库的目录集合（key = `${provider}|${fid}`），给按钮画星 */
  const [favoritedFolders, setFavoritedFolders] = useState<Set<string>>(new Set());
  const alive = useRef(true);
  const cur = providers.find((p) => p.id === active);
  const isWebdav = active === "webdav";
  /** [lc-2345] 当前是不是 Emby / Jellyfin 面板（两者共用一套 UI） */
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
        const r = await invoke<ListResp>("cloud_list", { provider, fid: fid || null, cursor: cur_ || null });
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

  /* [lc-2345] Emby / Jellyfin ──────────────────────────────────────────────
     列目录有两种入口形状：
       · 刚连上账号 → media_server_views（列用户的媒体库）
       · 进目录     → media_server_list（ParentId + itemType）
     剧集是「两跳」结构（Series → Season → Episode），itemType 必须一路带着走，
     否则后端无法判断该用 /Shows/{id}/Seasons 还是通用的 Items?ParentId=。 */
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

  const loadMsList = useCallback(
    async (accountId: string, parentId: string, itemType: string) => {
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
    },
    [],
  );

  // [lc-1902] 扫码登录统一走 useCloudQrLogin（串行轮询 + 到点自动换码 + 有上限的重试）
  // [lc-1903] 确认后**不要立刻**取目录：上游发放凭据有几百毫秒~数秒延迟，刚确认就 list
  // 会拿到「未授权/签名不存在」之类的 Err，被渲染成登录失败（用户看到的「确认了却没反应」）。
  // 这里改成 3 次退避重试（0 / 600ms / 1200ms），仍失败才报一条明确文案。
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
          setErr(`已登录成功，但读取目录失败：${String(e)}（凭据可能还在生效中，重进「云盘接入」页可重试）`);
        }
      }
    }
  });
  /** 手动/自动开始扫码前先清掉上一次的列表错误，避免旧报错和新二维码同屏 */
  const startQr = useCallback(
    (provider: string) => {
      setErr("");
      void qrLogin.start(provider);
    },
    [qrLogin.start],
  );

  useEffect(() => {
    alive.current = true;
    // [lc-1983] 只加载 WebDAV 账号与 ffmpeg 探测，不自动拉起扫码
    // [lc-2230] 原生网盘入口恢复后：已登录的网盘优先于 WebDAV 直接展示，
    // 否则用户每次进来都要手动点一枚胶囊（WebDAV 默认态保留给没登录任何盘的情况）。
    refreshProviders()
      .then((list) => {
        if (!alive.current) return;
        const firstLogged = list.find((p) => p.logged);
        if (!firstLogged) return;
        // 不走 switchProvider：它的闭包里 providers 还是空数组（首帧），
        // 会把已登录的盘判成未登录又拉起扫码。这里直接落状态 + 拉目录。
        setActive(firstLogged.id);
        void loadList("", "", true, firstLogged.id);
      })
      .catch((e) => alive.current && setErr(String(e)));
    loadWdAccounts();
    loadMsAccounts();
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
    // [lc-2345] Emby / Jellyfin：切到该 tab 时优先连该类型上次/第一个账号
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
      // 面包屑上没存 itemType；回到库根用 views，其余按通用 Items 列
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
        await invoke("cloud_play", { provider: active, fileId: e.fileId, name: e.name, mode: mode || null });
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
      // [lc-2345] 断开 = 回到该类型的账号列表（不删配置），与 WebDAV 同语义
      setMsActive(null);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      return;
    }
    await invoke("cloud_logout", { provider: active }).catch(() => {});
    await refreshProviders();
    setItems([]);
    setCrumbs([{ fid: "", name: "根目录" }]);
    void startQr(active);
  };

  // 改名提交
  const submitRename = async (e: Entry) => {
    if (!renaming || !renaming.value.trim() || renaming.value === e.name) {
      setRenaming(null);
      return;
    }
    setErr("");
    try {
      await invoke("cloud_rename", { provider: active, fileId: e.fileId, newName: renaming.value.trim() });
      setItems((prev) => prev.map((it) => (it.fileId === e.fileId ? { ...it, name: renaming.value.trim() } : it)));
      setRenaming(null);
    } catch (ex) {
      setErr(String(ex));
    }
  };

  // WebDAV 账号操作
  const addWdAccount = async () => {
    if (!wdForm) return;
    setErr("");
    try {
      await invoke("webdav_account_add", { name: wdForm.name, url: wdForm.url, username: wdForm.user, password: wdForm.pass });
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
    if (wdActive === id) {
      setWdActive(list.length ? list[0].id : null);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      if (list.length) void loadWebdav(list[0].id, "", true);
    }
  };

  /* [lc-2345] Emby / Jellyfin 账号操作（与 WebDAV 同构：连接 / 添加 / 删除） */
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
      if (r?.id) {
        // 登录接口成功即代表凭据可用，直接进媒体库列表（省一次点击）
        await connectMsAccount(r.id);
      }
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const delMsAccount = async (id: string) => {
    await invoke("media_server_del", { id }).catch(() => {});
    const list = await loadMsAccounts();
    if (msActive === id) {
      const mine = list.filter((a) => a.kind === active);
      const pick = mine[0]?.id ?? null;
      setMsActive(pick);
      setItems([]);
      setCrumbs([{ fid: "", name: "根目录" }]);
      if (pick) void loadMsViews(pick);
    }
  };

  // [lc-1892] 拉取媒体库索引并按 (类型|标题) 分组；文件按 季/集 排序
  // [lc-2578] 优先走独立页 CloudLibraryView（有季集、搜索、刷新刮削）；
  // 没有回调时才退回本页内联的简易分组视图（只是保底，不再作为主路径）。
  const openLibView = useCallback(async () => {
    setErr("");
    if (onOpenLibrary) {
      // 用真实厂商名（`providers` 里带 label）；WebDAV 用账号名
      const label =
        providers.find((p) => p.id === active)?.label ||
        wdAccounts.find((a) => a.id === active)?.name ||
        active;
      onOpenLibrary(active, label);
      return;
    }
    try {
      const r = await invoke<LibResp>("cloud_library_items", { provider: active });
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
          a.kind === "episode" ? a.season - b.season || a.episode - b.episode : a.title.localeCompare(b.title),
        ),
      }));
      groups.sort((a, b) => a.title.localeCompare(b.title, "zh"));
      setLibGroups(groups);
      setLibView(true);
    } catch (e) {
      setErr(String(e));
    }
  }, [active, onOpenLibrary, providers, wdAccounts]);

  const playLib = async (f: CloudLibItem) => {
    setErr("");
    try {
      await invoke("cloud_play", { provider: active, fileId: f.fileId, name: f.name, mode: mode || null });
    } catch (ex) {
      setErr(String(ex));
    }
  };

  const pickWdAccount = (id: string) => {
    setWdActive(id);
    setCrumbs([{ fid: "", name: "根目录" }]);
    void loadWebdav(id, "", true);
  };

  // [lc-1890] 把当前所在目录加入媒体库并扫描（追加根，不覆盖已选根）
  // [lc-2580] 语义升级为「收藏即入库」：走 cloud_library_favorite_folder，
  //  一次调用完成「加根 + 扫描 + 增量刮削」；WebDAV 也放开了。
  const addRootAndScan = async () => {
    // 媒体服务器（lc-2345）没有 cloud_library 索引：它的媒体库由服务端提供，不参与我们扫描
    if (isMediaServer || libBusy) return;
    const last = crumbs[crumbs.length - 1];
    if (!last?.fid) {
      setErr("请先进入要收藏的目录（根目录不能直接收藏）");
      return;
    }
    // WebDAV 的 provider 用 `webdav:<账号id>`（cloud_source 按前缀分派）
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
          `已入库 ${scan.count} 项（电影 ${scan.movies} / 剧集文件 ${scan.episodes}）${scrapeNote}`
            + (ALLOW_JAVHUB && scan.jav > 0 ? `，JAV 识别 ${scan.jav} 条（侧边栏 JavHub 查看）` : "")
            + (scan.resumable ? "；没扫完，再点一次「继续扫描」接着跑" : ""),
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

  /** [lc-2580] 当前所在目录是否已收藏（按钮画 ★ 用）。
   *  WebDAV 的 provider 前缀与网盘不同，这里统一算 key。 */
  const curFolderFavorited = (() => {
    const last = crumbs[crumbs.length - 1];
    if (!last?.fid) return false;
    const providerId = isWebdav ? `webdav:${wdActive}` : active;
    return favoritedFolders.has(`${providerId}|${last.fid}`);
  })();

  /** [lc-2580] 载入已收藏目录（面板打开/切盘时刷新一次，给星标状态兜底） */
  useEffect(() => {
    if (isMediaServer) return;
    let mine = true;
    invoke<{ provider: string; fid: string; name: string }[]>("cloud_library_favorites")
      .then((rows) => {
        if (!mine) return;
        setFavoritedFolders(new Set(rows.map((r) => `${r.provider}|${r.fid}`)));
      })
      .catch(() => {
        /* 没收藏过 / 读取失败都不影响浏览 */
      });
    return () => {
      mine = false;
    };
  }, [isMediaServer, active]);

  // [lc-2345] 媒体服务器不参与我们的转码档：取流是 static=true 原样发文件，
  // 服务端转码要走它们的 /Videos/{id}/master.m3u8，本版不做（如实不显示该档）。
  const showServerHls = !isWebdav && !isMediaServer && SERVER_HLS.has(active);
  const showLocalHls = !showServerHls && !isMediaServer && ffmpegOk === true && active !== "115";

  /* 返回首页：整页交叉淡入淡出（与 JavHub 同款；系统减动效时直接切） */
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
      {/* 头部与库页同构：圆形返回 + 标题 */}
      <div className="page-head">
        <button className="back" title="返回" onClick={handleBack}>‹</button>
        <h3 className="c115-title">云盘接入</h3>
      </div>

      {/* [lc-1985] 导航胶囊对齐应用标准（libf-bar/libf-open）
          [lc-2230] 恢复原生网盘入口：lc-1983 曾整体移除，但网盘能力一直在（且刚修好取链），
          只剩 WebDAV 会让用户点不到。每个盘一枚胶囊，圆点表示登录态。 */}
      <div className="libf-bar">
        <button type="button" className={`libf-open${wdActive && isWebdav ? " on" : ""}`} onClick={() => switchProvider("webdav")}>
          WebDAV
          <span className={`c115-dot${wdActive ? " ok" : ""}`} title={wdActive ? "已连接" : "未连接"} />
        </button>
        {/* [lc-2345] Emby / Jellyfin：与 WebDAV 并列的两种「直连型」来源。
            它们不是网盘，所以不参与扫码/续签/转码那套逻辑，走自己的账号+浏览链路。 */}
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
              <span className={`c115-dot${mine.length > 0 ? " ok" : ""}`} title={mine.length > 0 ? "已配置" : "未配置"} />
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

      <div className="c115-view" key={isWebdav ? `wd-${wdActive}` : isMediaServer ? `${active}-${msActive}` : active}>

      {/* 工具行：用户/退出（左）+ 播放档（右） */}
      {logged && (
        <div className="c115-bar">
          {!isWebdav && !isMediaServer && cur && (
            <>
              <span className="c115-user">{cur.userName ? `已登录：${cur.userName}` : "已登录"}</span>
              <button className="c115-mini" onClick={logout} title="退出登录（清除本机凭据）">
                <IcoLogoutL size={13} strokeWidth={2} /> 退出
              </button>
            </>
          )}
          {/* [lc-2345] 媒体服务器：显示当前账号名（用户要能确认连的是哪台机器） */}
          {isMediaServer && msActive && (
            <>
              <span className="c115-user">
                {(() => {
                  const a = msAccounts.find((x) => x.id === msActive);
                  return a ? `${a.label} · ${a.name}` : "已连接";
                })()}
              </span>
              <button className="c115-mini" onClick={logout} title="断开当前账号（不删除配置）">
                <IcoLogoutL size={13} strokeWidth={2} /> 断开
              </button>
            </>
          )}
          {isWebdav && wdActive && (
            <button className="c115-mini" onClick={logout} title="断开当前账号（不删除配置）">
              <IcoLogoutL size={13} strokeWidth={2} /> 断开
            </button>
          )}
          {/* [lc-1811] 播放三档：直链(续签) / 服务端转码 / 本地转码 */}
          {(showServerHls || showLocalHls) && (
            <div className="c115-mode" title="直链走本地续签代理（链接过期自动换新，播放不中断）；转码档用于编码不兼容或非会员限速">
              <button type="button" className={`c115-seg${mode === "" ? " on" : ""}`} onClick={() => setMode("")}>
                直链·自动续签
              </button>
              {showServerHls && (
                <button type="button" className={`c115-seg${mode === "server" ? " on" : ""}`} onClick={() => setMode("server")}>
                  服务端转码
                </button>
              )}
              {showLocalHls && (
                <button type="button" className={`c115-seg${mode === "local" ? " on" : ""}`} onClick={() => setMode("local")}>
                  本地转码
                </button>
              )}
            </div>
          )}
          {/* [lc-1890] 网盘媒体库：当前目录加入媒体库并扫描（识别标题/季集，为刮削与详情页打底）
              [lc-2345] 媒体服务器不参与：它自己的媒体库结构（库/剧/季/集）已经由服务端提供，
              再走一遍我们的扫描+刮削只会做出第二份索引，与 Emby 数据打架。
              [lc-2580] WebDAV 也放开了（走 cloud_source 统一入口）；按钮文案改成「收藏此目录」，
              语义对齐「收藏 = 入库」（用户不再需要理解「加入媒体库」和「收藏」是两件事）。 */}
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
              {libBusy ? "扫描中…" : scanResumable ? "继续扫描" : curFolderFavorited ? "★ 已收藏" : "☆ 收藏并入库"}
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
          {/* [lc-2578] WebDAV 也能入库了（走 cloud_source 统一入口），
              单独给一个媒体库入口 —— 以前这里被 `!isWebdav` 挡掉，用户扫完也不知道去哪看。 */}
          {isWebdav && !isMediaServer && (
            <button
              className="c115-mini"
              title="按标题浏览已入库的影片（带 TMDB 海报、季集结构）"
              onClick={() => (libView ? setLibView(false) : void openLibView())}
            >
              {libView ? "文件浏览" : "媒体库"}
            </button>
          )}
        </div>
      )}
      {libNote && <p className="c115-dim" style={{ margin: "4px 0 0" }}>{libNote}</p>}

      {err && <p className="c115-err">{err}</p>}

      {/* WebDAV：账号管理（未连接时） */}
      {isWebdav && !wdActive && (
        <div className="c115-login">
          <div className="c115-wdlist">
            {wdAccounts.map((a) => (
              <div key={a.id} className="c115-wdrow">
                <button type="button" className="c115-wdpick" onClick={() => pickWdAccount(a.id)}>
                  <span className="c115-wdname">{a.name}</span>
                  <span className="c115-wdurl">{a.url}</span>
                </button>
                <button className="c115-mini danger" title="删除账号" onClick={() => void delWdAccount(a.id)}>
                  <IcoTrashL size={13} strokeWidth={2} />
                </button>
              </div>
            ))}
            {wdAccounts.length === 0 && (
              <>
                <p className="c115-login-title">还没有 WebDAV 账号</p>
                <p className="hint">支持 NAS / OpenList(alist) / 坚果云等任意 WebDAV 服务</p>
              </>
            )}
          </div>
          {wdForm ? (
            <div className="c115-wdform">
              <input placeholder="名称（如：家里 NAS）" value={wdForm.name} onChange={(e) => setWdForm({ ...wdForm, name: e.target.value })} />
              <input placeholder="地址 https://dav.example.com/dav" value={wdForm.url} onChange={(e) => setWdForm({ ...wdForm, url: e.target.value })} />
              <input placeholder="账号" value={wdForm.user} onChange={(e) => setWdForm({ ...wdForm, user: e.target.value })} />
              <input placeholder="密码" type="password" value={wdForm.pass} onChange={(e) => setWdForm({ ...wdForm, pass: e.target.value })} />
              <div className="c115-wdform-btns">
                <button className="c115-mini" onClick={addWdAccount}>验证并保存</button>
                <button className="c115-mini" onClick={() => setWdForm({ name: "OpenList", url: "http://127.0.0.1:5244/dav", user: wdForm.user, pass: wdForm.pass })}>
                  OpenList 预设
                </button>
                <button className="c115-mini" onClick={() => setWdForm(null)}>取消</button>
              </div>
              <p className="c115-dim">OpenList / alist：地址填 <code>http://主机:5244/dav</code>，账号密码为 OpenList 的 WebDAV 凭据。</p>
            </div>
          ) : (
            <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
              <button className="c115-mini" onClick={() => setWdForm({ name: "", url: "", user: "", pass: "" })}>
                <IcoPlusL size={13} strokeWidth={2} /> 添加 WebDAV 账号
              </button>
              <button className="c115-mini" onClick={() => setWdForm({ name: "OpenList", url: "http://127.0.0.1:5244/dav", user: "", pass: "" })}>
                OpenList 预设
              </button>
            </div>
          )}
          <p className="c115-dim">密码用本机 AES-256-GCM 加密存储（enc:v1），不会上传到任何服务器。</p>
        </div>
      )}

      {/* [lc-2345] Emby / Jellyfin：账号管理（未连接时）。
          与 WebDAV 同一套交互（账号列表 → 表单 → 验证并保存），但登录必须真的
          打一次 /Users/AuthenticateByName —— 这两个服务的密码不是用来拼 Basic Auth 的，
          拿不到 AccessToken 就什么都做不了，所以「保存 = 已经验证过」。 */}
      {isMediaServer && !msActive && (
        <div className="c115-login">
          <div className="c115-wdlist">
            {msAccounts
              .filter((a) => a.kind === active)
              .map((a) => (
                <div key={a.id} className="c115-wdrow">
                  <button type="button" className="c115-wdpick" onClick={() => void connectMsAccount(a.id)}>
                    <span className="c115-wdname">{a.name}</span>
                    <span className="c115-wdurl">
                      {a.url} · {a.username}
                    </span>
                  </button>
                  <button className="c115-mini danger" title="删除账号" onClick={() => void delMsAccount(a.id)}>
                    <IcoTrashL size={13} strokeWidth={2} />
                  </button>
                </div>
              ))}
            {msAccounts.filter((a) => a.kind === active).length === 0 && (
              <>
                <p className="c115-login-title">还没有{active === "emby" ? " Emby " : " Jellyfin "}账号</p>
                <p className="hint">
                  填服务器地址（如 <code>http://192.168.1.10:8096</code>）与账号密码，验证通过后即可浏览媒体库
                </p>
              </>
            )}
          </div>
          {msForm && msForm.kind === active ? (
            <div className="c115-wdform">
              <input
                placeholder="名称（如：家里 Emby，可留空）"
                value={msForm.name}
                onChange={(e) => setMsForm({ ...msForm, name: e.target.value })}
              />
              <input
                placeholder={active === "emby" ? "地址 http://主机:8096" : "地址 http://主机:8096/jellyfin 视部署而定"}
                value={msForm.url}
                onChange={(e) => setMsForm({ ...msForm, url: e.target.value })}
              />
              <input
                placeholder="用户名"
                value={msForm.user}
                onChange={(e) => setMsForm({ ...msForm, user: e.target.value })}
              />
              <input
                placeholder="密码"
                type="password"
                value={msForm.pass}
                onChange={(e) => setMsForm({ ...msForm, pass: e.target.value })}
              />
              {/* [lc-2345] 自签证书：API 侧一直宽容，但取流是 mpv 直连，
                  它会校验证书。不给这个开关就是「能登录能浏览、点播放报错」。 */}
              <label className="c115-dim" style={{ display: "flex", alignItems: "center", gap: 6 }}>
                <input
                  type="checkbox"
                  checked={msForm.insecure}
                  onChange={(e) => setMsForm({ ...msForm, insecure: e.target.checked })}
                />
                跳过 HTTPS 证书校验（自签证书 / 内网部署勾选）
              </label>
              <div className="c115-wdform-btns">
                <button className="c115-mini" onClick={() => void addMsAccount()}>
                  登录并保存
                </button>
                <button className="c115-mini" onClick={() => setMsForm(null)}>
                  取消
                </button>
              </div>
              <p className="c115-dim">
                地址不带尾斜杠；自签 HTTPS 证书也可用。登录会真实请求一次服务器，失败会直接显示原因。
              </p>
            </div>
          ) : (
            <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
              <button
                className="c115-mini"
                onClick={() =>
                  setMsForm({
                    kind: active === "jellyfin" ? "jellyfin" : "emby",
                    name: "",
                    url: "",
                    user: "",
                    pass: "",
                    insecure: false,
                  })
                }
              >
                <IcoPlusL size={13} strokeWidth={2} /> 添加{active === "emby" ? " Emby " : " Jellyfin "}账号
              </button>
            </div>
          )}
          <p className="c115-dim">密码与 AccessToken 用本机 AES-256-GCM 加密存储（enc:v1），不会上传到任何服务器。</p>
        </div>
      )}

      {/* 扫码登录（网盘厂商） */}
      {providers.length > 0 && !isWebdav && !isMediaServer && !logged && (
        <div className="c115-login">
          {qrLogin.image ? (
            <>
              <div className="c115-qrwrap">
                <img className="c115-qr" src={qrLogin.image} alt="登录二维码" />
              </div>
              <p className={`c115-qrmsg${qrLogin.phase === "error" ? " err" : ""}`}>
                {qrLogin.message}
                {qrLogin.phase !== "success" && qrLogin.secondsLeft > 0 ? ` · ${qrLogin.secondsLeft}s 后自动刷新` : ""}
              </p>
            </>
          ) : (
            <div className="c115-qrwrap">
              <div className="c115-qr" aria-hidden="true" />
            </div>
          )}
          {!qrLogin.image && qrLogin.message && (
            <p className={`c115-qrmsg${qrLogin.phase === "error" ? " err" : ""}`}>{qrLogin.message}</p>
          )}
          <button className="c115-mini" onClick={() => void startQr(active)} disabled={qrLogin.phase === "loading"}>
            <IcoRefreshL size={13} strokeWidth={2} /> 刷新二维码
          </button>
          {/* [lc-2232] 百度扫码在上游侧固定回通用失败码 310005（空 v/假 v/真 v 同码），
              无法据此定位；成熟工具（BaiduPCS-Go/Py）都只做 Cookie 导入。这里给可验证的路径：
              贴 Cookie → 后端调 uinfo 验一次 → 通过才落盘。 */}
          {active === "baidu" && (
            <CookieLogin onSaved={() => void refreshProviders()} />
          )}
          <p className="c115-dim">
            登录凭据只保存在本机（{active === "115" ? "cloud115.json" : "direct-cloud-auth.json"}），不会上传到任何服务器。
          </p>
        </div>
      )}

      {logged && !libView && (
        <>
          <div className="c115-crumbs">
            {crumbs.map((c, i) => (
              <span key={`${c.fid}-${i}`} className="c115-crumb">
                {i > 0 && <span className="c115-sep">/</span>}
                <button type="button" onClick={() => jumpCrumb(i)}>
                  {c.name}
                </button>
              </span>
            ))}
          </div>
          <div className="c115-grid">
            {items.map((e) => (
              <div
                key={`${e.fileId}-${e.name}`}
                className={`c115-item${e.isDir ? " dir" : ""}`}
                onClick={() => (e.isDir ? openDir(e) : undefined)}
              >
                <span className={`c115-ico ${e.kind}`}>
                  {e.isDir ? <IcoFolderL size={15} strokeWidth={1.8} /> : <IcoVideoL size={15} strokeWidth={1.8} />}
                </span>
                {/* 改名态：行内编辑；WebDAV 不支持改名（协议侧无 rename 证据） */}
                {renaming?.id === e.fileId ? (
                  <input
                    className="c115-rename"
                    autoFocus
                    value={renaming.value}
                    onClick={(ev) => ev.stopPropagation()}
                    onChange={(ev) => setRenaming({ id: e.fileId, value: ev.target.value })}
                    onKeyDown={(ev) => {
                      if (ev.key === "Enter") void submitRename(e);
                      if (ev.key === "Escape") setRenaming(null);
                    }}
                    onBlur={() => void submitRename(e)}
                  />
                ) : (
                  <span className="c115-name" title={e.name}>
                    {e.name}
                  </span>
                )}
                <span className="c115-size">{fmtSize(e.size)}</span>
                {!isWebdav && RENAMEABLE.has(active) && !e.isDir && renaming?.id !== e.fileId && (
                  <button
                    className="c115-play ghost"
                    title="重命名"
                    onClick={(ev) => {
                      ev.stopPropagation();
                      setRenaming({ id: e.fileId, value: e.name });
                    }}
                  >
                    <IcoRenameL size={12} strokeWidth={2} />
                  </button>
                )}
                {!e.isDir && e.kind !== "other" && e.kind !== "sub" && (
                  <button
                    className="c115-play pl-circle pl-xs on-surface"
                    title={mode === "server" ? "服务端转码播放" : mode === "local" ? "本地 ffmpeg 转码播放" : "直链播放（过期自动续链）"}
                    onClick={(ev) => {
                      ev.stopPropagation();
                      void play(e);
                    }}
                  >
                    <PlayGlyph size={11} />
                  </button>
                )}
              </div>
            ))}
          </div>
          {loading && <div className="c115-loading">加载中…</div>}
          {!loading && items.length === 0 && (
            <div className="c115-empty">
              <IcoFolderL size={34} strokeWidth={1.4} />
              <p>空目录（或没有可播放的媒体文件）</p>
            </div>
          )}
          {cursor && !loading && !isWebdav && !isMediaServer && (
            <button className="c115-more" onClick={() => loadList(crumbs[crumbs.length - 1].fid, cursor, false, active)}>
              加载更多
            </button>
          )}
        </>
      )}
      {/* [lc-1892] 媒体库视图：按标题分组的索引卡片（TMDB 海报/年份/集数），点击播第一集。
          番号命中的文件不在这里 —— 扫描时已分流到侧边栏 JavHub 页（lc-1907）。 */}
      {logged && !isWebdav && libView && (
        <>
          <div className="c115-crumbs">
            <span className="c115-crumb">
              <button type="button" onClick={() => setLibView(false)}>‹ 返回文件浏览</button>
            </span>
            <span className="c115-crumb">媒体库 · {libGroups?.length ?? 0} 部</span>
          </div>
          <div className="c115-grid">
            {(libGroups || []).map((g) => (
              <div key={g.key} className="c115-item" onClick={() => g.files[0] && void playLib(g.files[0])}>
                {g.meta?.poster ? (
                  <img className="c115-libposter" src={tmdbImg(g.meta.poster, "w185")} alt="" loading="lazy" />
                ) : (
                  <span className={`c115-ico ${g.files[0]?.kind === "episode" ? "video" : "other"}`}>
                    <IcoVideoL size={15} strokeWidth={1.8} />
                  </span>
                )}
                <span className="c115-name" title={g.title}>
                  {g.title}
                  {g.year ? ` (${g.year})` : ""}
                </span>
                <span className="c115-size">
                  {g.files[0]?.kind === "episode" ? `S${g.files[0].season || 1} · ${g.files.length} 集` : "电影"}
                </span>
                <button
                  className="c115-play pl-circle pl-xs on-surface"
                  title="播放（直链自动续签）"
                  onClick={(ev) => {
                    ev.stopPropagation();
                    if (g.files[0]) void playLib(g.files[0]);
                  }}
                >
                  <PlayGlyph size={11} />
                </button>
              </div>
            ))}
          </div>
          {libGroups && libGroups.length === 0 && (
            <div className="c115-empty">
              <IcoFolderL size={34} strokeWidth={1.4} />
              <p>还没有入库 —— 进到媒体目录点「加入媒体库」扫描</p>
            </div>
          )}
        </>
      )}
      </div>
    </main>
  );
}
