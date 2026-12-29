// components/settings/musicEngine/MusicBasicPanel.tsx —— 音乐源引擎核心策略与手机端/跨端接入面板。
import { useEffect, useState } from "react";
import {
  Copy as IcoCopy,
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  Link2 as IcoLink,
  RefreshCw as IcoRefresh,
  Zap as IcoTest,
} from "@/components/icons";
import { copyTextWithToast } from "../../../lib/builtinDanmu/logParser";
import {
  testMusicOnlineSource,
  type MusicOnlineConfigInfo,
} from "../../../lib/musicOnlineApi";
import type { ClientAuthSnapshot } from "../../../lib/nasServicesApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";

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

function maskCode(code: string): string {
  if (!code) return "未生成";
  if (code.length <= 14) return "••••••••••••";
  return `${code.slice(0, 9)}••••••••••••${code.slice(-6)}`;
}

export function MusicBasicPanel({
  cfg,
  endpoint,
  authSnap,
  canEditSources,
  busy,
  onSave,
  onToggleClientAuth,
  onReload,
}: {
  cfg: MusicOnlineConfigInfo;
  endpoint: string;
  authSnap: ClientAuthSnapshot | null;
  canEditSources: boolean;
  busy: boolean;
  onSave: (next: MusicOnlineConfigInfo, toast?: string) => Promise<void>;
  onToggleClientAuth: (next: boolean) => Promise<void>;
  onReload: () => Promise<void>;
}) {
  const [customDraft, setCustomDraft] = useState(cfg.customApi);
  const [testing, setTesting] = useState(false);
  const [testOk, setTestOk] = useState<boolean | null>(null);
  const [testMsg, setTestMsg] = useState("");
  const [showAuth, setShowAuth] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  useEffect(() => {
    setCustomDraft(cfg.customApi);
  }, [cfg.customApi]);

  const origin = typeof window !== "undefined" ? window.location.origin : "";
  const fullEndpoint = `${origin}${endpoint}`;
  const authCode = authSnap?.authCode || "";
  const pairLink =
    origin && authCode
      ? `anibox-music://pair?server=${encodeURIComponent(origin)}&auth=${encodeURIComponent(authCode)}`
      : "";
  const displayPairLink =
    origin && authCode
      ? `anibox-music://pair?server=${encodeURIComponent(origin)}&auth=${showAuth ? encodeURIComponent(authCode) : maskCode(authCode)}`
      : "等待获取授权码";

  const handleTest = async () => {
    if (testing) return;
    setTesting(true);
    setTestMsg("");
    setTestOk(null);
    try {
      const res = await testMusicOnlineSource("晴天");
      const msg = res.ok
        ? `聚合检索正常，命中 ${res.count ?? 0} 首（耗时 ${res.latency ?? 0} ms）`
        : `测试失败：${res.error || "上游不可用"}`;
      setTestOk(res.ok);
      setTestMsg(msg);
      showAppToast(msg);
    } catch (e) {
      const msg = `测试异常：${e instanceof Error ? e.message : String(e)}`;
      setTestOk(false);
      setTestMsg(msg);
      showAppToast(msg);
    } finally {
      setTesting(false);
    }
  };

  return (
    <>
      <SettingsGroup title="引擎开关与聚合策略">
        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">启用音乐源引擎</div>
            <div className="mse-row-desc">
              由 NAS 服务端统一运行社区插件、并发搜歌、拉取歌词并提供防盗链音频流代理
            </div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.enabled}
              ariaLabel="启用音乐源引擎"
              disabled={!canEditSources || busy}
              onChange={(next) => {
                if (next && !cfg.enabled) {
                  askConfirmEnable(
                    "音乐源引擎（在线音乐聚合）",
                    () => onSave({ ...cfg, enabled: true }, "已启用音乐源引擎"),
                    "开启后将允许本机并发检索与解析第三方在线音乐接口与社区脚本。",
                  );
                  return;
                }
                void onSave({ ...cfg, enabled: next }, next ? "已启用音乐源引擎" : "已停用音乐源引擎");
              }}
            />
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">解析与检索模式</div>
            <div className="mse-row-desc">
              智能聚合并发调度 LX 与 MusicFree 插件、原生网易云与 QQ 源及兜底通道
            </div>
          </div>
          <div className="mse-row-ctl">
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
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">默认检索平台</div>
            <div className="mse-row-desc">客户端未显式指定平台时使用的默认搜索范围</div>
          </div>
          <div className="mse-row-ctl">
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
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">首选音质档位</div>
            <div className="mse-row-desc">优先向 LX 洛雪源、MusicFree 插件与原生网易云请求该音质</div>
          </div>
          <div className="mse-row-ctl">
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
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">无损失效自动降级</div>
            <div className="mse-row-desc">母带或 FLAC 不可用时按 320k 至 128k 逐级回落以保障起播</div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.losslessFallback}
              ariaLabel="无损失效自动降级"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSave({ ...cfg, losslessFallback: next })}
            />
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">本地曲库优先</div>
            <div className="mse-row-desc">飞牛本地曲库已存在同曲时优先使用本地音频文件</div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.localFirst}
              ariaLabel="本地曲库优先"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSave({ ...cfg, localFirst: next })}
            />
          </div>
        </div>

        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">自定义兜底 API</div>
            <div className="mse-row-desc">
              可选填写自建 GDStudio 或 Meting 接口地址，留空时自动使用内置通道
            </div>
          </div>
          <div className="mse-form-row">
            <input
              type="text"
              className="spg-input"
              placeholder="https://music-api.gdstudio.xyz/api.php"
              value={customDraft}
              disabled={!canEditSources || busy}
              onChange={(e) => setCustomDraft(e.target.value)}
            />
            <button
              type="button"
              className="spg-btn"
              disabled={!canEditSources || busy || customDraft === cfg.customApi}
              onClick={() => void onSave({ ...cfg, customApi: customDraft }, "已保存自定义接口地址")}
            >
              <span>保存地址</span>
            </button>
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={testing}
              onClick={() => void handleTest()}
            >
              <IcoTest size={14} />
              <span>{testing ? "测试中…" : "测试连通"}</span>
            </button>
          </div>
          {testMsg && (
            <div className={`mse-alert ${testOk ? "is-ok" : "is-err"}`}>{testMsg}</div>
          )}
        </div>
      </SettingsGroup>

      <SettingsGroup
        title="手机端与跨端接入"
        action={
          <button type="button" className="spg-btn" onClick={() => void onReload()}>
            <IcoRefresh size={13} />
            <span>刷新状态</span>
          </button>
        }
      >
        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">允许手机端与桌面端连接</div>
            <div className="mse-row-desc">
              开启后，手机端「我的 → 音乐源引擎」或「NAS 增强服务」即可直接共享本机全部社区音源、网易云日推与导入歌单
            </div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={!!authSnap?.enabled}
              ariaLabel="允许手机端与桌面端连接"
              disabled={!canEditSources || busy}
              onChange={(v) => void onToggleClientAuth(v)}
            />
          </div>
        </div>

        {/* 一键快捷配对链接 */}
        <div className="mse-block">
          <div className="mse-pair-card">
            <div className="mse-pair-head">
              <div className="mse-pair-title">手机端快捷接入链接（含服务地址与授权码）</div>
              <div className="mse-badges">
                <span className={`mse-badge ${authSnap?.enabled ? "is-ok" : "is-err"}`}>
                  {authSnap?.enabled ? "授权已开启" : "授权未开启"}
                </span>
              </div>
            </div>
            <div className="mse-row-desc">
              复制下方链接后，在手机端「我的 → 音乐源引擎」粘贴即可一键自动识别地址与授权码并完成接入
            </div>
            <div className="mse-endpoint-box">
              <code className="mse-endpoint-code">{displayPairLink}</code>
              <div className="mse-endpoint-acts">
                <button
                  type="button"
                  className="spg-btn"
                  disabled={!authCode}
                  onClick={() => setShowAuth((v) => !v)}
                >
                  {showAuth ? <IcoEyeOff size={13} /> : <IcoEye size={13} />}
                  <span>{showAuth ? "隐藏密钥" : "显示完整"}</span>
                </button>
                <button
                  type="button"
                  className="spg-btn is-primary"
                  disabled={!pairLink}
                  onClick={() => void copyTextWithToast(pairLink, "手机端快捷接入链接")}
                >
                  <IcoLink size={13} />
                  <span>复制配对链接</span>
                </button>
              </div>
            </div>
          </div>
        </div>

        {/* 音乐源统一接口地址 */}
        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">音乐源引擎接口地址</div>
            <div className="mse-row-desc">
              供手机端与桌面端直连使用，支持直接粘贴至手机端「音乐源引擎」页面地址栏
            </div>
          </div>
          <div className="mse-endpoint-box">
            <code className="mse-endpoint-code">{fullEndpoint}</code>
            <div className="mse-endpoint-acts">
              <button
                type="button"
                className="spg-btn"
                onClick={() => void copyTextWithToast(fullEndpoint, "音乐源引擎接口地址")}
              >
                <IcoCopy size={13} />
                <span>复制接口地址</span>
              </button>
            </div>
          </div>
        </div>

        {/* 客户端授权码 */}
        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">客户端授权码（ABK1）</div>
            <div className="mse-row-desc">
              与「授权与链接」共用同一授权码，手机端已配对 NAS 增强服务时自动复用，无需重复填写
            </div>
          </div>
          <div className="mse-endpoint-box">
            <code className="mse-endpoint-code">{showAuth ? authCode || "未生成" : maskCode(authCode)}</code>
            <div className="mse-endpoint-acts">
              <button
                type="button"
                className="spg-btn"
                disabled={!authCode}
                onClick={() => setShowAuth((v) => !v)}
              >
                {showAuth ? <IcoEyeOff size={13} /> : <IcoEye size={13} />}
                <span>{showAuth ? "隐藏" : "显示"}</span>
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={!authCode}
                onClick={() => void copyTextWithToast(authCode, "ABK1 授权码")}
              >
                <IcoCopy size={13} />
                <span>复制授权码</span>
              </button>
            </div>
          </div>
        </div>
      </SettingsGroup>
      {confirmModal}
    </>
  );
}
