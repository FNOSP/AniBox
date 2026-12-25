// components/settings/danmuEngine/EnginePushTab.tsx —— 局域网播放器弹幕直推面板（支持 OK 影视等）。
import { useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  Search as IcoSearch,
  Send as IcoSend,
  X as IcoX,
} from "@/components/icons";
import {
  isAbortError,
  saveEngineEnvBatch,
  streamSearchAnime,
  testGetBangumi,
} from "../../../lib/builtinDanmu/api";
import { SLOW_OR_OVERSEAS_SOURCES, SOURCE_LABEL_MAP } from "../../../lib/builtinDanmu/catalog";
import type {
  DanmuAnimeItem,
  DanmuEpisodeItem,
  StreamSourceProgress,
} from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

export function EnginePushTab({
  canEdit,
  running,
  defaultPushUrl,
  publicApiBase,
  activeSources = [],
  hasProxy = false,
  onOpenConfig,
  onOpenProxy,
  onSavedDefaultUrl,
}: {
  canEdit: boolean;
  running: boolean;
  defaultPushUrl: string;
  publicApiBase: string;
  activeSources?: string[];
  hasProxy?: boolean;
  onOpenConfig?: () => void;
  onOpenProxy?: () => void;
  onSavedDefaultUrl?: () => Promise<void>;
}) {
  const [pushUrl, setPushUrl] = useState(defaultPushUrl);
  const [keyword, setKeyword] = useState("");
  const [searchBusy, setSearchBusy] = useState(false);
  const [searchElapsed, setSearchElapsed] = useState(0);
  const [searchError, setSearchError] = useState("");
  const [searchChecked, setSearchChecked] = useState(false);
  const [animes, setAnimes] = useState<DanmuAnimeItem[]>([]);
  const [searchProgress, setSearchProgress] = useState<{
    done: number;
    total: number;
    pending: string[];
    sources: StreamSourceProgress[];
  }>({ done: 0, total: 0, pending: [], sources: [] });
  const [selectedAnime, setSelectedAnime] = useState<DanmuAnimeItem | null>(null);
  const [episodes, setEpisodes] = useState<DanmuEpisodeItem[]>([]);
  const [epBusy, setEpBusy] = useState(false);
  const [epJump, setEpJump] = useState("");
  const [pushingEpId, setPushingEpId] = useState<number | null>(null);
  const [savingUrl, setSavingUrl] = useState(false);
  const searchAbortRef = useRef<AbortController | null>(null);

  useEffect(() => {
    if (!pushUrl && defaultPushUrl) setPushUrl(defaultPushUrl);
  }, [defaultPushUrl, pushUrl]);

  useEffect(() => () => searchAbortRef.current?.abort(), []);

  useEffect(() => {
    if (!searchBusy) {
      setSearchElapsed(0);
      return;
    }
    const id = window.setInterval(() => setSearchElapsed((s) => s + 1), 1000);
    return () => window.clearInterval(id);
  }, [searchBusy]);

  const slowSourceLabels = useMemo(
    () =>
      activeSources
        .filter((s) => SLOW_OR_OVERSEAS_SOURCES.has(s))
        .map((s) => SOURCE_LABEL_MAP[s] || s),
    [activeSources],
  );

  const handleSaveDefaultUrl = async () => {
    if (!canEdit || savingUrl) return;
    setSavingUrl(true);
    try {
      await saveEngineEnvBatch({ set: { DANMU_PUSH_URL: pushUrl.trim() } });
      await onSavedDefaultUrl?.();
      showAppToast("已设为默认推送地址");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSavingUrl(false);
    }
  };

  const runSearch = async () => {
    const kw = keyword.trim();
    if (!kw || searchBusy) return;
    searchAbortRef.current?.abort();
    const ctrl = new AbortController();
    searchAbortRef.current = ctrl;
    setSearchBusy(true);
    setSearchChecked(false);
    setSearchError("");
    setAnimes([]);
    setSearchProgress({ done: 0, total: 0, pending: [], sources: [] });
    setSelectedAnime(null);
    setEpisodes([]);
    let totalFound = 0;
    try {
      await streamSearchAnime(
        kw,
        {
          onStart: (ev) => {
            setSearchProgress({
              done: 0,
              total: ev.totalCount,
              pending: ev.sources,
              sources: [],
            });
          },
          onBatch: (ev) => {
            if (Array.isArray(ev.animes) && ev.animes.length > 0) {
              totalFound += ev.animes.length;
              setAnimes((prev) => {
                const seen = new Set(prev.map((a) => a.animeId));
                const next = [...prev];
                for (const item of ev.animes) {
                  if (!seen.has(item.animeId)) {
                    seen.add(item.animeId);
                    next.push(item);
                  }
                }
                return next;
              });
            }
            setSearchProgress((prev) => ({
              done: ev.doneCount,
              total: ev.totalCount,
              pending: ev.pending,
              sources: [
                ...prev.sources,
                {
                  source: ev.source,
                  label: ev.label,
                  status: ev.status,
                  elapsedMs: ev.elapsedMs,
                  addedCount: ev.addedCount,
                  error: ev.error,
                },
              ],
            }));
          },
          onDone: (ev) => {
            setSearchChecked(true);
            if (ev.totalAnimes === 0 && totalFound === 0) {
              showAppToast("未搜到相关剧集");
            }
          },
        },
        ctrl.signal,
      );
      setSearchChecked(true);
    } catch (e) {
      if (isAbortError(e)) {
        setSearchChecked(true);
        showAppToast(totalFound > 0 ? "已停止继续等待，保留当前结果" : "已取消搜索");
      } else {
        const msg = e instanceof Error ? e.message : String(e);
        setSearchError(msg);
        showAppToast(`搜索失败：${msg}`);
      }
    } finally {
      if (searchAbortRef.current === ctrl) searchAbortRef.current = null;
      setSearchBusy(false);
    }
  };

  const openAnime = async (anime: DanmuAnimeItem) => {
    setSelectedAnime(anime);
    setEpBusy(true);
    setEpJump("");
    try {
      const res = await testGetBangumi(anime.animeId);
      setEpisodes(res.episodes);
    } catch (e) {
      setEpisodes([]);
      showAppToast(`获取分集失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setEpBusy(false);
    }
  };

  const handlePush = async (ep: DanmuEpisodeItem) => {
    const target = pushUrl.trim();
    if (!target) {
      showAppToast("请先输入外部播放器推送地址");
      return;
    }
    setPushingEpId(ep.episodeId);
    try {
      const commentUrl = `${publicApiBase.replace(/\/+$/, "")}/api/v2/comment/${ep.episodeId}?format=xml`;
      await fetch(`${target}${encodeURIComponent(commentUrl)}`, {
        method: "GET",
        mode: "no-cors",
      });
      showAppToast(`已推送：${ep.episodeTitle || `第 ${ep.episodeNumber} 集`}`);
    } catch (e) {
      showAppToast(`推送失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setPushingEpId(null);
    }
  };

  const filteredEpisodes = epJump.trim()
    ? episodes.filter(
        (ep) =>
          String(ep.episodeNumber ?? "").includes(epJump.trim()) ||
          String(ep.episodeTitle ?? "").toLowerCase().includes(epJump.trim().toLowerCase()),
      )
    : episodes;

  if (!running) {
    return (
      <div className="dme-empty-card">
        内置弹幕引擎当前未运行，请先开启引擎后再向局域网播放器推送弹幕
      </div>
    );
  }

  return (
    <div className="dme-tab-pane">
      <SettingsGroup title="推送目标配置">
        <div className="spg-row is-block">
          <div className="spg-input-row">
            <input
              type="url"
              className="spg-input"
              value={pushUrl}
              onChange={(e) => setPushUrl(e.target.value)}
              placeholder="例如 http://192.168.1.100:9978/action?do=refresh&type=danmaku&path="
            />
            {canEdit && (
              <button
                type="button"
                className="spg-btn"
                disabled={savingUrl}
                onClick={() => void handleSaveDefaultUrl()}
              >
                <IcoCheck size={13} />
                <span>{savingUrl ? "保存中…" : "存为默认"}</span>
              </button>
            )}
          </div>
          <div className="spg-input-row">
            <input
              type="text"
              className="spg-input"
              value={keyword}
              onChange={(e) => setKeyword(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && void runSearch()}
              placeholder="输入剧名搜索并选择要推送的分集"
            />
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={searchBusy || !keyword.trim()}
              onClick={() => void runSearch()}
            >
              <IcoSearch size={13} />
              <span>
                {searchBusy
                  ? searchElapsed > 0
                    ? `搜索中 ${searchElapsed}s`
                    : "搜索中…"
                  : "搜索"}
              </span>
            </button>
            {searchBusy && (
              <button
                type="button"
                className="spg-btn"
                onClick={() => searchAbortRef.current?.abort()}
              >
                <IcoX size={13} />
                <span>取消</span>
              </button>
            )}
          </div>
          {(searchProgress.total > 0 || searchProgress.sources.length > 0) && (
            <div className="dme-stream-bar">
              <div className="dme-stream-meta">
                <span>
                  {searchBusy
                    ? `已聚合 ${searchProgress.done} / ${searchProgress.total} 个源，当前 ${animes.length} 条`
                    : `聚合完成（${searchProgress.done} / ${searchProgress.total} 个源，共 ${animes.length} 条）`}
                </span>
                {searchBusy && searchProgress.pending.length > 0 && (
                  <div className="dme-stream-pills">
                    {searchProgress.pending.slice(0, 5).map((s) => (
                      <span className="dme-source-tag is-pending" key={s}>
                        {SOURCE_LABEL_MAP[s] || s}
                      </span>
                    ))}
                    {searchProgress.pending.length > 5 && (
                      <span className="dme-source-tag is-pending">
                        +{searchProgress.pending.length - 5}
                      </span>
                    )}
                  </div>
                )}
              </div>
              <div className="spg-inline-group">
                {searchBusy && slowSourceLabels.length > 0 && !hasProxy && onOpenProxy && (
                  <button type="button" className="spg-btn" onClick={onOpenProxy}>
                    配置代理
                  </button>
                )}
                {searchBusy && onOpenConfig && !onOpenProxy && (
                  <button type="button" className="spg-btn" onClick={onOpenConfig}>
                    调整数据源
                  </button>
                )}
              </div>
            </div>
          )}
          {searchError && <div className="spg-feedback err">{searchError}</div>}
          {searchChecked && !searchError && animes.length === 0 && (
            <div className="dme-empty-hint">未搜到相关剧集，可尝试更换关键词或调整数据源</div>
          )}
        </div>
      </SettingsGroup>

      {animes.length > 0 && (
        <SettingsGroup title={`搜索结果（${animes.length}）`}>
          <div className="spg-row is-block">
            <div className="dme-list-stack">
              {animes.map((a) => {
                const active = selectedAnime?.animeId === a.animeId;
                return (
                  <button
                    type="button"
                    key={a.animeId}
                    className={`dme-item-row is-clickable${active ? " is-selected" : ""}`}
                    onClick={() => void openAnime(a)}
                  >
                    <div className="dme-item-main">
                      <div className="dme-item-title">{a.animeTitle}</div>
                      <div className="dme-item-sub">
                        {a.episodeCount ? `共 ${a.episodeCount} 集` : ""}
                        {a.source ? ` / ${SOURCE_LABEL_MAP[a.source] || a.source}` : ""}
                      </div>
                    </div>
                    <span className="dme-badge">选集</span>
                  </button>
                );
              })}
            </div>
          </div>
        </SettingsGroup>
      )}

      {selectedAnime && (
        <SettingsGroup
          title={`推送分集：${selectedAnime.animeTitle}（${episodes.length} 集）`}
          action={
            <input
              type="text"
              className="spg-input dme-mini-search"
              value={epJump}
              onChange={(e) => setEpJump(e.target.value)}
              placeholder="定位集号"
            />
          }
        >
          <div className="spg-row is-block">
            {epBusy ? (
              <div className="dme-empty-hint">正在加载分集…</div>
            ) : (
              <div className="dme-list-stack">
                {filteredEpisodes.map((ep) => (
                  <div className="dme-item-row" key={ep.episodeId}>
                    <div className="dme-item-main">
                      <div className="dme-item-title">
                        第 {ep.episodeNumber || "-"} 集
                      </div>
                      <div className="dme-item-sub">{ep.episodeTitle || `ID ${ep.episodeId}`}</div>
                    </div>
                    <button
                      type="button"
                      className="spg-btn is-primary"
                      disabled={pushingEpId === ep.episodeId}
                      onClick={() => void handlePush(ep)}
                    >
                      <IcoSend size={13} />
                      <span>{pushingEpId === ep.episodeId ? "推送中…" : "推送"}</span>
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </SettingsGroup>
      )}
    </div>
  );
}
