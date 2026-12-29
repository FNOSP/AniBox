// components/settings/iptvEngine/IptvModulesTab.tsx —— 139 个内置抓取模块（央视频/咪咕/卫视/地方台/体育/直播/电台）总控与动态配置。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  QrCode as IcoQr,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  SlidersHorizontal as IcoSliders,
} from "@/components/icons";
import {
  fetchIptvExtractors,
  postIptvExtractorsAction,
} from "../../../lib/builtinIptv/api";
import type {
  ExtractorConfigField,
  ExtractorModuleItem,
  ExtractorsStateData,
} from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";

export function IptvModulesTab({
  canEdit,
  running,
  refreshTick,
}: {
  canEdit: boolean;
  running: boolean;
  refreshTick: number;
}) {
  const [state, setState] = useState<ExtractorsStateData | null>(null);
  const [loading, setLoading] = useState(false);
  const [busyId, setBusyId] = useState("");
  const [region, setRegion] = useState("全部");
  const [onlyEnabled, setOnlyEnabled] = useState(false);
  const [query, setQuery] = useState("");
  const [expandedId, setExpandedId] = useState("");
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const load = useCallback(async () => {
    if (!running) return;
    setLoading(true);
    try {
      const data = await fetchIptvExtractors();
      setState(data);
    } catch (e) {
      showAppToast(`加载抓取模块失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, [running]);

  useEffect(() => {
    void load();
  }, [load, refreshTick]);

  const regions = useMemo(() => {
    const list = state?.modules || [];
    const seen = new Map<string, { area: boolean; count: number; enabled: number }>();
    for (const m of list) {
      const r = m.region || "其他";
      const cur = seen.get(r) || { area: !!m.regionIsArea, count: 0, enabled: 0 };
      cur.count += 1;
      if (m.enabled) cur.enabled += 1;
      seen.set(r, cur);
    }
    const entries = [...seen.entries()].sort((a, b) => {
      if (a[1].area !== b[1].area) return a[1].area ? -1 : 1;
      return b[1].enabled - a[1].enabled || a[0].localeCompare(b[0], "zh-CN");
    });
    return entries.map(([name, info]) => ({ name, ...info }));
  }, [state]);

  const filteredModules = useMemo(() => {
    const list = state?.modules || [];
    const kw = query.trim().toLowerCase();
    return list.filter((m) => {
      if (onlyEnabled && !m.enabled) return false;
      if (region !== "全部" && (m.region || "其他") !== region) return false;
      if (
        kw &&
        !`${m.name} ${m.id} ${m.region} ${m.description}`.toLowerCase().includes(kw)
      ) {
        return false;
      }
      return true;
    });
  }, [state, region, onlyEnabled, query]);

  const totalEnabled = useMemo(
    () => (state?.modules || []).filter((m) => m.enabled).length,
    [state],
  );
  const totalChannels = useMemo(
    () => (state?.modules || []).reduce((acc, m) => acc + (m.health?.channelCount || 0), 0),
    [state],
  );

  const doToggleModule = async (mod: ExtractorModuleItem, next: boolean) => {
    if (!canEdit || busyId) return;
    setBusyId(mod.id);
    try {
      const data = (await postIptvExtractorsAction({
        action: "toggleModule",
        id: mod.id,
        enabled: next,
      })) as ExtractorsStateData;
      if (data?.modules) setState(data);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      showAppToast(`${next ? "已启用" : "已停用"}「${mod.name}」`);
    } catch (e) {
      showAppToast(`切换失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusyId("");
    }
  };

  const handleToggleModule = (mod: ExtractorModuleItem, next: boolean) => {
    if (!canEdit || busyId) return;
    if (next) {
      askConfirmEnable(
        `直播抓取模块「${mod.name}」`,
        () => doToggleModule(mod, true),
        mod.description || "启用后将由本机抓取该第三方平台公开直播频道流。",
      );
      return;
    }
    void doToggleModule(mod, false);
  };

  const handleRefreshModule = async (mod: ExtractorModuleItem) => {
    if (!canEdit || busyId) return;
    setBusyId(`ref_${mod.id}`);
    try {
      const data = (await postIptvExtractorsAction({
        action: "refresh",
        id: mod.id,
      })) as ExtractorsStateData;
      if (data?.modules) setState(data);
      showAppToast(`已触发「${mod.name}」后台抓取`);
    } catch (e) {
      showAppToast(`抓取失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusyId("");
    }
  };

  const doToggleContentFlag = async (
    key: "enableBuiltInSources" | "enableBuiltInSubscriptions",
    next: boolean,
  ) => {
    if (!canEdit || busyId) return;
    setBusyId(key);
    try {
      const data = (await postIptvExtractorsAction({
        action: "contentFlag",
        key,
        enabled: next,
      })) as ExtractorsStateData;
      if (data?.modules) setState(data);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      showAppToast("已更新内容来源开关");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusyId("");
    }
  };

  const handleToggleContentFlag = (
    key: "enableBuiltInSources" | "enableBuiltInSubscriptions",
    next: boolean,
  ) => {
    if (!canEdit || busyId) return;
    if (next) {
      const label =
        key === "enableBuiltInSources"
          ? "内置直播单频道源"
          : "内置直播订阅源";
      askConfirmEnable(
        label,
        () => doToggleContentFlag(key, true),
        "开启后将加载第三方直播频道地址并纳入播放列表。",
      );
      return;
    }
    void doToggleContentFlag(key, false);
  };

  if (!running) {
    return (
      <SettingsGroup title="内置抓取模块">
        <div className="spg-row is-block">
          <span className="spg-val-muted">请先在上方启动内置直播源引擎</span>
        </div>
      </SettingsGroup>
    );
  }

  return (
    <div className="dme-tab-pane">
      {/* ── 内容来源总开关 ── */}
      <SettingsGroup title="内置内容来源">
        <SettingsRow
          label="启用内置单频道源（精选独立频道）"
          control={
            <SettingsSwitch
              ariaLabel="启用内置单频道源"
              checked={!!state?.contentFlags?.enableBuiltInSources}
              disabled={!canEdit || busyId === "enableBuiltInSources"}
              onChange={(v) => void handleToggleContentFlag("enableBuiltInSources", v)}
            />
          }
        />
        <SettingsRow
          label="启用内置订阅源（维护者策展频道列表）"
          control={
            <SettingsSwitch
              ariaLabel="启用内置订阅源"
              checked={!!state?.contentFlags?.enableBuiltInSubscriptions}
              disabled={!canEdit || busyId === "enableBuiltInSubscriptions"}
              onChange={(v) => void handleToggleContentFlag("enableBuiltInSubscriptions", v)}
            />
          }
        />
      </SettingsGroup>

      {/* ── 全部内置抓取模块 ── */}
      <SettingsGroup
        title={`抓取模块（已启用 ${totalEnabled} / ${state?.modules.length ?? 0}，模块频道 ${totalChannels}）`}
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className={`spg-btn${onlyEnabled ? " is-primary" : ""}`}
              onClick={() => setOnlyEnabled((v) => !v)}
            >
              <span>{onlyEnabled ? "显示全部" : "仅看已启用"}</span>
            </button>
            <button
              type="button"
              className="spg-btn"
              disabled={loading}
              onClick={() => void load()}
            >
              <IcoRefresh size={13} />
              <span>{loading ? "加载中…" : "刷新"}</span>
            </button>
          </div>
        }
      >
        <div className="spg-row is-block">
          <div className="dme-toolbar" style={{ marginBottom: 10 }}>
            <div className="dme-search-box">
              <IcoSearch size={14} className="dme-search-ico" />
              <input
                className="dme-search-input"
                placeholder="搜索模块名称、地区（如 央视频、咪咕、抖音、广东、广播）"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
            </div>
          </div>
          <div className="dme-cat-bar">
            <button
              type="button"
              className={`dme-meta-chip${region === "全部" ? " is-ok" : ""}`}
              style={{ cursor: "pointer" }}
              onClick={() => setRegion("全部")}
            >
              全部地区
            </button>
            {regions.map((r) => (
              <button
                key={r.name}
                type="button"
                className={`dme-meta-chip${region === r.name ? " is-ok" : ""}`}
                style={{ cursor: "pointer" }}
                onClick={() => setRegion(region === r.name ? "全部" : r.name)}
              >
                {r.name} {r.enabled}/{r.count}
              </button>
            ))}
          </div>
        </div>

        <div className="iptv-src-list">
          {filteredModules.map((mod) => {
            const expanded = expandedId === mod.id;
            const healthStatus = mod.health?.status || "idle";
            const hasConfig = (mod.configSchema || []).some((f) => !f.hidden) || mod.refreshConfigurable;
            return (
              <div key={mod.id} className={`iptv-src-item${mod.enabled ? "" : " is-disabled"}`}>
                <div className="iptv-src-top">
                  <div className="iptv-src-main">
                    <div className="iptv-src-title-row">
                      <span className="iptv-src-name">{mod.name}</span>
                      <span className="iptv-tag">{mod.region || "其他"}</span>
                      {mod.outbound === "proxy" && (
                        <span className="iptv-tag is-accent">走代理</span>
                      )}
                      {mod.enabled && (mod.health?.channelCount ?? 0) > 0 && (
                        <span className="iptv-tag is-ok">{mod.health.channelCount} 频道</span>
                      )}
                      {mod.enabled && healthStatus === "failed" && (
                        <span className="iptv-tag is-err" title={mod.health?.lastError}>
                          抓取异常
                        </span>
                      )}
                      {mod.health?.credentialRejected && (
                        <span className="iptv-tag is-err">凭证失效</span>
                      )}
                    </div>
                    {mod.description && (
                      <div className="iptv-preset-desc">{mod.description}</div>
                    )}
                    {mod.enabled && mod.health?.lastError && healthStatus === "failed" && (
                      <div className="iptv-preset-desc" style={{ color: "var(--bad, #ff453a)" }}>
                        {mod.health.lastError}
                      </div>
                    )}
                  </div>

                  <div className="iptv-src-actions">
                    <SettingsSwitch
                      ariaLabel={`启用 ${mod.name}`}
                      checked={mod.enabled}
                      disabled={!canEdit || busyId === mod.id}
                      onChange={(v) => void handleToggleModule(mod, v)}
                    />
                    {canEdit && mod.enabled && (
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={busyId === `ref_${mod.id}`}
                        onClick={() => void handleRefreshModule(mod)}
                      >
                        <IcoRefresh size={13} />
                        <span>抓取</span>
                      </button>
                    )}
                    {canEdit && hasConfig && (
                      <button
                        type="button"
                        className="spg-btn"
                        onClick={() => setExpandedId(expanded ? "" : mod.id)}
                      >
                        <IcoSliders size={13} />
                        <span>{expanded ? "收起" : "配置"}</span>
                      </button>
                    )}
                  </div>
                </div>

                {expanded && canEdit && (
                  <ModuleConfigEditor
                    module={mod}
                    onSaved={(nextState) => {
                      if (nextState) setState(nextState);
                      window.dispatchEvent(new Event("anibox:iptv-changed"));
                    }}
                  />
                )}
              </div>
            );
          })}
          {filteredModules.length === 0 && (
            <div className="spg-row is-block">
              <span className="spg-val-muted">未匹配到符合条件的抓取模块</span>
            </div>
          )}
        </div>
      </SettingsGroup>
      {confirmModal}
    </div>
  );
}

function ModuleConfigEditor({
  module,
  onSaved,
}: {
  module: ExtractorModuleItem;
  onSaved: (next?: ExtractorsStateData) => void;
}) {
  const visibleFields = useMemo(
    () => (module.configSchema || []).filter((f) => !f.hidden),
    [module.configSchema],
  );

  const [values, setValues] = useState<Record<string, unknown>>(() => {
    const init: Record<string, unknown> = {};
    for (const f of visibleFields) {
      if (f.secret || f.type === "password" || f.type === "secret") {
        init[f.key] = "";
      } else {
        init[f.key] = module.config?.[f.key] ?? f.default ?? "";
      }
    }
    return init;
  });
  const [refreshMinutes, setRefreshMinutes] = useState(module.refreshMinutes);
  const [saving, setSaving] = useState(false);

  // 可选扫码登录支持（如咪咕、部分平台模块）
  const [qrDataUrl, setQrDataUrl] = useState("");
  const [qrStatus, setQrStatus] = useState("");
  const pollRef = useRef<number | null>(null);

  useEffect(() => {
    return () => {
      if (pollRef.current) window.clearInterval(pollRef.current);
    };
  }, []);

  const handleSave = async () => {
    if (saving) return;
    setSaving(true);
    try {
      const payloadCfg: Record<string, unknown> = {};
      for (const f of visibleFields) {
        const val = values[f.key];
        if ((f.secret || f.type === "password" || f.type === "secret") && val === "") {
          continue; // 空串表示保留原密钥
        }
        payloadCfg[f.key] = val;
      }
      const res = (await postIptvExtractorsAction({
        action: "saveConfig",
        id: module.id,
        config: payloadCfg,
        refreshMinutes: module.refreshConfigurable ? refreshMinutes : undefined,
      })) as ExtractorsStateData;
      showAppToast(`已保存「${module.name}」配置`);
      onSaved(res?.modules ? res : undefined);
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleStartQrLogin = async () => {
    try {
      setQrStatus("正在生成登录二维码…");
      const res = (await postIptvExtractorsAction({
        action: "loginStart",
        id: module.id,
      })) as Record<string, unknown>;
      const img = String(res.qrDataUrl || res.qrcode || res.qr || "");
      const key = String(res.key || res.token || "");
      if (!img) {
        setQrStatus(String(res.message || "该模块暂不支持扫码登录"));
        return;
      }
      setQrDataUrl(img);
      setQrStatus("请使用对应 App 扫码确认登录");
      if (pollRef.current) window.clearInterval(pollRef.current);
      pollRef.current = window.setInterval(async () => {
        try {
          const pr = (await postIptvExtractorsAction({
            action: "loginPoll",
            id: module.id,
            key,
          })) as Record<string, unknown>;
          if (pr.done || pr.status === "ok" || pr.loggedIn) {
            if (pollRef.current) window.clearInterval(pollRef.current);
            setQrDataUrl("");
            setQrStatus("扫码登录成功，凭证已自动写入");
            showAppToast(`「${module.name}」扫码登录成功`);
            onSaved();
          } else if (pr.expired || pr.status === "expired") {
            if (pollRef.current) window.clearInterval(pollRef.current);
            setQrStatus("二维码已过期，请重新生成");
          }
        } catch {
          /* ignore */
        }
      }, 2500);
    } catch (e) {
      setQrStatus(`扫码登录不可用：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const renderField = (field: ExtractorConfigField) => {
    const val = values[field.key];
    const isSecret = field.secret || field.type === "password" || field.type === "secret";
    const isBool = field.type === "boolean" || typeof field.default === "boolean";
    const isSelect = field.type === "select" || (Array.isArray(field.options) && field.options.length > 0);
    const isNumber = field.type === "number";

    if (isBool) {
      return (
        <div key={field.key} className="dme-form-cell">
          <label className="dme-form-label">{field.label || field.key}</label>
          <div style={{ paddingTop: 4 }}>
            <SettingsSwitch
              ariaLabel={field.label || field.key}
              checked={Boolean(val)}
              onChange={(v) => setValues((p) => ({ ...p, [field.key]: v }))}
            />
          </div>
        </div>
      );
    }

    if (isSelect && field.options) {
      return (
        <div key={field.key} className="dme-form-cell">
          <label className="dme-form-label">{field.label || field.key}</label>
          <select
            className="spg-input"
            value={String(val ?? "")}
            onChange={(e) => {
              const raw = e.target.value;
              setValues((p) => ({
                ...p,
                [field.key]: typeof field.default === "number" ? Number(raw) : raw,
              }));
            }}
          >
            {field.options.map((opt) => {
              const ov = typeof opt === "object" ? String(opt.value) : String(opt);
              const ol = typeof opt === "object" ? opt.label : String(opt);
              return (
                <option key={ov} value={ov}>
                  {ol}
                </option>
              );
            })}
          </select>
        </div>
      );
    }

    return (
      <div key={field.key} className="dme-form-cell">
        <label className="dme-form-label">
          {field.label || field.key}
          {isSecret && module.secretsSet?.[field.key] ? "（已设置，留空不修改）" : ""}
        </label>
        <input
          type={isSecret ? "password" : isNumber ? "number" : "text"}
          className="spg-input"
          placeholder={
            isSecret && module.secretHints?.[field.key]
              ? module.secretHints[field.key]
              : field.placeholder || ""
          }
          value={String(val ?? "")}
          onChange={(e) =>
            setValues((p) => ({
              ...p,
              [field.key]: isNumber ? Number(e.target.value) : e.target.value,
            }))
          }
        />
      </div>
    );
  };

  return (
    <div className="iptv-src-adv">
      <div className="dme-form-grid">
        {visibleFields.map(renderField)}
        {module.refreshConfigurable && (
          <div className="dme-form-cell">
            <label className="dme-form-label">
              刷新周期（分钟，{module.minRefreshMinutes} - {module.maxRefreshMinutes}）
            </label>
            <input
              type="number"
              className="spg-input"
              min={module.minRefreshMinutes}
              max={module.maxRefreshMinutes}
              value={refreshMinutes}
              onChange={(e) => setRefreshMinutes(Number(e.target.value) || module.defaultRefreshMinutes)}
            />
          </div>
        )}
      </div>

      {qrDataUrl && (
        <div style={{ display: "flex", alignItems: "center", gap: 12, padding: "6px 0" }}>
          <img
            src={qrDataUrl}
            alt="登录二维码"
            style={{ width: 120, height: 120, borderRadius: 8, background: "#fff", padding: 4 }}
          />
          <span className="spg-val-muted">{qrStatus}</span>
        </div>
      )}
      {!qrDataUrl && qrStatus && <div className="spg-val-muted">{qrStatus}</div>}

      <div className="dme-toolbar">
        <div>
          {module.helper && (
            <button type="button" className="spg-btn" onClick={() => void handleStartQrLogin()}>
              <IcoQr size={13} />
              <span>扫码登录</span>
            </button>
          )}
        </div>
        <button
          type="button"
          className="spg-btn is-primary"
          disabled={saving}
          onClick={() => void handleSave()}
        >
          <IcoCheck size={13} />
          <span>{saving ? "保存中…" : "保存模块配置"}</span>
        </button>
      </div>
    </div>
  );
}
