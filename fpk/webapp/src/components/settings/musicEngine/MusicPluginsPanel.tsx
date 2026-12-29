// components/settings/musicEngine/MusicPluginsPanel.tsx —— 社区音源目录（拾光 / pdone / Huibq / playlistout / musicdl）
// 及 LX 洛雪脚本 / MusicFree plugins.json 插件导入、启停、测活与热更新管理面板。
import { useState } from "react";
import {
  Check as IcoCheck,
  Download as IcoDownload,
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
  Zap as IcoTest,
} from "@/components/icons";
import {
  deleteMusicPlugin,
  importMusicPluginScript,
  importMusicPluginUrl,
  importMusicPreset,
  testMusicPlugin,
  toggleMusicPlugin,
  updateMusicPlugin,
  type MusicCommunityPresetInfo,
  type MusicPluginInfo,
} from "../../../lib/musicOnlineApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";

export function MusicPluginsPanel({
  plugins,
  presets,
  nodeReady,
  canEditSources,
  onChanged,
}: {
  plugins: MusicPluginInfo[];
  presets: MusicCommunityPresetInfo[];
  nodeReady: boolean;
  canEditSources: boolean;
  onChanged: (nextPlugins: MusicPluginInfo[], nextPresets?: MusicCommunityPresetInfo[]) => void;
}) {
  const [urlInput, setUrlInput] = useState("");
  const [scriptOpen, setScriptOpen] = useState(false);
  const [scriptInput, setScriptInput] = useState("");
  const [busyMap, setBusyMap] = useState<Record<string, boolean>>({});
  const [importing, setImporting] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const setKeyBusy = (k: string, v: boolean) => setBusyMap((prev) => ({ ...prev, [k]: v }));

  const doInstallPreset = async (preset: MusicCommunityPresetInfo) => {
    if (!canEditSources || preset.kind === "builtin" || busyMap[preset.id]) return;
    setKeyBusy(preset.id, true);
    try {
      const res = await importMusicPreset(preset.id);
      onChanged(res.plugins, res.presets);
      showAppToast(`已导入 ${preset.name}（${res.imported.length} 个音源）`);
    } catch (e) {
      showAppToast(`导入失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setKeyBusy(preset.id, false);
    }
  };

  const handleInstallPreset = (preset: MusicCommunityPresetInfo) => {
    if (!canEditSources || preset.kind === "builtin" || busyMap[preset.id]) return;
    askConfirmEnable(
      `社区音乐源预设「${preset.name}」`,
      () => doInstallPreset(preset),
      preset.description,
    );
  };

  const doImportUrl = async () => {
    const u = urlInput.trim();
    if (!u || importing || !canEditSources) return;
    setImporting(true);
    try {
      const res = await importMusicPluginUrl(u);
      onChanged(res.plugins);
      setUrlInput("");
      showAppToast(`导入成功（共 ${res.imported.length} 个音源）`);
    } catch (e) {
      showAppToast(`导入失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setImporting(false);
    }
  };

  const handleImportUrl = () => {
    const u = urlInput.trim();
    if (!u || importing || !canEditSources) return;
    askConfirmEnable(
      "自定义网络音乐源脚本 / 订阅",
      () => doImportUrl(),
      `将拉取并运行第三方地址：${u}`,
    );
  };

  const doImportScript = async () => {
    const code = scriptInput.trim();
    if (!code || importing || !canEditSources) return;
    setImporting(true);
    try {
      const res = await importMusicPluginScript(code);
      onChanged(res.plugins);
      setScriptInput("");
      setScriptOpen(false);
      showAppToast(`已导入脚本：${res.plugin.name}`);
    } catch (e) {
      showAppToast(`脚本解析失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setImporting(false);
    }
  };

  const handleImportScript = () => {
    const code = scriptInput.trim();
    if (!code || importing || !canEditSources) return;
    askConfirmEnable(
      "自定义 JS 音乐源脚本",
      () => doImportScript(),
      "将导入并在沙箱内执行您粘贴的第三方音乐源脚本。",
    );
  };

  const doToggle = async (p: MusicPluginInfo, next: boolean) => {
    if (!canEditSources) return;
    setKeyBusy(p.id, true);
    try {
      const updated = await toggleMusicPlugin(p.id, next);
      onChanged(plugins.map((item) => (item.id === p.id ? updated : item)));
    } catch (e) {
      showAppToast(`切换失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setKeyBusy(p.id, false);
    }
  };

  const handleToggle = (p: MusicPluginInfo, next: boolean) => {
    if (!canEditSources) return;
    if (next && !p.enabled) {
      askConfirmEnable(
        `音乐源插件「${p.name}」`,
        () => doToggle(p, true),
        p.platforms && p.platforms.length > 0
          ? `涉及平台：${p.platforms.join(" / ")}，开启后将通过该第三方插件解析在线音频。`
          : "开启后将通过该第三方插件解析在线音频。",
      );
      return;
    }
    void doToggle(p, next);
  };

  const handleTest = async (p: MusicPluginInfo) => {
    setKeyBusy(`test:${p.id}`, true);
    try {
      const res = await testMusicPlugin(p.id);
      onChanged(res.plugins);
      showAppToast(
        res.ok
          ? `${p.name} 可用（${res.latency} ms）`
          : `${p.name} 不可用：${res.error || "无返回"}`,
      );
    } catch (e) {
      showAppToast(`测活异常：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setKeyBusy(`test:${p.id}`, false);
    }
  };

  const handleUpdate = async (p: MusicPluginInfo) => {
    if (!canEditSources) return;
    setKeyBusy(`upd:${p.id}`, true);
    try {
      const next = await updateMusicPlugin(p.id);
      onChanged(next);
      showAppToast(`已更新 ${p.name}`);
    } catch (e) {
      showAppToast(`更新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setKeyBusy(`upd:${p.id}`, false);
    }
  };

  const handleDelete = async (p: MusicPluginInfo) => {
    if (!canEditSources) return;
    setKeyBusy(`del:${p.id}`, true);
    try {
      const res = await deleteMusicPlugin(p.id);
      onChanged(res.plugins, res.presets);
      showAppToast(`已移除 ${p.name}`);
    } catch (e) {
      showAppToast(`删除失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setKeyBusy(`del:${p.id}`, false);
    }
  };

  return (
    <>
      {!nodeReady && (
        <div className="mse-alert is-err">
          未检测到 Node.js 22 运行时，LX 与 MusicFree 插件沙箱暂不可用，请在飞牛应用中心安装 nodejs_v22。
        </div>
      )}

      <SettingsGroup title="社区活跃音源仓库（一键导入）">
        {presets.map((preset) => {
          const isBusy = !!busyMap[preset.id];
          return (
            <div key={preset.id} className="mse-repo-item">
              <div className="mse-repo-top">
                <div className="mse-repo-head">
                  <div className="mse-repo-title-line">
                    <span className="mse-repo-name">{preset.name}</span>
                    <div className="mse-badges">
                      {preset.tags?.map((tg) => (
                        <span
                          key={tg}
                          className={`mse-badge${tg === "已内置" ? " is-ok" : " is-accent"}`}
                        >
                          {tg}
                        </span>
                      ))}
                    </div>
                  </div>
                  <div className="mse-repo-slug">{preset.repo}</div>
                </div>

                <div className="mse-repo-acts">
                  {preset.kind === "builtin" ? (
                    <span className="mse-badge is-ok">
                      <IcoCheck size={12} />
                      <span>已内置</span>
                    </span>
                  ) : (
                    <button
                      type="button"
                      className={`spg-btn${preset.installed ? "" : " is-primary"}`}
                      disabled={!canEditSources || !nodeReady || isBusy}
                      onClick={() => void handleInstallPreset(preset)}
                    >
                      <IcoDownload size={13} />
                      <span>{isBusy ? "拉取中…" : preset.installed ? "重新拉取" : "一键导入"}</span>
                    </button>
                  )}
                </div>
              </div>

              <div className="mse-repo-desc">{preset.description}</div>
            </div>
          );
        })}
      </SettingsGroup>

      <SettingsGroup title="自定义导入 LX 脚本与 MusicFree 订阅">
        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">从网络链接导入</div>
            <div className="mse-row-desc">
              支持洛雪 .js 自定义音源脚本或 MusicFree plugins.json 订阅地址，GitHub 链接自动走多镜像回退
            </div>
          </div>
          <div className="mse-form-row">
            <input
              type="text"
              className="spg-input"
              placeholder="https://raw.githubusercontent.com/.../plugins.json 或 .js"
              value={urlInput}
              disabled={!canEditSources || !nodeReady || importing}
              onChange={(e) => setUrlInput(e.target.value)}
            />
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={!canEditSources || !nodeReady || importing || !urlInput.trim()}
              onClick={() => void handleImportUrl()}
            >
              <IcoPlus size={14} />
              <span>{importing ? "导入中…" : "导入链接"}</span>
            </button>
            <button
              type="button"
              className="spg-btn"
              disabled={!canEditSources || !nodeReady}
              onClick={() => setScriptOpen((v) => !v)}
            >
              <span>{scriptOpen ? "收起源码框" : "粘贴 JS 脚本"}</span>
            </button>
          </div>

          {scriptOpen && (
            <div className="spg-subpanel">
              <textarea
                className="spg-textarea"
                style={{ minHeight: 132, fontFamily: "ui-monospace, Consolas, monospace" }}
                placeholder="粘贴完整的 LX 自定义音源脚本或 MusicFree 插件 JS 源码…"
                value={scriptInput}
                onChange={(e) => setScriptInput(e.target.value)}
              />
              <div style={{ display: "flex", justifyContent: "flex-end" }}>
                <button
                  type="button"
                  className="spg-btn is-primary"
                  disabled={importing || !scriptInput.trim()}
                  onClick={() => void handleImportScript()}
                >
                  <span>{importing ? "解析中…" : "解析并导入"}</span>
                </button>
              </div>
            </div>
          )}
        </div>
      </SettingsGroup>

      <SettingsGroup title={`已安装音源插件（${plugins.length}）`}>
        {plugins.length === 0 ? (
          <div className="mse-empty">
            尚未安装外部插件。可点击上方拾光、pdone 或 Huibq 社区预设一键导入；未安装时仍可使用内置原生网易云、QQ 源与聚合兜底接口。
          </div>
        ) : (
          plugins.map((p) => {
            const protoTag = p.protocol === "lx" ? "LX 洛雪" : "MusicFree";
            return (
              <div key={p.id} className="mse-repo-item">
                <div className="mse-repo-top">
                  <div className="mse-repo-head">
                    <div className="mse-repo-title-line">
                      <span className="mse-repo-name">{p.name}</span>
                      <div className="mse-badges">
                        <span className="mse-badge is-accent">{protoTag}</span>
                        {p.version && <span className="mse-badge">v{p.version}</span>}
                        {p.lastTestOk === true && (
                          <span className="mse-badge is-ok">可用 {p.lastTestMs ?? 0}ms</span>
                        )}
                        {p.lastTestOk === false && (
                          <span className="mse-badge is-err">异常</span>
                        )}
                      </div>
                    </div>
                    {p.platforms && p.platforms.length > 0 && (
                      <div className="mse-repo-desc">支持平台：{p.platforms.join(" / ")}</div>
                    )}
                    {p.lastTestOk === false && p.lastTestErr && (
                      <div className="mse-repo-desc" style={{ color: "var(--danger)" }}>
                        上次测活错误：{p.lastTestErr}
                      </div>
                    )}
                  </div>

                  <div className="mse-repo-acts">
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={!!busyMap[`test:${p.id}`]}
                      onClick={() => void handleTest(p)}
                      title="测活"
                    >
                      <IcoTest size={13} />
                      <span>{busyMap[`test:${p.id}`] ? "测活中" : "测活"}</span>
                    </button>
                    {p.sourceUrl && (
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={!canEditSources || !!busyMap[`upd:${p.id}`]}
                        onClick={() => void handleUpdate(p)}
                        title="更新脚本"
                      >
                        <IcoRefresh size={13} />
                        <span>更新</span>
                      </button>
                    )}
                    <button
                      type="button"
                      className="spg-btn is-danger"
                      disabled={!canEditSources || !!busyMap[`del:${p.id}`]}
                      onClick={() => void handleDelete(p)}
                      title="移除"
                    >
                      <IcoTrash size={13} />
                    </button>
                    <SettingsSwitch
                      checked={p.enabled}
                      ariaLabel={`启用 ${p.name}`}
                      disabled={!canEditSources || !!busyMap[p.id]}
                      onChange={(next) => void handleToggle(p, next)}
                    />
                  </div>
                </div>
              </div>
            );
          })
        )}
      </SettingsGroup>
      {confirmModal}
    </>
  );
}
