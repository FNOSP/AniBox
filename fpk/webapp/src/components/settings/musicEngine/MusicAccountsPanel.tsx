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
import { SettingsGroup, SettingsRow } from "../SettingsControls";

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
      setDailyTracks(res.list.slice(0, 12));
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
      <SettingsGroup title="网易云音乐账号（扫码登录 / 每日推荐）">
        <SettingsRow
          label={account.loggedIn ? `已登录：${account.nickname || `UID ${account.uid}`}` : "未登录网易云账号"}
          value={
            account.loggedIn
              ? "扫码凭据以 0600 加密存放于 NAS 本地，可用于每日推荐与账号高品直链"
              : "登录后解锁网易云个性化每日推荐与个人权益音质"
          }
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center" }}>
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
                  className="spg-btn"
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
          }
        />

        {qrImg && (
          <div style={{ padding: "8px 16px 14px", display: "flex", alignItems: "center", gap: 16 }}>
            <img
              src={qrImg}
              alt="网易云登录二维码"
              style={{ width: 136, height: 136, borderRadius: 10, background: "#fff", padding: 6 }}
            />
            <div style={{ fontSize: 13, color: "var(--tx2)", lineHeight: 1.6 }}>
              <div>{qrMsg}</div>
              <button
                type="button"
                className="spg-btn"
                style={{ marginTop: 8 }}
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
        )}

        {dailyTracks.length > 0 && (
          <div style={{ padding: "6px 16px 14px" }}>
            {previewUrl && (
              <div style={{ marginBottom: 10, display: "flex", alignItems: "center", gap: 10 }}>
                <span style={{ fontSize: 12, color: "var(--tx2)", maxWidth: 200, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>
                  试听：{previewTitle}
                </span>
                <audio controls autoPlay src={previewUrl} style={{ height: 32, flex: 1 }} />
              </div>
            )}
            <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
              {dailyTracks.map((tr) => (
                <div
                  key={`${tr.source}:${tr.id}`}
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
                      {tr.artist} {tr.album ? `— ${tr.album}` : ""}
                    </div>
                  </div>
                  <div style={{ display: "flex", gap: 6 }}>
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => {
                        setPreviewTitle(`${tr.title} - ${tr.artist}`);
                        setPreviewUrl(buildMusicWebStreamUrl(tr));
                      }}
                    >
                      <IcoPlay size={13} />
                    </button>
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={!canEditSources}
                      onClick={() => void onSaveTrack(tr)}
                      title="转存到 NAS 本地曲库"
                    >
                      <IcoDownload size={13} />
                    </button>
                  </div>
                </div>
              ))}
            </div>
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title={`多平台歌单解析导入（${playlists.length}）`}>
        <SettingsRow
          label="导入外部歌单"
          value="参考 PlaylistOut，粘贴网易云 / QQ / 汽水抖音 / 酷狗 / 酷我分享文案或链接即可导入"
          stack
          control={
            <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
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
                style={{ width: 260 }}
                placeholder="粘贴歌单链接、短链或歌单 ID…"
                value={plInput}
                disabled={!canEditSources || plBusy}
                onChange={(e) => setPlInput(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn"
                disabled={!canEditSources || plBusy || !plInput.trim()}
                onClick={() => void handleImportPlaylist()}
              >
                <IcoDownload size={14} />
                <span>{plBusy ? "解析中…" : "解析导入"}</span>
              </button>
            </div>
          }
        />

        {playlists.map((pl) => {
          const open = expandedPl === pl.id;
          return (
            <div key={pl.id}>
              <SettingsRow
                label={pl.title}
                value={`${pl.platform.toUpperCase()}  ${pl.trackCount} 首${pl.creator ? `  创建者 ${pl.creator}` : ""}`}
                control={
                  <div style={{ display: "flex", gap: 6 }}>
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => setExpandedPl(open ? "" : pl.id)}
                    >
                      <span>{open ? "收起" : "查看曲目"}</span>
                    </button>
                    <button
                      type="button"
                      className="spg-btn"
                      disabled={!canEditSources}
                      onClick={() => void handleDeletePlaylist(pl.id)}
                    >
                      <IcoTrash size={13} />
                    </button>
                  </div>
                }
              />
              {open && (
                <div style={{ padding: "4px 16px 12px", display: "flex", flexDirection: "column", gap: 4 }}>
                  {pl.tracks.slice(0, 20).map((t, idx) => (
                    <div
                      key={`${pl.id}_${t.id}_${idx}`}
                      style={{
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                        fontSize: 12,
                        padding: "5px 10px",
                        borderRadius: 6,
                        background: "var(--bg2)",
                      }}
                    >
                      <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap", flex: 1 }}>
                        {idx + 1}. {t.title} — {t.artist}
                      </span>
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={!canEditSources}
                        onClick={() => void onSaveTrack(t)}
                      >
                        <IcoDownload size={12} />
                      </button>
                    </div>
                  ))}
                  {pl.tracks.length > 20 && (
                    <div style={{ fontSize: 12, color: "var(--tx2)", paddingTop: 4 }}>
                      仅展示前 20 首，共 {pl.tracks.length} 首已同步供客户端使用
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
