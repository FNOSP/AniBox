// components/settings/iptvEngine/IptvProxyTab.tsx —— 直播源网络代理（支持一键共享弹幕引擎代理）与 EPG 节目单配置。
import { useEffect, useState } from "react";
import { Check as IcoCheck, Wifi as IcoWifi } from "@/components/icons";
import { testIptvProxy } from "../../../lib/iptvEngine/api";
import type { IptvEngineConfig, IptvProxyProbeItem } from "../../../lib/iptvEngine/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

export function IptvProxyTab({
  canEdit,
  config,
  danmuProxyReady,
  saving,
  onSaveConfig,
}: {
  canEdit: boolean;
  config: IptvEngineConfig;
  danmuProxyReady: boolean;
  saving: boolean;
  onSaveConfig: (next: IptvEngineConfig, toastText: string) => Promise<void>;
}) {
  const [followDanmu, setFollowDanmu] = useState(config.proxy.followDanmuProxy);
  const [enabled, setEnabled] = useState(config.proxy.enabled);
  const [server, setServer] = useState(config.proxy.server);
  const [mode, setMode] = useState<"selected" | "all">(config.proxy.mode);
  const [epgText, setEpgText] = useState((config.epgUrls || []).join("\n"));

  const [testing, setTesting] = useState(false);
  const [probeVia, setProbeVia] = useState(false);
  const [results, setResults] = useState<IptvProxyProbeItem[]>([]);

  useEffect(() => {
    setFollowDanmu(config.proxy.followDanmuProxy);
    setEnabled(config.proxy.enabled);
    setServer(config.proxy.server);
    setMode(config.proxy.mode);
    setEpgText((config.epgUrls || []).join("\n"));
  }, [config]);

  const handleSave = async () => {
    if (!canEdit || saving) return;
    const epgUrls = epgText
      .split(/\r?\n/)
      .map((s) => s.trim())
      .filter(Boolean);
    await onSaveConfig(
      {
        ...config,
        epgUrls,
        proxy: {
          followDanmuProxy: followDanmu,
          enabled,
          server: server.trim(),
          mode,
        },
      },
      "已保存代理与 EPG 配置",
    );
  };

  const handleTest = async () => {
    if (testing) return;
    setTesting(true);
    setResults([]);
    try {
      const res = await testIptvProxy({
        followDanmuProxy: followDanmu,
        server: enabled ? server.trim() : "",
      });
      setProbeVia(res.via);
      setResults(res.results);
    } catch (e) {
      showAppToast(`测试失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setTesting(false);
    }
  };

  return (
    <div className="dme-tab-pane">
      <SettingsGroup
        title="网络代理"
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={testing}
              onClick={() => void handleTest()}
            >
              <IcoWifi size={13} />
              <span>{testing ? "探测中…" : "测试连通性"}</span>
            </button>
            {canEdit && (
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={saving}
                onClick={() => void handleSave()}
              >
                <IcoCheck size={13} />
                <span>{saving ? "保存中…" : "保存配置"}</span>
              </button>
            )}
          </div>
        }
      >
        <SettingsRow
          label="复用内置弹幕引擎代理"
          value={danmuProxyReady ? "弹幕引擎代理已就绪" : "弹幕引擎未配置代理"}
          control={
            <SettingsSwitch
              ariaLabel="复用内置弹幕引擎代理"
              checked={followDanmu}
              disabled={!canEdit}
              onChange={setFollowDanmu}
            />
          }
        />

        <SettingsRow
          label="启用独立代理"
          control={
            <SettingsSwitch
              ariaLabel="启用独立代理"
              checked={enabled}
              disabled={!canEdit}
              onChange={setEnabled}
            />
          }
        />

        <SettingsRow
          label="代理作用范围"
          control={
            <select
              className="spg-input"
              style={{ width: 220 }}
              disabled={!canEdit}
              value={mode}
              onChange={(e) => setMode(e.target.value === "all" ? "all" : "selected")}
            >
              <option value="selected">仅勾选走代理的订阅源（推荐）</option>
              <option value="all">全部订阅源与测活流量</option>
            </select>
          }
        />

        <SettingsRow
          label="独立代理服务器地址"
          stack
          control={
            <input
              className="spg-input"
              disabled={!canEdit || !enabled}
              placeholder="支持 http://、https://、socks5://、socks5h://（如 socks5://127.0.0.1:7890）"
              value={server}
              onChange={(e) => setServer(e.target.value)}
            />
          }
        />

        {results.length > 0 && (
          <div className="spg-row is-block">
            <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
              <span className="spg-val-muted">
                探测链路：{probeVia ? "经代理通道" : "本机直连"}
              </span>
              {results.map((r) => (
                <div
                  key={r.target}
                  className={`iptv-test-banner ${r.ok ? "is-ok" : "is-err"}`}
                >
                  <span>{r.name}</span>
                  <span>
                    {r.ok
                      ? `HTTP ${r.statusCode} ${r.latencyMs}ms`
                      : `${r.error || `HTTP ${r.statusCode}`} ${r.latencyMs}ms`}
                  </span>
                </div>
              ))}
            </div>
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title="EPG 电子节目单（可选）">
        <div className="spg-row is-block">
          <div className="dme-form-cell">
            <label className="dme-form-label">
              EPG XML 地址（每行一条，支持 .xml 与 .xml.gz，自动与订阅源内置 EPG 合并）
            </label>
            <textarea
              className="iptv-textarea"
              disabled={!canEdit}
              placeholder="https://epg.112114.xyz/pp.xml"
              value={epgText}
              onChange={(e) => setEpgText(e.target.value)}
            />
          </div>
        </div>
      </SettingsGroup>
    </div>
  );
}
