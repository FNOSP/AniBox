import "../../../styles/28-webrs.css";
import { useCallback, useEffect, useMemo, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Check as IcoCheck,
  Download as IcoDownload,
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
  Zap as IcoZap,
} from "@/components/icons";
import { AppSettings } from "../../../types";
import { TvboxImport } from "../../webrs/TvboxImport";
import {
  MaccmsCatItem,
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  WebrsCatalogItem,
  WebrsGroup,
  WebrsRuleInfo,
  WebrsUpdateItem,
} from "../../webrs/WebrsPanel";
import { SoraniAuthModal, notifySoraniAuthChanged } from "../../webrs/SoraniAuthModal";

type SubGroup = "maccms" | "kazumi";
type TestStatus = { status: string; count: number; error: string };

function readEnabledKey(key: string): string[] | null {
  try {
    const raw = localStorage.getItem(key);
    if (raw == null) return null;
    const v = JSON.parse(raw);
    return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
  } catch {
    return null;
  }
}

function modeBadge(mode?: string): string {
  switch (mode) {
    case "api":
      return "API";
    case "tvbox-xml":
      return "XML";
    case "tvbox-t4":
      return "T4";
    case "tvbox-drpy":
      return "JS";
    default:
      return "";
  }
}

export function WebrsSourcesSection({
  settings,
  busy,
  onSettings,
}: {
  settings: AppSettings;
  busy: boolean;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const [group, setGroup] = useState<SubGroup>("maccms");
  const [srcs, setSrcs] = useState<WebrsRuleInfo[]>([]);
  const [loading, setLoading] = useState(true);
  const [enMac, setEnMac] = useState<string[] | null>(() => readEnabledKey(WEBRS_MACCMS_KEY));
  const [enKaz, setEnKaz] = useState<string[] | null>(() => readEnabledKey(WEBRS_ENABLED_KEY));
  const [tests, setTests] = useState<Record<string, TestStatus>>({});
  const [testing, setTesting] = useState(false);
  const [note, setNote] = useState("");
  const [err, setErr] = useState("");

  // 折叠表单状态
  const [drawer, setDrawer] = useState<"none" | "tvbox" | "addMac" | "addRule" | "catalog">("none");
  const [macName, setMacName] = useState("");
  const [macApi, setMacApi] = useState("");
  const [macReferer, setMacReferer] = useState("");
  const [macBusy, setMacBusy] = useState(false);
  const [ruleText, setRuleText] = useState("");
  const [ruleBusy, setRuleBusy] = useState(false);
  const [confirmDel, setConfirmDel] = useState<string | null>(null);

  // 在线目录
  const [mcat, setMcat] = useState<MaccmsCatItem[] | null>(null);
  const [mcatBusy, setMcatBusy] = useState(false);
  const [mcatRowBusy, setMcatRowBusy] = useState("");
  const [kcat, setKcat] = useState<WebrsCatalogItem[] | null>(null);
  const [kUpdates, setKUpdates] = useState<WebrsUpdateItem[]>([]);
  const [kcatBusy, setKcatBusy] = useState(false);
  const [kRowBusy, setKRowBusy] = useState<Record<string, "install" | "update">>({});
  const [catNote, setCatNote] = useState("");
  const [soraniAcct, setSoraniAcct] = useState<{ loggedIn: boolean; name: string; email: string } | null>(null);
  const [soraniAuthOpen, setSoraniAuthOpen] = useState(false);

  const loadSoraniAcct = useCallback(async () => {
    try {
      const r = await invoke<{ loggedIn?: boolean; name?: string; email?: string }>(
        "sorani_account_status",
      );
      setSoraniAcct({
        loggedIn: !!r?.loggedIn,
        name: r?.name ?? "",
        email: r?.email ?? "",
      });
    } catch {
      setSoraniAcct({ loggedIn: false, name: "", email: "" });
    }
  }, []);

  useEffect(() => {
    void loadSoraniAcct();
    const onChanged = () => void loadSoraniAcct();
    window.addEventListener("anibox:sorani-auth-changed", onChanged);
    return () => window.removeEventListener("anibox:sorani-auth-changed", onChanged);
  }, [loadSoraniAcct]);

  const logoutSorani = async () => {
    try {
      await invoke("sorani_logout");
      setSoraniAcct({ loggedIn: false, name: "", email: "" });
      notifySoraniAuthChanged();
      setNote("已退出青空账号");
    } catch (e) {
      setErr(String(e));
    }
  };

  const notifyWebrs = () => window.dispatchEvent(new Event("anibox:webrs-changed"));

  const refreshRules = useCallback(async () => {
    setLoading(true);
    try {
      const r = await invoke<WebrsRuleInfo[]>("webrs_rules");
      setSrcs(r);
      setErr("");
    } catch (e) {
      setErr(String(e));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refreshRules();
  }, [refreshRules]);

  const macSrcs = useMemo(() => srcs.filter((r) => (r.kind ?? "kazumi") === "maccms"), [srcs]);
  const kazSrcs = useMemo(() => srcs.filter((r) => (r.kind ?? "kazumi") !== "maccms"), [srcs]);
  const viewSrcs = group === "maccms" ? macSrcs : kazSrcs;

  const isEnabled = useCallback(
    (r: WebrsRuleInfo) => {
      const isMac = (r.kind ?? "kazumi") === "maccms";
      const list = isMac ? enMac : enKaz;
      return list == null || list.includes(r.name);
    },
    [enMac, enKaz],
  );

  const writeEnabled = (isMac: boolean, next: string[]) => {
    if (isMac) setEnMac(next);
    else setEnKaz(next);
    localStorage.setItem(isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY, JSON.stringify(next));
    notifyWebrs();
  };

  const toggleSource = (r: WebrsRuleInfo) => {
    const isMac = (r.kind ?? "kazumi") === "maccms";
    const pool = isMac ? macSrcs : kazSrcs;
    const cur = (isMac ? enMac : enKaz) ?? pool.map((x) => x.name);
    const next = cur.includes(r.name) ? cur.filter((x) => x !== r.name) : [...cur, r.name];
    writeEnabled(isMac, next);
  };

  const setAll = (on: boolean) => {
    const isMac = group === "maccms";
    writeEnabled(isMac, on ? viewSrcs.map((x) => x.name) : []);
  };

  const enabledCount = useMemo(() => viewSrcs.filter(isEnabled).length, [viewSrcs, isEnabled]);

  const testAll = async () => {
    if (testing || viewSrcs.length === 0) return;
    setTesting(true);
    setErr("");
    setNote("");
    const init: Record<string, TestStatus> = {};
    for (const r of viewSrcs) init[r.name] = { status: "loading", count: 0, error: "" };
    setTests((prev) => ({ ...prev, ...init }));
    try {
      const res = await invoke<WebrsGroup[]>("webrs_search_multi", {
        keyword: group === "maccms" ? "三体" : "少女",
        rules: viewSrcs.map((x) => x.name),
      });
      const next: Record<string, TestStatus> = {};
      for (const g of res) next[g.name] = { status: g.status, count: g.items.length, error: g.error };
      setTests((prev) => ({ ...prev, ...next }));
    } catch (e) {
      setErr(String(e));
    } finally {
      setTesting(false);
    }
  };

  const addMacSource = async () => {
    const name = macName.trim();
    const api = macApi.trim();
    if (!name || !api) {
      setErr("请填写源名称与采集接口地址");
      return;
    }
    let base = "";
    try {
      const u = new URL(api);
      if (u.protocol !== "http:" && u.protocol !== "https:") throw new Error();
      base = u.origin;
    } catch {
      setErr("采集接口必须是有效的 http 或 https 地址");
      return;
    }
    const rule = {
      name,
      version: "1.0.0",
      baseURL: base,
      referer: macReferer.trim(),
      searchMode: "api",
      searchApiConfig: {
        request: { method: "GET", url: api, query: { ac: "videolist", wd: "@keyword" } },
        listPath: "$.list[*]",
        namePath: "$.vod_name",
        sourcePath: "$.vod_id",
      },
      chapterMode: "api",
      chapterApiConfig: {
        request: { method: "GET", url: api, query: { ac: "detail", ids: "@source" } },
        format: "delimited",
        roadNamesPath: "$.list[*].vod_play_from",
        roadEpisodesPath: "$.list[*].vod_play_url",
      },
    };
    setMacBusy(true);
    setErr("");
    try {
      await invoke<string>("webrs_add_rule", { jsonText: JSON.stringify(rule, null, 2) });
      setMacName("");
      setMacApi("");
      setMacReferer("");
      setDrawer("none");
      await refreshRules();
      notifyWebrs();
      setNote(`已添加采集源「${name}」`);
    } catch (e) {
      setErr(String(e));
    } finally {
      setMacBusy(false);
    }
  };

  const addKazumiRule = async () => {
    const raw = ruleText.trim();
    if (!raw) return;
    setRuleBusy(true);
    setErr("");
    try {
      const added = await invoke<string>("webrs_add_rule", { jsonText: raw });
      setRuleText("");
      setDrawer("none");
      await refreshRules();
      notifyWebrs();
      setNote(`已导入规则「${added}」`);
    } catch (e) {
      setErr(String(e));
    } finally {
      setRuleBusy(false);
    }
  };

  const removeRule = async (r: WebrsRuleInfo) => {
    setConfirmDel(null);
    setErr("");
    try {
      await invoke("webrs_remove_rule", { ruleName: r.name });
      await refreshRules();
      const isMac = (r.kind ?? "kazumi") === "maccms";
      const cur = isMac ? enMac : enKaz;
      if (cur != null) writeEnabled(isMac, cur.filter((x) => x !== r.name));
      else notifyWebrs();
      setNote(`已删除「${r.name}」`);
    } catch (e) {
      setErr(String(e));
    }
  };

  const loadMacCatalog = async (force: boolean) => {
    if (mcatBusy) return;
    setMcatBusy(true);
    setCatNote("");
    try {
      const c = await invoke<{ items: MaccmsCatItem[] }>("webrs_maccms_catalog", { force });
      const items = c.items ?? [];
      setMcat(items);
      const up = items.filter((x) => x.updatable).length;
      setCatNote(`共 ${items.length} 个在线采集源，${up} 个可更新`);
    } catch (e) {
      setCatNote(String(e));
    } finally {
      setMcatBusy(false);
    }
  };

  const installMacCatalog = async (name: string) => {
    if (mcatRowBusy) return;
    setMcatRowBusy(name);
    try {
      await invoke("webrs_maccms_install", { name });
      await refreshRules();
      notifyWebrs();
      await loadMacCatalog(true);
    } catch (e) {
      setCatNote(String(e));
    } finally {
      setMcatRowBusy("");
    }
  };

  const loadKazCatalog = async (force: boolean) => {
    if (kcatBusy) return;
    setKcatBusy(true);
    setCatNote("");
    try {
      const c = await invoke<{ items: WebrsCatalogItem[] }>("webrs_catalog", { force });
      const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
      setKcat(c.items ?? []);
      setKUpdates(u.items ?? []);
      setCatNote(`共 ${c.items?.length ?? 0} 条规则，${u.items?.length ?? 0} 条可更新`);
    } catch (e) {
      setCatNote(String(e));
    } finally {
      setKcatBusy(false);
    }
  };

  const installOrUpdateKaz = async (name: string, action: "install" | "update") => {
    setKRowBusy((m) => ({ ...m, [name]: action }));
    try {
      await invoke(action === "install" ? "webrs_install_rule" : "webrs_update_rule", { name });
      await refreshRules();
      notifyWebrs();
      const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
      setKUpdates(u.items ?? []);
    } catch (e) {
      setCatNote(String(e));
    } finally {
      setKRowBusy((m) => {
        const next = { ...m };
        delete next[name];
        return next;
      });
    }
  };

  const updateAllKaz = async () => {
    if (kcatBusy || kUpdates.length === 0) return;
    setKcatBusy(true);
    let ok = 0;
    for (const u of kUpdates) {
      setKRowBusy((m) => ({ ...m, [u.name]: "update" }));
      try {
        await invoke("webrs_update_rule", { name: u.name });
        ok++;
      } catch {
        /* 跳过单条失败 */
      } finally {
        setKRowBusy((m) => {
          const next = { ...m };
          delete next[u.name];
          return next;
        });
      }
    }
    await refreshRules();
    notifyWebrs();
    try {
      const rem = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
      setKUpdates(rem.items ?? []);
    } catch {
      /* 忽略 */
    }
    setCatNote(`已更新 ${ok} 条规则`);
    setKcatBusy(false);
  };

  const localVerMap = useMemo(() => {
    const m: Record<string, string> = {};
    for (const r of srcs) if (r.version) m[r.name.toLowerCase()] = r.version;
    return m;
  }, [srcs]);

  const updateMap = useMemo(() => {
    const m: Record<string, WebrsUpdateItem> = {};
    for (const u of kUpdates) m[u.name.toLowerCase()] = u;
    return m;
  }, [kUpdates]);

  const toggleDrawer = (target: typeof drawer) => {
    const next = drawer === target ? "none" : target;
    setDrawer(next);
    setErr("");
    if (next === "catalog") {
      if (group === "maccms" && !mcat) void loadMacCatalog(false);
      if (group === "kazumi" && !kcat) void loadKazCatalog(false);
    }
  };

  return (
    <div className="src-stack">
      <div className="set-group">
        <div className="set-row">
          <div>
            <span className="set-k">在线资源搜索</span>
            <div className="set-desc">开启后，无片源的剧集与番剧详情页将显示在线搜索面板</div>
          </div>
          <button
            type="button"
            className={`set-sw${settings.webrsPanelEnabled ? " on" : ""}`}
            aria-pressed={!!settings.webrsPanelEnabled}
            aria-label="在线资源搜索"
            disabled={busy}
            onClick={() => onSettings({ webrsPanelEnabled: !settings.webrsPanelEnabled })}
          />
        </div>
      </div>

      {/* 源分类切换 + 快捷操作 */}
      <div className="src-bar">
        <div className="src-pills" role="tablist" aria-label="点播源分组">
          <button
            type="button"
            role="tab"
            aria-selected={group === "maccms"}
            className={`src-pill${group === "maccms" ? " on" : ""}`}
            onClick={() => {
              setGroup("maccms");
              setDrawer("none");
              setCatNote("");
            }}
          >
            影视采集源
            <span className="src-pill-n">{macSrcs.length}</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={group === "kazumi"}
            className={`src-pill${group === "kazumi" ? " on" : ""}`}
            onClick={() => {
              setGroup("kazumi");
              setDrawer("none");
              setCatNote("");
            }}
          >
            番剧规则源
            <span className="src-pill-n">{kazSrcs.length}</span>
          </button>
        </div>

        <div className="src-tools">
          <button
            type="button"
            className="set-btn"
            disabled={testing || viewSrcs.length === 0}
            onClick={() => void testAll()}
          >
            <IcoZap size={13} strokeWidth={2} />
            {testing ? "测试中…" : "测试全部"}
          </button>
          {group === "maccms" ? (
            <>
              <button
                type="button"
                className={`set-btn${drawer === "tvbox" ? " primary" : ""}`}
                onClick={() => toggleDrawer("tvbox")}
              >
                <IcoDownload size={13} strokeWidth={2} />
                TVBox 导入
              </button>
              <button
                type="button"
                className={`set-btn${drawer === "addMac" ? " primary" : ""}`}
                onClick={() => toggleDrawer("addMac")}
              >
                <IcoPlus size={13} strokeWidth={2} />
                添加采集源
              </button>
            </>
          ) : (
            <button
              type="button"
              className={`set-btn${drawer === "addRule" ? " primary" : ""}`}
              onClick={() => toggleDrawer("addRule")}
            >
              <IcoPlus size={13} strokeWidth={2} />
              导入规则
            </button>
          )}
          <button
            type="button"
            className={`set-btn${drawer === "catalog" ? " primary" : ""}`}
            onClick={() => toggleDrawer("catalog")}
          >
            <IcoRefresh size={13} strokeWidth={2} />
            在线目录
          </button>
        </div>
      </div>

      {/* 按需展开的抽屉面板 */}
      {drawer === "tvbox" && (
        <div className="set-group src-drawer">
          <TvboxImport
            onImported={async () => {
              await refreshRules();
              notifyWebrs();
              window.dispatchEvent(new Event("anibox:iptv-changed"));
              setNote("TVBox 源已导入");
            }}
          />
        </div>
      )}

      {drawer === "addMac" && (
        <div className="set-group src-drawer">
          <div className="src-form-grid">
            <input
              className="set-input"
              placeholder="源名称"
              value={macName}
              onChange={(e) => setMacName(e.target.value)}
            />
            <input
              className="set-input"
              placeholder="苹果CMS 接口地址 https://.../api.php/provide/vod"
              value={macApi}
              onChange={(e) => setMacApi(e.target.value)}
            />
            <input
              className="set-input"
              placeholder="防盗链 Referer（可选）"
              value={macReferer}
              onChange={(e) => setMacReferer(e.target.value)}
            />
          </div>
          <div className="set-actions">
            <button
              type="button"
              className="set-btn primary"
              disabled={macBusy || !macName.trim() || !macApi.trim()}
              onClick={() => void addMacSource()}
            >
              {macBusy ? "保存中…" : "添加"}
            </button>
            <button type="button" className="set-btn" onClick={() => setDrawer("none")}>
              取消
            </button>
          </div>
        </div>
      )}

      {drawer === "addRule" && (
        <div className="set-group src-drawer">
          <textarea
            className="set-ta"
            rows={5}
            placeholder="粘贴 Kazumi 规则 JSON"
            value={ruleText}
            onChange={(e) => setRuleText(e.target.value)}
          />
          <div className="set-actions">
            <button
              type="button"
              className="set-btn primary"
              disabled={ruleBusy || !ruleText.trim()}
              onClick={() => void addKazumiRule()}
            >
              {ruleBusy ? "导入中…" : "导入规则"}
            </button>
            <button type="button" className="set-btn" onClick={() => setDrawer("none")}>
              取消
            </button>
          </div>
        </div>
      )}

      {drawer === "catalog" && (
        <div className="set-group src-drawer">
          <div className="src-drawer-hd">
            <span className="set-k">{group === "maccms" ? "在线采集源目录" : "在线番剧规则目录"}</span>
            <div className="set-actions">
              {group === "kazumi" && kUpdates.length > 0 && (
                <button
                  type="button"
                  className="set-btn primary"
                  disabled={kcatBusy}
                  onClick={() => void updateAllKaz()}
                >
                  全部更新（{kUpdates.length}）
                </button>
              )}
              <button
                type="button"
                className="set-btn"
                disabled={group === "maccms" ? mcatBusy : kcatBusy}
                onClick={() =>
                  void (group === "maccms" ? loadMacCatalog(true) : loadKazCatalog(true))
                }
              >
                {(group === "maccms" ? mcatBusy : kcatBusy) ? "刷新中…" : "刷新目录"}
              </button>
            </div>
          </div>
          {catNote && <div className="set-note">{catNote}</div>}

          {group === "maccms" && mcat && (
            <div className="src-cat-list">
              {mcat.map((item) => {
                const st = !item.installed ? "new" : item.updatable ? "update" : "ok";
                return (
                  <div key={item.name} className="src-cat-row">
                    <span className="src-item-name" title={item.api}>
                      {item.name}
                    </span>
                    <span className="src-badge dim">v{item.version}</span>
                    {st === "ok" ? (
                      <span className="src-badge ok">已装</span>
                    ) : (
                      <button
                        type="button"
                        className="set-btn"
                        disabled={mcatRowBusy === item.name || mcatBusy}
                        onClick={() => void installMacCatalog(item.name)}
                      >
                        {mcatRowBusy === item.name ? "…" : st === "new" ? "安装" : "更新"}
                      </button>
                    )}
                  </div>
                );
              })}
            </div>
          )}

          {group === "kazumi" && kcat && (
            <div className="src-cat-list">
              {kcat.map((item) => {
                const lv = localVerMap[item.name.toLowerCase()];
                const up = updateMap[item.name.toLowerCase()];
                const st = !lv ? "new" : up ? "update" : "ok";
                const rBusy = kRowBusy[item.name];
                return (
                  <div key={item.name} className="src-cat-row">
                    <span className="src-item-name">{item.name}</span>
                    <span className="src-badge dim">v{item.version}</span>
                    {st === "ok" ? (
                      <span className="src-badge ok">已装</span>
                    ) : (
                      <button
                        type="button"
                        className="set-btn"
                        disabled={!!rBusy || kcatBusy}
                        onClick={() =>
                          void installOrUpdateKaz(item.name, st === "new" ? "install" : "update")
                        }
                      >
                        {rBusy ? "…" : st === "new" ? "安装" : "更新"}
                      </button>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      )}

      {err && <div className="src-alert err">{err}</div>}
      {note && <div className="src-alert ok">{note}</div>}

      {/* 青空次元（sorani）账号 —— 固定显示在「设置 → 源 → 点播源」顶部 */}
      <div className="set-group">
        <div className="set-row">
          <div>
            <span className="set-k">青空账号（sorani）</span>
            <div className="set-desc">
              {soraniAcct === null
                ? "读取中…"
                : soraniAcct.loggedIn
                  ? `已登录 ${soraniAcct.name || soraniAcct.email || "青空账号"}`
                  : "未登录，登录后可直取 m3u8 播放"}
            </div>
          </div>
          <div className="src-tools">
            {soraniAcct?.loggedIn ? (
              <button
                type="button"
                className="set-btn danger"
                onClick={() => void logoutSorani()}
              >
                退出登录
              </button>
            ) : (
              <button
                type="button"
                className="set-btn primary"
                onClick={() => setSoraniAuthOpen(true)}
              >
                登录 / 注册
              </button>
            )}
          </div>
        </div>
      </div>

      {/* 已安装源列表 */}
      <div className="set-group">
        <div className="src-list-hd">
          <span className="src-list-count">
            已启用 {enabledCount} / {viewSrcs.length}
          </span>
          <div className="src-list-bulk">
            <button type="button" className="src-link-btn" onClick={() => setAll(true)}>
              全选
            </button>
            <button type="button" className="src-link-btn" onClick={() => setAll(false)}>
              全不选
            </button>
          </div>
        </div>

        {loading ? (
          <div className="src-empty">读取源列表中…</div>
        ) : viewSrcs.length === 0 ? (
          <div className="src-empty">
            {group === "maccms" ? "暂无采集源，可通过 TVBox 导入或手动添加" : "暂无番剧规则源"}
          </div>
        ) : (
          <div className="src-list">
            {viewSrcs.map((r) => {
              const on = isEnabled(r);
              const badge = modeBadge(r.mode);
              const t = tests[r.name];
              return (
                <div key={r.name} className={`src-item${on ? " on" : ""}`}>
                  <button
                    type="button"
                    className={`src-chk${on ? " on" : ""}`}
                    role="checkbox"
                    aria-checked={on}
                    aria-label={`启用 ${r.name}`}
                    onClick={() => toggleSource(r)}
                  >
                    {on && <IcoCheck size={12} strokeWidth={2.6} />}
                  </button>
                  <span className="src-item-name" onClick={() => toggleSource(r)}>
                    {r.name}
                  </span>
                  {badge && <span className="src-badge info">{badge}</span>}
                  {r.version && group === "kazumi" && (
                    <span className="src-badge dim">v{r.version}</span>
                  )}
                  <span className="src-spacer" />
                  {r.name.toLowerCase() === "sorani" && (
                    soraniAcct?.loggedIn ? (
                      <span className="src-badge ok" title={soraniAcct.email || undefined}>
                        已登录 {soraniAcct.name || ""}
                      </span>
                    ) : (
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => setSoraniAuthOpen(true)}
                      >
                        登录 / 注册
                      </button>
                    )
                  )}
                  {t && (
                    <span
                      className={`src-badge ${
                        t.status === "ok"
                          ? "ok"
                          : t.status === "loading" || t.status === "empty"
                            ? "dim"
                            : "err"
                      }`}
                      title={t.error || undefined}
                    >
                      {t.status === "loading"
                        ? "测试中"
                        : t.status === "ok"
                          ? `${t.count} 条结果`
                          : t.status === "empty"
                            ? "无结果"
                            : "不可用"}
                    </span>
                  )}
                  {confirmDel === r.name ? (
                    <div className="src-del-confirm">
                      <button
                        type="button"
                        className="set-btn danger"
                        onClick={() => void removeRule(r)}
                      >
                        确认删除
                      </button>
                      <button
                        type="button"
                        className="set-btn"
                        onClick={() => setConfirmDel(null)}
                      >
                        取消
                      </button>
                    </div>
                  ) : (
                    <button
                      type="button"
                      className="src-icon-btn"
                      title={`删除 ${r.name}`}
                      onClick={() => setConfirmDel(r.name)}
                    >
                      <IcoTrash size={14} strokeWidth={1.8} />
                    </button>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>

      {soraniAuthOpen && (
        <SoraniAuthModal
          onDone={(acct) => {
            setSoraniAuthOpen(false);
            setSoraniAcct(acct);
            setNote(`已登录青空账号 ${acct.name || acct.email}`);
          }}
          onClose={() => setSoraniAuthOpen(false)}
        />
      )}
    </div>
  );
}
