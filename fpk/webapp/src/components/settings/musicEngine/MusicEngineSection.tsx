// components/settings/musicEngine/MusicEngineSection.tsx —— 「音乐在线源」Web 端服务端管理面板。
// 统一由 AniBox 服务端托管在线音乐源协议、音质与自定义上游接口，供手机端与桌面端通过 ABK1_ 授权码直连消费。
import { useCallback, useEffect, useState } from "react";
import { Copy as IcoCopy, RefreshCw as IcoRefresh, Zap as IcoTest } from "@/components/icons";
import { copyTextWithToast } from "../../../lib/builtinDanmu/logParser";
import {
  fetchMusicOnlineStatus,
  saveMusicOnlineConfig,
  testMusicOnlineSource,
  type MusicOnlineConfigInfo,
} from "../../../lib/musicOnlineApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

const SOURCE_OPTIONS = [
  { value: "netease", label: "网易云音乐（推荐）" },
  { value: "tencent", label: "QQ 音乐" },
  { value: "kugou", label: "酷狗音乐" },
  { value: "kuwo", label: "酷我音乐" },
  { value: "migu", label: "咪咕音乐" },
  { value: "joox", label: "JOOX" },
  { value: "ytmusic", label: "YouTube Music" },
  { value: "tidal", label: "Tidal" },
];

const QUALITY_OPTIONS: Array<{ value: MusicOnlineConfigInfo["quality"]; label: string }> = [
  { value: "128", label: "标准 128 kbps" },
  { value: "192", label: "较高 192 kbps" },
  { value: "320", label: "极高 320 kbps" },
  { value: "740", label: "无损 FLAC (740k)" },
  { value: "999", label: "母带 Hi-Res (999k)" },
];

export function MusicEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [cfg, setCfg] = useState<MusicOnlineConfigInfo>({
    enabled: true,
    provider: "gdstudio",
    source: "netease",
    customApi: "",
    quality: "320",
  });
  const [endpoint, setEndpoint] = useState("/api/v1/music-online");
  const [busy, setBusy] = useState(false);
  const [testing, setTesting] = useState(false);
  const [testMsg, setTestMsg] = useState("");

  const reload = useCallback(async () => {
    try {
      const st = await fetchMusicOnlineStatus();
      setCfg(st.config);
      setEndpoint(st.endpoint);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reload();
  }, [reload, refreshSeq]);

  const persist = async (next: MusicOnlineConfigInfo, toastText?: string) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const saved = await saveMusicOnlineConfig(next);
      setCfg(saved);
      if (toastText) showAppToast(toastText);
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleTest = async () => {
    if (testing) return;
    setTesting(true);
    setTestMsg("");
    try {
      const res = await testMusicOnlineSource("晴天");
      if (res.ok) {
        const msg = `连通正常（返回 ${res.count ?? 0} 首，耗时 ${res.latency ?? 0} ms）`;
        setTestMsg(msg);
        showAppToast(msg);
      } else {
        const msg = `连通失败：${res.error || "上游不可用"}`;
        setTestMsg(msg);
        showAppToast(msg);
      }
    } catch (e) {
      const msg = `测试异常：${e instanceof Error ? e.message : String(e)}`;
      setTestMsg(msg);
      showAppToast(msg);
    } finally {
      setTesting(false);
    }
  };

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const fullEndpoint = `${origin}${endpoint}`;

  return (
    <div className="spg-section">
      <SettingsGroup title="服务端在线音乐源">
        <SettingsRow
          label="启用在线音乐源"
          value="由 NAS 服务端代理在线搜歌、封面、歌词与防盗链音频流"
          control={
            <SettingsSwitch
              checked={cfg.enabled}
              ariaLabel="启用在线音乐源"
              disabled={!canEditSources || busy}
              onChange={(next) =>
                void persist({ ...cfg, enabled: next }, next ? "已开启在线音乐源" : "已关闭在线音乐源")
              }
            />
          }
        />

        <SettingsRow
          label="接口协议"
          value="默认使用社区 GDStudio 聚合源，也可切换自建 Meting 接口"
          control={
            <select
              className="spg-select"
              value={cfg.provider}
              disabled={!canEditSources || busy}
              onChange={(e) =>
                void persist(
                  { ...cfg, provider: e.target.value === "meting" ? "meting" : "gdstudio" },
                  "已更新音源协议",
                )
              }
            >
              <option value="gdstudio">GDStudio 聚合协议</option>
              <option value="meting">Meting 兼容协议</option>
            </select>
          }
        />

        <SettingsRow
          label="默认音源平台"
          value="手机端未指定音源时默认检索的平台"
          control={
            <select
              className="spg-select"
              value={cfg.source}
              disabled={!canEditSources || busy}
              onChange={(e) => void persist({ ...cfg, source: e.target.value }, "已切换默认音源")}
            >
              {SOURCE_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          }
        />

        <SettingsRow
          label="默认音质档位"
          value="无损不可用时由上游自动回落至最高可用码率"
          control={
            <select
              className="spg-select"
              value={cfg.quality}
              disabled={!canEditSources || busy}
              onChange={(e) =>
                void persist(
                  { ...cfg, quality: e.target.value as MusicOnlineConfigInfo["quality"] },
                  "已更新音质偏好",
                )
              }
            >
              {QUALITY_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
          }
        />

        <SettingsRow
          label="自定义接口地址"
          value="留空使用内置 GDStudio 接口，填 http(s):// 地址可覆写"
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <input
                type="text"
                className="spg-input"
                style={{ width: 240 }}
                placeholder="https://music-api.gdstudio.xyz/api.php"
                value={cfg.customApi}
                disabled={!canEditSources || busy}
                onChange={(e) => setCfg((prev) => ({ ...prev, customApi: e.target.value }))}
                onBlur={() => void persist(cfg, "已保存接口地址")}
              />
              <button
                type="button"
                className="spg-btn"
                disabled={testing}
                onClick={() => void handleTest()}
              >
                <IcoTest size={14} />
                <span>{testing ? "测试中…" : "测试连通"}</span>
              </button>
            </div>
          }
        />
      </SettingsGroup>

      <SettingsGroup title="跨端接入地址">
        <SettingsRow
          label="手机端 / 桌面端统一入口"
          value={testMsg || "手机端配对 AniBox NAS 增强服务后自动接入，无需重复配置"}
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <code className="spg-code">{fullEndpoint}</code>
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(fullEndpoint, "已复制音乐在线源地址")}
              >
                <IcoCopy size={14} />
                <span>复制</span>
              </button>
              <button type="button" className="spg-btn" onClick={() => void reload()}>
                <IcoRefresh size={14} />
              </button>
            </div>
          }
        />
      </SettingsGroup>
    </div>
  );
}
