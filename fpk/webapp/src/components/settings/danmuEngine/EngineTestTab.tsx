// components/settings/danmuEngine/EngineTestTab.tsx —— 弹幕匹配测试、永久收藏与原始接口调试。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Clock as IcoClock,
  Copy as IcoCopy,
  Download as IcoDownload,
  Heart as IcoHeart,
  Play as IcoPlay,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  Trash2 as IcoTrash,
  X as IcoX,
} from "@/components/icons";
import {
  addFavorite,
  fetchFavorites,
  invokeRawDebugApi,
  isAbortError,
  refreshFavorite,
  removeFavorite,
  streamMatchAnime,
  streamSearchAnime,
  testGetBangumi,
  testGetCommentRaw,
  updateFavoriteSchedule,
} from "../../../lib/builtinDanmu/api";
import {
  API_DEBUG_SPECS,
  SLOW_OR_OVERSEAS_SOURCES,
  SOURCE_LABEL_MAP,
} from "../../../lib/builtinDanmu/catalog";
import {
  copyTextWithToast,
  formatDanmuTime,
  parseDanmuCommentsFromPayload,
} from "../../../lib/builtinDanmu/logParser";
import type {
  DanmuAnimeItem,
  DanmuEpisodeItem,
  DanmuMatchItem,
  FavoriteItem,
  ParsedDanmuComment,
  StreamMatchParsedEvent,
  StreamSourceProgress,
} from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSegmented } from "../SettingsControls";

type TestMode = "auto" | "manual" | "favorite" | "raw";
type CommentModeFilter = "all" | "scroll" | "top" | "bottom";

const MODE_OPTIONS: { value: TestMode; label: string }[] = [
  { value: "auto", label: "自动匹配" },
  { value: "manual", label: "手动搜索" },
  { value: "favorite", label: "永久收藏" },
  { value: "raw", label: "接口调试" },
];

const WEEKDAY_LABELS = ["", "周一", "周二", "周三", "周四", "周五", "周六", "周日"];

export function EngineTestTab({
  canEdit,
  running,
  activeSources = [],
  hasProxy = false,
  onOpenConfig,
  onOpenProxy,
}: {
  canEdit: boolean;
  running: boolean;
  activeSources?: string[];
  hasProxy?: boolean;
  onOpenConfig?: () => void;
  onOpenProxy?: () => void;
}) {
  const [mode, setMode] = useState<TestMode>("auto");

  // ── 自动匹配状态（SSE 流式先匹先显 + 后续聚合） ──
  const [matchFileName, setMatchFileName] = useState("");
  const [matchBusy, setMatchBusy] = useState(false);
  const [matchElapsed, setMatchElapsed] = useState(0);
  const [matchError, setMatchError] = useState("");
  const [matchResults, setMatchResults] = useState<(DanmuMatchItem & { source?: string })[]>([]);
  const [matchChecked, setMatchChecked] = useState(false);
  const [matchParsed, setMatchParsed] = useState<StreamMatchParsedEvent | null>(null);
  const [matchProgress, setMatchProgress] = useState<{
    done: number;
    total: number;
    pending: string[];
    sources: StreamSourceProgress[];
  }>({ done: 0, total: 0, pending: [], sources: [] });
  const matchAbortRef = useRef<AbortController | null>(null);

  // ── 手动搜索状态（SSE 流式先出先显 + 后续聚合） ──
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
  const [epFilter, setEpFilter] = useState("");
  const searchAbortRef = useRef<AbortController | null>(null);

  // ── 弹幕拉取与预览 ──
  const [danmuBusy, setDanmuBusy] = useState(false);
  const [danmuTitle, setDanmuTitle] = useState("");
  const [danmuEpId, setDanmuEpId] = useState<number | null>(null);
  const [comments, setComments] = useState<ParsedDanmuComment[]>([]);
  const [commentFilter, setCommentFilter] = useState<CommentModeFilter>("all");
  const [commentQuery, setCommentQuery] = useState("");
  const [visibleLimit, setVisibleLimit] = useState(200);

  // ── 永久收藏状态 ──
  const [favorites, setFavorites] = useState<FavoriteItem[]>([]);
  const [favSupported, setFavSupported] = useState(true);
  const [favScheduleSupported, setFavScheduleSupported] = useState(true);
  const [favBusy, setFavBusy] = useState(false);
  const [favQuery, setFavQuery] = useState("");
  const [schedTarget, setSchedTarget] = useState<string | null>(null);
  const [schedFreq, setSchedFreq] = useState<"daily" | "weekly">("daily");
  const [schedWeekday, setSchedWeekday] = useState(1);
  const [schedTime, setSchedTime] = useState("03:00");

  // ── 原始接口调试状态 ──
  const [specId, setSpecId] = useState(API_DEBUG_SPECS[0].id);
  const [paramValues, setParamValues] = useState<Record<string, string>>({});
  const [rawBody, setRawBody] = useState("");
  const [rawBusy, setRawBusy] = useState(false);
  const [rawElapsed, setRawElapsed] = useState(0);
  const [rawError, setRawError] = useState("");
  const rawAbortRef = useRef<AbortController | null>(null);
  const [rawResult, setRawResult] = useState<{
    status: number;
    costMs: number;
    text: string;
  } | null>(null);

  // 卸载时中止所有在途请求
  useEffect(() => {
    return () => {
      matchAbortRef.current?.abort();
      searchAbortRef.current?.abort();
      rawAbortRef.current?.abort();
    };
  }, []);

  // 实时计时器：正在请求时每秒递增，方便直观看到耗时
  useEffect(() => {
    if (!matchBusy) {
      setMatchElapsed(0);
      return;
    }
    const id = window.setInterval(() => setMatchElapsed((s) => s + 1), 1000);
    return () => window.clearInterval(id);
  }, [matchBusy]);

  useEffect(() => {
    if (!searchBusy) {
      setSearchElapsed(0);
      return;
    }
    const id = window.setInterval(() => setSearchElapsed((s) => s + 1), 1000);
    return () => window.clearInterval(id);
  }, [searchBusy]);

  useEffect(() => {
    if (!rawBusy) {
      setRawElapsed(0);
      return;
    }
    const id = window.setInterval(() => setRawElapsed((s) => s + 1), 1000);
    return () => window.clearInterval(id);
  }, [rawBusy]);

  const slowSourceLabels = useMemo(
    () =>
      activeSources
        .filter((s) => SLOW_OR_OVERSEAS_SOURCES.has(s))
        .map((s) => SOURCE_LABEL_MAP[s] || s),
    [activeSources],
  );

  const renderSlowPendingHint = (elapsedSec: number) => {
    if (elapsedSec < 4) return null;
    const text =
      slowSourceLabels.length > 0 && !hasProxy
        ? `已等待 ${elapsedSec} 秒：${slowSourceLabels.join("、")} 未配置代理时响应较慢，可开启代理或调整数据源`
        : `已等待 ${elapsedSec} 秒：正在等待剩余数据源响应，可随时停止等待`;
    return (
      <div className="dme-pending-banner">
        <span>{text}</span>
        <div className="spg-inline-group">
          {onOpenProxy && !hasProxy && (
            <button type="button" className="spg-btn is-primary" onClick={onOpenProxy}>
              配置代理
            </button>
          )}
          {onOpenConfig && (
            <button type="button" className="spg-btn" onClick={onOpenConfig}>
              调整数据源
            </button>
          )}
        </div>
      </div>
    );
  };

  const renderStreamProgressBar = (
    progress: {
      done: number;
      total: number;
      pending: string[];
      sources: StreamSourceProgress[];
    },
    busy: boolean,
    resultCount: number,
    onStop: () => void,
  ) => {
    if (progress.total === 0 && progress.sources.length === 0) return null;
    const pendingOverseas = progress.pending.filter((s) => SLOW_OR_OVERSEAS_SOURCES.has(s));
    const hitSources = progress.sources.filter((s) => s.status === "hit");
    return (
      <div className="dme-stream-bar">
        <div className="dme-stream-meta">
          <span>
            {busy
              ? `已聚合 ${progress.done} / ${progress.total} 个源，当前 ${resultCount} 条`
              : `聚合完成（${progress.done} / ${progress.total} 个源，共 ${resultCount} 条）`}
          </span>
          <div className="dme-stream-pills">
            {hitSources.map((s) => (
              <span className="dme-source-tag is-hit" key={`hit-${s.source}`}>
                {SOURCE_LABEL_MAP[s.source] || s.label} +{s.addedCount}
              </span>
            ))}
            {busy &&
              progress.pending.slice(0, 6).map((s) => (
                <span className="dme-source-tag is-pending" key={`pend-${s}`}>
                  {SOURCE_LABEL_MAP[s] || s}
                </span>
              ))}
            {busy && progress.pending.length > 6 && (
              <span className="dme-source-tag is-pending">+{progress.pending.length - 6}</span>
            )}
          </div>
        </div>
        <div className="spg-inline-group">
          {busy && pendingOverseas.length > 0 && !hasProxy && onOpenProxy && (
            <button type="button" className="spg-btn" onClick={onOpenProxy}>
              配置代理
            </button>
          )}
          {busy && (
            <button type="button" className="spg-btn" onClick={onStop}>
              <IcoX size={13} />
              <span>停止等待</span>
            </button>
          )}
        </div>
      </div>
    );
  };

  const loadFavorites = useCallback(async () => {
    if (!running) return;
    setFavBusy(true);
    try {
      const res = await fetchFavorites();
      setFavorites(Array.isArray(res.favorites) ? res.favorites : []);
      setFavSupported(res.favoriteSupported !== false);
      setFavScheduleSupported(res.scheduledRefreshSupported !== false);
    } catch (e) {
      showAppToast(`加载收藏失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setFavBusy(false);
    }
  }, [running]);

  useEffect(() => {
    if (mode === "favorite" && running) {
      void loadFavorites();
    }
  }, [mode, running, loadFavorites]);

  const fetchEpisodeDanmu = async (epId: number, label: string) => {
    setDanmuBusy(true);
    setDanmuEpId(epId);
    setDanmuTitle(label);
    setVisibleLimit(200);
    setCommentQuery("");
    setCommentFilter("all");
    try {
      const res = await testGetCommentRaw(epId, "json");
      const parsed = parseDanmuCommentsFromPayload(res);
      setComments(parsed);
      showAppToast(`已拉取 ${parsed.length.toLocaleString()} 条弹幕`);
    } catch (e) {
      setComments([]);
      showAppToast(`拉取弹幕失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDanmuBusy(false);
    }
  };

  const handleExportDanmu = async (fmt: "xml" | "json" | "ass") => {
    if (!danmuEpId) return;
    try {
      const res = await testGetCommentRaw(danmuEpId, fmt);
      const blob = new Blob([res.text], { type: "text/plain;charset=utf-8" });
      const url = URL.createObjectURL(blob);
      const a = document.createElement("a");
      a.href = url;
      a.download = `${(danmuTitle || `danmu-${danmuEpId}`).replace(/[\\/:*?"<>|]/g, "_")}.${fmt}`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
      showAppToast(`已导出 ${fmt.toUpperCase()} 弹幕文件`);
    } catch (e) {
      showAppToast(`导出失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const runAutoMatch = async () => {
    const fn = matchFileName.trim();
    if (!fn || matchBusy) return;
    matchAbortRef.current?.abort();
    const ctrl = new AbortController();
    matchAbortRef.current = ctrl;
    setMatchBusy(true);
    setMatchChecked(false);
    setMatchError("");
    setMatchResults([]);
    setMatchParsed(null);
    setMatchProgress({ done: 0, total: 0, pending: [], sources: [] });
    let totalFound = 0;
    try {
      await streamMatchAnime(
        fn,
        {
          onParsed: (ev) => {
            setMatchParsed(ev);
            setMatchProgress({
              done: 0,
              total: ev.totalCount,
              pending: ev.sources,
              sources: [],
            });
          },
          onMatch: (ev) => {
            if (Array.isArray(ev.matches) && ev.matches.length > 0) {
              totalFound += ev.matches.length;
              setMatchResults((prev) => {
                const seen = new Set(prev.map((x) => `${x.animeId}:${x.episodeId}`));
                const next = [...prev];
                for (const m of ev.matches) {
                  const key = `${m.animeId}:${m.episodeId}`;
                  if (!seen.has(key)) {
                    seen.add(key);
                    next.push(m);
                  }
                }
                return next;
              });
            }
            setMatchProgress((prev) => ({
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
                  addedCount: ev.matches?.length ?? 0,
                  error: ev.error,
                },
              ],
            }));
          },
          onDone: (ev) => {
            setMatchChecked(true);
            if (ev.totalMatches === 0 && totalFound === 0) {
              showAppToast("未匹配到对应剧集");
            }
          },
        },
        ctrl.signal,
      );
      setMatchChecked(true);
    } catch (e) {
      if (isAbortError(e)) {
        setMatchChecked(true);
        showAppToast(totalFound > 0 ? "已停止继续等待，保留当前匹配结果" : "已取消匹配");
      } else {
        const msg = e instanceof Error ? e.message : String(e);
        setMatchError(msg);
        showAppToast(`匹配失败：${msg}`);
      }
    } finally {
      if (matchAbortRef.current === ctrl) matchAbortRef.current = null;
      setMatchBusy(false);
    }
  };

  const runManualSearch = async () => {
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
        showAppToast(totalFound > 0 ? "已停止继续等待，保留已聚合结果" : "已取消搜索");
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

  const selectAnime = async (anime: DanmuAnimeItem) => {
    setSelectedAnime(anime);
    setEpBusy(true);
    setEpFilter("");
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

  const handleAddFavorite = async () => {
    const kw = keyword.trim();
    if (!kw || !canEdit) return;
    try {
      const res = await addFavorite({ keyword: kw });
      showAppToast(res.message || `已收藏「${kw}」`);
    } catch (e) {
      showAppToast(`收藏失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const openScheduleEditor = (item: FavoriteItem) => {
    setSchedTarget(item.keyword);
    setSchedFreq(item.schedule?.frequency === "weekly" ? "weekly" : "daily");
    setSchedWeekday(item.schedule?.weekday || 1);
    setSchedTime(item.schedule?.time || "03:00");
  };

  const saveSchedule = async (enabled: boolean) => {
    if (!schedTarget) return;
    try {
      const res = await updateFavoriteSchedule({
        keyword: schedTarget,
        enabled,
        frequency: schedFreq,
        weekday: schedFreq === "weekly" ? schedWeekday : undefined,
        time: schedTime,
      });
      showAppToast(res.message || (enabled ? "定时刷新已保存" : "已关闭定时刷新"));
      setSchedTarget(null);
      await loadFavorites();
    } catch (e) {
      showAppToast(`设置失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const currentSpec = useMemo(
    () => API_DEBUG_SPECS.find((s) => s.id === specId) ?? API_DEBUG_SPECS[0],
    [specId],
  );

  const runRawDebug = async () => {
    if (rawBusy) return;
    let path = currentSpec.path;
    const qs = new URLSearchParams();
    for (const p of currentSpec.params) {
      const v = (paramValues[p.name] || "").trim();
      if (p.required && !v) {
        showAppToast(`请填写必填参数：${p.label}`);
        return;
      }
      if (!v) continue;
      if (path.includes(`:${p.name}`)) {
        path = path.replace(`:${p.name}`, encodeURIComponent(v));
      } else if (currentSpec.method === "GET" || p.name === "format") {
        qs.set(p.name, v);
      }
    }
    const queryStr = qs.toString();
    const fullPath = queryStr ? `${path}?${queryStr}` : path;

    let body: unknown;
    if (currentSpec.method === "POST") {
      if (currentSpec.hasBody) {
        if (!rawBody.trim()) {
          showAppToast("请填写 JSON 请求体");
          return;
        }
        body = rawBody;
      } else {
        const obj: Record<string, string> = {};
        for (const p of currentSpec.params) {
          const v = (paramValues[p.name] || "").trim();
          if (v) obj[p.name] = v;
        }
        body = obj;
      }
    }

    rawAbortRef.current?.abort();
    const ctrl = new AbortController();
    rawAbortRef.current = ctrl;
    setRawBusy(true);
    setRawError("");
    try {
      const res = await invokeRawDebugApi(currentSpec.method, fullPath, body, ctrl.signal);
      let pretty = res.bodyText;
      if (res.contentType.includes("json")) {
        try {
          pretty = JSON.stringify(JSON.parse(res.bodyText), null, 2);
        } catch {
          /* ignore */
        }
      }
      setRawResult({ status: res.status, costMs: res.costMs, text: pretty });
    } catch (e) {
      if (isAbortError(e)) {
        showAppToast("已取消请求");
      } else {
        const msg = e instanceof Error ? e.message : String(e);
        setRawError(msg);
        showAppToast(`请求失败：${msg}`);
      }
    } finally {
      if (rawAbortRef.current === ctrl) rawAbortRef.current = null;
      setRawBusy(false);
    }
  };

  const commentStats = useMemo(() => {
    let scroll = 0;
    let top = 0;
    let bottom = 0;
    for (const c of comments) {
      if (c.mode === 5) top++;
      else if (c.mode === 4) bottom++;
      else scroll++;
    }
    return { total: comments.length, scroll, top, bottom };
  }, [comments]);

  const filteredComments = useMemo(() => {
    const q = commentQuery.trim().toLowerCase();
    return comments.filter((c) => {
      if (commentFilter === "top" && c.mode !== 5) return false;
      if (commentFilter === "bottom" && c.mode !== 4) return false;
      if (commentFilter === "scroll" && (c.mode === 4 || c.mode === 5)) return false;
      if (q && !c.text.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [comments, commentFilter, commentQuery]);

  const filteredFavorites = useMemo(() => {
    const q = favQuery.trim().toLowerCase();
    if (!q) return favorites;
    return favorites.filter((f) =>
      [f.keyword, f.animeTitle || "", ...(f.sources || [])]
        .join(" ")
        .toLowerCase()
        .includes(q),
    );
  }, [favorites, favQuery]);

  const filteredEpisodes = useMemo(() => {
    const q = epFilter.trim().toLowerCase();
    if (!q) return episodes;
    return episodes.filter(
      (ep) =>
        String(ep.episodeNumber ?? "").toLowerCase().includes(q) ||
        String(ep.episodeTitle ?? "").toLowerCase().includes(q),
    );
  }, [episodes, epFilter]);

  if (!running) {
    return (
      <div className="dme-empty-card">
        内置弹幕引擎当前未运行，请先在上方开启引擎后再使用匹配测试与接口调试
      </div>
    );
  }

  return (
    <div className="dme-tab-pane">
      <div className="dme-submode-bar">
        <SettingsSegmented<TestMode>
          ariaLabel="测试与调试模式"
          value={mode}
          options={MODE_OPTIONS}
          onChange={setMode}
        />
      </div>

      {/* 1. 自动匹配测试 */}
      {mode === "auto" && (
        <SettingsGroup title="模拟播放器自动匹配">
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                type="text"
                className="spg-input"
                value={matchFileName}
                onChange={(e) => setMatchFileName(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && void runAutoMatch()}
                placeholder="输入文件名，如 葬送的芙莉莲 S01E01 或 庆余年.S02E08.2160p.WEB-DL.mkv"
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={matchBusy || !matchFileName.trim()}
                onClick={() => void runAutoMatch()}
              >
                <IcoPlay size={13} />
                <span>
                  {matchBusy
                    ? matchElapsed > 0
                      ? `匹配中 ${matchElapsed}s`
                      : "匹配中…"
                    : "开始匹配"}
                </span>
              </button>
              {matchBusy && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => matchAbortRef.current?.abort()}
                >
                  <IcoX size={13} />
                  <span>取消</span>
                </button>
              )}
            </div>
            {matchParsed && (
              <div className="dme-sub-label">
                已解析：{matchParsed.title}
                {matchParsed.season != null ? ` / 第 ${matchParsed.season} 季` : ""}
                {matchParsed.episode != null ? ` / 第 ${matchParsed.episode} 集` : ""}
                {matchParsed.year != null ? ` / ${matchParsed.year}` : ""}
              </div>
            )}
            {renderStreamProgressBar(matchProgress, matchBusy, matchResults.length, () =>
              matchAbortRef.current?.abort(),
            )}
            {matchError && <div className="spg-feedback err">{matchError}</div>}
            {matchChecked && !matchError && matchResults.length === 0 && (
              <div className="dme-empty-hint">未找到匹配的剧集条目</div>
            )}
            {matchResults.length > 0 && (
              <div className="dme-list-stack">
                {matchResults.map((m) => (
                  <div className="dme-item-row" key={`${m.animeId}-${m.episodeId}`}>
                    <div className="dme-item-main">
                      <div className="dme-item-title">{m.animeTitle}</div>
                      <div className="dme-item-sub">
                        {m.episodeTitle || `分集 ID ${m.episodeId}`}
                        {m.typeDescription ? ` / ${m.typeDescription}` : ""}
                      </div>
                    </div>
                    <button
                      type="button"
                      className="spg-btn is-primary"
                      disabled={danmuBusy}
                      onClick={() =>
                        void fetchEpisodeDanmu(
                          m.episodeId,
                          `${m.animeTitle} ${m.episodeTitle || ""}`.trim(),
                        )
                      }
                    >
                      拉取弹幕
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </SettingsGroup>
      )}

      {/* 2. 手动搜索测试 */}
      {mode === "manual" && (
        <SettingsGroup title="手动搜索剧集与分集">
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                type="text"
                className="spg-input"
                value={keyword}
                onChange={(e) => setKeyword(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && void runManualSearch()}
                placeholder="输入作品名或视频播放链接"
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={searchBusy || !keyword.trim()}
                onClick={() => void runManualSearch()}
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
              {canEdit && animes.length > 0 && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleAddFavorite()}
                >
                  <IcoHeart size={13} />
                  <span>收藏结果</span>
                </button>
              )}
            </div>

            {renderStreamProgressBar(searchProgress, searchBusy, animes.length, () =>
              searchAbortRef.current?.abort(),
            )}
            {searchError && <div className="spg-feedback err">{searchError}</div>}
            {searchChecked && !searchError && animes.length === 0 && (
              <div className="dme-empty-hint">未搜到匹配剧集，可尝试精简关键词或调整数据源</div>
            )}

            {animes.length > 0 && (
              <div className="dme-list-stack">
                {animes.map((a) => {
                  const active = selectedAnime?.animeId === a.animeId;
                  return (
                    <button
                      type="button"
                      key={a.animeId}
                      className={`dme-item-row is-clickable${active ? " is-selected" : ""}`}
                      onClick={() => void selectAnime(a)}
                    >
                      <div className="dme-item-main">
                        <div className="dme-item-title">{a.animeTitle}</div>
                        <div className="dme-item-sub">
                          ID {a.animeId}
                          {a.episodeCount ? ` / 共 ${a.episodeCount} 集` : ""}
                          {a.source ? ` / ${SOURCE_LABEL_MAP[a.source] || a.source}` : ""}
                        </div>
                      </div>
                      <span className="dme-badge">查看分集</span>
                    </button>
                  );
                })}
              </div>
            )}

            {selectedAnime && (
              <div className="spg-subpanel">
                <div className="dme-order-toolbar">
                  <span className="dme-field-title">
                    {selectedAnime.animeTitle}（{episodes.length} 集）
                  </span>
                  <input
                    type="text"
                    className="spg-input dme-mini-search"
                    value={epFilter}
                    onChange={(e) => setEpFilter(e.target.value)}
                    placeholder="筛选集号或标题"
                  />
                </div>
                {epBusy ? (
                  <div className="dme-empty-hint">正在加载分集列表…</div>
                ) : (
                  <div className="dme-ep-grid">
                    {filteredEpisodes.map((ep) => (
                      <button
                        type="button"
                        key={ep.episodeId}
                        className={`dme-ep-chip${danmuEpId === ep.episodeId ? " on" : ""}`}
                        disabled={danmuBusy}
                        title={ep.episodeTitle || `第 ${ep.episodeNumber} 集`}
                        onClick={() =>
                          void fetchEpisodeDanmu(
                            ep.episodeId,
                            `${selectedAnime.animeTitle} ${ep.episodeTitle || `第${ep.episodeNumber}集`}`,
                          )
                        }
                      >
                        <span className="dme-ep-num">
                          {ep.episodeNumber ? `第 ${ep.episodeNumber} 集` : `#${ep.episodeId}`}
                        </span>
                        {ep.episodeTitle && (
                          <span className="dme-ep-title">{ep.episodeTitle}</span>
                        )}
                      </button>
                    ))}
                  </div>
                )}
              </div>
            )}
          </div>
        </SettingsGroup>
      )}

      {/* 3. 永久收藏管理 */}
      {mode === "favorite" && (
        <SettingsGroup
          title="永久收藏缓存"
          action={
            <button
              type="button"
              className="spg-btn"
              disabled={favBusy}
              onClick={() => void loadFavorites()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
          }
        >
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                type="text"
                className="spg-input"
                value={favQuery}
                onChange={(e) => setFavQuery(e.target.value)}
                placeholder="搜索已收藏的剧名或来源"
              />
            </div>

            {!favSupported && (
              <div className="spg-feedback err">
                当前未开启本地文件缓存或 Redis，无法持久化保存收藏
              </div>
            )}

            {filteredFavorites.length === 0 ? (
              <div className="dme-empty-hint">
                {favBusy ? "加载中…" : "暂无收藏记录，可在手动搜索后点击收藏添加"}
              </div>
            ) : (
              <div className="dme-list-stack">
                {filteredFavorites.map((item) => (
                  <div className="dme-item-row" key={item.keyword}>
                    <div className="dme-item-main">
                      <div className="dme-item-title">{item.animeTitle || item.keyword}</div>
                      <div className="dme-item-sub">
                        {item.animeCount ? `${item.animeCount} 个候选条目` : ""}
                        {item.sources?.length
                          ? ` / ${item.sources.map((s) => SOURCE_LABEL_MAP[s] || s).join("、")}`
                          : ""}
                        {item.schedule?.enabled !== false && item.schedule?.time
                          ? ` / 定时 ${
                              item.schedule.frequency === "weekly"
                                ? WEEKDAY_LABELS[item.schedule.weekday || 1]
                                : "每天"
                            } ${item.schedule.time}`
                          : ""}
                      </div>
                    </div>
                    {canEdit && (
                      <div className="spg-inline-group">
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={async () => {
                            try {
                              const r = await refreshFavorite(item.keyword);
                              showAppToast(r.message || "已刷新收藏缓存");
                              await loadFavorites();
                            } catch (e) {
                              showAppToast(
                                `刷新失败：${e instanceof Error ? e.message : String(e)}`,
                              );
                            }
                          }}
                        >
                          <IcoRefresh size={13} />
                          <span>刷新</span>
                        </button>
                        {favScheduleSupported && (
                          <button
                            type="button"
                            className="spg-btn"
                            onClick={() => openScheduleEditor(item)}
                          >
                            <IcoClock size={13} />
                            <span>定时</span>
                          </button>
                        )}
                        <button
                          type="button"
                          className="spg-btn is-danger"
                          onClick={async () => {
                            try {
                              await removeFavorite(item.keyword);
                              showAppToast("已移除收藏");
                              await loadFavorites();
                            } catch (e) {
                              showAppToast(
                                `移除失败：${e instanceof Error ? e.message : String(e)}`,
                              );
                            }
                          }}
                        >
                          <IcoTrash size={13} />
                        </button>
                      </div>
                    )}
                  </div>
                ))}
              </div>
            )}

            {schedTarget && (
              <div className="spg-subpanel">
                <div className="dme-field-title">定时刷新设置：{schedTarget}（北京时间）</div>
                <div className="spg-input-row">
                  <select
                    className="spg-input dme-select"
                    value={schedFreq}
                    onChange={(e) => setSchedFreq(e.target.value as "daily" | "weekly")}
                  >
                    <option value="daily">每天</option>
                    <option value="weekly">每周</option>
                  </select>
                  {schedFreq === "weekly" && (
                    <select
                      className="spg-input dme-select"
                      value={schedWeekday}
                      onChange={(e) => setSchedWeekday(Number(e.target.value))}
                    >
                      {[1, 2, 3, 4, 5, 6, 7].map((d) => (
                        <option key={d} value={d}>
                          {WEEKDAY_LABELS[d]}
                        </option>
                      ))}
                    </select>
                  )}
                  <input
                    type="time"
                    className="spg-input dme-num-input"
                    value={schedTime}
                    onChange={(e) => setSchedTime(e.target.value)}
                  />
                </div>
                <div className="spg-inline-group">
                  <button
                    type="button"
                    className="spg-btn is-primary"
                    onClick={() => void saveSchedule(true)}
                  >
                    保存计划
                  </button>
                  <button
                    type="button"
                    className="spg-btn is-danger"
                    onClick={() => void saveSchedule(false)}
                  >
                    关闭定时
                  </button>
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => setSchedTarget(null)}
                  >
                    取消
                  </button>
                </div>
              </div>
            )}
          </div>
        </SettingsGroup>
      )}

      {/* 4. 原始接口调试 */}
      {mode === "raw" && (
        <SettingsGroup title="v2 弹幕接口调试">
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <select
                className="spg-input dme-select-wide"
                value={specId}
                onChange={(e) => {
                  setSpecId(e.target.value as typeof specId);
                  setParamValues({});
                  setRawResult(null);
                }}
              >
                {API_DEBUG_SPECS.map((s) => (
                  <option key={s.id} value={s.id}>
                    [{s.method}] {s.name} ({s.path})
                  </option>
                ))}
              </select>
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={rawBusy}
                onClick={() => void runRawDebug()}
              >
                <IcoPlay size={13} />
                <span>
                  {rawBusy
                    ? rawElapsed > 0
                      ? `请求中 ${rawElapsed}s`
                      : "请求中…"
                    : "发送请求"}
                </span>
              </button>
              {rawBusy && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => rawAbortRef.current?.abort()}
                >
                  <IcoX size={13} />
                  <span>取消</span>
                </button>
              )}
            </div>
            {rawBusy && renderSlowPendingHint(rawElapsed)}
            {rawError && <div className="spg-feedback err">{rawError}</div>}

            <div className="dme-form-grid">
              {currentSpec.params.map((p) => (
                <div className="dme-form-cell" key={p.name}>
                  <label className="dme-sub-label">
                    {p.label}
                    {p.required ? " *" : ""}
                  </label>
                  {p.options ? (
                    <select
                      className="spg-input"
                      value={paramValues[p.name] || ""}
                      onChange={(e) =>
                        setParamValues((prev) => ({ ...prev, [p.name]: e.target.value }))
                      }
                    >
                      <option value="">默认</option>
                      {p.options.map((opt) => (
                        <option key={opt} value={opt}>
                          {opt}
                        </option>
                      ))}
                    </select>
                  ) : (
                    <input
                      type="text"
                      className="spg-input"
                      value={paramValues[p.name] || ""}
                      placeholder={p.placeholder}
                      onKeyDown={(e) => e.key === "Enter" && void runRawDebug()}
                      onChange={(e) =>
                        setParamValues((prev) => ({ ...prev, [p.name]: e.target.value }))
                      }
                    />
                  )}
                </div>
              ))}
            </div>

            {currentSpec.hasBody && (
              <textarea
                className="spg-textarea dme-mono-area"
                rows={4}
                value={rawBody}
                onChange={(e) => setRawBody(e.target.value)}
                placeholder={currentSpec.bodyPlaceholder}
              />
            )}

            {rawResult && (
              <div className="dme-code-box">
                <div className="dme-code-head">
                  <span
                    className={`dme-status-badge${rawResult.status >= 400 ? " is-err" : " is-ok"}`}
                  >
                    HTTP {rawResult.status}
                  </span>
                  <span className="dme-sub-label">耗时 {rawResult.costMs} ms</span>
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => void copyTextWithToast(rawResult.text, "响应内容")}
                  >
                    <IcoCopy size={13} />
                    <span>复制</span>
                  </button>
                </div>
                <pre className="dme-code-pre">{rawResult.text.slice(0, 60000)}</pre>
              </div>
            )}
          </div>
        </SettingsGroup>
      )}

      {/* 公共弹幕预览面板（自动匹配与手动搜索共享） */}
      {(mode === "auto" || mode === "manual") && (danmuBusy || danmuEpId !== null) && (
        <SettingsGroup
          title={danmuTitle ? `弹幕预览：${danmuTitle}` : "弹幕预览"}
          action={
            danmuEpId && comments.length > 0 ? (
              <div className="spg-inline-group">
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleExportDanmu("xml")}
                >
                  <IcoDownload size={13} />
                  <span>XML</span>
                </button>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleExportDanmu("json")}
                >
                  <IcoDownload size={13} />
                  <span>JSON</span>
                </button>
                <button
                  type="button"
                  className="spg-btn"
                  onClick={() => void handleExportDanmu("ass")}
                >
                  <IcoDownload size={13} />
                  <span>ASS</span>
                </button>
              </div>
            ) : undefined
          }
        >
          <div className="spg-row is-block">
            {danmuBusy ? (
              <div className="dme-empty-hint">正在拉取并解析弹幕…</div>
            ) : (
              <>
                <div className="dme-order-toolbar">
                  <div className="dme-stat-chips">
                    <button
                      type="button"
                      className={`spg-chip${commentFilter === "all" ? " on" : ""}`}
                      onClick={() => setCommentFilter("all")}
                    >
                      全部 {commentStats.total.toLocaleString()}
                    </button>
                    <button
                      type="button"
                      className={`spg-chip${commentFilter === "scroll" ? " on" : ""}`}
                      onClick={() => setCommentFilter("scroll")}
                    >
                      滚动 {commentStats.scroll.toLocaleString()}
                    </button>
                    <button
                      type="button"
                      className={`spg-chip${commentFilter === "top" ? " on" : ""}`}
                      onClick={() => setCommentFilter("top")}
                    >
                      顶部 {commentStats.top.toLocaleString()}
                    </button>
                    <button
                      type="button"
                      className={`spg-chip${commentFilter === "bottom" ? " on" : ""}`}
                      onClick={() => setCommentFilter("bottom")}
                    >
                      底部 {commentStats.bottom.toLocaleString()}
                    </button>
                  </div>
                  <input
                    type="text"
                    className="spg-input dme-mini-search"
                    value={commentQuery}
                    onChange={(e) => setCommentQuery(e.target.value)}
                    placeholder="过滤弹幕关键词"
                  />
                </div>

                {filteredComments.length === 0 ? (
                  <div className="dme-empty-hint">暂无匹配弹幕</div>
                ) : (
                  <>
                    <div className="dme-danmu-preview-list">
                      {filteredComments.slice(0, visibleLimit).map((c, idx) => (
                        <div className="dme-danmu-line" key={`${c.time}-${idx}`}>
                          <span className="dme-danmu-time">{formatDanmuTime(c.time)}</span>
                          <span
                            className="dme-danmu-swatch"
                            style={{ backgroundColor: c.color }}
                            title={c.color}
                          />
                          <span className="dme-danmu-text">{c.text}</span>
                        </div>
                      ))}
                    </div>
                    {filteredComments.length > visibleLimit && (
                      <div className="dme-load-more">
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={() => setVisibleLimit((n) => n + 300)}
                        >
                          加载更多（已显示 {visibleLimit} / {filteredComments.length}）
                        </button>
                      </div>
                    )}
                  </>
                )}
              </>
            )}
          </div>
        </SettingsGroup>
      )}
    </div>
  );
}
