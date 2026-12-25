import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { openUrl } from "@tauri-apps/plugin-opener";
import { SetSelect } from "./SetSelect";
import {
  GAMEPAD_DEFAULTS,
  GAMEPAD_KEY_TABLE,
  GAMEPAD_RANGES,
  detectGamepad,
  fetchGamepadStatus,
  type GamepadStatusPayload,
} from "../../hooks/useGamepad";
// [mesh-bg] 动态底色：预设色表（托盘选项/默认值来源）+ 设置页实时预览
import { MESH_DEFAULT_COLORS, MESH_DEFAULT_PRESET, MESH_PRESETS, resolveMeshPalette } from "../background/palette";
import { MeshPreview } from "../background/MeshPreview";
import { ALLOW_REGISTRY_AUTOSTART, ALLOW_SELF_UPDATE } from "../../lib/storeEdition";
// [liquid-theme] 音效试听：只在用户点按钮时创建 AudioContext（Autoplay 政策要求手势内解锁）
import { auditionLiquidStage, createLiquidAudio, type LiquidAudio } from "../liquid-theme/audio";
import type { AppSettings } from "../../types";

const PAD_SETTING_FIELD = {
  stickDeadzone: "gamepadDeadzone",
  directionThreshold: "gamepadDirectionThreshold",
  repeatDelay: "gamepadRepeatDelay",
  repeatInterval: "gamepadRepeatInterval",
} as const;

const GAMEPAD_SLIDERS = [
  {
    key: "stickDeadzone",
    label: "摇杆死区",
    desc: "低于此值视为没有推杆（0.10–0.50）",
    fmt: (v: number) => v.toFixed(2),
  },
  {
    key: "directionThreshold",
    label: "方向阈值",
    desc: "推杆超过此值才触发方向（0.20–0.80）",
    fmt: (v: number) => v.toFixed(2),
  },
  {
    key: "repeatDelay",
    label: "长按延迟",
    desc: "按住多久开始连续移动（100–800ms）",
    fmt: (v: number) => `${Math.round(v)}ms`,
  },
  {
    key: "repeatInterval",
    label: "连跳间隔",
    desc: "连续移动的间隔（50–400ms）",
    fmt: (v: number) => `${Math.round(v)}ms`,
  },
] as const;

export function GeneralAppearanceTab({
  settings,
  onSettings,
  theme,
  onSubModalChange,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
  theme?: "light" | "dark";
  onSubModalChange?: (open: boolean) => void;
}) {
  const [busy, setBusy] = useState(false);
  const [note, setNote] = useState("");
  // [lc-2091] 关闭更新提醒的二次确认浮层（玻璃 .close-ask，替代原生 window.confirm）
  const [confirmUpdateOff, setConfirmUpdateOff] = useState(false);
  const [autostart, setAutostart] = useState(
    () => localStorage.getItem("fntv-autostart") === "1",
  );

  useEffect(() => {
    onSubModalChange?.(confirmUpdateOff);
    return () => onSubModalChange?.(false);
  }, [confirmUpdateOff, onSubModalChange]);

  /* [mesh-bg] 预览用的配色：与主背景共用 resolveMeshPalette（同源，避免预览与实际不一致）。
     theme 缺省时回落到 DOM 上的真实主题 —— 面板可能被独立渲染（如测试/未来复用到别处）。 */
  const meshTheme: "light" | "dark" =
    theme ??
    (typeof document !== "undefined" && document.documentElement.getAttribute("data-theme") === "dark"
      ? "dark"
      : "light");
  const previewPalette = resolveMeshPalette(
    settings.meshBgPreset ?? MESH_DEFAULT_PRESET,
    meshTheme,
    settings.meshBgColors ?? MESH_DEFAULT_COLORS,
  );

  /* [liquid-theme] 主题切换音效试听：实例**懒创建**（首次点试听时，处于用户手势内），
     用完保留复用，卸载时 dispose。音量跟随当前设置实时同步。 */
  const auditionRef = useRef<LiquidAudio | null>(null);
  const audition = (stage: "pour" | "impact" | "rise" | "settle", direction: "darken" | "lighten") => {
    if (!auditionRef.current) {
      auditionRef.current = createLiquidAudio({ volume: settings.themeSoundVolume ?? 0.45 });
    }
    const a = auditionRef.current;
    a.setVolume(settings.themeSoundVolume ?? 0.45);
    a.setMuted(false);
    auditionLiquidStage(a, stage, direction);
  };
  useEffect(
    () => () => {
      auditionRef.current?.dispose();
      auditionRef.current = null;
    },
    [],
  );

  /* ── 手柄 ──
     配置真值在 Rust（get_settings / set_settings 的 gamepad* 字段），
     死区/阈值/长按连跳也由 Rust 侧消费；前端只负责编辑与显示。
     连接状态由 `gamepad-status` 事件刷新，初始化调 `gamepad_status`。 */
  const padEnabled = settings.gamepadEnabled ?? GAMEPAD_DEFAULTS.enabled;
  const padValues = {
    stickDeadzone: settings.gamepadDeadzone ?? GAMEPAD_DEFAULTS.stickDeadzone,
    directionThreshold:
      settings.gamepadDirectionThreshold ?? GAMEPAD_DEFAULTS.directionThreshold,
    repeatDelay: settings.gamepadRepeatDelay ?? GAMEPAD_DEFAULTS.repeatDelay,
    repeatInterval: settings.gamepadRepeatInterval ?? GAMEPAD_DEFAULTS.repeatInterval,
  } as const;

  const [padConn, setPadConn] = useState<{ connected: boolean; name: string }>({
    connected: false,
    name: "",
  });

  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    void fetchGamepadStatus().then((st) => {
      if (alive) setPadConn(st);
    });
    listen<GamepadStatusPayload>("gamepad-status", (e) => {
      if (!alive) return;
      setPadConn({
        connected: !!e.payload?.connected,
        name: String(e.payload?.name ?? ""),
      });
    })
      .then((f) => {
        if (alive) un = f;
        else f();
      })
      .catch(() => {});
    return () => {
      alive = false;
      un?.();
    };
  }, []);

  const detectPad = async () => {
    setPadConn(await detectGamepad());
  };

  const setPadNum = (key: keyof typeof PAD_SETTING_FIELD, value: number) => {
    onSettings({ [PAD_SETTING_FIELD[key]]: value } as Partial<AppSettings>);
  };

  /** [lc-1437] 自启开关：真值在系统注册表里，前端只在 localStorage 记一份 UI 状态。
   *  写入失败（权限/杀软拦截）时**回滚开关**并把错误显示出来 —— 不能出现
   *  "界面显示已开启、实际没写进注册表"这种静默不一致。 */
  const toggleAutostart = async () => {
    const next = !autostart;
    setBusy(true);
    setNote("");
    try {
      await invoke("set_autostart", { enabled: next });
      setAutostart(next);
      localStorage.setItem("fntv-autostart", next ? "1" : "0");
      setNote(next ? "已设为开机自启" : "已取消开机自启");
    } catch (e) {
      setNote(String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <div className="set-sec">启动与窗口</div>
      <div className="set-row">
        <div>
          <span className="set-k">启动页</span>
          <div className="set-desc">登录成功后进入的页面</div>
        </div>
        <SetSelect
          label="启动页"
          value={settings.launchPage}
          disabled={busy}
          options={[
            { value: "home", label: "首页" },
            { value: "discover", label: "发现页" },
          ]}
          onChange={(v) => onSettings({ launchPage: v as AppSettings["launchPage"] })}
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">开机自启</span>
          <div className="set-desc">
            {ALLOW_REGISTRY_AUTOSTART
              ? "登录系统后自动启动本程序"
              : "Microsoft Store 版本请在系统启动应用设置中管理开机自启"}
          </div>
        </div>
        {ALLOW_REGISTRY_AUTOSTART ? (
          <button
            type="button"
            className={`set-sw${autostart ? " on" : ""}`}
            disabled={busy}
            aria-pressed={autostart}
            aria-label="开机自启"
            onClick={toggleAutostart}
          />
        ) : (
          <button
            type="button"
            className="set-btn"
            onClick={() => void openUrl("ms-settings:startupapps").catch(() => {})}
          >
            打开系统设置
          </button>
        )}
      </div>
      {/* [lc-2090] 更新提醒开关：关闭 = 完全停止检测更新，需二次确认；商店版由 Microsoft Store 自动管理 */}
      {ALLOW_SELF_UPDATE && (
        <div className="set-row">
          <div>
            <span className="set-k">更新提醒</span>
            <div className="set-desc">新版本发布时弹窗提醒（启动自动检查加定时复查）</div>
          </div>
          <button
            type="button"
            className={`set-sw${!settings.updateRemindOff ? " on" : ""}`}
            disabled={busy}
            aria-pressed={!settings.updateRemindOff}
            aria-label="更新提醒"
            onClick={() => {
              if (settings.updateRemindOff) {
                onSettings({ updateRemindOff: false });
                return;
              }
              setConfirmUpdateOff(true);
            }}
          />
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">关闭按钮</span>
          <div className="set-desc">点窗口右上角关闭时的行为</div>
        </div>
        <SetSelect
          label="关闭按钮行为"
          value={settings.exitMode}
          disabled={busy}
          options={[
            { value: "ask", label: "每次询问" },
            { value: "tray", label: "最小化到托盘" },
            { value: "exit", label: "直接退出" },
          ]}
          onChange={(v) => onSettings({ exitMode: v as AppSettings["exitMode"] })}
        />
      </div>
      {/* [lc-2057] 播放时自动隐藏主窗：调起播放器后把软件窗口收起来，
          播放器关闭时再显示回来。从托盘点一下也能随时叫出来。 */}
      <div className="set-row">
        <div>
          <span className="set-k">播放时隐藏主窗口</span>
          <div className="set-desc">
            调起播放器后自动隐藏软件窗口，关闭播放器再显示回来。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.hideMainOnPlay ? " on" : ""}`}
          aria-pressed={!!settings.hideMainOnPlay}
          aria-label="播放时隐藏主窗口"
          disabled={busy}
          onClick={() => onSettings({ hideMainOnPlay: !settings.hideMainOnPlay })}
        />
      </div>
      {note && <div className="set-note">{note}</div>}

      <div className="set-sec">界面与外观</div>
      {/* ── [mesh-bg] 动态底色（shaders.paper.design/mesh-gradient）──
          四项：开关 / 配色 / 速度 / 浓度。默认关闭 = 老用户画面零变化。
          「自定义颜色」选中后才出现 4 个色块，避免常驻占位。 */}
      <div className="set-row">
        <div>
          <span className="set-k">动态底色</span>
          <div className="set-desc">
            可流动的网点渐变作为软件背景，配色跟随深浅主题
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.meshBgEnabled ? " on" : ""}`}
          aria-pressed={!!settings.meshBgEnabled}
          aria-label="动态底色"
          onClick={() => onSettings({ meshBgEnabled: !settings.meshBgEnabled })}
        />
      </div>
      {settings.meshBgEnabled && (
        <>
          <div className="set-row set-row-col">
            <span className="set-k">预览</span>
            <MeshPreview
              colors={previewPalette.colors}
              distortion={previewPalette.distortion}
              swirl={previewPalette.swirl}
              speed={(settings.meshBgSpeed ?? 0.6) === 0 ? 0 : Math.max(0.35, settings.meshBgSpeed ?? 0.6)}
              opacity={settings.meshBgOpacity ?? 35}
              theme={meshTheme}
              disabled={settings.perfMode}
            />
            <div className="set-desc">
              预览按缩略尺寸渲染，实际背景铺满整个窗口，色斑位置会不同
            </div>
          </div>
          <div className="set-row">
            <div>
              <span className="set-k">配色</span>
              <div className="set-desc">切换底色色板；深浅主题各有一套配比</div>
            </div>
            <SetSelect
              label="底色配色"
              value={settings.meshBgPreset ?? MESH_DEFAULT_PRESET}
              disabled={busy}
              options={MESH_PRESETS.map((p) => ({ value: p.id, label: p.label }))}
              onChange={(v) =>
                onSettings({ meshBgPreset: v as AppSettings["meshBgPreset"] })
              }
            />
          </div>
          {(settings.meshBgPreset ?? MESH_DEFAULT_PRESET) === "custom" && (
            <div className="set-row set-row-col">
              <span className="set-k">自定义颜色</span>
              <div className="mesh-swatches">
                {(settings.meshBgColors ?? MESH_DEFAULT_COLORS).map((c, i) => (
                  <label className="mesh-swatch" key={i}>
                    <input
                      type="color"
                      value={c}
                      aria-label={`第 ${i + 1} 个色斑颜色`}
                      onChange={(e) => {
                        const next = [...(settings.meshBgColors ?? MESH_DEFAULT_COLORS)];
                        next[i] = e.target.value;
                        onSettings({ meshBgColors: next });
                      }}
                    />
                    <span style={{ background: c }} />
                  </label>
                ))}
              </div>
              <div className="set-desc">色斑随动画缓慢流动；四种颜色按各自轨迹漂移</div>
            </div>
          )}
          <div className={`set-row set-slider-row${settings.perfMode ? " set-row-dim" : ""}`}>
            <div>
              <span className="set-k">流动速度</span>
              <div className="set-desc">
                {settings.perfMode ? "性能模式下动态底色不渲染" : "0 为静止"}
              </div>
            </div>
            <div className="set-range-wrap">
              <input
                type="range"
                className="set-range"
                min={0}
                max={2}
                step={0.1}
                value={settings.meshBgSpeed ?? 0.6}
                disabled={busy || settings.perfMode}
                aria-label="流动速度"
                onChange={(e) => onSettings({ meshBgSpeed: Number(e.target.value) })}
              />
              <span className="set-range-val">
                {(settings.meshBgSpeed ?? 0.6) === 0
                  ? "静止"
                  : `${(settings.meshBgSpeed ?? 0.6).toFixed(1)}×`}
              </span>
            </div>
          </div>
          <div className="set-row set-slider-row">
            <div>
              <span className="set-k">可见度</span>
              <div className="set-desc">越高色斑越明显；过高会让文字对比度下降</div>
            </div>
            <div className="set-range-wrap">
              <input
                type="range"
                className="set-range"
                min={5}
                max={100}
                step={5}
                value={settings.meshBgOpacity ?? 35}
                disabled={busy}
                aria-label="底色可见度"
                onChange={(e) => onSettings({ meshBgOpacity: Number(e.target.value) })}
              />
              <span className="set-range-val">{settings.meshBgOpacity ?? 35}%</span>
            </div>
          </div>
        </>
      )}
      {/* [lc-2396] 详情页版式（剧集与电影共用）：original = 原有版式，polaris = 影院全屏详情页 */}
      <div className="set-row">
        <div>
          <span className="set-k">详情页版式</span>
          <div className="set-desc">
            影院：全屏背景大图配玻璃控制台，并同步启用动态海报环境光。原版：原有剧集两栏与电影杂志风。
          </div>
        </div>
        <SetSelect
          label="详情页版式"
          value={settings.detailStyle ?? "polaris"}
          disabled={busy}
          options={[
            { value: "polaris", label: "影院（默认）" },
            { value: "original", label: "原版" },
          ]}
          onChange={(v) => onSettings({ detailStyle: v as AppSettings["detailStyle"] })}
        />
      </div>
      {(settings.detailStyle ?? "polaris") !== "polaris" && (
        <div className="set-row">
          <div>
            <span className="set-k">电影详情页版式</span>
            <div className="set-desc">
              杂志：左标题右海报双栏，标题为艺术字。经典：满幅头图铺满首屏。
            </div>
          </div>
          <SetSelect
            label="电影详情页版式"
            value={settings.movieDetailStyle ?? "editorial"}
            disabled={busy}
            options={[
              { value: "editorial", label: "杂志（双栏，默认）" },
              { value: "classic", label: "经典（满幅头图）" },
            ]}
            onChange={(v) =>
              onSettings({ movieDetailStyle: v as AppSettings["movieDetailStyle"] })
            }
          />
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">首页轮播样式</span>
          <div className="set-desc">
            放映厅：无框柔糊浅底画廊（海报立卡与双行药丸播放）搭配非线性弹簧视差切换与右侧进度点，与影院详情页统一。横滑：整屏海报左右滑动。
          </div>
        </div>
        <SetSelect
          label="首页轮播样式"
          value={settings.carouselStyle ?? "spotlight"}
          disabled={busy}
          options={[
            { value: "spotlight", label: "放映厅（默认）" },
            { value: "misty", label: "横滑" },
          ]}
          onChange={(v) =>
            onSettings({ carouselStyle: v as AppSettings["carouselStyle"] })
          }
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">轮播透明标题</span>
          <div className="set-desc">首页轮播用影片透明 Logo 代替文字标题（无 Logo 时自动用文字）</div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.carouselLogo ? " on" : ""}`}
          aria-pressed={settings.carouselLogo}
          aria-label="轮播透明标题"
          onClick={() => onSettings({ carouselLogo: !settings.carouselLogo })}
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">4K 高清剧照</span>
          <div className="set-desc">首页轮播与详情页优先加载 TMDB 原图（4K），关闭时使用 1280px 节省内存</div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.hdStills4k ? " on" : ""}`}
          aria-pressed={!!settings.hdStills4k}
          aria-label="4K 高清剧照"
          onClick={() => onSettings({ hdStills4k: !settings.hdStills4k })}
        />
      </div>

      {/* ── [liquid-theme] 主题切换音效 ── */}
      <div className="set-row">
        <div>
          <span className="set-k">主题切换音效</span>
          <div className="set-desc">
            深浅切换时配合液体动画的水声（本地合成，不联网）。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.themeSound ? " on" : ""}`}
          aria-pressed={!!settings.themeSound}
          aria-label="主题切换音效"
          onClick={() => onSettings({ themeSound: !settings.themeSound })}
        />
      </div>
      {settings.themeSound && (
        <>
          <div className="set-row set-slider-row">
            <div>
              <span className="set-k">音效音量</span>
              <div className="set-desc">仅影响主题切换音效</div>
            </div>
            <div className="set-range-wrap">
              <input
                type="range"
                className="set-range"
                min={0}
                max={100}
                step={5}
                value={Math.round((settings.themeSoundVolume ?? 0.45) * 100)}
                aria-label="主题切换音效音量"
                onChange={(e) => onSettings({ themeSoundVolume: Number(e.target.value) / 100 })}
              />
              <span className="set-range-val">
                {Math.round((settings.themeSoundVolume ?? 0.45) * 100)}%
              </span>
            </div>
          </div>
          <div className="set-row set-row-col">
            <span className="set-k">试听</span>
            <div className="set-actions">
              <button type="button" className="set-btn" onClick={() => audition("pour", "darken")}>
                流出
              </button>
              <button type="button" className="set-btn" onClick={() => audition("impact", "darken")}>
                落底
              </button>
              <button type="button" className="set-btn" onClick={() => audition("rise", "lighten")}>
                上涨
              </button>
              <button type="button" className="set-btn" onClick={() => audition("settle", "lighten")}>
                完成
              </button>
            </div>
          </div>
        </>
      )}

      {/* ── 手柄操作（按需展开参数，开启前保持简洁） ── */}
      <div className="set-sec">手柄操作</div>
      <div className="set-row">
        <div>
          <span className="set-k">启用手柄操作</span>
          <div className="set-desc">用 Xbox 布局手柄浏览界面与控制播放</div>
        </div>
        <button
          type="button"
          className={`set-sw${padEnabled ? " on" : ""}`}
          aria-pressed={padEnabled}
          aria-label="启用手柄操作"
          onClick={() => onSettings({ gamepadEnabled: !padEnabled })}
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">连接状态</span>
          <div className="set-desc">需先按一下手柄按键以便系统识别</div>
        </div>
        <div className="set-pad-status">
          <span className={`set-pad-dot${padConn.connected ? " on" : " off"}`} />
          <span className="set-pad-name" title={padConn.name}>
            {padConn.connected ? padConn.name || "已连接" : "未检测到"}
          </span>
          <button
            type="button"
            className="set-btn"
            onClick={() => void detectPad()}
          >
            检测
          </button>
        </div>
      </div>
      {padEnabled && (
        <>
          {GAMEPAD_SLIDERS.map((s) => {
            const range = GAMEPAD_RANGES[s.key];
            return (
              <div className="set-row set-pad-slider" key={s.key}>
                <div>
                  <span className="set-k">{s.label}</span>
                  <div className="set-desc">{s.desc}</div>
                </div>
                <div className="set-range-wrap">
                  <input
                    type="range"
                    className="set-range"
                    min={range.min}
                    max={range.max}
                    step={range.step}
                    value={padValues[s.key]}
                    aria-label={s.label}
                    onChange={(e) => setPadNum(s.key, Number(e.target.value))}
                  />
                  <span className="set-range-val">{s.fmt(padValues[s.key])}</span>
                </div>
              </div>
            );
          })}
          <div className="set-pad-keys" aria-label="手柄按键说明">
            {GAMEPAD_KEY_TABLE.map((k) => (
              <div className="set-pad-key" key={k.btn}>
                <span className="set-pad-btn">{k.label}</span>
                <span className="set-pad-act">{k.action}</span>
              </div>
            ))}
          </div>
          <div className="set-hint">
            播放时 A 暂停、LB/RB 快退/快进 5 秒、LT/RT 调倍速、B 停止；界面中方向键移动焦点，
            A 确认。窗口失去焦点时系统会暂停手柄监听，点回窗口即可恢复。
          </div>
        </>
      )}

      {/* [lc-2091] 关闭更新提醒的二次确认（玻璃浮层，复用 .close-ask 同套样式） */}
      {ALLOW_SELF_UPDATE && confirmUpdateOff && (
        <div className="close-ask" onClick={() => setConfirmUpdateOff(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>关闭更新提醒</h3>
            <p>关闭后将完全停止检测更新：不再弹出新版本提醒，旧版本的问题将不予处理。</p>
            <div className="close-ask-acts">
              <button type="button" className="set-btn" onClick={() => setConfirmUpdateOff(false)}>
                取消
              </button>
              <button
                type="button"
                className="set-btn danger"
                onClick={() => {
                  setConfirmUpdateOff(false);
                  onSettings({ updateRemindOff: true });
                }}
              >
                关闭更新提醒
              </button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
