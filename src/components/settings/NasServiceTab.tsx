// components/settings/NasServiceTab.tsx —— 桌面端「NAS 服务」设置页。
// 连接部署在飞牛 NAS 上的 AniBox FPK（v1.5.60+）增强服务：
//   · 使用 ABK1_ 授权码完成设备激活与签名通信
//   · 一键共享 NAS 内置多平台弹幕引擎（danmu_api）
//   · 一键启用 NAS 本地智能片头片尾跳过
import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { CheckCircle2 as IcoOk, KeyRound as IcoKey, RefreshCw as IcoRefresh } from "@/components/icons";

interface NasServiceConfigView {
  enabled: boolean;
  serverUrl: string;
  authCodeSet: boolean;
  authCodeMasked: string;
  instanceId: string;
  useDanmu: boolean;
  useSkip: boolean;
  autoSkipIntro: boolean;
}

interface NasServiceActivateResult {
  ok: boolean;
  serverVersion: string;
  smartSkip: boolean;
  danmuApi: boolean;
  ffmpeg: boolean;
  instanceId: string;
  message: string;
}

export function NasServiceTab() {
  const [cfg, setCfg] = useState<NasServiceConfigView | null>(null);
  const [serverUrl, setServerUrl] = useState("");
  const [authCodeInput, setAuthCodeInput] = useState("");
  const [busy, setBusy] = useState(false);
  const [probe, setProbe] = useState<NasServiceActivateResult | null>(null);
  const [note, setNote] = useState<{ tone: "ok" | "err"; text: string } | null>(null);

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
      setNote({
        tone: "ok",
        text: `已连接 AniBox NAS v${res.serverVersion || "1.5.60"}（弹幕引擎：${
          res.danmuApi ? "运行中" : "未运行"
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
      <div className="set-group">
        <div className="set-row">
          <div>
            <div className="set-label">启用 AniBox NAS 增强服务</div>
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
          <div className="set-label">NAS 服务地址</div>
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
          <div className="set-label">
            <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
              <IcoKey size={14} />
              <span>ABK1 授权码</span>
            </span>
          </div>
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
              fontSize: 12.5,
              color: note.tone === "ok" ? "var(--ok, #22c55e)" : "var(--err, #ef4444)",
            }}
          >
            <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
              {note.tone === "ok" && <IcoOk size={14} />}
              <span>{note.text}</span>
            </span>
          </div>
        )}
      </div>

      <div className="set-group">
        <div className="set-row">
          <div>
            <div className="set-label">共享 NAS 内置多平台弹幕源</div>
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
            <div className="set-label">使用 NAS 智能片头片尾分段</div>
            <div className="set-desc">播放飞牛剧集时自动查询 NAS 本地分析结果</div>
          </div>
          <button
            type="button"
            className={`set-sw${cfg?.useSkip ? " on" : ""}`}
            aria-pressed={!!cfg?.useSkip}
            aria-label="使用 NAS 智能片头片尾分段"
            disabled={busy}
            onClick={() => void savePatch({ useSkip: !cfg?.useSkip })}
          />
        </div>

        <div className="set-row">
          <div>
            <div className="set-label">新集起播自动跳过片头</div>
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
              本地分析：{probe.ffmpeg ? "可用" : "未就绪"}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
