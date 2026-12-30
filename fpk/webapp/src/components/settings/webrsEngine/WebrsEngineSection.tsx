// components/settings/webrsEngine/WebrsEngineSection.tsx —— 「在线源引擎」设置总控台。
// 与桌面端「设置 → 源 → 点播源（WebrsSourcesSection）」功能 1:1 对齐：
//   · 在线资源搜索总开关（持久化至服务端 config + localStorage，控制详情页在线源搜索展示）；
//   · 青空账号（sorani）登录 / 注册 / 退出管理（凭据持久化于 NAS $TRIM_PKGVAR/webrs/）；
//   · 影视采集源 & 番剧规则源双分组管理（勾选启停、全选/全不选、批量测活、TVBox 单链导入、
//     手动添加苹果CMS 采集源、粘贴 Kazumi 规则 JSON、在线目录一键安装与更新、删除二次确认）。

import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Check as IcoCheck,
  Download as IcoDownload,
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
  Zap as IcoZap,
} from "@/components/icons";
import { invoke } from "../../../platform";
import type { AppSettings } from "../../../types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";
import { TvboxImport } from "../../webrs/TvboxImport";
import { SoraniAuthModal, notifySoraniAuthChanged } from "../../webrs/SoraniAuthModal";
import {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  isWebrsSourceEnabled,
  readEnabledKey,
  writeEnabledKey,
  type MaccmsCatItem,
  type WebrsCatalogItem,
  type WebrsGroup,
  type WebrsRuleInfo,
  type WebrsUpdateItem,
} from "../../webrs/webrsTypes";

type SubGroup = "maccms" | "kazumi";
type TestStatus = { status: string; count: number; error: string };
type DrawerKind = "none" | "tvbox" | "addMac" | "addRule" | "catalog";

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

export function WebrsEngineSection({
  settings,
  patchSettings,
  canEditSources,
  refreshSeq = 0,
}: {
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [group, setGroup] = useState<SubGroup>("maccms");
  const [srcs, setSrcs] = useState<WebrsRuleInfo[]>([]);
  const [loading, setLoading] = useState(true);
  const [enMac, setEnMac] = useState<string[] | null>(() => readEnabledKey(WEBRS_MACCMS_KEY));
  const [enKaz, setEnKaz] = useState<string[] | null>(() => readEnabledKey(WEBRS_ENABLED_KEY));
  const [tests, setTests] = useState<Record<string, TestStatus>>({});
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();
  const [testing, setTesting] = useState(false);
  const [note, setNote] = useState("");
  const [err, setErr] = useState("");
  const [toggleBusy, setToggleBusy] = useState(false);

  const [drawer, setDrawer] = useState<DrawerKind>("none");
  const [macName, setMacName] = useState("");
  const [macApi, setMacApi] = useState("");
  const [macReferer, setMacReferer] = useState("");
  const [macBusy, setMacBusy] = useState(false);
  const [ruleText, setRuleText] = useState("");
  const [ruleBusy, setRuleBusy] = useState(false);
  const [confirmDel, setConfirmDel] = useState<string | null>(null);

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

  const notifyWebrs = () => window.dispatchEvent(new Event("anibox:webrs-changed"));

  const loadSoraniAcct = useCallback(async () => {
    try {
      const r = await invoke<{ loggedIn?: boolean; name?: string; email?: string }>("sorani_account_status");
      setSoraniAcct({
        loggedIn: !!r?.loggedIn,
        name: r?.name ?? "",
        email: r?.email ?? "",
      });
    } catch {
      setSoraniAcct({ loggedIn: false, name: "", email: "" });
    }
  }, []);

  const refreshRules = useCallback(async () => {
    setLoading(true);
    try {
      const r = await invoke<WebrsRuleInfo[]>("webrs_rules");
      setSrcs(Array.isArray(r) ? r : []);
      setErr("");
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void refreshRules();
    void loadSoraniAcct();
  }, [refreshRules, loadSoraniAcct, refreshSeq]);

  useEffect(() => {
    const onSorani = () => void loadSoraniAcct();
    window.addEventListener("anibox:sorani-auth-changed", onSorani);
    return () => window.removeEventListener("anibox:sorani-auth-changed", onSorani);
  }, [loadSoraniAcct]);

  const panelOn = !!settings.webrsPanelEnabled;
  const macSrcs = useMemo(() => srcs.filter((r) => (r.kind ?? "kazumi") === "maccms"), [srcs]);
  const kazSrcs = useMemo(() => srcs.filter((r) => (r.kind ?? "kazumi") !== "maccms"), [srcs]);
  const viewSrcs = group === "maccms" ? macSrcs : kazSrcs;

  const isEnabled = useCallback(
    (r: WebrsRuleInfo) => {
      if (!panelOn) return false;
      const isMac = (r.kind ?? "kazumi") === "maccms";
      return isWebrsSourceEnabled(isMac ? enMac : enKaz, r.name);
    },
    [panelOn, enMac, enKaz],
  );

  const writeEnabled = useCallback((isMac: boolean, next: string[] | null) => {
    if (isMac) setEnMac(next);
    else setEnKaz(next);
    writeEnabledKey(isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY, next);
    notifyWebrs();
  }, []);

  /**
   * 总开关从关闭切为开启时：若两个分组曾为全空（如旧版清空过），自动恢复为 `null`（全部默认打开），
   * 实现「总开关默认关闭，开启一次之后全部子源默认打开，无需逐个手动开启」。
   */
  const ensureDefaultAllEnabledOnMasterOpen = useCallback(() => {
    let changed = false;
    if (enMac !== null && enMac.length === 0) {
      setEnMac(null);
      writeEnabledKey(WEBRS_MACCMS_KEY, null);
      changed = true;
    }
    if (enKaz !== null && enKaz.length === 0) {
      setEnKaz(null);
      writeEnabledKey(WEBRS_ENABLED_KEY, null);
      changed = true;
    }
    if (changed) notifyWebrs();
  }, [enMac, enKaz]);

  const toggleSource = (r: WebrsRuleInfo) => {
    const isMac = (r.kind ?? "kazumi") === "maccms";
    const groupAll = isMac ? macSrcs : kazSrcs;
    const applyToggle = () => {
      const cur = readEnabledKey(isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY);
      const curNames = cur === null ? groupAll.map((x) => x.name) : cur;
      const next = curNames.includes(r.name)
        ? curNames.filter((x) => x !== r.name)
        : [...curNames, r.name];
      // 若所有源都已被勾选，归一化回 null（默认全部打开）
      const normalized =
        groupAll.length > 0 && groupAll.every((x) => next.includes(x.name)) ? null : next;
      writeEnabled(isMac, normalized);
    };

    if (!panelOn) {
      // 总开关尚处于关闭状态时，先弹一次合规确认，确认后自动打开总开关并启用该源
      askConfirmEnable(
        "在线源引擎（详情页在线资源搜索）",
        async () => {
          await doTogglePanel(true, true);
          const cur = readEnabledKey(isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY);
          if (cur !== null && !cur.includes(r.name)) {
            writeEnabled(isMac, [...cur, r.name]);
          }
        },
        "开启总开关后全部已装在线源将默认打开，您可随时按需单独关闭或一键全部关闭。",
      );
      return;
    }
    applyToggle();
  };

  const enableAllCurrentGroup = () => {
    const isMac = group === "maccms";
    if (!panelOn) {
      askConfirmEnable(
        "在线源引擎（详情页在线资源搜索）",
        async () => {
          await doTogglePanel(true, true);
          writeEnabled(isMac, null);
          showAppToast(isMac ? "已开启总开关并一键打开全部影视采集源" : "已开启总开关并一键打开全部番剧规则源");
        },
        "开启总开关后全部已装在线源将默认打开，您可随时按需单独关闭或一键全部关闭。",
      );
      return;
    }
    writeEnabled(isMac, null);
    showAppToast(isMac ? "已一键打开全部影视采集源" : "已一键打开全部番剧规则源");
  };

  const disableAllCurrentGroup = () => {
    const isMac = group === "maccms";
    writeEnabled(isMac, []);
    showAppToast(isMac ? "已全部关闭影视采集源" : "已全部关闭番剧规则源");
  };

  const enabledCount = useMemo(() => viewSrcs.filter(isEnabled).length, [viewSrcs, isEnabled]);

  const doTogglePanel = async (next: boolean, silent = false) => {
    if (toggleBusy) return;
    setToggleBusy(true);
    try {
      if (next) ensureDefaultAllEnabledOnMasterOpen();
      await patchSettings({ webrsPanelEnabled: next });
      if (!silent) {
        showAppToast(
          next
            ? "已开启剧集详情页在线资源搜索（全部在线源已默认打开）"
            : "已关闭剧集详情页在线资源搜索",
        );
      }
    } finally {
      setToggleBusy(false);
    }
  };

  const handleTogglePanel = (next: boolean) => {
    if (toggleBusy) return;
    if (next) {
      askConfirmEnable(
        "在线源引擎（详情页在线资源搜索）",
        () => doTogglePanel(true),
        "开启后全部已安装的影视采集源与番剧规则源将默认打开，您可随时在下方一键全部关闭或单独调整。",
      );
      return;
    }
    void doTogglePanel(false);
  };

  const logoutSorani = async () => {
    try {
      await invoke("sorani_logout");
      setSoraniAcct({ loggedIn: false, name: "", email: "" });
      notifySoraniAuthChanged();
      setNote("已退出青空账号");
      showAppToast("已退出青空账号");
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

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
      for (const g of Array.isArray(res) ? res : []) {
        next[g.name] = { status: g.status, count: g.items.length, error: g.error };
      }
      setTests((prev) => ({ ...prev, ...next }));
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setTesting(false);
    }
  };

  const addMacSource = async () => {
    if (!canEditSources) return;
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
      showAppToast(`已添加采集源「${name}」`);
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setMacBusy(false);
    }
  };

  const addKazumiRule = async () => {
    if (!canEditSources) return;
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
      showAppToast(`已导入规则「${added}」`);
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setRuleBusy(false);
    }
  };

  const removeRule = async (r: WebrsRuleInfo) => {
    if (!canEditSources) return;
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
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  const loadMacCatalog = async (force: boolean) => {
    if (mcatBusy) return;
    setMcatBusy(true);
    setCatNote("");
    try {
      const c = await invoke<{ items: MaccmsCatItem[] }>("webrs_maccms_catalog", { force });
      const items = c?.items ?? [];
      setMcat(items);
      const up = items.filter((x) => x.updatable).length;
      setCatNote(`共 ${items.length} 个在线采集源，${up} 个可更新`);
    } catch (e) {
      setCatNote(e instanceof Error ? e.message : String(e));
    } finally {
      setMcatBusy(false);
    }
  };

  const installMacCatalog = async (name: string) => {
    if (!canEditSources || mcatRowBusy) return;
    setMcatRowBusy(name);
    try {
      await invoke("webrs_maccms_install", { name });
      await refreshRules();
      notifyWebrs();
      await loadMacCatalog(true);
      showAppToast(`已安装采集源「${name}」`);
    } catch (e) {
      setCatNote(e instanceof Error ? e.message : String(e));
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
      setKcat(c?.items ?? []);
      setKUpdates(u?.items ?? []);
      setCatNote(`共 ${c?.items?.length ?? 0} 条规则，${u?.items?.length ?? 0} 条可更新`);
    } catch (e) {
      setCatNote(e instanceof Error ? e.message : String(e));
    } finally {
      setKcatBusy(false);
    }
  };

  const installOrUpdateKaz = async (name: string, action: "install" | "update") => {
    if (!canEditSources) return;
    setKRowBusy((m) => ({ ...m, [name]: action }));
    try {
      await invoke(action === "install" ? "webrs_install_rule" : "webrs_update_rule", { name });
      await refreshRules();
      notifyWebrs();
      const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
      setKUpdates(u?.items ?? []);
      showAppToast(action === "install" ? `已安装规则「${name}」` : `已更新规则「${name}」`);
    } catch (e) {
      setCatNote(e instanceof Error ? e.message : String(e));
    } finally {
      setKRowBusy((m) => {
        const next = { ...m };
        delete next[name];
        return next;
      });
    }
  };

  const updateAllKaz = async () => {
    if (!canEditSources || kcatBusy || kUpdates.length === 0) return;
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
      setKUpdates(rem?.items ?? []);
    } catch {
      /* ignore */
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

  const toggleDrawer = (target: DrawerKind) => {
    const next = drawer === target ? "none" : target;
    setDrawer(next);
    setErr("");
    if (next === "catalog") {
      if (group === "maccms" && !mcat) void loadMacCatalog(false);
      if (group === "kazumi" && !kcat) void loadKazCatalog(false);
    }
  };

  return (
    <div className="spg-stack wbe-root">
      <SettingsGroup title="引擎开关与账号">
        <SettingsRow
          label="详情页在线资源搜索"
          value={
            settings.webrsPanelEnabled
              ? "已开启：无片源详情页自动展示，库内剧集可点击地球图标切换"
              : "默认关闭：开启一次后下方全部在线源将默认打开，可按需一键全开或全部关闭"
          }
          control={
            <SettingsSwitch
              checked={!!settings.webrsPanelEnabled}
              disabled={toggleBusy}
              ariaLabel="详情页在线资源搜索"
              onChange={(v) => void handleTogglePanel(v)}
            />
          }
        />

        <SettingsRow
          label="青空账号（sorani）"
          value={
            soraniAcct === null
              ? "读取中…"
              : soraniAcct.loggedIn
                ? `已登录 ${soraniAcct.name || soraniAcct.email || "青空账号"}`
                : "未登录，登录后可直接解析青空番剧 m3u8 播放"
          }
          control={
            soraniAcct?.loggedIn ? (
              <button
                type="button"
                className="spg-btn danger"
                disabled={!canEditSources}
                onClick={() => void logoutSorani()}
              >
                退出登录
              </button>
            ) : (
              <button
                type="button"
                className="spg-btn primary"
                disabled={!canEditSources}
                onClick={() => setSoraniAuthOpen(true)}
              >
                登录 / 注册
              </button>
            )
          }
        />
      </SettingsGroup>

      {/* 分组切换与工具栏 */}
      <div className="wbe-bar">
        <div className="wbe-pills" role="tablist" aria-label="在线源分组">
          <button
            type="button"
            role="tab"
            aria-selected={group === "maccms"}
            className={`wbe-pill${group === "maccms" ? " on" : ""}`}
            onClick={() => {
              setGroup("maccms");
              setDrawer("none");
              setCatNote("");
            }}
          >
            <span>影视采集源</span>
            <span className="wbe-pill-n">{macSrcs.length}</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={group === "kazumi"}
            className={`wbe-pill${group === "kazumi" ? " on" : ""}`}
            onClick={() => {
              setGroup("kazumi");
              setDrawer("none");
              setCatNote("");
            }}
          >
            <span>番剧规则源</span>
            <span className="wbe-pill-n">{kazSrcs.length}</span>
          </button>
        </div>

        <div className="wbe-tools">
          <button
            type="button"
            className="spg-btn"
            disabled={testing || viewSrcs.length === 0}
            onClick={() => void testAll()}
          >
            <IcoZap size={13} strokeWidth={2} />
            <span>{testing ? "测试中…" : "测试全部"}</span>
          </button>

          {group === "maccms" ? (
            <>
              <button
                type="button"
                className={`spg-btn${drawer === "tvbox" ? " primary" : ""}`}
                disabled={!canEditSources}
                onClick={() => toggleDrawer("tvbox")}
              >
                <IcoDownload size={13} strokeWidth={2} />
                <span>TVBox 导入</span>
              </button>
              <button
                type="button"
                className={`spg-btn${drawer === "addMac" ? " primary" : ""}`}
                disabled={!canEditSources}
                onClick={() => toggleDrawer("addMac")}
              >
                <IcoPlus size={13} strokeWidth={2} />
                <span>添加采集源</span>
              </button>
            </>
          ) : (
            <button
              type="button"
              className={`spg-btn${drawer === "addRule" ? " primary" : ""}`}
              disabled={!canEditSources}
              onClick={() => toggleDrawer("addRule")}
            >
              <IcoPlus size={13} strokeWidth={2} />
              <span>导入规则</span>
            </button>
          )}

          <button
            type="button"
            className={`spg-btn${drawer === "catalog" ? " primary" : ""}`}
            onClick={() => toggleDrawer("catalog")}
          >
            <IcoRefresh size={13} strokeWidth={2} />
            <span>在线目录</span>
          </button>
        </div>
      </div>

      {/* 按需展开抽屉 */}
      {drawer === "tvbox" && (
        <SettingsGroup title="TVBox 配置导入">
          <div className="wbe-drawer-body">
            <TvboxImport
              disabled={!canEditSources}
              onImported={async () => {
                await refreshRules();
                notifyWebrs();
                setNote("TVBox 点播源已导入");
                showAppToast("TVBox 点播源已导入");
              }}
            />
          </div>
        </SettingsGroup>
      )}

      {drawer === "addMac" && (
        <SettingsGroup title="添加苹果CMS 采集源">
          <div className="wbe-drawer-body">
            <div className="wbe-form-grid">
              <input
                className="spg-input"
                placeholder="源名称"
                value={macName}
                onChange={(e) => setMacName(e.target.value)}
              />
              <input
                className="spg-input"
                placeholder="苹果CMS 接口地址 https://.../api.php/provide/vod"
                value={macApi}
                onChange={(e) => setMacApi(e.target.value)}
              />
              <input
                className="spg-input"
                placeholder="防盗链 Referer（可选）"
                value={macReferer}
                onChange={(e) => setMacReferer(e.target.value)}
              />
            </div>
            <div className="wbe-drawer-acts">
              <button
                type="button"
                className="spg-btn primary"
                disabled={!canEditSources || macBusy || !macName.trim() || !macApi.trim()}
                onClick={() => void addMacSource()}
              >
                {macBusy ? "保存中…" : "添加"}
              </button>
              <button type="button" className="spg-btn" onClick={() => setDrawer("none")}>
                取消
              </button>
            </div>
          </div>
        </SettingsGroup>
      )}

      {drawer === "addRule" && (
        <SettingsGroup title="导入 Kazumi 番剧规则 JSON">
          <div className="wbe-drawer-body">
            <textarea
              className="wbe-textarea"
              rows={5}
              placeholder="粘贴 Kazumi 规则 JSON"
              value={ruleText}
              onChange={(e) => setRuleText(e.target.value)}
            />
            <div className="wbe-drawer-acts">
              <button
                type="button"
                className="spg-btn primary"
                disabled={!canEditSources || ruleBusy || !ruleText.trim()}
                onClick={() => void addKazumiRule()}
              >
                {ruleBusy ? "导入中…" : "导入规则"}
              </button>
              <button type="button" className="spg-btn" onClick={() => setDrawer("none")}>
                取消
              </button>
            </div>
          </div>
        </SettingsGroup>
      )}

      {drawer === "catalog" && (
        <SettingsGroup
          title={group === "maccms" ? "在线采集源目录" : "在线番剧规则目录"}
          action={
            <div className="wbe-tools">
              {group === "kazumi" && kUpdates.length > 0 && (
                <button
                  type="button"
                  className="spg-btn primary"
                  disabled={!canEditSources || kcatBusy}
                  onClick={() => void updateAllKaz()}
                >
                  全部更新（{kUpdates.length}）
                </button>
              )}
              <button
                type="button"
                className="spg-btn"
                disabled={group === "maccms" ? mcatBusy : kcatBusy}
                onClick={() =>
                  void (group === "maccms" ? loadMacCatalog(true) : loadKazCatalog(true))
                }
              >
                {(group === "maccms" ? mcatBusy : kcatBusy) ? "刷新中…" : "刷新目录"}
              </button>
            </div>
          }
        >
          <div className="wbe-drawer-body">
            {catNote && <div className="wbe-cat-note">{catNote}</div>}

            {group === "maccms" && mcat && (
              <div className="wbe-cat-list">
                {mcat.map((item) => {
                  const st = !item.installed ? "new" : item.updatable ? "update" : "ok";
                  return (
                    <div key={item.name} className="wbe-cat-row">
                      <span className="wbe-item-name" title={item.api}>
                        {item.name}
                      </span>
                      <span className="wbe-badge dim">v{item.version}</span>
                      {st === "ok" ? (
                        <span className="wbe-badge ok">已装</span>
                      ) : (
                        <button
                          type="button"
                          className="spg-btn"
                          disabled={!canEditSources || mcatRowBusy === item.name || mcatBusy}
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
              <div className="wbe-cat-list">
                {kcat.map((item) => {
                  const lv = localVerMap[item.name.toLowerCase()];
                  const up = updateMap[item.name.toLowerCase()];
                  const st = !lv ? "new" : up ? "update" : "ok";
                  const rBusy = kRowBusy[item.name];
                  return (
                    <div key={item.name} className="wbe-cat-row">
                      <span className="wbe-item-name">{item.name}</span>
                      <span className="wbe-badge dim">v{item.version}</span>
                      {st === "ok" ? (
                        <span className="wbe-badge ok">已装</span>
                      ) : (
                        <button
                          type="button"
                          className="spg-btn"
                          disabled={!canEditSources || !!rBusy || kcatBusy}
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
        </SettingsGroup>
      )}

      {err && <div className="wbe-alert err">{err}</div>}
      {note && <div className="wbe-alert ok">{note}</div>}

      {/* 已安装源列表 */}
      <SettingsGroup
        title={`${group === "maccms" ? "影视采集源列表" : "番剧规则源列表"}（已启用 ${enabledCount} / ${viewSrcs.length}）`}
        action={
          <div className="wbe-bulk">
            <button
              type="button"
              className="wbe-link-btn"
              disabled={viewSrcs.length === 0 || (panelOn && enabledCount === viewSrcs.length)}
              onClick={enableAllCurrentGroup}
            >
              一键全部打开
            </button>
            <button
              type="button"
              className="wbe-link-btn"
              disabled={viewSrcs.length === 0 || enabledCount === 0}
              onClick={disableAllCurrentGroup}
            >
              全部关闭
            </button>
          </div>
        }
      >
        {loading ? (
          <div className="wbe-empty">读取源列表中…</div>
        ) : viewSrcs.length === 0 ? (
          <div className="wbe-empty">
            {group === "maccms" ? "暂无采集源，可通过 TVBox 导入或手动添加" : "暂无番剧规则源"}
          </div>
        ) : (
          <div className="wbe-list">
            {viewSrcs.map((r) => {
              const on = isEnabled(r);
              const badge = modeBadge(r.mode);
              const t = tests[r.name];
              return (
                <div key={r.name} className={`wbe-item${on ? " on" : ""}`}>
                  <button
                    type="button"
                    className={`wbe-chk${on ? " on" : ""}`}
                    role="checkbox"
                    aria-checked={on}
                    aria-label={`启用 ${r.name}`}
                    onClick={() => toggleSource(r)}
                  >
                    {on && <IcoCheck size={12} strokeWidth={2.6} />}
                  </button>
                  <span className="wbe-item-name" onClick={() => toggleSource(r)}>
                    {r.name.toLowerCase() === "sorani" ? "青空 (sorani)" : r.name}
                  </span>
                  {badge && <span className="wbe-badge info">{badge}</span>}
                  {r.version && group === "kazumi" && (
                    <span className="wbe-badge dim">v{r.version}</span>
                  )}
                  <span className="wbe-spacer" />

                  {r.name.toLowerCase() === "sorani" &&
                    (soraniAcct?.loggedIn ? (
                      <span className="wbe-badge ok" title={soraniAcct.email || undefined}>
                        已登录 {soraniAcct.name || ""}
                      </span>
                    ) : (
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={!canEditSources}
                        onClick={() => setSoraniAuthOpen(true)}
                      >
                        登录 / 注册
                      </button>
                    ))}

                  {t && (
                    <span
                      className={`wbe-badge ${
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

                  {canEditSources &&
                    (confirmDel === r.name ? (
                      <div className="wbe-del-confirm">
                        <button
                          type="button"
                          className="spg-btn danger"
                          onClick={() => void removeRule(r)}
                        >
                          确认删除
                        </button>
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={() => setConfirmDel(null)}
                        >
                          取消
                        </button>
                      </div>
                    ) : (
                      <button
                        type="button"
                        className="wbe-icon-btn"
                        title={`删除 ${r.name}`}
                        aria-label={`删除 ${r.name}`}
                        onClick={() => setConfirmDel(r.name)}
                      >
                        <IcoTrash size={14} strokeWidth={1.8} />
                      </button>
                    ))}
                </div>
              );
            })}
          </div>
        )}
      </SettingsGroup>

      {soraniAuthOpen && (
        <SoraniAuthModal
          onDone={(acct) => {
            setSoraniAuthOpen(false);
            setSoraniAcct(acct);
            setNote(`已登录青空账号 ${acct.name || acct.email}`);
            showAppToast(`已登录青空账号 ${acct.name || acct.email}`);
          }}
          onClose={() => setSoraniAuthOpen(false)}
        />
      )}
      {confirmModal}
    </div>
  );
}
