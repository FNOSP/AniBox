// components/settings/musicEngine/MusicStoragePanel.tsx —— 边听边存 NAS 本地曲库配置、在线试搜试听与一键转存面板。
import { useEffect, useState } from "react";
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
import { SettingsGroup, SettingsSwitch } from "../SettingsControls";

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

  useEffect(() => {
    setDirDraft(cfg.saveDir);
  }, [cfg.saveDir]);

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
        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">开启边听边存</div>
            <div className="mse-row-desc">
              网页或手机端播放任意在线曲目时，后台自动下载并归档到 NAS 本地曲库目录
            </div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.saveOnPlay}
              ariaLabel="开启边听边存"
              disabled={!canEditSources || busy}
              onChange={(next) =>
                void onSaveConfig({ ...cfg, saveOnPlay: next }, next ? "已开启边听边存" : "已关闭边听边存")
              }
            />
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">自动补全专辑封面</div>
            <div className="mse-row-desc">音频文件落盘时同步下载并保存同名 .jpg 封面</div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.saveCover}
              ariaLabel="自动补全专辑封面"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSaveConfig({ ...cfg, saveCover: next })}
            />
          </div>
        </div>

        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">自动保存同步歌词 (.lrc)</div>
            <div className="mse-row-desc">音频落盘时同步保存同名 .lrc 歌词文件（包含双语翻译）</div>
          </div>
          <div className="mse-row-ctl">
            <SettingsSwitch
              checked={cfg.saveLyric}
              ariaLabel="自动保存同步歌词"
              disabled={!canEditSources || busy}
              onChange={(next) => void onSaveConfig({ ...cfg, saveLyric: next })}
            />
          </div>
        </div>

        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">NAS 本地曲库目录</div>
            <div className="mse-row-desc">
              当前生效目录：{effectiveSaveDir || "默认数据目录"}（可填写飞牛音乐监控目录如 /vol1/1000/Music/AniBox）
            </div>
          </div>
          <div className="mse-form-row">
            <input
              type="text"
              className="spg-input"
              placeholder="/vol1/1000/Music/AniBox（留空使用默认目录）"
              value={dirDraft}
              disabled={!canEditSources || busy}
              onChange={(e) => setDirDraft(e.target.value)}
            />
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={!canEditSources || busy}
              onClick={() => void onSaveConfig({ ...cfg, saveDir: dirDraft }, "已更新保存目录")}
            >
              <span>保存路径</span>
            </button>
          </div>
        </div>
      </SettingsGroup>

      <SettingsGroup title="全网聚合试搜与一键转存">
        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">多平台在线搜索</div>
            <div className="mse-row-desc">
              实时验证 LX、MusicFree、网易云与 QQ 多源聚合结果，支持在线试听与一键存盘至 NAS
            </div>
          </div>
          <div className="mse-form-row">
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
              placeholder="输入歌名或歌手关键词…"
              value={searchQ}
              onChange={(e) => setSearchQ(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") void handleSearch();
              }}
            />
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={searching || !searchQ.trim()}
              onClick={() => void handleSearch()}
            >
              <IcoSearch size={14} />
              <span>{searching ? "搜索中…" : "搜索"}</span>
            </button>
          </div>

          {playingTrack && (
            <div className="mse-audio-bar">
              <span className="mse-audio-label">
                正在试听：{playingTrack.title} - {playingTrack.artist}
              </span>
              <audio
                controls
                autoPlay
                src={buildMusicWebStreamUrl(playingTrack, cfg.quality)}
                className="mse-audio-el"
              />
            </div>
          )}

          {results.length > 0 && (
            <div className="mse-track-list">
              {results.map((tr) => {
                const k = `${tr.source}:${tr.id}`;
                return (
                  <div key={k} className="mse-track-item">
                    <div className="mse-track-main">
                      <div className="mse-track-title">{tr.title}</div>
                      <div className="mse-track-sub">
                        [{tr.source.toUpperCase()}] {tr.artist}
                        {tr.album ? ` / ${tr.album}` : ""}
                      </div>
                    </div>
                    <div className="mse-track-acts">
                      <button
                        type="button"
                        className="spg-btn"
                        onClick={() => setPlayingTrack(tr)}
                        title="试听"
                      >
                        <IcoPlay size={13} />
                        <span>试听</span>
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
        </div>
      </SettingsGroup>

      <SettingsGroup title={`已存 NAS 本地曲目（${savedList.length} 首 / ${formatBytes(savedBytes)}）`}>
        {savedList.length === 0 ? (
          <div className="mse-empty">
            暂无已转存曲目。可在上方搜索结果点击「存盘」，或开启「边听边存」自动归档至 NAS 曲库。
          </div>
        ) : (
          savedList.map((rec) => (
            <div key={rec.key} className="mse-repo-item">
              <div className="mse-repo-top">
                <div className="mse-repo-head">
                  <div className="mse-repo-title-line">
                    <span className="mse-repo-name">
                      {rec.title} - {rec.artist}
                    </span>
                    <div className="mse-badges">
                      <span className="mse-badge is-accent">{rec.source.toUpperCase()}</span>
                      <span className="mse-badge">{formatBytes(rec.sizeBytes)}</span>
                      {rec.coverPath && <span className="mse-badge is-ok">含封面</span>}
                      {rec.lyricPath && <span className="mse-badge is-ok">含 LRC</span>}
                    </div>
                  </div>
                  {rec.audioPath && <div className="mse-repo-slug">{rec.audioPath}</div>}
                </div>
                <div className="mse-repo-acts">
                  <button
                    type="button"
                    className="spg-btn is-danger"
                    disabled={!canEditSources}
                    onClick={() => void handleDeleteSaved(rec.key)}
                    title="删除本地音频、封面与歌词"
                  >
                    <IcoTrash size={13} />
                    <span>删除</span>
                  </button>
                </div>
              </div>
            </div>
          ))
        )}
      </SettingsGroup>
    </>
  );
}
