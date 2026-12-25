// components/settings/danmuEngine/EngineProxyTab.tsx —— 内置弹幕引擎独立代理配置与连通测试面板。
// 支持 HTTP / HTTPS / SOCKS5 正向代理（含仅海外源分流与全流量模式）以及原生 PROXY_URL 兼容反代规则。
import { useCallback, useEffect, useState } from "react";
import {
  Check as IcoCheck,
  ChevronDown as IcoDown,
  ChevronRight as IcoRight,
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  Zap as IcoTest,
} from "@/components/icons";
import {
  fetchEngineProxyConfig,
  saveEngineProxyConfig,
  testEngineProxy,
} from "../../../lib/builtinDanmu/api";
import type {
  EngineProxyConfig,
  EngineProxyMode,
  EngineProxyProbeItem,
} from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import {
  SettingsGroup,
  SettingsRow,
  SettingsSegmented,
  SettingsSwitch,
} from "../SettingsControls";

const PROXY_MODE_OPTIONS: { value: EngineProxyMode; label: string }[] = [
  { value: "overseas", label: "仅海外源走代理" },
  { value: "all", label: "全部流量走代理" },
];

export function EngineProxyTab({
  canEdit,
  running,
  onSaved,
}: {
  canEdit: boolean;
  running: boolean;
  onSaved?: () => Promise<void>;
}) {
  const [cfg, setCfg] = useState<EngineProxyConfig>({
    enabled: false,
    mode: "overseas",
    server: "",
    extraNoProxy: "",
    reverseProxy: "",
  });
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [testing, setTesting] = useState(false);
  const [showServer, setShowServer] = useState(false);
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [probeResults, setProbeResults] = useState<EngineProxyProbeItem[] | null>(null);
  const [probeError, setProbeError] = useState("");

  const loadConfig = useCallback(async () => {
    setLoading(true);
    try {
      const data = await fetchEngineProxyConfig();
      setCfg(data);
      if (data.reverseProxy || data.extraNoProxy) {
        setShowAdvanced(true);
      }
    } catch (e) {
      showAppToast(`加载代理配置失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadConfig();
  }, [loadConfig]);

  const handleSave = async () => {
    if (!canEdit || saving) return;
    if (cfg.enabled && !cfg.server.trim()) {
      showAppToast("请先填写代理服务器地址");
      return;
    }
    setSaving(true);
    try {
      const saved = await saveEngineProxyConfig({
        ...cfg,
        server: cfg.server.trim(),
        extraNoProxy: cfg.extraNoProxy.trim(),
        reverseProxy: cfg.reverseProxy.trim(),
      });
      setCfg(saved);
      await onSaved?.();
      showAppToast(running ? "代理设置已保存并热生效" : "代理设置已保存");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleTest = async () => {
    if (!canEdit || testing) return;
    const srv = cfg.server.trim();
    if (!srv) {
      showAppToast("请先填写代理服务器地址");
      return;
    }
    setTesting(true);
    setProbeResults(null);
    setProbeError("");
    try {
      const res = await testEngineProxy(srv);
      setProbeResults(res.results);
      if (res.ok) {
        showAppToast("代理连通正常");
      } else {
        showAppToast("代理探测未连通，请检查地址与端口");
      }
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      setProbeError(msg);
      showAppToast(`测试失败：${msg}`);
    } finally {
      setTesting(false);
    }
  };

  return (
    <div className="dme-tab-pane">
      <SettingsGroup
        title="正向网络代理"
        action={
          canEdit && (
            <div className="spg-inline-group">
              <button
                type="button"
                className="spg-btn"
                disabled={testing || loading || !cfg.server.trim()}
                onClick={() => void handleTest()}
              >
                <IcoTest size={13} />
                <span>{testing ? "测试中…" : "测试连通性"}</span>
              </button>
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={saving || loading}
                onClick={() => void handleSave()}
              >
                <IcoCheck size={13} />
                <span>{saving ? "保存中…" : "保存代理设置"}</span>
              </button>
            </div>
          )
        }
      >
        <SettingsRow
          label="启用正向代理"
          control={
            <SettingsSwitch
              ariaLabel="启用正向代理"
              checked={cfg.enabled}
              disabled={!canEdit || loading}
              onChange={(next) => setCfg((prev) => ({ ...prev, enabled: next }))}
            />
          }
        />

        <SettingsRow
          label="分流策略"
          stack
          control={
            <SettingsSegmented<EngineProxyMode>
              ariaLabel="代理分流策略"
              value={cfg.mode}
              options={PROXY_MODE_OPTIONS}
              onChange={(mode) => {
                if (canEdit) setCfg((prev) => ({ ...prev, mode }));
              }}
            />
          }
        />

        <div className="spg-row is-block">
          <div className="dme-field-title-wrap">
            <span className="dme-field-title">代理服务器地址</span>
            <span className="dme-env-tag">HTTP / HTTPS / SOCKS5</span>
          </div>
          <div className="spg-input-row">
            <input
              type={showServer ? "text" : "password"}
              className="spg-input"
              value={cfg.server}
              disabled={!canEdit || loading}
              placeholder="例如 http://192.168.31.1:7890 或 socks5://192.168.31.1:7891"
              onChange={(e) => setCfg((prev) => ({ ...prev, server: e.target.value }))}
            />
            <button
              type="button"
              className="spg-btn"
              onClick={() => setShowServer((v) => !v)}
              aria-label={showServer ? "隐藏地址" : "显示地址"}
            >
              {showServer ? <IcoEyeOff size={14} /> : <IcoEye size={14} />}
            </button>
          </div>
          {cfg.enabled && cfg.effectiveUrl && /^socks5/i.test(cfg.server) && (
            <div className="dme-sub-label">已自动启用本地 SOCKS5 桥接通道</div>
          )}
          {probeError && <div className="spg-feedback err">{probeError}</div>}
          {probeResults && probeResults.length > 0 && (
            <div className="dme-list-stack">
              {probeResults.map((item) => (
                <div className="dme-item-row" key={item.name}>
                  <div className="dme-item-main">
                    <div className="dme-item-title">{item.name}</div>
                    <div className="dme-item-sub">
                      {item.ok
                        ? `HTTP ${item.statusCode} / ${item.latencyMs} ms`
                        : item.error || "连接失败"}
                    </div>
                  </div>
                  <span className={`dme-status-badge${item.ok ? " is-ok" : " is-err"}`}>
                    {item.ok ? "连通" : "失败"}
                  </span>
                </div>
              ))}
            </div>
          )}
        </div>
      </SettingsGroup>

      <SettingsGroup
        title="高级与反代规则"
        action={
          <button
            type="button"
            className="spg-link-btn"
            onClick={() => setShowAdvanced((v) => !v)}
          >
            {showAdvanced ? <IcoDown size={14} /> : <IcoRight size={14} />}
            <span>{showAdvanced ? "收起" : "展开"}</span>
          </button>
        }
      >
        {showAdvanced && (
          <>
            <div className="spg-row is-block">
              <div className="dme-field-title-wrap">
                <span className="dme-field-title">额外直连白名单</span>
                <span className="dme-env-tag">NO_PROXY</span>
              </div>
              <input
                type="text"
                className="spg-input"
                value={cfg.extraNoProxy}
                disabled={!canEdit || loading}
                placeholder="逗号分隔域名或网段，如 example.com,10.0.0.0/8"
                onChange={(e) => setCfg((prev) => ({ ...prev, extraNoProxy: e.target.value }))}
              />
            </div>

            <div className="spg-row is-block">
              <div className="dme-field-title-wrap">
                <span className="dme-field-title">专用 / 万能反代地址</span>
                <span className="dme-env-tag">PROXY_URL</span>
              </div>
              <input
                type="text"
                className="spg-input"
                value={cfg.reverseProxy}
                disabled={!canEdit || loading}
                placeholder="兼容上游规则，如 bahamut@https://proxy.example.com 或 @https://worker.example.com"
                onChange={(e) => setCfg((prev) => ({ ...prev, reverseProxy: e.target.value }))}
              />
            </div>
          </>
        )}
      </SettingsGroup>
    </div>
  );
}
