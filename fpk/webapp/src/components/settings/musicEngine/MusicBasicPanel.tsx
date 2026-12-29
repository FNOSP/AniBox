// components/settings/musicEngine/MusicBasicPanel.tsx —— 音乐源引擎核心策略与跨端入口面板。
import { useState } from "react";
import { Copy as IcoCopy, RefreshCw as IcoRefresh, Zap as IcoTest } from "@/components/icons";
import { copyTextWithToast } from "../../../lib/builtinDanmu/logParser";
import {
  testMusicOnlineSource,
  type MusicOnlineConfigInfo,
} from "../../../lib/musicOnlineApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

const SOURCE_OPTIONS = [
  { value: "all", label: "全平台并发聚合（推荐）" },
  { value: "netease", label: "网易云音乐" },
  { value: "tencent", label: "QQ 音乐" },
  { value: "kugou", label: "酷狗音乐" },
  { value: "kuwo", label: "酷我音乐" },
  { value: "migu", label: "咪咕音乐" },
  { value: "joox", label: "JOOX" },
  { value: "ytmusic", label: "YouTube Music" },
  { value: "tidal", label: "Tidal" },
];

const QUALITY_OPTIONS: Array<{ value: MusicOnlineConfigInfo["quality"]; label: string }> = [
  { value: "999", label: "母带 / Hi-Res (999k)" },
  { value: "740", label: "无损 FLAC (740k)" },
  { value: "320", label: "极高 320 kbps" },
  { value: "192", label: "较高 192 kbps" },
  { value: "128", label: "标准 128 kbps" },
];

export function MusicBasicPanel({
  cfg,
  endpoint,
  canEditSources,
  busy,
  onSave,
  onReload,
}: {
  cfg: MusicOnlineConfigInfo;
  endpoint: string;
  canEditSources: boolean;
  busy: boolean;
  onSave: (next: MusicOnlineConfigInfo, toast?: string) => Promise<void>;
  onReload: () => Promise<void>;
}) {
  const [customDraft, setCustomDraft] = useState(cfg.customApi);
  const [testing, setTesting] = useState(false);
  const [testMsg, setTestMsg] = useState("");

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const fullEndpoint = `${origin}${endpoint}`;

  const handleTest = async () => {
    if (testing) return;
    setTesting(true);
    setTestMsg("");
    try {
      const res = await testMusicOnlineSource("晴天");
      const msg = res.ok
        ? `聚合检索正常（命中 ${res.count ?? 0} 首，耗时 ${res.latency ?? 0} ms）`
        : `测试失败：${res.error || "上游不可用"}`;
      setTestMsg(msg);
      showAppToast(msg);
    } catch (e) {
      const msg = `测试异常：${e instanceof Error ? e.message : String(e)}`;
      setTestMsg(msg);
      showAppToast(msg);
    } finally {
      setTesting(false);
    }
  };

  return (
    <>
      <SettingsGroup title="引擎开关与聚合策略">
        <SettingsRow
          label="启用音乐源引擎"
          value="由 NAS 服务端统一提供插件运行、聚合搜歌、歌词与防盗链音频流代理"
          control={
            <SettingsSwitch
              checked={cfg.enabled}
              ariaLabel="启用音乐源引擎"
              disabled={!canEditSources || busy}
              onChange={(next) =>
                void onSave({ ...cfg, enabled: next }, next ? "已启用音乐源引擎" : "已停用音乐源引擎")
              }
            />
          }
        />

        <SettingsRow
          label="解析与检索模式"
          value="智能聚合会并发调度 LX / MusicFree 插件、原生网易云/QQ 与兜底源"
          control={
            <select
              className="spg-select"
              value={cfg.provider}
              disabled={!canEditSources || busy}
              onChange={(e) => {
                const v = e.target.value;
                const provider: MusicOnlineConfigInfo["provider"] =
                  v === "meting" ? "meting" : v === "gdstudio" ? "gdstudio" : "auto";
                void onSave({ ...cfg, provider }, "已更新解析模式");
              }}
            >
              <option value="auto">智能多源聚合（推荐）</option>
              <option value="gdstudio">仅 GDStudio 聚合接口</option>
              <option value="meting">自定义 Meting 协议</option>
            </select>
          }
        />

        <SettingsRow
          label="默认检索平台"
          value="客户端未指定平台时的默认搜索范围"
          control={
            <select
              className="spg-select"
              value={cfg.source}
              disabled={!canEditSources || busy}
              onChange={(e) => void onSave({ ...cfg, source: e.target.value }, "已更新默认平台")}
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
          label="首选音质档位"
          value="优先向 LX / MusicFree / 原生源请求该音质"
          control={
            <select
              className="spg-select"
              value={cfg.quality}
              disabled={!canEditSources || busy}
              onChange={(e) =>
                void onSave(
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
          label="无损失效自动降级"
          value="母带 / FLAC 不可用时自动按 320k → 128k 逐级回落保障起播"
          control={
            <SettingsSwitch
              checked={cfg.losslessFallback}
              ariaLabel="无损失效自动降级"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSave({ ...cfg, losslessFallback: next })}
            />
          }
        />

        <SettingsRow
          label="本地曲库优先"
          value="飞牛本地曲库已存在同曲时优先使用本地源文件"
          control={
            <SettingsSwitch
              checked={cfg.localFirst}
              ariaLabel="本地曲库优先"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSave({ ...cfg, localFirst: next })}
            />
          }
        />

        <SettingsRow
          label="自定义兜底 API"
          value="可选填写自建 GDStudio 或 Meting 接口地址，留空走内置通道"
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <input
                type="text"
                className="spg-input"
                style={{ width: 260 }}
                placeholder="https://music-api.gdstudio.xyz/api.php"
                value={customDraft}
                disabled={!canEditSources || busy}
                onChange={(e) => setCustomDraft(e.target.value)}
                onBlur={() => {
                  if (customDraft !== cfg.customApi) {
                    void onSave({ ...cfg, customApi: customDraft }, "已保存自定义接口地址");
                  }
                }}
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

      <SettingsGroup title="跨端共享接口">
        <SettingsRow
          label="手机端 / 桌面端统一入口"
          value={testMsg || "手机端配对 NAS 增强服务后自动共享全部社区音源与网易云登录态"}
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <code className="spg-code">{fullEndpoint}</code>
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(fullEndpoint, "已复制音乐源引擎地址")}
              >
                <IcoCopy size={14} />
                <span>复制</span>
              </button>
              <button type="button" className="spg-btn" onClick={() => void onReload()}>
                <IcoRefresh size={14} />
              </button>
            </div>
          }
        />
      </SettingsGroup>
    </>
  );
}
