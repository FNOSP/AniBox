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
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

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

  const setKeyBusy = (k: string, v: boolean) =>
    setBusyMap((prev) => ({ ...prev, [k]: v }));

  const handleInstallPreset = async (preset: MusicCommunityPresetInfo) => {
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

  const handleImportUrl = async () => {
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

  const handleImportScript = async () => {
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

  const handleToggle = async (p: MusicPluginInfo, next: boolean) => {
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
        <div
          style={{
            padding: "10px 14px",
            borderRadius: 10,
            background: "rgba(239,68,68,0.12)",
            color: "var(--tx1)",
            fontSize: 13,
            marginBottom: 12,
          }}
        >
          未检测到 Node.js 22 运行时，LX / MusicFree 插件沙箱暂不可用；请在飞牛应用中心安装 nodejs_v22。
        </div>
      )}

      <SettingsGroup title="社区活跃音源仓库（一键导入）">
        {presets.map((preset) => {
          const isBusy = !!busyMap[preset.id];
          return (
            <SettingsRow
              key={preset.id}
              label={`${preset.name}（${preset.repo}）`}
              value={preset.description}
              control={
                preset.kind === "builtin" ? (
                  <span
                    style={{
                      display: "inline-flex",
                      alignItems: "center",
                      gap: 4,
                      fontSize: 12,
                      color: "var(--accent)",
                      fontWeight: 600,
                    }}
                  >
                    <IcoCheck size={14} />
                    <span>已内置</span>
                  </span>
                ) : (
                  <button
                    type="button"
                    className="spg-btn"
                    disabled={!canEditSources || !nodeReady || isBusy}
                    onClick={() => void handleInstallPreset(preset)}
                  >
                    <IcoDownload size={14} />
                    <span>{isBusy ? "拉取中…" : preset.installed ? "重新拉取" : "一键导入"}</span>
                  </button>
                )
              }
            />
          );
        })}
      </SettingsGroup>

      <SettingsGroup title="自定义导入 LX 脚本 / MusicFree 订阅">
        <SettingsRow
          label="从链接导入"
          value="支持洛雪 .js 音源脚本链接或 MusicFree plugins.json 订阅地址（GitHub 链接自动多镜像回退）"
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <input
                type="text"
                className="spg-input"
                style={{ width: 320 }}
                placeholder="https://raw.githubusercontent.com/.../plugins.json 或 .js"
                value={urlInput}
                disabled={!canEditSources || !nodeReady || importing}
                onChange={(e) => setUrlInput(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn"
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
          }
        />

        {scriptOpen && (
          <div style={{ padding: "8px 16px 14px" }}>
            <textarea
              className="spg-input"
              style={{ width: "100%", minHeight: 120, height: "auto", fontFamily: "monospace", fontSize: 12 }}
              placeholder="粘贴完整的 LX 自定义音源脚本或 MusicFree 插件 JS 源码…"
              value={scriptInput}
              onChange={(e) => setScriptInput(e.target.value)}
            />
            <div style={{ marginTop: 8, display: "flex", justifyContent: "flex-end" }}>
              <button
                type="button"
                className="spg-btn"
                disabled={importing || !scriptInput.trim()}
                onClick={() => void handleImportScript()}
              >
                <span>{importing ? "解析中…" : "解析并导入"}</span>
              </button>
            </div>
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title={`已安装音源插件（${plugins.length}）`}>
        {plugins.length === 0 ? (
          <SettingsRow
            label="尚未安装外部插件"
            value="可点击上方拾光 / pdone / Huibq 社区预设一键导入，未安装时仍可使用内置原生源与聚合接口"
          />
        ) : (
          plugins.map((p) => {
            const protoTag = p.protocol === "lx" ? "LX 洛雪" : "MusicFree";
            const pfText = p.platforms?.length ? `平台: ${p.platforms.join("/")}` : "";
            const testText =
              p.lastTestOk === true
                ? `可用 (${p.lastTestMs ?? 0}ms)`
                : p.lastTestOk === false
                  ? `异常: ${p.lastTestErr || "失败"}`
                  : "";
            const metaParts = [protoTag, p.version ? `v${p.version}` : "", pfText, testText].filter(Boolean);
            return (
              <SettingsRow
                key={p.id}
                label={p.name}
                value={metaParts.join("  ")}
                control={
                  <div style={{ display: "flex", gap: 6, alignItems: "center" }}>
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
                      </button>
                    )}
                    <button
                      type="button"
                      className="spg-btn"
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
                }
              />
            );
          })
        )}
      </SettingsGroup>
    </>
  );
}
