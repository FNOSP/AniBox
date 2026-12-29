// components/settings/musicEngine/MusicEngineSection.tsx —— 「音乐源引擎」总控工作台。
// 分层组织四大子面板：基础与策略 / 社区音源与插件（LX & MusicFree）/ 网易云与歌单导入 / 边听边存与试搜。
import { useCallback, useEffect, useState } from "react";
import {
  HardDrive as IcoStorage,
  Layers as IcoPlugins,
  Settings as IcoBasic,
  UserCheck as IcoAccount,
} from "@/components/icons";
import {
  DEFAULT_MUSIC_CONFIG,
  fetchImportedPlaylists,
  fetchMusicOnlineStatus,
  fetchMusicPluginsAndPresets,
  fetchSavedMusicList,
  saveMusicOnlineConfig,
  saveMusicTrackToNas,
  type ImportedPlaylistInfo,
  type MusicCommunityPresetInfo,
  type MusicOnlineConfigInfo,
  type MusicOnlineStatusResponse,
  type MusicOnlineTrackInfo,
  type MusicPluginInfo,
  type SavedMusicRecordInfo,
} from "../../../lib/musicOnlineApi";
import {
  fetchClientAuthStatus,
  toggleClientAuth,
  type ClientAuthSnapshot,
} from "../../../lib/nasServicesApi";
import { showAppToast } from "../../../lib/metaApply";
import { MusicAccountsPanel } from "./MusicAccountsPanel";
import { MusicBasicPanel } from "./MusicBasicPanel";
import { MusicPluginsPanel } from "./MusicPluginsPanel";
import { MusicStoragePanel } from "./MusicStoragePanel";

type SubTab = "basic" | "plugins" | "accounts" | "storage";

const SUB_TABS: Array<{ value: SubTab; label: string; icon: typeof IcoBasic }> = [
  { value: "basic", label: "基础与策略", icon: IcoBasic },
  { value: "plugins", label: "音源与插件", icon: IcoPlugins },
  { value: "accounts", label: "网易云与歌单", icon: IcoAccount },
  { value: "storage", label: "边听边存", icon: IcoStorage },
];

export function MusicEngineSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [subTab, setSubTab] = useState<SubTab>("basic");
  const [status, setStatus] = useState<MusicOnlineStatusResponse>({
    ok: true,
    config: DEFAULT_MUSIC_CONFIG,
    endpoint: "/api/v1/music-online",
    nodeReady: false,
    pluginCount: 0,
    enabledPluginCount: 0,
    neteaseAccount: { loggedIn: false },
    playlistCount: 0,
    savedCount: 0,
    savedBytes: 0,
    effectiveSaveDir: "",
  });
  const [authSnap, setAuthSnap] = useState<ClientAuthSnapshot | null>(null);
  const [plugins, setPlugins] = useState<MusicPluginInfo[]>([]);
  const [presets, setPresets] = useState<MusicCommunityPresetInfo[]>([]);
  const [playlists, setPlaylists] = useState<ImportedPlaylistInfo[]>([]);
  const [savedList, setSavedList] = useState<SavedMusicRecordInfo[]>([]);
  const [savedBytes, setSavedBytes] = useState(0);
  const [busy, setBusy] = useState(false);

  const reloadAll = useCallback(async () => {
    try {
      const [st, pp, pls, sv, auth] = await Promise.all([
        fetchMusicOnlineStatus(),
        fetchMusicPluginsAndPresets(),
        fetchImportedPlaylists(),
        fetchSavedMusicList(),
        fetchClientAuthStatus().catch(() => null),
      ]);
      setStatus(st);
      setPlugins(pp.plugins);
      setPresets(pp.presets);
      setPlaylists(pls);
      setSavedList(sv.list);
      setSavedBytes(sv.totalBytes);
      if (auth) setAuthSnap(auth);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void reloadAll();
  }, [reloadAll, refreshSeq]);

  const handleSaveConfig = async (next: MusicOnlineConfigInfo, toast?: string) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const saved = await saveMusicOnlineConfig(next);
      setStatus((prev) => ({
        ...prev,
        config: saved.config,
        effectiveSaveDir: saved.effectiveSaveDir || prev.effectiveSaveDir,
      }));
      if (toast) showAppToast(toast);
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleToggleClientAuth = async (next: boolean) => {
    if (!canEditSources || busy) return;
    setBusy(true);
    try {
      const enabled = await toggleClientAuth(next);
      setAuthSnap((prev) => (prev ? { ...prev, enabled } : prev));
      showAppToast(enabled ? "已开启外部客户端授权" : "已关闭外部客户端授权");
    } catch (e) {
      showAppToast(`切换授权失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleSaveTrack = async (track: MusicOnlineTrackInfo) => {
    try {
      const res = await saveMusicTrackToNas(track, status.config.quality);
      setSavedList(res.list);
      setSavedBytes(res.totalBytes);
      setStatus((prev) => ({ ...prev, savedCount: res.list.length, savedBytes: res.totalBytes }));
      showAppToast(`已转存至 NAS：${res.record.title}`);
    } catch (e) {
      showAppToast(`转存失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const enabledPluginCount = plugins.filter((p) => p.enabled).length;

  return (
    <div className="spg-section mse-root">
      {/* 顶部四格状态概览 */}
      <div className="mse-metrics">
        <div className="mse-metric-card">
          <div className="mse-metric-label">引擎状态</div>
          <div className={`mse-metric-val${status.config.enabled ? " is-ok" : " is-dim"}`}>
            {status.config.enabled ? "运行中" : "已停用"}
          </div>
          <div className="mse-metric-sub">
            {status.nodeReady ? `Node ${status.nodeVersion || "22 就绪"}` : "未检出 Node.js 22"}
          </div>
        </div>

        <div className="mse-metric-card">
          <div className="mse-metric-label">社区音源插件</div>
          <div className="mse-metric-val">
            {enabledPluginCount} / {plugins.length}
          </div>
          <div className="mse-metric-sub">LX 与 MusicFree 沙箱</div>
        </div>

        <div className="mse-metric-card">
          <div className="mse-metric-label">网易云账号</div>
          <div className="mse-metric-val">
            {status.neteaseAccount.loggedIn ? status.neteaseAccount.nickname || "已登录" : "未登录"}
          </div>
          <div className="mse-metric-sub">
            {status.neteaseAccount.loggedIn ? "日推与高品直链已解锁" : "可前往账号页扫码"}
          </div>
        </div>

        <div className="mse-metric-card">
          <div className="mse-metric-label">曲库与歌单</div>
          <div className="mse-metric-val">{savedList.length} 首已存</div>
          <div className="mse-metric-sub">{playlists.length} 个已导入歌单</div>
        </div>
      </div>

      {/* 子分区切换栏 */}
      <div className="mse-subnav" role="tablist" aria-label="音乐源引擎分区">
        {SUB_TABS.map((t) => {
          const Icon = t.icon;
          const active = subTab === t.value;
          return (
            <button
              key={t.value}
              type="button"
              role="tab"
              aria-selected={active}
              className={`mse-subtab${active ? " on" : ""}`}
              onClick={() => setSubTab(t.value)}
            >
              <Icon size={14} />
              <span>{t.label}</span>
            </button>
          );
        })}
      </div>

      {subTab === "basic" && (
        <div className="mse-panel">
          <MusicBasicPanel
            cfg={status.config}
            endpoint={status.endpoint}
            authSnap={authSnap}
            canEditSources={canEditSources}
            busy={busy}
            onSave={handleSaveConfig}
            onToggleClientAuth={handleToggleClientAuth}
            onReload={reloadAll}
          />
        </div>
      )}

      {subTab === "plugins" && (
        <div className="mse-panel">
          <MusicPluginsPanel
            plugins={plugins}
            presets={presets}
            nodeReady={status.nodeReady}
            canEditSources={canEditSources}
            onChanged={(nextPlugins, nextPresets) => {
              setPlugins(nextPlugins);
              if (nextPresets) setPresets(nextPresets);
            }}
          />
        </div>
      )}

      {subTab === "accounts" && (
        <div className="mse-panel">
          <MusicAccountsPanel
            account={status.neteaseAccount}
            playlists={playlists}
            canEditSources={canEditSources}
            onAccountChange={(next) => setStatus((prev) => ({ ...prev, neteaseAccount: next }))}
            onPlaylistsChange={(next) => setPlaylists(next)}
            onSaveTrack={handleSaveTrack}
          />
        </div>
      )}

      {subTab === "storage" && (
        <div className="mse-panel">
          <MusicStoragePanel
            cfg={status.config}
            effectiveSaveDir={status.effectiveSaveDir}
            savedList={savedList}
            savedBytes={savedBytes}
            canEditSources={canEditSources}
            busy={busy}
            onSaveConfig={handleSaveConfig}
            onSaveTrack={handleSaveTrack}
            onSavedChanged={(list, totalBytes) => {
              setSavedList(list);
              setSavedBytes(totalBytes);
            }}
          />
        </div>
      )}
    </div>
  );
}
