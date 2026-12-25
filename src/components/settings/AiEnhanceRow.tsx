/* AI 增强（补帧与超分运行时）+ NVIDIA RTX 视频增强设置区（从 SettingsPanel.tsx 拆出）。
 * 顺带修复 `ai-enhance-progress` listen 在 StrictMode 下的卸载竞态问题。 */
import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";

export function AiEnhanceRow() {
  const [status, setStatus] = useState<{
    installed: boolean;
    ready: boolean;
    version: string;
    installedAt: string;
    engine: string;
    defaultOn: boolean;
    superresDmlReady: boolean;
    mvtoolsReady: boolean;
    svpReady: boolean;
    superresEngine: string;
    tscale: string;
    gpu?: string;
  } | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [err, setErr] = useState("");
  const [pct, setPct] = useState(-1);
  const [dlSpeed, setDlSpeed] = useState(-1);
  const [dlRemain, setDlRemain] = useState(-1);
  const [upd, setUpd] = useState<{
    local: string;
    remote: string;
    hasUpdate: boolean;
    notes?: string;
    missingSvp?: boolean;
  } | null>(null);

  const refresh = useCallback(() => {
    invoke<{
      installed: boolean;
      ready: boolean;
      version: string;
      installedAt: string;
      engine: string;
      defaultOn: boolean;
      superresDmlReady: boolean;
      mvtoolsReady: boolean;
      svpReady: boolean;
      superresEngine: string;
      tscale: string;
      gpu?: string;
    }>("ai_enhance_status")
      .then(setStatus)
      .catch(() => setStatus(null));
    invoke<{ local: string; remote: string; hasUpdate: boolean; notes?: string; missingSvp?: boolean }>(
      "ai_enhance_check_update",
    )
      .then(setUpd)
      .catch(() => setUpd(null));
  }, []);

  const pickEngine = async (engine: string) => {
    if (engine === (status?.engine ?? "auto")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_engine", { engine, defaultOn: null });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };
  const toggleDefaultOn = async () => {
    setErr("");
    try {
      await invoke("ai_enhance_set_engine", {
        engine: status?.engine ?? "auto",
        defaultOn: !(status?.defaultOn ?? false),
      });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };
  const pickTscale = async (t: string) => {
    if (t === (status?.tscale ?? "sphinx")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_tscale", { tscale: t });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };

  useEffect(() => {
    refresh();
    let alive = true;
    let unlisten: (() => void) | undefined;
    let lastBytes = -1;
    let lastAt = 0;
    listen<{ downloaded: number; total: number }>("ai-enhance-progress", (e) => {
      if (!alive) return;
      const { downloaded, total } = e.payload;
      setPct(total > 0 ? Math.min(100, (downloaded / total) * 100) : 0);
      const now = Date.now();
      if (lastBytes >= 0 && now - lastAt >= 400) {
        const bps = ((downloaded - lastBytes) * 1000) / (now - lastAt);
        if (bps > 0) {
          setDlSpeed(bps);
          if (total > downloaded) setDlRemain((total - downloaded) / bps);
          else setDlRemain(-1);
        }
        lastBytes = downloaded;
        lastAt = now;
      } else if (lastBytes < 0) {
        lastBytes = downloaded;
        lastAt = now;
      }
    })
      .then((f) => {
        if (alive) unlisten = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      unlisten?.();
    };
  }, [refresh]);

  const download = async () => {
    setErr("");
    setBusy("base");
    setPct(0);
    setDlSpeed(-1);
    setDlRemain(-1);
    try {
      await invoke("ai_enhance_download");
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(null);
      setPct(-1);
      setDlSpeed(-1);
      setDlRemain(-1);
    }
  };
  const pickSuperres = async (engine: string) => {
    if (engine === (status?.superresEngine ?? "off")) return;
    setErr("");
    try {
      await invoke("ai_enhance_set_superres", { engine });
      refresh();
    } catch (e) {
      setErr(String(e));
    }
  };

  const remove = async () => {
    setErr("");
    setBusy("base");
    try {
      await invoke("ai_enhance_delete");
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(null);
    }
  };

  return (
    <div className="set-row set-row-col" style={{ gap: 8 }}>
      <div className="set-row" style={{ flex: 1, gap: 10 }}>
        <span className="set-k">AI 增强（补帧与超分组件）</span>
        <span className="set-desc" style={{ flex: 1 }}>
          {status === null
            ? "检测中…"
            : status.ready
              ? `已就绪（${status.version}${status.installedAt ? " / " + status.installedAt : ""}）`
              : status.installed
                ? `已安装 ${status.version}，但组件文件不完整——重新下载可修复`
                : "未安装，运行时约 47MB，下载到用户目录（不占安装盘）"}
        </span>
        {status?.ready ? (
          <button type="button" className="sub-cred-btn" onClick={() => void remove()} disabled={!!busy}>
            删除组件
          </button>
        ) : (
          <button
            type="button"
            className="sub-cred-btn on"
            onClick={() => void download()}
            disabled={!!busy}
          >
            {busy === "base"
              ? "下载中…"
              : upd?.hasUpdate
                ? `更新到 ${upd.remote}`
                : status?.installed
                  ? "重新下载"
                  : "下载并启用"}
          </button>
        )}
      </div>
      {upd?.hasUpdate ? (
        <div className="set-warn" style={{ paddingLeft: 4 }}>
          组件有新版本 {upd.local || "?"} → <b>{upd.remote}</b>：修复缺陷并新增能力
          （1.3.1 起 SVP 补帧按显示器刷新率自适应取档——160Hz 屏补到 160，不再固定 60FPS）。
          点右上「更新到 {upd.remote}」即可，约 47MB。
        </div>
      ) : upd?.missingSvp && status?.ready ? (
        <div className="set-warn" style={{ paddingLeft: 4 }}>
          当前组件缺少 SVP 补帧文件（实测最强真实补帧）——建议更新组件获得
          SVP 补帧档（按显示器刷新率自适应）。
        </div>
      ) : null}
      {status?.gpu ? (
        <div className="set-row" style={{ paddingLeft: 4 }}>
          <span className="set-desc">
            当前显卡：<b style={{ color: "var(--text-strong)" }}>{status.gpu}</b>
            　·　RIFE 补帧仅 720P 及以下源可实时（需 RTX4060/RX6600 级以上；
            1080P 源实测 RTX5070 都跟不上，会自动降级 MVTools）
          </span>
        </div>
      ) : null}
      <div className="set-row set-row-col" style={{ paddingLeft: 4 }}>
        <div className="set-btn-row">
          <span className="set-k" style={{ flex: "none" }}>插帧引擎</span>
          {(
            [
              ["builtin", "内置平滑"],
              ["rife", "RIFE AI 2×"],
              ["svp", "SVP 补帧"],
              ["mvtools", "MVTools 2×"],
            ] as const
          ).map(([val, label]) => {
            const cur = status?.engine ?? "auto";
            const on = cur === val || (cur === "auto" && val === "builtin");
            const rifeLocked = val === "rife" && !status?.ready;
            const svpLocked = val === "svp" && !status?.svpReady;
            const mvtoolsLocked = val === "mvtools" && !status?.mvtoolsReady;
            return (
              <button
                key={val}
                type="button"
                className={`sub-cred-btn${on ? " on" : ""}`}
                style={{ opacity: rifeLocked || svpLocked || mvtoolsLocked ? 0.4 : 1 }}
                title={
                  rifeLocked
                    ? "RIFE：AI 在帧间补新帧，效果最好——需先下载 AI 增强组件"
                    : val === "rife"
                      ? "RIFE：AI 在帧间补新帧，效果最好（ncnn Vulkan，仅 720P 及以下源实时）。跟不上实时会自动降级 MVTools 60FPS"
                      : svpLocked
                        ? "SVP：open-svpflow 按显示器刷新率自适应补帧，OpenCL GPU 加速——需更新 AI 增强组件到 1.3.1+"
                        : val === "svp"
                          ? "SVP：open-svpflow 按显示器刷新率补帧（160Hz 屏补到 160，OpenCL GPU 加速，实测 5070 上 1080P 5.8× 实时，性能最好的真实补帧）。跟不上会自动降级 MVTools"
                          : mvtoolsLocked
                            ? "MVTools：真实运动补偿补帧，廉价全显卡——需先下载 AI 增强组件（含 mvtools.dll）"
                            : val === "mvtools"
                              ? "MVTools：运动补偿补帧到 2×（24→48/30→60），代价低、全显卡；RIFE 跟不上时的兜底档"
                              : "内置平滑：MPV 自带时间插值，零开销（60Hz 屏适用；高刷屏会自动改用音频同步）"
                }
                onClick={() =>
                  rifeLocked
                    ? setErr("RIFE 档需先下载 AI 增强组件")
                    : svpLocked
                      ? setErr("SVP 档需更新 AI 增强组件到 1.3.1+")
                      : mvtoolsLocked
                        ? setErr("MVTools 档需先下载 AI 增强组件")
                        : void pickEngine(val)
                }
              >
                {label}
              </button>
            );
          })}
          <button
            type="button"
            className={`sub-cred-btn${status?.defaultOn ? " on" : ""}`}
            title="开启后每次播放自动挂所选引擎（倍速/HDR 自动让路）"
            onClick={() => void toggleDefaultOn()}
          >
            {status?.defaultOn ? "播放时自动开 ✓" : "播放时自动开"}
          </button>
        </div>
        {(status?.engine ?? "auto") === "builtin" || (status?.engine ?? "auto") === "auto" ? (
          <div className="set-btn-row" style={{ marginTop: 6 }}>
            <span className="set-k" style={{ flex: "none" }}>内置平滑档位</span>
            {(
              [
                ["oversample", "电影", "去抖动，零模糊——oversample"],
                ["sphinx", "动漫", "sphinx + 0.65 模糊度：既丝滑又能收紧二次元线条，不发糊"],
                ["bicubic", "极致丝滑", "bicubic 默认稍糊，param -0.40 稍锐化，压制过度黏糊感"],
              ] as const
            ).map(([val, label, tip]) => {
              const cur = status?.tscale ?? "sphinx";
              return (
                <button
                  key={val}
                  type="button"
                  className={`sub-cred-btn${cur === val ? " on" : ""}`}
                  title={tip}
                  onClick={() => void pickTscale(val)}
                >
                  {label}
                </button>
              );
            })}
          </div>
        ) : null}
        <span className="set-desc">
          插帧 = 动起来更顺滑（不提高清晰度）。引擎切换下次播放生效；
          正在播放时用播放器右键「AI增强 › 插帧 开/关」实时切。
        </span>
      </div>
      {busy && pct >= 0 && (
        <div style={{ display: "flex", alignItems: "center", gap: 8, paddingLeft: 4 }}>
          <div
            style={{
              flex: 1,
              height: 6,
              borderRadius: 999,
              background: "var(--line)",
              overflow: "hidden",
            }}
          >
            <div
              style={{
                width: `${pct}%`,
                height: "100%",
                borderRadius: 999,
                background: "var(--accent-solid)",
                transition: "width 0.2s ease",
              }}
            />
          </div>
          <span className="set-desc" style={{ flex: "none", minWidth: 176, textAlign: "right" }}>
            {pct < 100 ? pct.toFixed(1) : "100"}%
            {dlSpeed > 0 && pct < 100 && (
              <>
                {" · "}
                {dlSpeed >= 1024 * 1024
                  ? `${(dlSpeed / 1024 / 1024).toFixed(1)} MB/s`
                  : `${Math.round(dlSpeed / 1024)} KB/s`}
                {dlRemain > 0 && (
                  <>
                    {" · 剩 "}
                    {dlRemain >= 60
                      ? `${Math.ceil(dlRemain / 60)} 分钟`
                      : `${Math.ceil(dlRemain)} 秒`}
                  </>
                )}
              </>
            )}
          </span>
        </div>
      )}
      <div className="set-row set-row-col" style={{ paddingLeft: 4 }}>
        <div className="set-btn-row">
          <span className="set-k" style={{ flex: "none" }}>AI 超分引擎</span>
          {(
            [
              ["off", "关闭"],
              ["dml", "AnimeJaNai · DML"],
            ] as const
          ).map(([val, label]) => {
            const cur = status?.superresEngine ?? "off";
            const on = cur === val;
            const locked = val === "dml" && !status?.superresDmlReady;
            return (
              <button
                key={val}
                type="button"
                className={`sub-cred-btn${on ? " on" : ""}`}
                style={{ opacity: locked ? 0.4 : 1 }}
                title={
                  val === "dml"
                    ? "AnimeJaNai V2 L1 x2 · DirectML · 全显卡（需基础组件）"
                    : "不挂 AI 超分（GLSL 着色器链不受影响）"
                }
                onClick={() => (locked ? setErr("需先下载基础组件") : void pickSuperres(val))}
              >
                {label}
              </button>
            );
          })}
        </div>
        <span className="set-desc">
          AI 超分限 SDR 且源 ≤1920x1200，超限自动跳过回退 GLSL 链。
        </span>
      </div>

      <div className="set-desc">
        MVTools 光流补偿补帧（全显卡）+ RIFE AI 补帧（仅 720P 及以下源实时）+ AnimeJaNai AI 超分（可选）。
        补帧：倍速 / HDR / 超 4K 自动让路；超分：SDR 且 ≤1920x1200（DML 1080P 源可能跟不上实时，自动跳过）。
        引擎切换下次播放生效，播放中用播放器的「插帧」按钮实时切。
      </div>
      {err && <div className="set-warn">{err}</div>}
      <RtxVideoRow />
    </div>
  );
}

export function RtxVideoRow() {
  type RtxStatus = {
    vsr: boolean;
    hdr: boolean;
    gpuOk: boolean;
    gpuNote: string;
    systemHdr: boolean;
    supported: boolean;
  };
  const [status, setStatus] = useState<RtxStatus | null>(null);
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);

  const refresh = () => {
    invoke<RtxStatus>("rtx_video_status")
      .then(setStatus)
      .catch((e) => setErr(String(e)));
  };
  useEffect(refresh, []);

  const pick = async (vsr: boolean, hdr: boolean) => {
    setErr("");
    setBusy(true);
    try {
      await invoke("rtx_video_set", { vsr, hdr });
      refresh();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const gpuOk = status?.gpuOk ?? false;
  const hdrUsable = gpuOk && (status?.systemHdr ?? false);

  const switchBtn = (on: boolean, enabled: boolean, title: string, onClick: () => void) => (
    <button
      type="button"
      className={`set-sw${on ? " on" : ""}`}
      aria-pressed={on}
      disabled={busy || !enabled}
      style={{ opacity: enabled ? 1 : 0.4 }}
      title={title}
      onClick={onClick}
    />
  );

  return (
    <div className="set-row set-row-col" style={{ paddingLeft: 4, gap: 8 }}>
      <div className="set-btn-row" style={{ alignItems: "baseline" }}>
        <span className="set-k" style={{ flex: "none" }}>RTX 视频增强</span>
        <span className="set-desc" style={{ flex: 1 }}>
          由显卡驱动直接处理，不用下载组件（RTX 20 系及以上）
        </span>
      </div>

      <div className="set-btn-row" style={{ gap: 8 }}>
        {switchBtn(
          status?.vsr ?? false,
          gpuOk,
          gpuOk
            ? "由显卡把画面放大到屏幕分辨率（最多 4 倍）；源不比屏幕小时不生效"
            : status?.gpuNote || "需要 NVIDIA RTX 显卡",
          () => void pick(!status?.vsr, status?.hdr ?? false),
        )}
        <span className="set-desc" style={{ flex: 1 }}>
          超分辨率：把低清画面重画到屏幕分辨率
        </span>
      </div>

      <div className="set-btn-row" style={{ gap: 8 }}>
        {switchBtn(
          status?.hdr ?? false,
          hdrUsable,
          !gpuOk
            ? status?.gpuNote || "需要 NVIDIA RTX 显卡"
            : !status?.systemHdr
              ? "先在 Windows「设置 → 系统 → 显示 → HDR」打开 HDR"
              : "把 SDR 片源转换成 HDR 输出；HDR 片源不受影响",
          () => void pick(status?.vsr ?? false, !status?.hdr),
        )}
        <span className="set-desc" style={{ flex: 1 }}>
          HDR 转换：SDR 片源转成 HDR 输出，需要屏幕已开着 HDR
        </span>
      </div>

      <div className="set-desc">
        还要在 NVIDIA App 的「系统 → 视频 → RTX 视频增强」里打开超分辨率 / HDR，否则画面不会有变化。
        正在播放时切换立即生效，可以和上面的 AI 超分、补帧同时开。
      </div>
      {status && !status.gpuOk && <div className="set-desc">{status.gpuNote}</div>}
      {err && <div className="set-warn">{err}</div>}
    </div>
  );
}
