/* Polaris 影院版式详情页专属「在线资源」面板（Web 端与桌面端 1:1 对齐）。
 *
 * 特点：
 *   · 视觉严格沿用 Polaris 深色玻璃语言（与桌面 src/components/detail/polaris/PolarisOnlinePanel.tsx 同源）；
 *   · 复用 Go 后端 SSE 流式搜索（/app/anibox/api/bridge/webrs/search-stream）实现「先搜出来的源立显 + 自动展开首源选集」；
 *   · 点击选集自动解析并经同源防盗链流代理拉起 Web 内置播放器，携带整条线路选集支持播放器内无缝切集连播；
 *   · 与「设置 → 在线源引擎」通过同一套 localStorage 勾选键、事件与青空账号状态实时联动。 */

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  Check as IcoCheck,
  Search as IcoSearch,
  Settings as IcoSettings,
  SlidersHorizontal as IcoFilter,
  X as IcoClose,
} from "@/components/icons";
import { invoke } from "../../../platform";
import {
  launchWebrsPlayer,
  webrsSearchStream,
  type WebrsResolveResponse,
} from "../../../lib/webrsStream";
import {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  isWebrsSourceEnabled,
  readEnabledKey,
  writeEnabledKey,
  type WebrsGroup,
  type WebrsRoad,
  type WebrsRuleInfo,
  type WebrsSearchItem,
} from "../../webrs/webrsTypes";
import { SoraniAuthModal } from "../../webrs/SoraniAuthModal";

function sortGroups(list: WebrsGroup[]): WebrsGroup[] {
  return [...list].sort((a, b) => {
    const rank = (g: WebrsGroup) => {
      const isSorani = g.name.toLowerCase() === "sorani";
      if (isSorani && g.status === "ok") return 0;
      if (g.status === "ok") return 1;
      if (isSorani && g.status === "captcha") return 2;
      if (g.status === "captcha") return 3;
      if (isSorani) return 4;
      if (g.status === "empty") return 5;
      return 6;
    };
    const d = rank(a) - rank(b);
    return d !== 0 ? d : a.name.localeCompare(b.name);
  });
}

function srcLabel(name: string): string {
  return name.toLowerCase() === "sorani" ? "青空" : name;
}

export function PolarisOnlinePanel({
  title,
  kind,
  poster,
  onOpenSettings,
}: {
  title: string;
  kind?: "kazumi" | "maccms";
  poster?: string;
  onOpenSettings?: () => void;
}) {
  const [kw, setKw] = useState(title);
  const [srcs, setSrcs] = useState<WebrsRuleInfo[]>([]);
  const [enKaz, setEnKaz] = useState<string[] | null>(() => readEnabledKey(WEBRS_ENABLED_KEY));
  const [enMac, setEnMac] = useState<string[] | null>(() => readEnabledKey(WEBRS_MACCMS_KEY));

  const [groups, setGroups] = useState<WebrsGroup[] | null>(null);
  const [searching, setSearching] = useState(false);
  const [searchProgress, setSearchProgress] = useState<{ done: number; total: number } | null>(null);
  const [searchErr, setSearchErr] = useState("");
  const [showOther, setShowOther] = useState(false);

  const [activeRule, setActiveRule] = useState("");
  const [activeItem, setActiveItem] = useState<WebrsSearchItem | null>(null);
  const [roads, setRoads] = useState<WebrsRoad[]>([]);
  const [roadIdx, setRoadIdx] = useState(0);
  const [chaptersBusy, setChaptersBusy] = useState(false);
  const [chaptersErr, setChaptersErr] = useState("");

  const [resolvingEp, setResolvingEp] = useState<string | null>(null);
  const [playingEp, setPlayingEp] = useState<string | null>(null);
  const [statusNote, setStatusNote] = useState("");
  const [playErr, setPlayErr] = useState("");

  const [mgrOpen, setMgrOpen] = useState(false);
  const [soraniAuthOpen, setSoraniAuthOpen] = useState(false);
  const [soraniLoggedIn, setSoraniLoggedIn] = useState<boolean | null>(null);

  const pendingSoraniEp = useRef<WebrsSearchItem | null>(null);
  const autoSearchedRef = useRef("");
  const activeSearchIdRef = useRef("");
  const abortRef = useRef<AbortController | null>(null);
  const autoExpandedRef = useRef(false);
  const userPickedRef = useRef(false);
  const triedAutoRulesRef = useRef<Set<string>>(new Set());
  const groupsRef = useRef<WebrsGroup[]>([]);

  const viewSrcs = useMemo(
    () => (kind ? srcs.filter((s) => (s.kind ?? "kazumi") === kind) : srcs),
    [srcs, kind],
  );

  const kindOf = useCallback(
    (name: string): "kazumi" | "maccms" =>
      srcs.find((r) => r.name === name)?.kind ?? "kazumi",
    [srcs],
  );

  const isEnabled = useCallback(
    (name: string) => {
      const list = kindOf(name) === "maccms" ? enMac : enKaz;
      return isWebrsSourceEnabled(list, name);
    },
    [kindOf, enKaz, enMac],
  );

  const enabledNames = useMemo(
    () => viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name),
    [viewSrcs, isEnabled],
  );

  const refreshRules = useCallback(async () => {
    try {
      const r = await invoke<WebrsRuleInfo[]>("webrs_rules");
      const list = Array.isArray(r) ? r : [];
      setSrcs(list);
      return list;
    } catch {
      return [];
    }
  }, []);

  const refreshSoraniAcct = useCallback(async () => {
    try {
      const r = await invoke<{ loggedIn?: boolean }>("sorani_account_status");
      setSoraniLoggedIn(!!r?.loggedIn);
    } catch {
      setSoraniLoggedIn(false);
    }
  }, []);

  useEffect(() => {
    setKw(title);
  }, [title]);

  useEffect(() => {
    void refreshRules();
    void refreshSoraniAcct();
    const onWebrs = () => {
      setEnKaz(readEnabledKey(WEBRS_ENABLED_KEY));
      setEnMac(readEnabledKey(WEBRS_MACCMS_KEY));
      void refreshRules();
    };
    const onSorani = () => void refreshSoraniAcct();
    window.addEventListener("anibox:webrs-changed", onWebrs);
    window.addEventListener("anibox:sorani-auth-changed", onSorani);
    return () => {
      window.removeEventListener("anibox:webrs-changed", onWebrs);
      window.removeEventListener("anibox:sorani-auth-changed", onSorani);
      abortRef.current?.abort();
    };
  }, [refreshRules, refreshSoraniAcct]);

  const openChapters = useCallback(
    async (rule: string, item: WebrsSearchItem, isAuto = false) => {
      if (!isAuto) {
        userPickedRef.current = true;
      } else {
        triedAutoRulesRef.current.add(rule);
      }
      setActiveRule(rule);
      setActiveItem(item);
      setRoads([]);
      setRoadIdx(0);
      setChaptersErr("");
      setPlayErr("");
      setStatusNote("");
      setChaptersBusy(true);
      let loadedOk = false;
      try {
        const res = await invoke<{ roads?: WebrsRoad[] }>("webrs_chapters", {
          ruleName: rule,
          url: item.url,
        });
        const list = Array.isArray(res?.roads) ? res.roads : [];
        setRoads(list);
        if (list.length > 0) {
          loadedOk = true;
        } else if (!isAuto) {
          setChaptersErr("未解析到可播放选集");
        }
      } catch (e) {
        if (!isAuto) setChaptersErr(e instanceof Error ? e.message : String(e));
      } finally {
        setChaptersBusy(false);
      }
      if (isAuto && !loadedOk && !userPickedRef.current) {
        const nextOk = groupsRef.current.find(
          (g) => g.status === "ok" && g.items.length > 0 && !triedAutoRulesRef.current.has(g.name),
        );
        if (nextOk) {
          void openChapters(nextOk.name, nextOk.items[0], true);
        } else {
          autoExpandedRef.current = false;
          setChaptersErr("未解析到可播放选集");
        }
      }
    },
    [],
  );

  const doSearch = useCallback(
    async (rawKw: string) => {
      const key = rawKw.trim();
      if (!key) return;
      const picked = viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name);
      if (picked.length === 0) {
        setSearchErr("未启用任何源，请点击右侧筛选按钮勾选或前往「在线源引擎」配置");
        return;
      }
      abortRef.current?.abort();
      const ctrl = new AbortController();
      abortRef.current = ctrl;

      const sid = `polaris-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      activeSearchIdRef.current = sid;
      autoExpandedRef.current = false;
      userPickedRef.current = false;
      triedAutoRulesRef.current = new Set();
      groupsRef.current = [];
      setSearching(true);
      setSearchProgress({ done: 0, total: picked.length });
      setSearchErr("");
      setPlayErr("");
      setChaptersErr("");
      setStatusNote("");
      setShowOther(false);
      setActiveRule("");
      setActiveItem(null);
      setRoads([]);
      setRoadIdx(0);
      setGroups([]);
      try {
        const res = await webrsSearchStream({
          keyword: key,
          rules: picked,
          signal: ctrl.signal,
          onChunk: ({ group, done, total }) => {
            if (activeSearchIdRef.current !== sid) return;
            setSearchProgress({ done, total });
            setGroups((prev) => {
              const base = prev ?? [];
              const next = sortGroups([...base.filter((x) => x.name !== group.name), group]);
              groupsRef.current = next;
              return next;
            });
            if (
              group.status === "ok" &&
              group.items.length > 0 &&
              !autoExpandedRef.current &&
              !userPickedRef.current
            ) {
              autoExpandedRef.current = true;
              void openChapters(group.name, group.items[0], true);
            }
          },
        });
        if (activeSearchIdRef.current !== sid) return;
        const sorted = sortGroups(Array.isArray(res) ? res : []);
        groupsRef.current = sorted;
        setGroups(sorted);
        if (!autoExpandedRef.current && !userPickedRef.current) {
          const firstOk = sorted.find((g) => g.status === "ok" && g.items.length > 0);
          if (firstOk) {
            autoExpandedRef.current = true;
            void openChapters(firstOk.name, firstOk.items[0], true);
          }
        }
      } catch (e) {
        if (ctrl.signal.aborted || activeSearchIdRef.current !== sid) return;
        setSearchErr(e instanceof Error ? e.message : String(e));
        setGroups([]);
      } finally {
        if (activeSearchIdRef.current === sid) {
          setSearching(false);
          setSearchProgress(null);
        }
      }
    },
    [viewSrcs, isEnabled, openChapters],
  );

  // 源清单就绪后自动搜索一次当前标题
  useEffect(() => {
    const key = title.trim();
    if (!key || viewSrcs.length === 0 || autoSearchedRef.current === `${kind ?? "all"}:${key}`) {
      return;
    }
    autoSearchedRef.current = `${kind ?? "all"}:${key}`;
    void doSearch(key);
  }, [title, kind, viewSrcs.length, doSearch]);

  const currentEps = roads[roadIdx]?.episodes ?? [];

  const playEp = useCallback(
    async (ep: WebrsSearchItem) => {
      if (!activeRule || !activeItem || resolvingEp) return;
      setResolvingEp(ep.url);
      setPlayErr("");
      setStatusNote(
        activeRule.toLowerCase() === "sorani" ? "正在获取青空播放直链" : "正在解析视频直链",
      );
      try {
        const r = await invoke<WebrsResolveResponse>("webrs_resolve", {
          ruleName: activeRule,
          url: ep.url,
        });
        setStatusNote("正在打开播放器");
        launchWebrsPlayer({
          seriesTitle: activeItem.name || title,
          ruleName: activeRule,
          episode: ep,
          resolved: r,
          roadEpisodes: currentEps,
          poster,
        });
        setPlayingEp(ep.url);
        setStatusNote(`已起播 ${ep.name}`);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        if (activeRule.toLowerCase() === "sorani" && msg.includes("登录")) {
          pendingSoraniEp.current = ep;
        }
        setPlayErr(msg);
        setStatusNote("");
      } finally {
        setResolvingEp(null);
      }
    },
    [activeRule, activeItem, resolvingEp, currentEps, poster, title],
  );

  const toggleSource = (r: WebrsRuleInfo) => {
    const isMac = (r.kind ?? "kazumi") === "maccms";
    const key = isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY;
    const allInKind = srcs.filter((x) => ((x.kind ?? "kazumi") === "maccms") === isMac);
    const cur = isMac ? enMac : enKaz;
    const curNames = cur === null ? allInKind.map((x) => x.name) : cur;
    const next = curNames.includes(r.name)
      ? curNames.filter((x) => x !== r.name)
      : [...curNames, r.name];
    const normalized =
      allInKind.length > 0 && allInKind.every((x) => next.includes(x.name)) ? null : next;
    if (isMac) setEnMac(normalized);
    else setEnKaz(normalized);
    writeEnabledKey(key, normalized);
    window.dispatchEvent(new Event("anibox:webrs-changed"));
  };

  const enableAllSources = () => {
    const kaz = viewSrcs.filter((x) => (x.kind ?? "kazumi") !== "maccms");
    const mac = viewSrcs.filter((x) => (x.kind ?? "kazumi") === "maccms");
    if (kaz.length > 0) {
      setEnKaz(null);
      writeEnabledKey(WEBRS_ENABLED_KEY, null);
    }
    if (mac.length > 0) {
      setEnMac(null);
      writeEnabledKey(WEBRS_MACCMS_KEY, null);
    }
    window.dispatchEvent(new Event("anibox:webrs-changed"));
  };

  const disableAllSources = () => {
    const kaz = viewSrcs.filter((x) => (x.kind ?? "kazumi") !== "maccms");
    const mac = viewSrcs.filter((x) => (x.kind ?? "kazumi") === "maccms");
    if (kaz.length > 0) {
      setEnKaz([]);
      writeEnabledKey(WEBRS_ENABLED_KEY, []);
    }
    if (mac.length > 0) {
      setEnMac([]);
      writeEnabledKey(WEBRS_MACCMS_KEY, []);
    }
    window.dispatchEvent(new Event("anibox:webrs-changed"));
  };

  const okGroups = (groups ?? []).filter((g) => g.status === "ok" && g.items.length > 0);
  const otherGroups = (groups ?? []).filter((g) => !(g.status === "ok" && g.items.length > 0));
  const activeGroup = okGroups.find((g) => g.name === activeRule) ?? null;
  const soraniNeedLogin = activeRule.toLowerCase() === "sorani" && playErr.includes("登录");

  return (
    <div className="pdt-ol">
      <div className="pdt-ol-head">
        <div className="pdt-section-head pdt-ol-title">
          <span className="pdt-section-label">在线资源</span>
          <span className="pdt-section-hint">
            {searching
              ? okGroups.length > 0
                ? `已命中 ${okGroups.length} 个源 (${searchProgress?.done ?? 0}/${searchProgress?.total ?? enabledNames.length})`
                : `已搜 ${searchProgress?.done ?? 0}/${searchProgress?.total ?? enabledNames.length}`
              : groups
                ? `${okGroups.length} 个可用源`
                : `${enabledNames.length} 个已启用`}
          </span>
        </div>

        <form
          className="pdt-ol-search"
          onSubmit={(e) => {
            e.preventDefault();
            void doSearch(kw);
          }}
        >
          <IcoSearch size={14} strokeWidth={2.2} className="pdt-ol-search-ico" aria-hidden="true" />
          <input
            type="text"
            className="pdt-ol-input"
            value={kw}
            onChange={(e) => setKw(e.target.value)}
            placeholder="输入片名搜索"
            aria-label="搜索在线资源"
          />
          <button type="submit" className="pdt-ol-submit" disabled={searching || !kw.trim()}>
            {searching ? "搜索中" : "搜索"}
          </button>
          <button
            type="button"
            className="pdt-ol-icon-btn"
            onClick={() => setMgrOpen(true)}
            title="筛选在线源"
            aria-label="筛选在线源"
          >
            <IcoFilter size={15} strokeWidth={2.1} aria-hidden="true" />
          </button>
          {onOpenSettings && (
            <button
              type="button"
              className="pdt-ol-icon-btn"
              onClick={onOpenSettings}
              title="在线源引擎设置"
              aria-label="在线源引擎设置"
            >
              <IcoSettings size={15} strokeWidth={2.1} aria-hidden="true" />
            </button>
          )}
        </form>
      </div>

      {searching && okGroups.length === 0 && (
        <div className="pdt-ol-skeleton" aria-hidden="true">
          <span className="pdt-ol-sk-pill" />
          <span className="pdt-ol-sk-pill" />
          <span className="pdt-ol-sk-pill" />
          <span className="pdt-ol-sk-pill wide" />
        </div>
      )}

      {!searching && searchErr && <div className="pdt-ol-alert err">{searchErr}</div>}

      {groups && (okGroups.length > 0 || !searching) && (
        <div className="pdt-ol-sources" role="tablist" aria-label="选择来源">
          {okGroups.map((g) => {
            const on = g.name === activeRule;
            const isSorani = g.name.toLowerCase() === "sorani";
            return (
              <button
                key={g.name}
                type="button"
                role="tab"
                aria-selected={on}
                className={`pdt-season-pill pdt-ol-src-pill${on ? " active" : ""}`}
                onClick={() => {
                  if (g.name === activeRule) return;
                  setActiveRule(g.name);
                  void openChapters(g.name, g.items[0]);
                }}
              >
                <span>{srcLabel(g.name)}</span>
                <span className="pdt-ol-count">{g.items.length}</span>
                {isSorani && soraniLoggedIn === false && <span className="pdt-ol-tag">需登录</span>}
              </button>
            );
          })}
          {otherGroups.length > 0 && (
            <button
              type="button"
              className={`pdt-season-pill pdt-ol-src-more${showOther ? " on" : ""}`}
              onClick={() => setShowOther((v) => !v)}
            >
              未命中 / 异常 {otherGroups.length}
            </button>
          )}
        </div>
      )}

      {showOther && otherGroups.length > 0 && (
        <div className="pdt-ol-others">
          {otherGroups.map((g) => (
            <div key={g.name} className="pdt-ol-other-item" title={g.error || undefined}>
              <span className={`pdt-ol-dot ${g.status}`} />
              <span className="pdt-ol-other-name">{srcLabel(g.name)}</span>
              <span className="pdt-ol-other-st">
                {g.status === "captcha" ? "需验证" : g.status === "empty" ? "无结果" : "异常"}
              </span>
            </div>
          ))}
        </div>
      )}

      {activeGroup && activeGroup.items.length > 1 && (
        <div className="pdt-ol-matches" role="list" aria-label="匹配条目">
          {activeGroup.items.map((it) => {
            const on = activeItem?.url === it.url;
            return (
              <button
                key={it.url}
                type="button"
                role="listitem"
                className={`pdt-ol-match${on ? " active" : ""}`}
                onClick={() => void openChapters(activeRule, it)}
                title={it.name}
              >
                {it.name}
              </button>
            );
          })}
        </div>
      )}

      {activeGroup && activeItem && (
        <div className="pdt-ol-stage">
          {roads.length > 1 && (
            <div className="pdt-season-pills pdt-ol-roads">
              {roads.map((rd, idx) => (
                <button
                  key={`${rd.name}-${idx}`}
                  type="button"
                  className={`pdt-season-pill${idx === roadIdx ? " active" : ""}`}
                  onClick={() => setRoadIdx(idx)}
                >
                  {rd.name || `线路 ${idx + 1}`}
                </button>
              ))}
            </div>
          )}

          {activeRule.toLowerCase() === "sorani" && soraniLoggedIn === false && !playErr && (
            <div className="pdt-ol-alert auth">
              <span>青空源播放需登录账号</span>
              <button
                type="button"
                className="pdt-ol-cta"
                onClick={() => setSoraniAuthOpen(true)}
              >
                登录 / 注册
              </button>
            </div>
          )}

          {statusNote && !playErr && <div className="pdt-ol-status">{statusNote}</div>}

          {playErr && (
            <div className="pdt-ol-alert err">
              <span>{playErr}</span>
              {soraniNeedLogin && (
                <button
                  type="button"
                  className="pdt-ol-cta"
                  onClick={() => setSoraniAuthOpen(true)}
                >
                  登录 / 注册青空
                </button>
              )}
            </div>
          )}

          {chaptersBusy && (
            <div className="pdt-ol-ep-grid" aria-hidden="true">
              {Array.from({ length: 12 }).map((_, i) => (
                <div key={i} className="pdt-ol-ep-sk" />
              ))}
            </div>
          )}

          {!chaptersBusy && chaptersErr && <div className="pdt-ol-alert err">{chaptersErr}</div>}

          {!chaptersBusy && currentEps.length > 0 && (
            <div className="pdt-ol-ep-grid">
              {currentEps.map((ep) => {
                const isResolving = resolvingEp === ep.url;
                const isPlaying = playingEp === ep.url;
                return (
                  <button
                    key={ep.url}
                    type="button"
                    className={`pdt-ol-ep${isPlaying ? " active" : ""}${isResolving ? " busy" : ""}`}
                    disabled={!!resolvingEp}
                    onClick={() => void playEp(ep)}
                    title={ep.name}
                  >
                    <span>{isResolving ? "解析中" : ep.name}</span>
                  </button>
                );
              })}
            </div>
          )}
        </div>
      )}

      {!searching && groups && okGroups.length === 0 && !searchErr && (
        <div className="pdt-ol-empty">暂无可用来源，可调整关键词或筛选启用源</div>
      )}

      {mgrOpen &&
        createPortal(
          <div className="pdt-ol-mask" onClick={() => setMgrOpen(false)}>
            <div className="pdt-ol-modal" onClick={(e) => e.stopPropagation()}>
              <div className="pdt-ol-modal-hd">
                <div>
                  <h3>在线源筛选</h3>
                  <span>
                    已启用 {enabledNames.length} / {viewSrcs.length}
                  </span>
                </div>
                <div className="pdt-ol-modal-acts">
                  <button
                    type="button"
                    className="pdt-ol-mini-btn"
                    disabled={viewSrcs.length === 0 || enabledNames.length === viewSrcs.length}
                    onClick={enableAllSources}
                  >
                    一键全部打开
                  </button>
                  <button
                    type="button"
                    className="pdt-ol-mini-btn"
                    disabled={viewSrcs.length === 0 || enabledNames.length === 0}
                    onClick={disableAllSources}
                  >
                    全部关闭
                  </button>
                  <button
                    type="button"
                    className="pdt-ol-icon-btn"
                    onClick={() => setMgrOpen(false)}
                    aria-label="关闭"
                  >
                    <IcoClose size={15} strokeWidth={2.2} />
                  </button>
                </div>
              </div>
              <div className="pdt-ol-modal-list">
                {viewSrcs.map((r) => {
                  const on = isEnabled(r.name);
                  const isMac = (r.kind ?? "kazumi") === "maccms";
                  return (
                    <button
                      key={r.name}
                      type="button"
                      className={`pdt-ol-modal-row${on ? " on" : ""}`}
                      onClick={() => toggleSource(r)}
                    >
                      <span className={`pdt-ol-chk${on ? " on" : ""}`}>
                        {on && <IcoCheck size={12} strokeWidth={2.8} />}
                      </span>
                      <span className="pdt-ol-modal-name">{srcLabel(r.name)}</span>
                      <span className="pdt-ol-modal-kind">{isMac ? "采集源" : "番剧规则"}</span>
                    </button>
                  );
                })}
              </div>
            </div>
          </div>,
          document.body,
        )}

      {soraniAuthOpen && (
        <SoraniAuthModal
          onDone={() => {
            setSoraniAuthOpen(false);
            setSoraniLoggedIn(true);
            setPlayErr("");
            const ep = pendingSoraniEp.current;
            pendingSoraniEp.current = null;
            if (ep) void playEp(ep);
          }}
          onClose={() => setSoraniAuthOpen(false)}
        />
      )}
    </div>
  );
}
