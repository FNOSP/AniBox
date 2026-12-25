// components/settings/NasServiceTab.tsx —— 桌面端「NAS 服务」设置页。
// 连接部署在飞牛 NAS 上的 AniBox FPK（v1.5.60+）增强服务：
//   - 使用 ABK1_ 授权码完成设备激活与签名通信
//   - 一键共享 NAS 内置多平台弹幕引擎（danmu_api）
//   - 一键自动接入 NAS 内置 IPTV 直播源引擎（发现页「直播 IPTV」自动加载）
//   - 一键启用 NAS 本地智能片头片尾跳过
import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { CheckCircle2 as IcoOk, KeyRound as IcoKey, Radio as IcoRadio, RefreshCw as IcoRefresh } from "@/components/icons";

interface NasServiceConfigView {
  enabled: boolean;
  serverUrl: string;
  authCodeSet: boolean;
  authCodeMasked: string;
  instanceId: string;
  useDanmu: boolean;
  useIptv: boolean;
  useDuanju: boolean;
  useSkip: boolean;
  autoSkipIntro: boolean;
}

interface NasServiceActivateResult {
  ok: boolean;
  serverVersion: string;
  smartSkip: boolean;
  danmuApi: boolean;
  iptv: boolean;
  iptvVersion: string;
  iptvEndpoint: string;
  iptvEpgEndpoint: string;
  duanju: boolean;
  duanjuVersion: string;
  duanjuEndpoint: string;
  ffmpeg: boolean;
  instanceId: string;
  message: string;
}

interface NasIptvDebugReport {
  ok: boolean;
  nasUrl: string;
  iptvRunning: boolean;
  iptvVersion: string;
  groupCount: number;
  channelCount: number;
  elapsedMs: number;
  summary: string;
  detail: string;
}

interface NasDanmuDebugStep {
  step: string;
  ok: boolean;
  ms: number;
  summary: string;
  detail: string;
}

interface NasDanmuDebugReport {
  ok: boolean;
  keyword: string;
  episode: number;
  nasDanmuBase: string;
  effectiveBases: string[];
  selfHostedActive: boolean;
  steps: NasDanmuDebugStep[];
}

export function NasServiceTab({
  onOpenSmartSkip,
}: {
  onOpenSmartSkip?: () => void;
} = {}) {
  const [cfg, setCfg] = useState<NasServiceConfigView | null>(null);
  const [serverUrl, setServerUrl] = useState("");
  const [authCodeInput, setAuthCodeInput] = useState("");
  const [busy, setBusy] = useState(false);
  const [probe, setProbe] = useState<NasServiceActivateResult | null>(null);
  const [note, setNote] = useState<{ tone: "ok" | "err"; text: string } | null>(null);
  const [dbgKeyword, setDbgKeyword] = useState("凡人修仙传");
  const [dbgEp, setDbgEp] = useState(1);
  const [dbgBusy, setDbgBusy] = useState(false);
  const [dbgReport, setDbgReport] = useState<NasDanmuDebugReport | null>(null);
  const [dbgErr, setDbgErr] = useState<string | null>(null);
  const [iptvDbgBusy, setIptvDbgBusy] = useState(false);
  const [iptvDbgReport, setIptvDbgReport] = useState<NasIptvDebugReport | null>(null);
  const [iptvDbgErr, setIptvDbgErr] = useState<string | null>(null);

  const runIptvDebug = async () => {
    setIptvDbgBusy(true);
    setIptvDbgErr(null);
    setIptvDbgReport(null);
    try {
      const rep = await invoke<NasIptvDebugReport>("nas_iptv_debug");
      setIptvDbgReport(rep);
    } catch (e) {
      setIptvDbgErr(String(e));
    } finally {
      setIptvDbgBusy(false);
    }
  };

  const runDanmuDebug = async () => {
    setDbgBusy(true);
    setDbgErr(null);
    setDbgReport(null);
    try {
      const rep = await invoke<NasDanmuDebugReport>("nas_service_debug_danmu", {
        keyword: dbgKeyword.trim() || "凡人修仙传",
        episode: Math.max(1, Number(dbgEp) || 1),
      });
      setDbgReport(rep);
    } catch (e) {
      setDbgErr(String(e));
    } finally {
      setDbgBusy(false);
    }
  };

  useEffect(() => {
    invoke<NasServiceConfigView>("nas_service_get_config")
      .then((res) => {
        setCfg(res);
        setServerUrl(res.serverUrl || "");
      })
      .catch(() => {});
  }, []);

  const savePatch = async (patch: Record<string, unknown>, okText?: string) => {
    setBusy(true);
    setNote(null);
    try {
      const next = await invoke<NasServiceConfigView>("nas_service_save_config", {
        input: patch,
      });
      setCfg(next);
      setServerUrl(next.serverUrl || "");
      window.dispatchEvent(new Event("anibox:nas-service-changed"));
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      if (okText) setNote({ tone: "ok", text: okText });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setBusy(false);
    }
  };

  const handleActivate = async () => {
    const url = serverUrl.trim();
    if (!url) {
      setNote({ tone: "err", text: "请先填写 AniBox NAS 服务地址（如 http://192.168.1.10:22350）" });
      return;
    }
    setBusy(true);
    setNote(null);
    try {
      const res = await invoke<NasServiceActivateResult>("nas_service_activate", {
        serverUrl: url,
        authCode: authCodeInput.trim() || null,
      });
      setProbe(res);
      setAuthCodeInput("");
      const latest = await invoke<NasServiceConfigView>("nas_service_get_config");
      setCfg(latest);
      window.dispatchEvent(new Event("anibox:nas-service-changed"));
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      window.dispatchEvent(new Event("anibox:duanju-changed"));
      setNote({
        tone: "ok",
        text: `已连接 AniBox NAS v${res.serverVersion || "1.5.60"}（弹幕引擎：${
          res.danmuApi ? "运行中" : "未运行"
        } / IPTV：${
          res.iptv ? (res.iptvVersion ? `运行中 v${res.iptvVersion}` : "运行中") : "未运行"
        } / 短剧引擎：${
          res.duanju ? (res.duanjuVersion ? `运行中 v${res.duanjuVersion}` : "运行中") : "未运行"
        } / 片头分析：${res.ffmpeg ? "就绪" : "无 ffmpeg"}）`,
      });
    } catch (e) {
      setProbe(null);
      setNote({ tone: "err", text: String(e) });
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="src-stack">
      <div className="set-sec">连接与授权</div>
      <div className="set-group">
        <div className="set-row">
          <div>
            <span className="set-k">启用 AniBox NAS 增强服务</span>
            <div className="set-desc">通过授权码连接飞牛 NAS 上的 AniBox FPK 服务</div>
          </div>
          <button
            type="button"
            className={`set-sw${cfg?.enabled ? " on" : ""}`}
            aria-pressed={!!cfg?.enabled}
            aria-label="启用 AniBox NAS 增强服务"
            disabled={busy}
            onClick={() => void savePatch({ enabled: !cfg?.enabled })}
          />
        </div>

        <div className="set-row set-row-col">
          <span className="set-k">NAS 服务地址</span>
          <input
            type="text"
            className="set-input"
            placeholder="http://192.168.1.10:22350"
            value={serverUrl}
            onChange={(e) => setServerUrl(e.target.value)}
            disabled={busy}
          />
        </div>

        <div className="set-row set-row-col">
          <span className="set-k" style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
            <IcoKey size={14} />
            <span>ABK1 授权码</span>
          </span>
          <input
            type="password"
            className="set-input"
            placeholder={
              cfg?.authCodeSet
                ? `已保存 (${cfg.authCodeMasked})，留空保持不变`
                : "在 AniBox Web 设置 → NAS 服务 中复制 ABK1_ 授权码"
            }
            value={authCodeInput}
            onChange={(e) => setAuthCodeInput(e.target.value)}
            disabled={busy}
          />
        </div>

        <div className="set-row">
          <div className="set-desc">
            {cfg?.instanceId ? `设备标识：${cfg.instanceId}` : "连接后自动生成设备标识"}
          </div>
          <div style={{ display: "flex", gap: 8 }}>
            <button
              type="button"
              className="set-btn"
              disabled={busy}
              onClick={() =>
                void savePatch(
                  {
                    serverUrl: serverUrl.trim(),
                    ...(authCodeInput.trim() ? { authCode: authCodeInput.trim() } : {}),
                  },
                  "配置已加密保存",
                )
              }
            >
              仅保存
            </button>
            <button
              type="button"
              className="set-btn primary"
              disabled={busy}
              onClick={() => void handleActivate()}
            >
              <IcoRefresh size={14} />
              <span>{busy ? "连接中…" : "测试并激活"}</span>
            </button>
          </div>
        </div>

        {note && (
          <div
            className="set-row"
            style={{
              fontSize: 12,
              color: note.tone === "ok" ? "var(--rdx-ok-fg, #22c55e)" : "var(--rdx-err-fg, #ef4444)",
            }}
          >
            <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
              {note.tone === "ok" && <IcoOk size={14} />}
              <span>{note.text}</span>
            </span>
          </div>
        )}
      </div>

      <div className="set-sec">自动同步服务</div>
      <div className="set-group">
        <div className="set-row">
          <div>
            <span className="set-k">共享 NAS 内置多平台弹幕源</span>
            <div className="set-desc">
              自动将 NAS 上的内置 danmu_api 接入桌面端弹幕聚合链路
            </div>
          </div>
          <button
            type="button"
            className={`set-sw${cfg?.useDanmu ? " on" : ""}`}
            aria-pressed={!!cfg?.useDanmu}
            aria-label="共享 NAS 内置多平台弹幕源"
            disabled={busy}
            onClick={() => void savePatch({ useDanmu: !cfg?.useDanmu })}
          />
        </div>

        <div className="set-row">
          <div>
            <span className="set-k">自动接入 NAS IPTV</span>
            <div className="set-desc">
              自动同步 NAS 内置 IPTV 引擎至发现页「IPTV」，支持多线路与实时更新
            </div>
          </div>
          <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
            <button
              type="button"
              className="set-btn"
              disabled={iptvDbgBusy || busy}
              onClick={() => void runIptvDebug()}
            >
              <IcoRadio size={13} />
              <span>{iptvDbgBusy ? "测试中…" : "测试接口"}</span>
            </button>
            <button
              type="button"
              className={`set-sw${cfg?.useIptv ? " on" : ""}`}
              aria-pressed={!!cfg?.useIptv}
              aria-label="自动接入 NAS IPTV"
              disabled={busy}
              onClick={() => void savePatch({ useIptv: !cfg?.useIptv })}
            />
          </div>
        </div>

        <div className="set-row">
          <div>
            <span className="set-k">自动接入 NAS 红果短剧</span>
            <div className="set-desc">
              通过 NAS 内置红果短剧引擎接入发现页「短剧」，自动同步并复用内置播放器连播
            </div>
          </div>
          <button
            type="button"
            className={`set-sw${cfg?.useDuanju !== false ? " on" : ""}`}
            aria-pressed={cfg?.useDuanju !== false}
            aria-label="自动接入 NAS 红果短剧"
            disabled={busy}
            onClick={() => void savePatch({ useDuanju: !(cfg?.useDuanju !== false) })}
          />
        </div>

        {(iptvDbgErr || iptvDbgReport) && (
          <div
            className="set-row"
            style={{
              fontSize: 12,
              color:
                iptvDbgErr || !iptvDbgReport?.ok
                  ? "var(--rdx-err-fg, #ef4444)"
                  : "var(--rdx-ok-fg, #22c55e)",
            }}
          >
            <div style={{ display: "flex", flexDirection: "column", gap: 4, width: "100%" }}>
              <span>
                {iptvDbgErr
                  ? `IPTV 接口测试异常：${iptvDbgErr}`
                  : `${iptvDbgReport?.summary ?? ""}${
                      iptvDbgReport?.elapsedMs ? `（${iptvDbgReport.elapsedMs}ms）` : ""
                    }`}
              </span>
              {iptvDbgReport?.detail && (
                <pre
                  style={{
                    margin: 0,
                    whiteSpace: "pre-wrap",
                    wordBreak: "break-all",
                    fontSize: 12,
                    opacity: 0.72,
                    fontFamily: "monospace",
                    color: "var(--text-2)",
                  }}
                >
                  {iptvDbgReport.detail}
                </pre>
              )}
            </div>
          </div>
        )}

        <div className="set-row">
          <div>
            <span className="set-k">使用 NAS 智能片头片尾分段</span>
            <div className="set-desc">播放飞牛剧集时自动查询 NAS 本地分析结果</div>
          </div>
          <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
            {onOpenSmartSkip && (
              <button type="button" className="set-btn" onClick={onOpenSmartSkip}>
                管理分析任务
              </button>
            )}
            <button
              type="button"
              className={`set-sw${cfg?.useSkip ? " on" : ""}`}
              aria-pressed={!!cfg?.useSkip}
              aria-label="使用 NAS 智能片头片尾分段"
              disabled={busy}
              onClick={() => void savePatch({ useSkip: !cfg?.useSkip })}
            />
          </div>
        </div>

        <div className="set-row">
          <div>
            <span className="set-k">新集起播自动跳过片头</span>
            <div className="set-desc">从头播放剧集且命中 NAS 片头分段时直接跳至正片</div>
          </div>
          <button
            type="button"
            className={`set-sw${cfg?.autoSkipIntro ? " on" : ""}`}
            aria-pressed={!!cfg?.autoSkipIntro}
            aria-label="新集起播自动跳过片头"
            disabled={busy || !cfg?.useSkip}
            onClick={() => void savePatch({ autoSkipIntro: !cfg?.autoSkipIntro })}
          />
        </div>

        {probe && (
          <div className="set-row">
            <div className="set-desc">
              服务端版本：v{probe.serverVersion} / 弹幕引擎：{probe.danmuApi ? "可用" : "未启动"} /
              IPTV：{probe.iptv ? "可用" : "未启动"} / 短剧引擎：
              {probe.duanju ? `可用${probe.duanjuVersion ? ` v${probe.duanjuVersion}` : ""}` : "未启动"} /
              本地分析：{probe.ffmpeg ? "可用" : "未就绪"}
            </div>
          </div>
        )}
      </div>

      <div className="set-sec">弹幕匹配诊断</div>
      <div className="set-group">
        <div className="set-row set-row-col">
          <span className="set-k">NAS 弹幕匹配 Debug 测试</span>
          <div className="set-desc">
            逐跳实测「配置开关 → 搜索番剧 → 获取分集 → 拉取弹幕」，快速排查匹配不到弹幕的原因
          </div>
          <div style={{ display: "flex", gap: 8, width: "100%", alignItems: "center" }}>
            <input
              type="text"
              className="set-input"
              style={{ flex: 1 }}
              value={dbgKeyword}
              onChange={(e) => setDbgKeyword(e.target.value)}
              placeholder="输入片名关键词（如：凡人修仙传）"
              disabled={dbgBusy}
            />
            <input
              type="number"
              min={1}
              className="set-input"
              style={{ width: 76 }}
              value={dbgEp}
              onChange={(e) => setDbgEp(Math.max(1, Number(e.target.value) || 1))}
              disabled={dbgBusy}
              title="测试集号"
            />
            <button
              type="button"
              className="set-btn primary"
              disabled={dbgBusy}
              onClick={() => void runDanmuDebug()}
            >
              {dbgBusy ? "测试中…" : "开始测试"}
            </button>
          </div>

          {dbgErr && (
            <div style={{ fontSize: 12, color: "var(--rdx-err-fg, #ef4444)", marginTop: 6 }}>
              测试异常：{dbgErr}
            </div>
          )}

          {dbgReport && (
            <div
              style={{
                marginTop: 8,
                width: "100%",
                padding: "10px 12px",
                borderRadius: 10,
                background: "rgba(128,128,128,0.08)",
                fontSize: 12,
                display: "flex",
                flexDirection: "column",
                gap: 8,
              }}
            >
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                <strong
                  style={{
                    color: dbgReport.ok
                      ? "var(--rdx-ok-fg, #22c55e)"
                      : "var(--rdx-err-fg, #ef4444)",
                  }}
                >
                  {dbgReport.ok ? "全链路测试通过" : "测试未命中或失败"}
                </strong>
                <button
                  type="button"
                  className="set-btn"
                  onClick={() => {
                    const txt = JSON.stringify(dbgReport, null, 2);
                    void navigator.clipboard?.writeText(txt);
                  }}
                >
                  复制日志
                </button>
              </div>
              {dbgReport.steps.map((s, idx) => (
                <div
                  key={idx}
                  style={{
                    paddingTop: 6,
                    borderTop: "1px solid rgba(128,128,128,0.14)",
                  }}
                >
                  <div style={{ display: "flex", justifyContent: "space-between", gap: 8 }}>
                    <span style={{ fontWeight: 500 }}>
                      {s.ok ? "✓" : "✕"} {s.step}
                    </span>
                    <span style={{ opacity: 0.7 }}>{s.ms > 0 ? `${s.ms}ms` : ""}</span>
                  </div>
                  <div style={{ opacity: 0.85, marginTop: 2 }}>{s.summary}</div>
                  {s.detail && (
                    <pre
                      style={{
                        margin: "4px 0 0",
                        whiteSpace: "pre-wrap",
                        wordBreak: "break-all",
                        fontSize: 12,
                        opacity: 0.72,
                        fontFamily: "monospace",
                      }}
                    >
                      {s.detail}
                    </pre>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
