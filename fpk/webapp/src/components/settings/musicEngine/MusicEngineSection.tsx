// components/settings/musicEngine/MusicEngineSection.tsx —— 「音乐源引擎」总控工作台。
// 分层组织四大工作台子页：基础与策略 / 社区音源与插件（LX & MusicFree）/ 网易云与歌单导入 / 边听边存与试搜。
import { useCallback, useEffect, useState } from "react";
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
import { showAppToast } from "../../../lib/metaApply";
import { SettingsSegmented } from "../SettingsControls";
import { MusicAccountsPanel } from "./MusicAccountsPanel";
import { MusicBasicPanel } from "./MusicBasicPanel";
import { MusicPluginsPanel } from "./MusicPluginsPanel";
import { MusicStoragePanel } from "./MusicStoragePanel";

type SubTab = "basic" | "plugins" | "accounts" | "storage";

const SUB_TABS: Array<{ value: SubTab; label: string }> = [
  { value: "basic", label: "基础与策略" },
  { value: "plugins", label: "音源与插件" },
  { value: "accounts", label: "网易云与歌单" },
  { value: "storage", label: "边听边存" },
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
  const [plugins, setPlugins] = useState<MusicPluginInfo[]>([]);
  const [presets, setPresets] = useState<MusicCommunityPresetInfo[]>([]);
  const [playlists, setPlaylists] = useState<ImportedPlaylistInfo[]>([]);
  const [savedList, setSavedList] = useState<SavedMusicRecordInfo[]>([]);
  const [savedBytes, setSavedBytes] = useState(0);
  const [busy, setBusy] = useState(false);

  const reloadAll = useCallback(async () => {
    try {
      const [st, pp, pls, sv] = await Promise.all([
        fetchMusicOnlineStatus(),
        fetchMusicPluginsAndPresets(),
        fetchImportedPlaylists(),
        fetchSavedMusicList(),
      ]);
      setStatus(st);
      setPlugins(pp.plugins);
      setPresets(pp.presets);
      setPlaylists(pls);
      setSavedList(sv.list);
      setSavedBytes(sv.totalBytes);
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
    <div className="spg-section">
      {/* 顶部四格概览指标条 */}
      <div
        style={{
          display: "grid",
          gridTemplateColumns: "repeat(auto-fit, minmax(130px, 1fr))",
          gap: 10,
          marginBottom: 14,
        }}
      >
        <MetricCard
          title="引擎状态"
          value={status.config.enabled ? "运行中" : "已停用"}
          sub={status.nodeReady ? `Node ${status.nodeVersion || "就绪"}` : "未检出 Node"}
        />
        <MetricCard
          title="社区插件"
          value={`${enabledPluginCount} / ${plugins.length}`}
          sub="LX & MusicFree"
        />
        <MetricCard
          title="网易云账号"
          value={status.neteaseAccount.loggedIn ? status.neteaseAccount.nickname || "已登录" : "未登录"}
          sub={status.neteaseAccount.loggedIn ? "日推与高品可用" : "可扫码登录"}
        />
        <MetricCard
          title="NAS 本地曲库"
          value={`${savedList.length} 首`}
          sub={`${playlists.length} 个导入歌单`}
        />
      </div>

      {/* 子分区切换胶囊 */}
      <div style={{ marginBottom: 14 }}>
        <SettingsSegmented
          value={subTab}
          options={SUB_TABS}
          ariaLabel="音乐源引擎分区"
          onChange={(v) => setSubTab(v as SubTab)}
        />
      </div>

      {subTab === "basic" && (
        <MusicBasicPanel
          cfg={status.config}
          endpoint={status.endpoint}
          canEditSources={canEditSources}
          busy={busy}
          onSave={handleSaveConfig}
          onReload={reloadAll}
        />
      )}

      {subTab === "plugins" && (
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
      )}

      {subTab === "accounts" && (
        <MusicAccountsPanel
          account={status.neteaseAccount}
          playlists={playlists}
          canEditSources={canEditSources}
          onAccountChange={(next) => setStatus((prev) => ({ ...prev, neteaseAccount: next }))}
          onPlaylistsChange={(next) => setPlaylists(next)}
          onSaveTrack={handleSaveTrack}
        />
      )}

      {subTab === "storage" && (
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
      )}
    </div>
  );
}

function MetricCard({ title, value, sub }: { title: string; value: string; sub: string }) {
  return (
    <div
      style={{
        padding: "10px 12px",
        borderRadius: 12,
        background: "var(--bg2)",
        border: "1px solid var(--bd1)",
      }}
    >
      <div style={{ fontSize: 12, color: "var(--tx2)" }}>{title}</div>
      <div
        style={{
          fontSize: 16,
          fontWeight: 600,
          marginTop: 4,
          overflow: "hidden",
          textOverflow: "ellipsis",
          whiteSpace: "nowrap",
        }}
      >
        {value}
      </div>
      <div style={{ fontSize: 12, color: "var(--tx2)", marginTop: 2 }}>{sub}</div>
    </div>
  );
}
