import { useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { open as openFileDialog } from "@tauri-apps/plugin-dialog";
import { AiEnhanceRow } from "./AiEnhanceRow";
import { SetSelect } from "./SetSelect";
// [lc-2009] 滤镜速查弹窗（折叠块版式，数据在 src/lib/shaderGuide.ts，可随新版 UI 同步搬走）
import { ShaderGuideModal } from "./ShaderGuideModal";
import type { AppSettings } from "../../types";

const SHADER_PRESET_OPTIONS = [
  { value: "aq_hq_a", label: "动漫 A4K HQ：Mode A（线条重建+放大）" },
  { value: "aq_hq_b", label: "动漫 A4K HQ：Mode B（柔和重建+放大）" },
  { value: "aq_hq_c", label: "动漫 A4K HQ：Mode C（降噪放大·噪点多）" },
  { value: "aq_hq_aa", label: "动漫 A4K HQ：Mode A+A（二次重建·极追求线条）" },
  { value: "aq_hq_bb", label: "动漫 A4K HQ：Mode B+B（二次柔和重建）" },
  { value: "aq_hq_ca", label: "动漫 A4K HQ：Mode C+A（降噪+重建）" },
  { value: "aq_ft_a", label: "动漫 A4K Fast：Mode A（轻量线条重建+放大）" },
  { value: "aq_ft_b", label: "动漫 A4K Fast：Mode B（轻量柔和重建）" },
  { value: "aq_ft_c", label: "动漫 A4K Fast：Mode C（降噪放大）" },
  { value: "aq_ft_aa", label: "动漫 A4K Fast：Mode A+A（二次轻量重建）" },
  { value: "aq_ft_bb", label: "动漫 A4K Fast：Mode B+B（二次轻量柔和重建）" },
  { value: "aq_ft_ca", label: "动漫 A4K Fast：Mode C+A（降噪+轻量重建）" },
  { value: "aq_dtdd", label: "动漫 A4K：A4K-DTDD（去噪·去模糊·细化·加深）" },
  { value: "fsrcnnx_2", label: "真人 FSRCNNX：2x2+Krig（轻量·弱显卡）" },
  { value: "fsrcnnx_8", label: "真人 FSRCNNX：2x8+Krig（均衡·推荐）" },
  { value: "fsrcnnx_16", label: "真人 FSRCNNX：2x16+SSim+Krig（高质量）" },
  { value: "fsrcnnx_56", label: "真人 FSRCNNX：2x56+SSim+Krig（极致·高配置）" },
  { value: "artcnn_16", label: "ArtCNN：/16（中等）" },
  { value: "artcnn_16ds", label: "ArtCNN：/16DS（降噪+锐化）" },
  { value: "artcnn_16dn", label: "ArtCNN：/16DN（强降噪）" },
  { value: "artcnn_32", label: "ArtCNN：/32（高质量）" },
  { value: "artcnn_32_ravu4", label: "ArtCNN：/32+RAVU-LITE-R4" },
  { value: "artcnn_32ds", label: "ArtCNN：/32DS（降噪+锐化）" },
  { value: "artcnn_32dn", label: "ArtCNN：/32DN（强降噪）" },
  { value: "artcnn_48", label: "ArtCNN：/48（极高质量·高配置）" },
  { value: "artcnn_48ds", label: "ArtCNN：/48DS（极高质量+降噪）" },
  { value: "artcnn_48ds_cmp", label: "ArtCNN：/48DS_CMP（+压缩伪影修复）" },
  { value: "cunny_faster", label: "动漫 CuNNy：faster（极轻量）" },
  { value: "cunny_fast", label: "动漫 CuNNy：fast（轻量）" },
  { value: "cunny_2x12", label: "动漫 CuNNy：2x12（入门）" },
  { value: "cunny_3x12", label: "动漫 CuNNy：3x12（低端）" },
  { value: "cunny_4x12", label: "动漫 CuNNy：4x12（中低端）" },
  { value: "cunny_4x16", label: "动漫 CuNNy：4x16（均衡）" },
  { value: "cunny_4x24", label: "动漫 CuNNy：4x24（中高端）" },
  { value: "cunny_4x32", label: "动漫 CuNNy：4x32（高端）" },
  { value: "cunny_8x32", label: "动漫 CuNNy：8x32（极致·极高开销）" },
  { value: "sw_nnedi3_x4", label: "单开关：LUMA NNEDI3/x4" },
  { value: "sw_nnedi3_x6", label: "单开关：LUMA NNEDI3/x6" },
  { value: "sw_fsrcnnx_16", label: "单开关：LUMA FSRCNNX/2x16" },
  { value: "sw_ravu_r2", label: "单开关：LUMA RAVU-ZOOM-R2" },
  { value: "sw_ravu_r3", label: "单开关：LUMA RAVU-ZOOM-R3" },
  { value: "sw_ravu_r4", label: "单开关：LUMA RAVU-LITE-R4" },
  { value: "sw_ssim_sr", label: "单开关：SSimSuperRes（放大后修正）" },
  { value: "sw_ssim_ds", label: "单开关：SSimDownscaler（高→低下采样）" },
  { value: "sw_cfl", label: "单开关：CHROMA CFL（色度放大）" },
  { value: "sw_krig", label: "单开关：CHROMA Krig（色度放大）" },
  { value: "sw_fsr_easu", label: "单开关：AMD FSR_EASU（放大）" },
  { value: "sw_fsr_rgb", label: "单开关：AMD FSR_RGB（放大）" },
  { value: "sw_aq_restore", label: "单开关：Anime4K 重建" },
  { value: "sw_aq_gan", label: "单开关：Anime4K 放大（GAN）" },
  { value: "sw_sharpen", label: "单开关：自适应锐化" },
  { value: "sw_fakehdr", label: "单开关：伪HDR（SDR 提亮观感）" },
] as const;

const RENDER_TIER_LABEL: Record<string, string> = {
  low: "流畅兼容",
  balanced: "均衡",
  quality: "高画质",
};

/** [lc-1799] 浏览按钮统一实现：系统文件选择器选 .exe，取消返回 null。 */
async function browseExe(): Promise<string | null> {
  const picked = await openFileDialog({
    multiple: false,
    title: "选择可执行文件",
    filters: [{ name: "可执行文件", extensions: ["exe"] }],
  });
  if (typeof picked === "string" && picked.trim()) return picked.trim();
  return null;
}

export function PlaybackQualityTab({
  settings,
  onSettings,
  onSubModalChange,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
  onSubModalChange?: (open: boolean) => void;
}) {
  /* ── [player] 播放器选择 ── */
  const playerKind = settings.playerKind ?? "mpv";
  const [potPath, setPotPath] = useState(() => settings.potplayerPath ?? "");
  const [potStatus, setPotStatus] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);
  const [potBusy, setPotBusy] = useState(false);

  /* [lc-1798] 本机 mpv 路径（与 PotPlayer 同款：留空自动探测 + 探测/校验按钮 + 状态行）。 */
  const [mpvLocalPath, setMpvLocalPath] = useState(() => settings.mpvPath ?? "");
  const [mpvStatus, setMpvStatus] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);
  const [mpvBusy, setMpvBusy] = useState(false);

  /* [lc-1802] 着色器（按需拉取，切到本 Tab 才查询后端） */
  const [shaderPreset, setShaderPreset] = useState("");
  const [shaderCustom, setShaderCustom] = useState(false);
  const [shaderNote, setShaderNote] = useState("");
  const [shaderChain, setShaderChain] = useState("");
  const [guideOpen, setGuideOpen] = useState(false);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    invoke<{ preset?: string; custom?: boolean; raw?: string }>("shader_settings_get")
      .then((r) => {
        if (!mountedRef.current) return;
        setShaderPreset(r?.preset ?? "");
        setShaderCustom(!!r?.custom);
        setShaderChain(r?.raw ?? "");
      })
      .catch(() => {});
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    onSubModalChange?.(guideOpen);
    return () => onSubModalChange?.(false);
  }, [guideOpen, onSubModalChange]);

  useEffect(() => {
    setMpvLocalPath(settings.mpvPath ?? "");
  }, [settings.mpvPath]);

  useEffect(() => {
    setPotPath(settings.potplayerPath ?? "");
  }, [settings.potplayerPath]);

  const shaderOptions = useMemo(
    () => [
      { value: "", label: shaderCustom ? "自定义（见说明）" : "默认（不着色器）" },
      ...SHADER_PRESET_OPTIONS,
    ],
    [shaderCustom],
  );

  const setShader = async (preset: string) => {
    setShaderPreset(preset);
    setShaderCustom(false);
    try {
      const r = await invoke<{ applied: boolean; chain?: string }>("shader_settings_set", { preset });
      if (!mountedRef.current) return;
      if (typeof r?.chain === "string") setShaderChain(r.chain);
      setShaderNote(
        preset === ""
          ? "已关闭着色器（恢复默认）" + (r?.applied ? "，本次播放已生效" : "")
          : "着色器已保存" + (r?.applied ? "，本次播放已生效" : "（下次播放生效）"),
      );
    } catch (e) {
      if (mountedRef.current) setShaderNote(String(e));
    }
  };

  const detectMpvLocal = async () => {
    setMpvBusy(true);
    setMpvStatus(null);
    try {
      const r = await invoke<{ path?: string }>("detect_mpv_local");
      if (!mountedRef.current) return;
      const p = (r?.path ?? "").trim();
      if (!p) {
        setMpvStatus({ tone: "err", text: "未探测到本机 mpv（可手动填写 mpv.exe 完整路径）" });
        return;
      }
      setMpvLocalPath(p);
      onSettings({ mpvPath: p });
      setMpvStatus({ tone: "ok", text: `已定位：${p}` });
    } catch (e) {
      if (mountedRef.current) setMpvStatus({ tone: "err", text: String(e) });
    } finally {
      if (mountedRef.current) setMpvBusy(false);
    }
  };

  /** 支持 overridePath，修复点击「浏览…」后闭包读到旧 mpvLocalPath 导致新选路径未校验未保存的 Bug。 */
  const validateMpvLocal = async (overridePath?: string) => {
    setMpvBusy(true);
    setMpvStatus(null);
    try {
      const t = (overridePath ?? mpvLocalPath).trim();
      if (!t) {
        onSettings({ mpvPath: "" });
        setMpvStatus({ tone: "dim", text: "已保存：留空 = 起播时自动探测常见安装路径" });
        return;
      }
      const r = await invoke<{ valid: boolean; resolved: string }>("validate_mpv_local_path", { path: t });
      if (!mountedRef.current) return;
      if (r?.valid && r.resolved) {
        setMpvLocalPath(r.resolved);
        onSettings({ mpvPath: r.resolved });
        setMpvStatus({ tone: "ok", text: `路径有效：${r.resolved}` });
      } else {
        setMpvStatus({ tone: "err", text: `无效路径：${t}（需为已存在的 mpv.exe）` });
      }
    } catch (e) {
      if (mountedRef.current) setMpvStatus({ tone: "err", text: String(e) });
    } finally {
      if (mountedRef.current) setMpvBusy(false);
    }
  };

  const choosePlayer = (v: string) => {
    const kind = v === "potplayer" ? "potplayer" : v === "mpv-local" ? "mpv-local" : "mpv";
    setPotStatus(null);
    setMpvStatus(null);
    onSettings({ playerKind: kind });
  };

  const detectPot = async () => {
    setPotBusy(true);
    setPotStatus(null);
    try {
      const r = await invoke<{ path?: string }>("detect_potplayer");
      if (!mountedRef.current) return;
      const p = (r?.path ?? "").trim();
      if (p) {
        setPotPath(p);
        setPotStatus({ tone: "ok", text: `已找到：${p}` });
        onSettings({ playerKind: "potplayer", potplayerPath: p });
      } else {
        setPotStatus({
          tone: "err",
          text: "未安装（未在常见安装路径找到 PotPlayer）",
        });
      }
    } catch (e) {
      if (mountedRef.current) setPotStatus({ tone: "err", text: String(e) });
    } finally {
      if (mountedRef.current) setPotBusy(false);
    }
  };

  const validatePot = async (save: boolean, overridePath?: string) => {
    const p = (overridePath ?? potPath).trim();
    if (!p) {
      setPotStatus({
        tone: "dim",
        text: "路径为空：播放时将自动探测常见安装路径",
      });
      if (save && (settings.potplayerPath ?? "")) onSettings({ potplayerPath: "" });
      return;
    }
    setPotBusy(true);
    setPotStatus(null);
    try {
      const r = await invoke<{ valid?: boolean; resolved?: string }>(
        "validate_potplayer_path",
        { path: p },
      );
      if (!mountedRef.current) return;
      if (r?.valid) {
        const resolved = (r.resolved || p).trim();
        setPotPath(resolved);
        setPotStatus({ tone: "ok", text: `已找到：${resolved}` });
        if (save && resolved !== (settings.potplayerPath ?? "")) {
          onSettings({ potplayerPath: resolved });
        }
      } else {
        setPotStatus({
          tone: "err",
          text: "路径无效（必须指向已存在的 .exe 文件）",
        });
      }
    } catch (e) {
      if (mountedRef.current) setPotStatus({ tone: "err", text: String(e) });
    } finally {
      if (mountedRef.current) setPotBusy(false);
    }
  };

  const hw = settings.mpvHardware;
  const effTier = RENDER_TIER_LABEL[hw?.effectiveTier ?? ""] ?? "自动";

  return (
    <>
      <div className="set-sec">播放器</div>
      <div className="set-row">
        <div>
          <span className="set-k">播放器选择</span>
          <div className="set-desc">
            默认随包自带 mpv；也可改用本机安装的 mpv（自动检测常见安装路径）或 PotPlayer。
            本机 mpv 出现兼容问题时请自行处理，应用不对其做适配修复。
          </div>
        </div>
        <SetSelect
          label="播放器选择"
          value={playerKind}
          options={[
            { value: "mpv", label: "自带 mpv（推荐）" },
            { value: "mpv-local", label: "本机 mpv（兼容自负）" },
            { value: "potplayer", label: "本机 PotPlayer" },
          ]}
          onChange={choosePlayer}
        />
      </div>
      {playerKind === "mpv" && (
        <div className="set-row">
          <div>
            <span className="set-k">播放窗口模式</span>
            <div className="set-desc">
              软件内一体在主窗口原位无缝切换至播放界面，完整保留 mpv 功能与控件，点右上角关闭返回主界面。
            </div>
          </div>
          <SetSelect
            label="播放窗口模式"
            value={(settings.playerIntegrated ?? true) ? "integrated" : "window"}
            options={[
              { value: "integrated", label: "软件内一体（默认）" },
              { value: "window", label: "独立窗口" },
            ]}
            onChange={(v) => onSettings({ playerIntegrated: v === "integrated" })}
          />
        </div>
      )}
      {(playerKind === "mpv" || playerKind === "mpv-local") && (
        <div className="set-row">
          <div>
            <span className="set-k">显示跳过片头片尾按钮</span>
            <div className="set-desc">
              关闭后隐藏播放器左下角的跳过悬浮按钮，仍保留进度条高亮与自动跳过。
            </div>
          </div>
          <button
            type="button"
            className={`set-sw${settings.mpvShowSkipButton ?? true ? " on" : ""}`}
            aria-pressed={settings.mpvShowSkipButton ?? true}
            aria-label="显示跳过片头片尾按钮"
            onClick={() =>
              onSettings({
                mpvShowSkipButton: !(settings.mpvShowSkipButton ?? true),
              })
            }
          />
        </div>
      )}

      <div className="set-sec">画面</div>
      {playerKind === "mpv" && (
        <div className="set-row">
          <div>
            <span className="set-k">渲染画质</span>
            <div className="set-desc">
              {hw?.primaryGpu ? `显卡：${hw.primaryGpu}，当前生效：${effTier}` : `当前生效：${effTier}`}
            </div>
          </div>
          <SetSelect
            label="渲染画质"
            value={settings.mpvRenderProfile ?? "auto"}
            options={[
              { value: "auto", label: "自动（按硬件自适应）" },
              { value: "low", label: "流畅兼容（老核显/低配）" },
              { value: "balanced", label: "均衡" },
              { value: "quality", label: "高画质（中高端独显）" },
            ]}
            onChange={(v) =>
              onSettings({
                mpvRenderProfile: v as "auto" | "low" | "balanced" | "quality",
              })
            }
          />
        </div>
      )}
      {playerKind === "mpv" && (
        <div className="set-row">
          <div>
            <span className="set-k">玻璃模糊</span>
            <div className="set-desc">
              玻璃面板后面的画面磨砂效果。若播放画面整体偏色（如发蓝），
              关闭后即可恢复。
            </div>
          </div>
          <button
            type="button"
            className={`set-sw${settings.playerGlassBlur ?? true ? " on" : ""}`}
            aria-pressed={settings.playerGlassBlur ?? true}
            aria-label="玻璃模糊"
            onClick={() =>
              onSettings({ playerGlassBlur: !(settings.playerGlassBlur ?? true) })
            }
          />
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">着色器</span>
          <div className="set-desc">
            默认为空（不着色器）。选择后立即保存并同步到播放器；与播放器内
            「着色器」菜单是同一份配置。
            {shaderCustom && " （当前为播放器侧设置的自定义链，选择预设将覆盖）"}
            {"　"}
            <button
              type="button"
              className="sg-chip"
              onClick={() => setGuideOpen(true)}
              title="按片源与性能选滤镜的组合速查表"
            >
              滤镜速查
            </button>
          </div>
        </div>
        <SetSelect
          label="着色器"
          value={shaderPreset}
          options={shaderOptions}
          onChange={(v) => void setShader(v)}
        />
      </div>
      {shaderNote && <span className="set-note">{shaderNote}</span>}

      {playerKind === "potplayer" && (
        <>
          <div className="set-sec">外部播放器路径</div>
          <div className="set-row set-row-col">
            <span className="set-k">PotPlayer 路径</span>
            <input
              className="set-input"
              type="text"
              spellCheck={false}
              placeholder="留空将自动探测常见安装路径，或填写 PotPlayerMini64.exe 的完整路径"
              value={potPath}
              disabled={potBusy}
              onChange={(e) => setPotPath(e.target.value)}
              onBlur={() => {
                if (potPath.trim() !== (settings.potplayerPath ?? "")) {
                  void validatePot(true);
                }
              }}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void validatePot(true);
                }
              }}
            />
            <div className="set-actions">
              <button
                type="button"
                className="set-btn"
                disabled={potBusy}
                onClick={async () => {
                  const p = await browseExe();
                  if (!p) return;
                  setPotPath(p);
                  await validatePot(true, p);
                }}
              >
                浏览…
              </button>
              <button type="button" className="set-btn" disabled={potBusy} onClick={detectPot}>
                自动探测
              </button>
              <button type="button" className="set-btn" disabled={potBusy} onClick={() => void validatePot(false)}>
                校验
              </button>
              {potStatus && (
                <span className={`set-pot-status ${potStatus.tone}`}>
                  {potStatus.text}
                </span>
              )}
            </div>
            <div className="set-desc">
              路径为空时，将在起播时自动探测常见安装路径；填写后需指向已存在的 .exe。
            </div>
          </div>
          <div className="set-warn">
            PotPlayer 模式不支持内置弹幕、uosc 底栏与精确暂停/跳转/倍速控制；
            需要 Referer/UA 的 HLS 源会提示切回 mpv。
          </div>
        </>
      )}

      {playerKind === "mpv-local" && (
        <>
          <div className="set-sec">外部播放器路径</div>
          <div className="set-row set-row-col">
            <span className="set-k">本机 mpv 路径</span>
            <input
              className="set-input"
              type="text"
              spellCheck={false}
              placeholder="留空将自动探测常见安装路径，或填写 mpv.exe 的完整路径"
              value={mpvLocalPath}
              disabled={mpvBusy}
              onChange={(e) => setMpvLocalPath(e.target.value)}
              onBlur={() => {
                if (mpvLocalPath.trim() !== (settings.mpvPath ?? "")) void validateMpvLocal();
              }}
              onKeyDown={(e) => {
                if (e.key === "Enter") {
                  e.preventDefault();
                  void validateMpvLocal();
                }
              }}
            />
            <div className="set-actions">
              <button
                type="button"
                className="set-btn"
                disabled={mpvBusy}
                onClick={async () => {
                  const p = await browseExe();
                  if (!p) return;
                  setMpvLocalPath(p);
                  await validateMpvLocal(p);
                }}
              >
                浏览…
              </button>
              <button type="button" className="set-btn" disabled={mpvBusy} onClick={detectMpvLocal}>
                自动探测
              </button>
              <button type="button" className="set-btn" disabled={mpvBusy} onClick={() => void validateMpvLocal()}>
                校验
              </button>
              {mpvStatus && (
                <span className={`set-pot-status ${mpvStatus.tone}`}>{mpvStatus.text}</span>
              )}
            </div>
            <div className="set-desc">
              路径为空时，将在起播时自动探测常见安装路径（Program Files / winget / PATH）；填写后需指向已存在的 mpv.exe。
            </div>
          </div>
          <div className="set-warn">
            本机 mpv 不包含应用自带播放器的配套能力（uosc 底栏、内置弹幕、字幕搜索/挂载、
            快进快捷键等脚本均不加载）；出现兼容问题请自行处理，应用不做适配修复。
          </div>
        </>
      )}

      <div className="set-sec">AI 补帧与超分</div>
      <AiEnhanceRow />

      <div className="set-sec">性能</div>
      <div className="set-row">
        <div>
          <span className="set-k">性能模式</span>
          <div className="set-desc">关闭动画与磨砂效果，低配机更流畅</div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.perfMode ? " on" : ""}`}
          aria-pressed={settings.perfMode}
          aria-label="性能模式"
          onClick={() => onSettings({ perfMode: !settings.perfMode })}
        />
      </div>

      {/* [lc-2009] 滤镜速查弹窗：折叠块版式（动漫/真人场景推荐 + 系列速查 + 单开关叠加） */}
      <ShaderGuideModal
        open={guideOpen}
        onClose={() => setGuideOpen(false)}
        onApply={setShader}
        chain={shaderChain}
        onChainChange={(nextChain) => {
          setShaderChain(nextChain);
          invoke<{ preset?: string; custom?: boolean; raw?: string }>("shader_settings_get")
            .then((r) => {
              if (!mountedRef.current) return;
              setShaderPreset(r?.preset ?? "");
              setShaderCustom(!!r?.custom);
              setShaderChain(r?.raw ?? nextChain);
            })
            .catch(() => {});
        }}
      />
    </>
  );
}
