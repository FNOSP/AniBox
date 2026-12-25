/* ⚙ 在线源管理 Portal 弹窗（仅在点击齿轮打开时挂载）：
   聚合一键测试、全选/清空、导入 Kazumi 规则、添加苹果CMS 采集源、TVBox 导入、
   在线采集源目录与在线规则目录。 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { createPortal } from "react-dom";
import { Zap } from "@/components/icons";
import { TvboxImport } from "./TvboxImport";
import type {
  MaccmsCatItem,
  WebrsCatalogItem,
  WebrsGroup,
  WebrsRuleInfo,
  WebrsUpdateItem,
} from "./webrsTypes";

export function WebrsSourceManagerModal({
  kind,
  kw,
  srcs,
  viewSrcs,
  enabledNames,
  isEnabled,
  onToggleSource,
  onSetAllSources,
  onRemoveRule,
  onRefreshRules,
  onHint,
  onClearErr,
  onClose,
}: {
  kind?: "kazumi" | "maccms";
  kw: string;
  srcs: WebrsRuleInfo[];
  viewSrcs: WebrsRuleInfo[];
  enabledNames: string[];
  isEnabled: (name: string) => boolean;
  onToggleSource: (name: string) => void;
  onSetAllSources: (on: boolean) => void;
  onRemoveRule: (name: string) => Promise<void>;
  onRefreshRules: () => Promise<WebrsRuleInfo[]>;
  onHint: (hint: string) => void;
  onClearErr: () => void;
  onClose: () => void;
}) {
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  // Esc 关闭（避开输入法合成态）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape" && !e.isComposing) onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [onClose]);

  // 添加 Kazumi 规则
  const [addOpen, setAddOpen] = useState(false);
  const [addText, setAddText] = useState("");
  const [addErr, setAddErr] = useState("");
  // 添加苹果CMS 采集源
  const [macOpen, setMacOpen] = useState(false);
  const [macName, setMacName] = useState("");
  const [macApi, setMacApi] = useState("");
  const [macReferer, setMacReferer] = useState("");
  const [macBusy, setMacBusy] = useState(false);
  const [macErr, setMacErr] = useState("");
  // TVBox 导入
  const [tvboxOpen, setTvboxOpen] = useState(false);
  // 一键测试源
  const [tests, setTests] = useState<Record<string, { status: string; count: number; error: string }>>({});
  const [testing, setTesting] = useState(false);
  // 在线采集源目录
  const [mcat, setMcat] = useState<MaccmsCatItem[] | null>(null);
  const [mcatBusy, setMcatBusy] = useState(false);
  const [mcatMsg, setMcatMsg] = useState<{ kind: "ok" | "err" | "note"; text: string } | null>(null);
  const [mcatBusyName, setMcatBusyName] = useState("");
  // 在线 Kazumi 规则目录
  const [catalog, setCatalog] = useState<WebrsCatalogItem[] | null>(null);
  const [updates, setUpdates] = useState<WebrsUpdateItem[]>([]);
  const [catBusy, setCatBusy] = useState(false);
  const [catMsg, setCatMsg] = useState<{ kind: "ok" | "err" | "note"; text: string } | null>(null);
  const [rowBusy, setRowBusy] = useState<Record<string, "install" | "update">>({});

  const localVer = useMemo(() => {
    const m: Record<string, string> = {};
    for (const r of srcs) if (r.version) m[r.name.toLowerCase()] = r.version;
    return m;
  }, [srcs]);

  const updateMap = useMemo(() => {
    const m: Record<string, WebrsUpdateItem> = {};
    for (const u of updates) m[u.name.toLowerCase()] = u;
    return m;
  }, [updates]);

  const addRule = async () => {
    setAddErr("");
    try {
      const name = await invoke<string>("webrs_add_rule", { jsonText: addText });
      if (!mountedRef.current) return;
      setAddOpen(false);
      setAddText("");
      await onRefreshRules();
      onClearErr();
      onHint(`已添加源「${name}」，记得在列表里勾选它`);
    } catch (e) {
      if (mountedRef.current) setAddErr(String(e));
    }
  };

  const addMacSource = async () => {
    setMacErr("");
    const name = macName.trim();
    const api = macApi.trim();
    const referer = macReferer.trim();
    if (!name) {
      setMacErr("请填写源名称");
      return;
    }
    if (!/^https?:\/\//i.test(api)) {
      setMacErr("采集接口必须以 http:// 或 https:// 开头");
      return;
    }
    let base: string;
    try {
      base = new URL(api).origin;
    } catch {
      setMacErr("采集接口地址无效");
      return;
    }
    if (referer && !/^https?:\/\//i.test(referer)) {
      setMacErr("Referer 必须以 http:// 或 https:// 开头");
      return;
    }
    const rule = {
      name,
      version: "1.0.0",
      baseURL: base,
      ...(referer ? { referer } : {}),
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
    try {
      await invoke<string>("webrs_add_rule", { jsonText: JSON.stringify(rule, null, 2) });
      if (!mountedRef.current) return;
      setMacOpen(false);
      setMacName("");
      setMacApi("");
      setMacReferer("");
      await onRefreshRules();
      onClearErr();
      onHint(`已添加采集源「${name}」，记得在列表里勾选它`);
    } catch (e) {
      if (mountedRef.current) setMacErr(String(e));
    } finally {
      if (mountedRef.current) setMacBusy(false);
    }
  };

  const testAll = async () => {
    if (testing) return;
    const key = kw.trim() || "少女";
    setTesting(true);
    setAddErr("");
    const loading: Record<string, { status: string; count: number; error: string }> = {};
    for (const r of viewSrcs) loading[r.name] = { status: "loading", count: 0, error: "" };
    setTests(loading);
    try {
      const r = await invoke<WebrsGroup[]>("webrs_search_multi", {
        keyword: key,
        rules: viewSrcs.map((s) => s.name),
      });
      if (!mountedRef.current) return;
      const next: Record<string, { status: string; count: number; error: string }> = {};
      for (const g of r) next[g.name] = { status: g.status, count: g.items.length, error: g.error };
      setTests(next);
    } catch (e) {
      if (!mountedRef.current) return;
      setAddErr(String(e));
      setTests({});
    } finally {
      if (mountedRef.current) setTesting(false);
    }
  };

  const checkMCatalog = useCallback(
    async (force: boolean) => {
      if (mcatBusy) return;
      setMcatBusy(true);
      setMcatMsg({ kind: "note", text: force ? "正在刷新在线采集源…" : "正在读取在线采集源…" });
      try {
        const c = await invoke<{ items: MaccmsCatItem[] }>("webrs_maccms_catalog", { force });
        if (!mountedRef.current) return;
        setMcat(c.items ?? []);
        const up = (c.items ?? []).filter((x) => x.updatable).length;
        const miss = (c.items ?? []).filter((x) => !x.installed).length;
        setMcatMsg({
          kind: "ok",
          text: `目录 ${c.items?.length ?? 0} 条采集源：${miss} 条未安装、${up} 条可更新`,
        });
      } catch (e) {
        if (mountedRef.current) setMcatMsg({ kind: "err", text: String(e) });
      } finally {
        if (mountedRef.current) setMcatBusy(false);
      }
    },
    [mcatBusy],
  );

  const installMaccms = useCallback(
    async (name: string) => {
      if (mcatBusyName) return;
      setMcatBusyName(name);
      try {
        await invoke("webrs_maccms_install", { name });
        await onRefreshRules();
        if (mountedRef.current) await checkMCatalog(true);
      } catch (e) {
        if (mountedRef.current) setMcatMsg({ kind: "err", text: String(e) });
      } finally {
        if (mountedRef.current) setMcatBusyName("");
      }
    },
    [mcatBusyName, onRefreshRules, checkMCatalog],
  );

  const checkUpdates = useCallback(
    async (force: boolean) => {
      if (catBusy) return;
      setCatBusy(true);
      setCatMsg({ kind: "note", text: force ? "正在刷新在线规则目录…" : "正在读取在线规则目录…" });
      try {
        const c = await invoke<{ items: WebrsCatalogItem[] }>("webrs_catalog", { force });
        const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
        if (!mountedRef.current) return;
        setCatalog(c.items ?? []);
        setUpdates(u.items ?? []);
        setCatMsg({
          kind: "ok",
          text: `目录 ${c.items?.length ?? 0} 条规则，${u.items?.length ?? 0} 条可更新`,
        });
      } catch (e) {
        if (mountedRef.current) setCatMsg({ kind: "err", text: String(e) });
      } finally {
        if (mountedRef.current) setCatBusy(false);
      }
    },
    [catBusy],
  );

  const installOrUpdate = useCallback(
    async (name: string, action: "install" | "update") => {
      setRowBusy((m) => ({ ...m, [name]: action }));
      setCatMsg({ kind: "note", text: `${action === "install" ? "安装" : "更新"}「${name}」…` });
      try {
        const r = await invoke<{ name: string; version: string }>(
          action === "install" ? "webrs_install_rule" : "webrs_update_rule",
          { name },
        );
        await onRefreshRules();
        const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
        if (!mountedRef.current) return;
        setUpdates(u.items ?? []);
        setCatMsg({
          kind: "ok",
          text: `已${action === "install" ? "安装" : "更新"}「${r.name}」v${r.version}`,
        });
      } catch (e) {
        if (mountedRef.current) {
          setCatMsg({
            kind: "err",
            text: `${action === "install" ? "安装" : "更新"}「${name}」失败：${e}`,
          });
        }
      } finally {
        if (mountedRef.current) {
          setRowBusy((m) => {
            const n = { ...m };
            delete n[name];
            return n;
          });
        }
      }
    },
    [onRefreshRules],
  );

  const updateAll = useCallback(async () => {
    if (catBusy) return;
    const targets = updates.map((u) => u.name);
    if (targets.length === 0) {
      setCatMsg({ kind: "note", text: "没有可更新的规则" });
      return;
    }
    setCatBusy(true);
    let ok = 0;
    let fail = 0;
    for (let i = 0; i < targets.length; i++) {
      if (!mountedRef.current) return;
      const name = targets[i];
      setRowBusy((m) => ({ ...m, [name]: "update" }));
      setCatMsg({ kind: "note", text: `更新中 ${i + 1}/${targets.length}：「${name}」…` });
      try {
        await invoke("webrs_update_rule", { name });
        ok++;
      } catch {
        fail++;
      } finally {
        if (mountedRef.current) {
          setRowBusy((m) => {
            const n = { ...m };
            delete n[name];
            return n;
          });
        }
      }
    }
    await onRefreshRules();
    if (!mountedRef.current) return;
    try {
      const u = await invoke<{ items: WebrsUpdateItem[] }>("webrs_check_updates");
      if (mountedRef.current) setUpdates(u.items ?? []);
    } catch {
      /* 忽略：至少把已更新的结果报出去 */
    }
    if (!mountedRef.current) return;
    setCatBusy(false);
    setCatMsg({
      kind: fail ? "err" : "ok",
      text: `全部更新完成：成功 ${ok} 条${fail ? `，失败 ${fail} 条` : ""}`,
    });
  }, [catBusy, updates, onRefreshRules]);

  return createPortal(
    <div className="ddet-mask" onClick={onClose}>
      <div className="sum-modal webrs-add-modal" onClick={(e) => e.stopPropagation()}>
        <div className="sum-modal-h">
          <h3>
            {kind === "maccms" ? "采集源管理" : kind === "kazumi" ? "规则源管理" : "源管理"}{" "}
            <span className="webrs-mgr-count">
              已勾选 {enabledNames.length} / {viewSrcs.length}
            </span>
          </h3>
          <button className="ddet-close sum-modal-x" onClick={onClose}>
            ×
          </button>
        </div>
        <div className="webrs-mgr-body">
          <div className="webrs-mgr-acts">
            <button
              onClick={testAll}
              disabled={testing}
              title="对全部源各发一次真实搜索，检验源是否可用"
            >
              {testing ? (
                "测试中…"
              ) : (
                <>
                  <Zap size={13} style={{ marginRight: 4 }} />
                  一键测试
                </>
              )}
            </button>
            <button onClick={() => onSetAllSources(true)}>全选</button>
            <button onClick={() => onSetAllSources(false)}>清空</button>
            {kind !== "maccms" && (
              <button className="webrs-mgr-addbtn" onClick={() => setAddOpen((v) => !v)}>
                {addOpen ? "收起" : "＋ 添加源"}
              </button>
            )}
            {kind !== "kazumi" && (
              <button className="webrs-mgr-addbtn" onClick={() => setMacOpen((v) => !v)}>
                {macOpen ? "收起" : "＋ 采集源"}
              </button>
            )}
            {kind !== "kazumi" && (
              <button
                className="webrs-mgr-addbtn"
                onClick={() => setTvboxOpen((v) => !v)}
                title="从 TVBox 配置链接里提取可用的采集源与直播源"
              >
                {tvboxOpen ? "收起" : "⇩ TVBox 导入"}
              </button>
            )}
          </div>

          {tvboxOpen && (
            <TvboxImport
              onImported={async () => {
                await onRefreshRules();
                onHint("TVBox 导入完成，记得到列表里勾选新采集源");
              }}
            />
          )}

          {macOpen && (
            <div className="webrs-mac-form">
              <div className="webrs-mac-hint">
                苹果CMS V10 采集接口（剧集/电影资源站），地址形如 https://xxx/api.php/provide/vod
                —— 只填地址即可，搜索与选集自动按标准协议生成。
              </div>
              <input
                className="webrs-mac-input"
                value={macName}
                onChange={(e) => setMacName(e.target.value)}
                placeholder="源名称（如：量子资源）"
              />
              <input
                className="webrs-mac-input"
                value={macApi}
                onChange={(e) => setMacApi(e.target.value)}
                placeholder="采集接口地址 https://xxx/api.php/provide/vod"
              />
              <input
                className="webrs-mac-input"
                value={macReferer}
                onChange={(e) => setMacReferer(e.target.value)}
                placeholder="Referer（可选，一般留空）"
              />
              {macErr && <div className="webrs-err">{macErr}</div>}
              <div className="webrs-add-acts">
                <button
                  className="webrs-go"
                  disabled={macBusy || !macName.trim() || !macApi.trim()}
                  onClick={addMacSource}
                >
                  {macBusy ? "添加中…" : "添加"}
                </button>
              </div>
            </div>
          )}

          {addOpen && (
            <>
              <textarea
                className="webrs-add-ta"
                value={addText}
                onChange={(e) => setAddText(e.target.value)}
                placeholder="粘贴 Kazumi 规则 JSON（可从 KazumiRules 仓库复制规则文件全文），须包含 name 字段"
                rows={10}
              />
              {addErr && <div className="webrs-err">{addErr}</div>}
              <div className="webrs-add-acts">
                <button className="webrs-go" disabled={!addText.trim()} onClick={addRule}>
                  导入
                </button>
              </div>
            </>
          )}

          <div className="webrs-mgr-list">
            {viewSrcs.map((r) => {
              const t = tests[r.name];
              return (
                <div key={r.name} className={`webrs-mgr-row${isEnabled(r.name) ? " on" : ""}`}>
                  <label className="webrs-mgr-main">
                    <input
                      type="checkbox"
                      checked={isEnabled(r.name)}
                      onChange={() => onToggleSource(r.name)}
                    />
                    <span className="webrs-mgr-name">{r.name}</span>
                    {r.mode === "api" && <span className="webrs-mgr-mode">API</span>}
                    {r.mode === "tvbox-xml" && <span className="webrs-mgr-mode">XML</span>}
                    {r.mode === "tvbox-t4" && <span className="webrs-mgr-mode">T4</span>}
                    {r.mode === "tvbox-drpy" && <span className="webrs-mgr-mode">JS</span>}
                  </label>
                  {t && (
                    <span
                      className={`webrs-mgr-test ${t.status}`}
                      title={t.error || (t.status === "ok" ? `搜索正常，${t.count} 条结果` : "")}
                    >
                      {t.status === "loading"
                        ? "…"
                        : t.status === "ok"
                          ? `✓ ${t.count} 条`
                          : t.status === "empty"
                            ? "无结果"
                            : "✗ 失败"}
                    </span>
                  )}
                  <button
                    className="webrs-mgr-x"
                    title={`删除源 ${r.name}`}
                    onClick={() => void onRemoveRule(r.name)}
                  >
                    ×
                  </button>
                </div>
              );
            })}
            {viewSrcs.length === 0 && (
              <div className="webrs-note">
                {kind === "maccms"
                  ? "没有可用采集源 —— 「＋ 采集源」填一个苹果CMS 接口地址即可"
                  : "没有可用规则源 —— 「＋ 添加源」导入 Kazumi 规则，或到「规则目录」安装"}
              </div>
            )}
          </div>

          {kind !== "kazumi" && (
            <div className="webrs-cat">
              <div className="webrs-cat-hd">
                <span className="webrs-cat-title">在线采集源</span>
                <button onClick={() => checkMCatalog(true)} disabled={mcatBusy}>
                  {mcatBusy ? "检查中…" : "检查更新"}
                </button>
              </div>
              {mcatMsg && (
                <div
                  className={`webrs-cat-msg ${
                    mcatMsg.kind === "err" ? "err" : mcatMsg.kind === "ok" ? "ok" : ""
                  }`}
                >
                  {mcatMsg.text}
                </div>
              )}
              {mcat && (
                <div className="webrs-cat-list">
                  {mcat.map((x) => {
                    const state = !x.installed ? "new" : x.updatable ? "update" : "installed";
                    return (
                      <div key={x.name} className="webrs-cat-row">
                        <span className="webrs-cat-name" title={x.api}>
                          {x.name}
                        </span>
                        <span className="webrs-cat-ver">v{x.version}</span>
                        <span className={`webrs-cat-state ${state}`}>
                          {state === "new"
                            ? "未装"
                            : state === "update"
                              ? `可更新 v${x.localVersion} → v${x.version}`
                              : `已装 v${x.localVersion || x.version}`}
                        </span>
                        {state !== "installed" && (
                          <button
                            className="webrs-cat-act"
                            disabled={mcatBusyName === x.name || mcatBusy}
                            onClick={() => installMaccms(x.name)}
                          >
                            {mcatBusyName === x.name ? "…" : state === "new" ? "安装" : "更新"}
                          </button>
                        )}
                      </div>
                    );
                  })}
                </div>
              )}
              {!mcat && !mcatBusy && (
                <div className="webrs-note">点「检查更新」拉取在线采集源目录（带 6 小时缓存）</div>
              )}
            </div>
          )}

          {kind !== "maccms" && (
            <div className="webrs-cat">
              <div className="webrs-cat-hd">
                <span className="webrs-cat-title">在线规则</span>
                <button onClick={() => checkUpdates(true)} disabled={catBusy}>
                  {catBusy ? "检查中…" : "检查更新"}
                </button>
                <button
                  className="webrs-cat-upall"
                  onClick={updateAll}
                  disabled={catBusy || updates.length === 0}
                  title={updates.length ? `更新 ${updates.length} 条可更新规则` : "暂无可更新规则"}
                >
                  全部更新{updates.length ? ` (${updates.length})` : ""}
                </button>
              </div>
              {catMsg && (
                <div
                  className={`webrs-cat-msg ${
                    catMsg.kind === "err" ? "err" : catMsg.kind === "ok" ? "ok" : ""
                  }`}
                >
                  {catMsg.text}
                </div>
              )}
              {catalog && (
                <div className="webrs-cat-list">
                  {catalog.map((it) => {
                    const lv = localVer[it.name.toLowerCase()];
                    const up = updateMap[it.name.toLowerCase()];
                    const busy = rowBusy[it.name];
                    const state = !lv ? "new" : up ? "update" : "installed";
                    return (
                      <div key={it.name} className="webrs-cat-row">
                        <span
                          className="webrs-cat-name"
                          title={it.author ? `${it.name} · ${it.author}` : it.name}
                        >
                          {it.name}
                        </span>
                        <span className="webrs-cat-ver">v{it.version}</span>
                        <span className={`webrs-cat-state ${state}`}>
                          {state === "new"
                            ? "未装"
                            : state === "update"
                              ? `可更新 v${lv} → v${it.version}`
                              : `已装 v${lv}`}
                        </span>
                        {state === "new" && (
                          <button
                            className="webrs-cat-act"
                            disabled={!!busy || catBusy}
                            onClick={() => installOrUpdate(it.name, "install")}
                          >
                            {busy === "install" ? "安装中…" : "安装"}
                          </button>
                        )}
                        {state === "update" && (
                          <button
                            className="webrs-cat-act on"
                            disabled={!!busy || catBusy}
                            onClick={() => installOrUpdate(it.name, "update")}
                          >
                            {busy === "update" ? "更新中…" : "更新"}
                          </button>
                        )}
                      </div>
                    );
                  })}
                  {catalog.length === 0 && <div className="webrs-note">在线目录为空</div>}
                </div>
              )}
              {!catalog && !catBusy && (
                <div className="webrs-note">
                  点「检查更新」从 KazumiRules 拉取在线规则目录（带 6 小时缓存）
                </div>
              )}
            </div>
          )}

          <div className="webrs-mgr-tip">
            {kind === "maccms"
              ? "勾选后关闭本面板，搜索只查已勾选的采集源。一键测试用搜索框关键词（空则「少女」）。"
              : "勾选后关闭本面板，搜索只查已勾选的源；内置规则源删除后随启动恢复，采集源删除后可到「检查更新」重装。一键测试用搜索框关键词（空则「少女」）。"}
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
