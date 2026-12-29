// components/settings/musicEngine/MusicStoragePanel.tsx —— 边听边存 NAS 本地曲库配置、在线试搜试听与一键转存面板。
import { useState } from "react";
import {
  Download as IcoDownload,
  Play as IcoPlay,
  Search as IcoSearch,
  Trash2 as IcoTrash,
} from "@/components/icons";
import {
  buildMusicWebStreamUrl,
  deleteSavedMusicTrack,
  searchMusicOnline,
  type MusicOnlineConfigInfo,
  type MusicOnlineTrackInfo,
  type SavedMusicRecordInfo,
} from "../../../lib/musicOnlineApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

function formatBytes(n: number): string {
  if (!n || n <= 0) return "0 B";
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / 1024 / 1024).toFixed(1)} MB`;
  return `${(n / 1024 / 1024 / 1024).toFixed(2)} GB`;
}

export function MusicStoragePanel({
  cfg,
  effectiveSaveDir,
  savedList,
  savedBytes,
  canEditSources,
  busy,
  onSaveConfig,
  onSaveTrack,
  onSavedChanged,
}: {
  cfg: MusicOnlineConfigInfo;
  effectiveSaveDir: string;
  savedList: SavedMusicRecordInfo[];
  savedBytes: number;
  canEditSources: boolean;
  busy: boolean;
  onSaveConfig: (next: MusicOnlineConfigInfo, toast?: string) => Promise<void>;
  onSaveTrack: (track: MusicOnlineTrackInfo) => Promise<void>;
  onSavedChanged: (list: SavedMusicRecordInfo[], totalBytes: number) => void;
}) {
  const [dirDraft, setDirDraft] = useState(cfg.saveDir);
  const [searchQ, setSearchQ] = useState("");
  const [searchSrc, setSearchSrc] = useState("all");
  const [searching, setSearching] = useState(false);
  const [results, setResults] = useState<MusicOnlineTrackInfo[]>([]);
  const [playingTrack, setPlayingTrack] = useState<MusicOnlineTrackInfo | null>(null);
  const [savingId, setSavingId] = useState("");

  const handleSearch = async () => {
    const q = searchQ.trim();
    if (!q || searching) return;
    setSearching(true);
    try {
      const list = await searchMusicOnline(q, searchSrc, 15);
      setResults(list);
      if (list.length === 0) showAppToast("未搜到相关曲目");
    } catch (e) {
      showAppToast(`搜索失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSearching(false);
    }
  };

  const handleSaveOne = async (tr: MusicOnlineTrackInfo) => {
    const key = `${tr.source}:${tr.id}`;
    if (savingId || !canEditSources) return;
    setSavingId(key);
    try {
      await onSaveTrack(tr);
    } finally {
      setSavingId("");
    }
  };

  const handleDeleteSaved = async (key: string) => {
    if (!canEditSources) return;
    const res = await deleteSavedMusicTrack(key);
    onSavedChanged(res.list, res.totalBytes);
    showAppToast("已删除本地文件");
  };

  return (
    <>
      <SettingsGroup title="边听边存进 NAS 本地曲库">
        <SettingsRow
          label="开启边听边存"
          value="客户端或网页播放任意在线曲目时，后台自动下载落盘到 NAS 曲库目录"
          control={
            <SettingsSwitch
              checked={cfg.saveOnPlay}
              ariaLabel="开启边听边存"
              disabled={!canEditSources || busy}
              onChange={(next) =>
                void onSaveConfig({ ...cfg, saveOnPlay: next }, next ? "已开启边听边存" : "已关闭边听边存")
              }
            />
          }
        />

        <SettingsRow
          label="自动补全专辑封面"
          value="音频落盘时同步保存同名 .jpg 高清封面"
          control={
            <SettingsSwitch
              checked={cfg.saveCover}
              ariaLabel="自动补全专辑封面"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSaveConfig({ ...cfg, saveCover: next })}
            />
          }
        />

        <SettingsRow
          label="自动保存同步歌词 (.lrc)"
          value="音频落盘时同步保存同名 .lrc 歌词文件（含翻译）"
          control={
            <SettingsSwitch
              checked={cfg.saveLyric}
              ariaLabel="自动保存同步歌词"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSaveConfig({ ...cfg, saveLyric: next })}
            />
          }
        />

        <SettingsRow
          label="NAS 本地曲库目录"
          value={`当前生效目录：${effectiveSaveDir || "默认数据目录"}（可填飞牛音乐扫描目录如 /vol1/1000/Music/AniBox）`}
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <input
                type="text"
                className="spg-input"
                style={{ width: 320 }}
                placeholder="/vol1/1000/Music/AniBox（留空使用默认目录）"
                value={dirDraft}
                disabled={!canEditSources || busy}
                onChange={(e) => setDirDraft(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn"
                disabled={!canEditSources || busy}
                onClick={() => void onSaveConfig({ ...cfg, saveDir: dirDraft }, "已更新保存目录")}
              >
                <span>保存路径</span>
              </button>
            </div>
          }
        />
      </SettingsGroup>

      <SettingsGroup title="全网聚合试搜与一键转存">
        <SettingsRow
          label="多平台在线搜索"
          value="直接验证 LX / MusicFree / 网易云 / QQ 多源聚合结果，支持在线试听与转存 NAS"
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
              <select
                className="spg-select"
                value={searchSrc}
                onChange={(e) => setSearchSrc(e.target.value)}
              >
                <option value="all">全部平台</option>
                <option value="netease">网易云</option>
                <option value="tencent">QQ 音乐</option>
                <option value="kugou">酷狗</option>
                <option value="kuwo">酷我</option>
                <option value="migu">咪咕</option>
              </select>
              <input
                type="text"
                className="spg-input"
                style={{ width: 220 }}
                placeholder="输入歌名或歌手…"
                value={searchQ}
                onChange={(e) => setSearchQ(e.target.value)}
                onKeyDown={(e) => {
                  if (e.key === "Enter") void handleSearch();
                }}
              />
              <button
                type="button"
                className="spg-btn"
                disabled={searching || !searchQ.trim()}
                onClick={() => void handleSearch()}
              >
                <IcoSearch size={14} />
                <span>{searching ? "搜索中…" : "搜索"}</span>
              </button>
            </div>
          }
        />

        {playingTrack && (
          <div style={{ padding: "8px 16px", display: "flex", alignItems: "center", gap: 10 }}>
            <span style={{ fontSize: 12, color: "var(--tx2)", maxWidth: 200, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
              正在试听：{playingTrack.title}
            </span>
            <audio
              controls
              autoPlay
              src={buildMusicWebStreamUrl(playingTrack, cfg.quality)}
              style={{ height: 32, flex: 1 }}
            />
          </div>
        )}

        {results.length > 0 && (
          <div style={{ padding: "6px 16px 14px", display: "flex", flexDirection: "column", gap: 6 }}>
            {results.map((tr) => {
              const k = `${tr.source}:${tr.id}`;
              return (
                <div
                  key={k}
                  style={{
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: 10,
                    padding: "6px 10px",
                    borderRadius: 8,
                    background: "var(--bg2)",
                  }}
                >
                  <div style={{ minWidth: 0, flex: 1 }}>
                    <div style={{ fontSize: 13, fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                      {tr.title}
                    </div>
                    <div style={{ fontSize: 12, color: "var(--tx2)", overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                      [{tr.source}] {tr.artist} {tr.album ? `— ${tr.album}` : ""}
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6 }}>
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => setPlayingTrack(tr)}
                      title="试听"
                    >
                      <IcoPlay size={13} />
                    </button>
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={!canEditSources || savingId === k}
                      onClick={() => void handleSaveOne(tr)}
                      title="存至 NAS"
                    >
                      <IcoDownload size={13} />
                      <span>{savingId === k ? "转存中" : "存盘"}</span>
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title={`已存 NAS 本地曲目（${savedList.length} 首 / ${formatBytes(savedBytes)}）`}>
        {savedList.length === 0 ? (
          <SettingsRow
            label="暂无已转存曲目"
            value="可在上方搜索结果点「存盘」，或开启「边听边存」自动归档到 NAS 曲库"
          />
        ) : (
          savedList.map((rec) => (
            <SettingsRow
              key={rec.key}
              label={`${rec.title} — ${rec.artist}`}
              value={`${rec.source.toUpperCase()}  ${formatBytes(rec.sizeBytes)}${rec.lyricPath ? "  含LRC" : ""}${rec.coverPath ? "  含封面" : ""}`}
              control={
                <button
                  type="button"
                  className="spg-btn"
                  disabled={!canEditSources}
                  onClick={() => void handleDeleteSaved(rec.key)}
                  title="删除本地音频、封面与歌词"
                >
                  <IcoTrash size={13} />
                </button>
              }
            />
          ))
        )}
      </SettingsGroup>
    </>
  );
}
