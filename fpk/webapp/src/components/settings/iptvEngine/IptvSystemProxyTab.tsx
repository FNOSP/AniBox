// components/settings/iptvEngine/IptvSystemProxyTab.tsx —— 全量系统配置、网络代理（支持一键复用弹幕代理与实测）与配置备份。
import { useCallback, useEffect, useRef, useState } from "react";
import {
  Check as IcoCheck,
  Download as IcoDownload,
  RefreshCw as IcoSync,
  Upload as IcoUpload,
  Wifi as IcoWifi,
} from "@/components/icons";
import {
  exportIptvConfigBackup,
  fetchIptvSystemConfig,
  importIptvConfigBackup,
  saveIptvSystemConfig,
  syncDanmuProxyToIptv,
  testIptvUpstreamProxy,
} from "../../../lib/builtinIptv/api";
import type { AkiraProxyTestResult, AkiraSystemConfig } from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

export function IptvSystemProxyTab({
  canEdit,
  running,
  danmuProxyReady,
  refreshTick,
  onSaved,
}: {
  canEdit: boolean;
  running: boolean;
  danmuProxyReady: boolean;
  refreshTick: number;
  onSaved?: () => Promise<void>;
}) {
  const [cfg, setCfg] = useState<AkiraSystemConfig>({});
  const [saving, setSaving] = useState(false);
  const [testingProxy, setTestingProxy] = useState(false);
  const [proxyResult, setProxyResult] = useState<AkiraProxyTestResult | null>(null);
  const fileRef = useRef<HTMLInputElement | null>(null);

  const load = useCallback(async () => {
    if (!running) return;
    try {
      const data = await fetchIptvSystemConfig();
      setCfg(data);
    } catch (e) {
      showAppToast(`加载系统配置失败：${e instanceof Error ? e.message : String(e)}`);
    }
  }, [running]);

  useEffect(() => {
    void load();
  }, [load, refreshTick]);

  const handleSave = async () => {
    if (!canEdit || saving) return;
    setSaving(true);
    try {
      await saveIptvSystemConfig({
        programInfoUpdateInterval: String(cfg.programInfoUpdateInterval ?? "6"),
        host: cfg.host ?? "",
        pass: cfg.pass ?? "",
        cctvLogoStyle: cfg.cctvLogoStyle || "dark",
        enableTvgNormalize: cfg.enableTvgNormalize !== false,
        enableDisplayNameUnify: cfg.enableDisplayNameUnify === true,
        enableClientDispatch: cfg.enableClientDispatch === true,
        refreshToken: cfg.refreshToken !== false,
        proxy: cfg.proxy ?? "",
      });
      showAppToast("系统配置已保存并热生效");
      await load();
      await onSaved?.();
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleTestProxy = async () => {
    if (testingProxy) return;
    setTestingProxy(true);
    setProxyResult(null);
    try {
      const res = await testIptvUpstreamProxy(String(cfg.proxy || ""));
      setProxyResult(res);
    } catch (e) {
      setProxyResult({ success: false, message: e instanceof Error ? e.message : String(e) });
    } finally {
      setTestingProxy(false);
    }
  };

  const handleSyncDanmuProxy = async () => {
    if (!canEdit || saving) return;
    setSaving(true);
    try {
      await syncDanmuProxyToIptv();
      showAppToast("已将弹幕引擎代理同步至直播源引擎");
      await load();
      await onSaved?.();
    } catch (e) {
      showAppToast(`同步失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleExport = async () => {
    try {
      const data = await exportIptvConfigBackup();
      const blob = new Blob([JSON.stringify(data, null, 2)], { type: "application/json" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `anibox-iptv-backup-${new Date().toISOString().slice(0, 10)}.json`;
      a.click();
      URL.revokeObjectURL(url);
      showAppToast("已导出配置备份");
    } catch (e) {
      showAppToast(`导出失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handleImportFile = async (file: File) => {
    if (!canEdit) return;
    try {
      const text = await file.text();
      const parsed = JSON.parse(text);
      await importIptvConfigBackup(parsed);
      showAppToast("配置备份导入成功");
      await load();
      await onSaved?.();
    } catch (e) {
      showAppToast(`导入失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  if (!running) {
    return (
      <SettingsGroup title="系统配置与代理">
        <div className="spg-row is-block">
          <span className="spg-val-muted">请先启动内置直播源引擎</span>
        </div>
      </SettingsGroup>
    );
  }

  return (
    <div className="dme-tab-pane">
      {/* ── 核心运行与分发设置 ── */}
      <SettingsGroup
        title="定时更新与系统参数"
        action={
          canEdit && (
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={saving}
              onClick={() => void handleSave()}
            >
              <IcoCheck size={13} />
              <span>{saving ? "保存中…" : "保存全部配置"}</span>
            </button>
          )
        }
      >
        <div className="spg-row is-block">
          <div className="dme-form-grid">
            <div className="dme-form-cell">
              <label className="dme-form-label">自动更新周期（小时，1 - 168，每天自动刷新建议 6 或 24）</label>
              <input
                type="number"
                min={1}
                max={168}
                className="spg-input"
                disabled={!canEdit}
                value={String(cfg.programInfoUpdateInterval ?? "6")}
                onChange={(e) =>
                  setCfg((p) => ({ ...p, programInfoUpdateInterval: e.target.value }))
                }
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">央视频 CCTV 台标样式</label>
              <select
                className="spg-input"
                disabled={!canEdit}
                value={cfg.cctvLogoStyle || "dark"}
                onChange={(e) => setCfg((p) => ({ ...p, cctvLogoStyle: e.target.value }))}
              >
                <option value="dark">深色卡片（默认）</option>
                <option value="light">浅色卡片</option>
                <option value="blue">央视蓝</option>
              </select>
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">订阅访问密码（可选，防公网裸奔）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="留空免密访问，填写后对外订阅自动附带密码段"
                value={cfg.pass ?? ""}
                onChange={(e) => setCfg((p) => ({ ...p, pass: e.target.value }))}
              />
            </div>
            <div className="dme-form-cell">
              <label className="dme-form-label">自定义公网访问基址（可选）</label>
              <input
                className="spg-input"
                disabled={!canEdit}
                placeholder="外网反代改写 Host 时填写，如 https://nas.example.com"
                value={cfg.host ?? ""}
                onChange={(e) => setCfg((p) => ({ ...p, host: e.target.value }))}
              />
            </div>
          </div>
        </div>

        <SettingsRow
          label="EPG 名称自动规范化（提升节目单匹配率）"
          control={
            <SettingsSwitch
              ariaLabel="EPG 名称自动规范化"
              checked={cfg.enableTvgNormalize !== false}
              disabled={!canEdit}
              onChange={(v) => setCfg((p) => ({ ...p, enableTvgNormalize: v }))}
            />
          }
        />
        <SettingsRow
          label="统一频道显示名称（配合频道别名合并同台）"
          control={
            <SettingsSwitch
              ariaLabel="统一频道显示名称"
              checked={cfg.enableDisplayNameUnify === true}
              disabled={!canEdit}
              onChange={(v) => setCfg((p) => ({ ...p, enableDisplayNameUnify: v }))}
            />
          }
        />
        <SettingsRow
          label="客户端就近取流分发"
          control={
            <SettingsSwitch
              ariaLabel="客户端就近取流分发"
              checked={cfg.enableClientDispatch === true}
              disabled={!canEdit}
              onChange={(v) => setCfg((p) => ({ ...p, enableClientDispatch: v }))}
            />
          }
        />
        <SettingsRow
          label="自动保活与刷新平台 Token"
          control={
            <SettingsSwitch
              ariaLabel="自动保活与刷新平台 Token"
              checked={cfg.refreshToken !== false}
              disabled={!canEdit}
              onChange={(v) => setCfg((p) => ({ ...p, refreshToken: v }))}
            />
          }
        />
      </SettingsGroup>

      {/* ── 网络代理（原生支持 HTTP / HTTPS / SOCKS5）── */}
      <SettingsGroup
        title="网络代理（海外模块与境外源专用）"
        action={
          <div className="spg-inline-group">
            {canEdit && danmuProxyReady && (
              <button
                type="button"
                className="spg-btn"
                disabled={saving}
                onClick={() => void handleSyncDanmuProxy()}
              >
                <IcoSync size={13} />
                <span>一键复用弹幕代理</span>
              </button>
            )}
            <button
              type="button"
              className="spg-btn"
              disabled={testingProxy}
              onClick={() => void handleTestProxy()}
            >
              <IcoWifi size={13} />
              <span>{testingProxy ? "测试中…" : "测试连通性"}</span>
            </button>
          </div>
        }
      >
        <SettingsRow
          label="代理服务器地址"
          stack
          control={
            <input
              className="spg-input"
              disabled={!canEdit}
              placeholder="支持 http://、https://、socks5://、socks5h://（如 socks5://127.0.0.1:7890）"
              value={cfg.proxy ?? ""}
              onChange={(e) => setCfg((p) => ({ ...p, proxy: e.target.value }))}
            />
          }
        />

        {Array.isArray(cfg.proxyModules) && cfg.proxyModules.length > 0 && (
          <div className="spg-row is-block">
            <div className="dme-meta-strip">
              <span className="dme-meta-chip">走代理模块</span>
              {cfg.proxyModules.map((pm) => (
                <span key={pm.id} className="dme-meta-chip">
                  {pm.name}
                </span>
              ))}
            </div>
          </div>
        )}

        {proxyResult && (
          <div className="spg-row is-block">
            <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
              {proxyResult.message && (
                <span className="spg-val-muted">{proxyResult.message}</span>
              )}
              {(proxyResult.results || []).map((r) => (
                <div
                  key={r.name}
                  className={`iptv-test-banner ${r.ok ? "is-ok" : "is-err"}`}
                >
                  <span>{r.name}</span>
                  <span>
                    {r.ok
                      ? `HTTP ${r.status || 200} ${r.ms ?? r.latencyMs ?? 0}ms`
                      : r.error || `HTTP ${r.status || "失败"}`}
                  </span>
                </div>
              ))}
            </div>
          </div>
        )}
      </SettingsGroup>

      {/* ── 配置备份导出 / 导入 ── */}
      {canEdit && (
        <SettingsGroup title="配置备份与恢复">
          <div className="spg-row is-block">
            <div className="spg-inline-group">
              <button type="button" className="spg-btn" onClick={() => void handleExport()}>
                <IcoDownload size={13} />
                <span>导出全部配置 JSON</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                onClick={() => fileRef.current?.click()}
              >
                <IcoUpload size={13} />
                <span>导入配置备份</span>
              </button>
              <input
                ref={fileRef}
                type="file"
                accept="application/json,.json"
                style={{ display: "none" }}
                onChange={(e) => {
                  const f = e.target.files?.[0];
                  if (f) void handleImportFile(f);
                  e.target.value = "";
                }}
              />
            </div>
          </div>
        </SettingsGroup>
      )}
    </div>
  );
}
