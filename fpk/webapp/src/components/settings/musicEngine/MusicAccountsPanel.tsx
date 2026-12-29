// components/settings/musicEngine/MusicAccountsPanel.tsx —— 网易云扫码登录、每日推荐预览与多平台歌单解析导入（playlistout）。
import { useEffect, useRef, useState } from "react";
import {
  Download as IcoDownload,
  Play as IcoPlay,
  QrCode as IcoQr,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { buildQrDataUrl } from "../../../lib/danmakuConfigApi";
import {
  buildMusicWebStreamUrl,
  checkNeteaseQr,
  createNeteaseQr,
  deleteImportedPlaylist,
  fetchMusicDailyTracks,
  importExternalPlaylist,
  logoutNeteaseAccount,
  type ImportedPlaylistInfo,
  type MusicOnlineTrackInfo,
  type NeteaseAccountInfo,
} from "../../../lib/musicOnlineApi";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

export function MusicAccountsPanel({
  account,
  playlists,
  canEditSources,
  onAccountChange,
  onPlaylistsChange,
  onSaveTrack,
}: {
  account: NeteaseAccountInfo;
  playlists: ImportedPlaylistInfo[];
  canEditSources: boolean;
  onAccountChange: (next: NeteaseAccountInfo) => void;
  onPlaylistsChange: (next: ImportedPlaylistInfo[]) => void;
  onSaveTrack: (track: MusicOnlineTrackInfo) => Promise<void>;
}) {
  const [qrKey, setQrKey] = useState("");
  const [qrImg, setQrImg] = useState("");
  const [qrMsg, setQrMsg] = useState("");
  const [qrBusy, setQrBusy] = useState(false);
  const pollRef = useRef<number | null>(null);

  const [dailyLoading, setDailyLoading] = useState(false);
  const [dailyTracks, setDailyTracks] = useState<MusicOnlineTrackInfo[]>([]);
  const [previewUrl, setPreviewUrl] = useState("");
  const [previewTitle, setPreviewTitle] = useState("");

  const [plInput, setPlInput] = useState("");
  const [plPlatform, setPlPlatform] = useState("auto");
  const [plBusy, setPlBusy] = useState(false);
  const [expandedPl, setExpandedPl] = useState<string>("");

  const stopPoll = () => {
    if (pollRef.current !== null) {
      window.clearInterval(pollRef.current);
      pollRef.current = null;
    }
  };

  useEffect(() => () => stopPoll(), []);

  const handleStartQr = async () => {
    if (!canEditSources || qrBusy) return;
    stopPoll();
    setQrBusy(true);
    setQrMsg("正在生成网易云登录二维码…");
    try {
      const { key, qrUrl } = await createNeteaseQr();
      setQrKey(key);
      const dataUrl = await buildQrDataUrl(qrUrl);
      setQrImg(dataUrl || "");
      setQrMsg("请使用网易云音乐 App 扫描二维码");
      pollRef.current = window.setInterval(() => {
        void checkNeteaseQr(key)
          .then((st) => {
            setQrMsg(st.message);
            if (st.state === "success" && st.account) {
              stopPoll();
              setQrKey("");
              setQrImg("");
              onAccountChange(st.account);
              showAppToast(`网易云登录成功：${st.account.nickname || st.account.uid}`);
            } else if (st.state === "expired") {
              stopPoll();
            }
          })
          .catch(() => {});
      }, 2000);
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      setQrMsg(`生成失败：${msg}`);
      showAppToast(msg);
    } finally {
      setQrBusy(false);
    }
  };

  const handleLogout = async () => {
    if (!canEditSources) return;
    stopPoll();
    await logoutNeteaseAccount();
    onAccountChange({ loggedIn: false });
    showAppToast("已退出网易云登录");
  };

  const handleLoadDaily = async () => {
    if (dailyLoading) return;
    setDailyLoading(true);
    try {
      const res = await fetchMusicDailyTracks();
      setDailyTracks(res.list.slice(0, 15));
    } catch (e) {
      showAppToast(`获取失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDailyLoading(false);
    }
  };

  const handleImportPlaylist = async () => {
    const raw = plInput.trim();
    if (!raw || plBusy || !canEditSources) return;
    setPlBusy(true);
    try {
      const res = await importExternalPlaylist(raw, plPlatform);
      onPlaylistsChange(res.playlists);
      setPlInput("");
      setExpandedPl(res.playlist.id);
      showAppToast(`已导入歌单「${res.playlist.title}」（${res.playlist.trackCount} 首）`);
    } catch (e) {
      showAppToast(`歌单解析失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setPlBusy(false);
    }
  };

  const handleDeletePlaylist = async (id: string) => {
    if (!canEditSources) return;
    const next = await deleteImportedPlaylist(id);
    onPlaylistsChange(next);
    showAppToast("已移除歌单");
  };

  return (
    <>
      <SettingsGroup title="网易云音乐账号与每日推荐">
        <div className="mse-row">
          <div className="mse-row-info">
            <div className="mse-row-title">
              {account.loggedIn ? `已登录：${account.nickname || `UID ${account.uid}`}` : "未登录网易云账号"}
            </div>
            <div className="mse-row-desc">
              {account.loggedIn
                ? "扫码凭据以 0600 权限保存于 NAS 本地，手机端同步共享个性化每日推荐与账号权益音质"
                : "登录后解锁个性化每日推荐与个人权益高品音质，未登录时默认提供热歌榜"}
            </div>
          </div>
          <div className="mse-row-ctl">
            {account.loggedIn ? (
              <button
                type="button"
                className="spg-btn"
                disabled={!canEditSources}
                onClick={() => void handleLogout()}
              >
                <span>退出登录</span>
              </button>
            ) : (
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!canEditSources || qrBusy}
                onClick={() => void handleStartQr()}
              >
                <IcoQr size={14} />
                <span>{qrKey ? "刷新二维码" : "扫码登录"}</span>
              </button>
            )}
            <button
              type="button"
              className="spg-btn"
              disabled={dailyLoading}
              onClick={() => void handleLoadDaily()}
            >
              <IcoRefresh size={14} />
              <span>{dailyLoading ? "拉取中…" : account.loggedIn ? "预览日推" : "预览热榜"}</span>
            </button>
          </div>
        </div>

        {qrImg && (
          <div className="mse-block">
            <div className="spg-qr-box">
              <img src={qrImg} alt="网易云登录二维码" className="spg-qr-img" />
              <div className="spg-qr-side">
                <div className="mse-row-desc">{qrMsg}</div>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => {
                    stopPoll();
                    setQrKey("");
                    setQrImg("");
                  }}
                >
                  取消扫码
                </button>
              </div>
            </div>
          </div>
        )}

        {dailyTracks.length > 0 && (
          <div className="mse-block">
            {previewUrl && (
              <div className="mse-audio-bar">
                <span className="mse-audio-label">试听：{previewTitle}</span>
                <audio controls autoPlay src={previewUrl} className="mse-audio-el" />
              </div>
            )}
            <div className="mse-track-list">
              {dailyTracks.map((tr) => (
                <div key={`${tr.source}:${tr.id}`} className="mse-track-item">
                  <div className="mse-track-main">
                    <div className="mse-track-title">{tr.title}</div>
                    <div className="mse-track-sub">
                      {tr.artist}
                      {tr.album ? ` / ${tr.album}` : ""}
                    </div>
                  </div>
                  <div className="mse-track-acts">
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => {
                        setPreviewTitle(`${tr.title} - ${tr.artist}`);
                        setPreviewUrl(buildMusicWebStreamUrl(tr));
                      }}
                      title="试听"
                    >
                      <IcoPlay size={13} />
                      <span>试听</span>
                    </button>
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={!canEditSources}
                      onClick={() => void onSaveTrack(tr)}
                      title="转存到 NAS 本地曲库"
                    >
                      <IcoDownload size={13} />
                      <span>存盘</span>
                    </button>
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title={`多平台歌单解析导入（${playlists.length}）`}>
        <div className="mse-block">
          <div className="mse-row-info">
            <div className="mse-row-title">导入外部歌单</div>
            <div className="mse-row-desc">
              支持网易云、QQ 音乐、汽水抖音、酷狗与酷我歌单分享文案、短链或歌单 ID，导入后手机端自动同步显示
            </div>
          </div>
          <div className="mse-form-row">
            <select
              className="spg-select"
              value={plPlatform}
              onChange={(e) => setPlPlatform(e.target.value)}
            >
              <option value="auto">自动识别平台</option>
              <option value="netease">网易云音乐</option>
              <option value="tencent">QQ 音乐</option>
              <option value="qishui">汽水 / 抖音音乐</option>
              <option value="kugou">酷狗音乐</option>
              <option value="kuwo">酷我音乐</option>
            </select>
            <input
              type="text"
              className="spg-input"
              placeholder="粘贴歌单链接、短链或歌单 ID…"
              value={plInput}
              disabled={!canEditSources || plBusy}
              onChange={(e) => setPlInput(e.target.value)}
            />
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={!canEditSources || plBusy || !plInput.trim()}
              onClick={() => void handleImportPlaylist()}
            >
              <IcoDownload size={14} />
              <span>{plBusy ? "解析中…" : "解析导入"}</span>
            </button>
          </div>
        </div>

        {playlists.map((pl) => {
          const open = expandedPl === pl.id;
          return (
            <div key={pl.id} className="mse-repo-item">
              <div className="mse-repo-top">
                <div className="mse-repo-head">
                  <div className="mse-repo-title-line">
                    <span className="mse-repo-name">{pl.title}</span>
                    <div className="mse-badges">
                      <span className="mse-badge is-accent">{pl.platform.toUpperCase()}</span>
                      <span className="mse-badge">{pl.trackCount} 首</span>
                      {pl.creator && <span className="mse-badge">创建者 {pl.creator}</span>}
                    </div>
                  </div>
                </div>
                <div className="mse-repo-acts">
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => setExpandedPl(open ? "" : pl.id)}
                  >
                    <span>{open ? "收起曲目" : "查看曲目"}</span>
                  </button>
                  <button
                    type="button"
                    className="spg-btn is-danger"
                    disabled={!canEditSources}
                    onClick={() => void handleDeletePlaylist(pl.id)}
                    title="移除歌单"
                  >
                    <IcoTrash size={13} />
                  </button>
                </div>
              </div>

              {open && (
                <div className="mse-track-list">
                  {pl.tracks.slice(0, 30).map((t, idx) => (
                    <div key={`${pl.id}_${t.id}_${idx}`} className="mse-track-item">
                      <div className="mse-track-main">
                        <div className="mse-track-title">
                          {idx + 1}. {t.title}
                        </div>
                        <div className="mse-track-sub">
                          {t.artist}
                          {t.album ? ` / ${t.album}` : ""}
                        </div>
                      </div>
                      <div className="mse-track-acts">
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={() => {
                            setPreviewTitle(`${t.title} - ${t.artist}`);
                            setPreviewUrl(buildMusicWebStreamUrl(t));
                          }}
                        >
                          <IcoPlay size={12} />
                        </button>
                        <button
                          type="button"
                          className="spg-btn"
                          disabled={!canEditSources}
                          onClick={() => void onSaveTrack(t)}
                        >
                          <IcoDownload size={12} />
                        </button>
                      </div>
                    </div>
                  ))}
                  {pl.tracks.length > 30 && (
                    <div className="mse-row-desc">
                      当前预览前 30 首，全部 {pl.tracks.length} 首已同步至客户端
                    </div>
                  )}
                </div>
              )}
            </div>
          );
        })}
      </SettingsGroup>
    </>
  );
}
