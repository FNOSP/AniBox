/* Polaris 新版详情页专属「在线资源」面板（暗色玻璃影院语言）。
 *
 * 与旧版 WebrsPanel 完全分离：
 *   · 视觉严格沿用 Polaris 深色口径（白 8% 玻璃底 / 白 14% 描边 / 高对比白字 /
 *     选中态白 95% 底 + #000 黑字），避免浅色主题 token 落在深色控制台上失真；
 *   · 复用后端 webrs_* 命令、SoraniAuthModal 与同一套源勾选 localStorage 键，
 *     与「设置 → 源 → 点播源」实时联动；
 *   · 默认把青空（sorani）排在首位；单条匹配自动展开选集；无结果/异常源默认折叠。 */
import "../../../styles/28-webrs.css";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import {
  Check as IcoCheck,
  Search as IcoSearch,
  SlidersHorizontal as IcoFilter,
  X as IcoClose,
} from "@/components/icons";
import {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  type WebrsGroup,
  type WebrsRoad,
  type WebrsRuleInfo,
  type WebrsSearchItem,
} from "../../webrs/WebrsPanel";
import { SoraniAuthModal } from "../../webrs/SoraniAuthModal";

type SniffStatus = {
  rule: string;
  url: string;
  status: "loading" | "hooked" | "hit" | "timeout" | "failed";
  message: string;
};

function readEnabledKey(key: string): string[] | null {
  try {
    const raw = localStorage.getItem(key);
    if (raw == null) return null;
    const v = JSON.parse(raw);
    return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
  } catch {
    return null;
  }
}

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
}: {
  title: string;
  kind?: "kazumi" | "maccms";
  poster?: string;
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
  const sniffTask = useRef<{ rule: string; url: string } | null>(null);
  const lastSniffUrl = useRef<Record<string, string>>({});
  const autoSearchedRef = useRef("");
  const activeSearchIdRef = useRef("");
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
      return list == null || list.includes(name);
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
      setSrcs(r);
      return r;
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
    };
  }, [refreshRules, refreshSoraniAcct]);

  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<SniffStatus>("webrs-sniff-status", (ev) => {
      const p = ev.payload;
      if (!p || !sniffTask.current) return;
      if (p.rule !== sniffTask.current.rule) return;
      if (p.url) lastSniffUrl.current[p.rule] = p.url;
      if (p.message) setStatusNote(p.message);
    })
      .then((fn) => {
        if (alive) un = fn;
        else fn();
      })
      .catch(() => {});
    return () => {
      alive = false;
      if (un) un();
    };
  }, []);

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
        if (!isAuto) setChaptersErr(String(e));
      } finally {
        setChaptersBusy(false);
      }
      // 自动展开首个命中源若失败或无有效选集，顺延尝试下一个尚未试过的已命中源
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

  // 订阅流式搜索推送：先搜出来的源立刻增量展示，收到首个命中源立即自动展开选集
  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<{ searchId: string; group: WebrsGroup; done: number; total: number }>(
      "webrs-search-chunk",
      (ev) => {
        if (!alive) return;
        const p = ev.payload;
        if (!p || p.searchId !== activeSearchIdRef.current || !p.group) return;
        setSearchProgress({ done: p.done, total: p.total });
        setGroups((prev) => {
          const base = prev ?? [];
          const next = sortGroups([...base.filter((x) => x.name !== p.group.name), p.group]);
          groupsRef.current = next;
          return next;
        });
        if (
          p.group.status === "ok" &&
          p.group.items.length > 0 &&
          !autoExpandedRef.current &&
          !userPickedRef.current
        ) {
          autoExpandedRef.current = true;
          void openChapters(p.group.name, p.group.items[0], true);
        }
      },
    )
      .then((fn) => {
        if (alive) un = fn;
        else fn();
      })
      .catch(() => {});
    return () => {
      alive = false;
      if (un) un();
    };
  }, [openChapters]);

  const doSearch = useCallback(
    async (rawKw: string) => {
      const key = rawKw.trim();
      if (!key) return;
      const picked = viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name);
      if (picked.length === 0) {
        setSearchErr("未启用任何源，请点击右侧筛选按钮勾选");
        return;
      }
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
        const res = await invoke<WebrsGroup[]>("webrs_search_multi", {
          keyword: key,
          rules: picked,
          searchId: sid,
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
        if (activeSearchIdRef.current !== sid) return;
        setSearchErr(String(e));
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

  const playEp = useCallback(
    async (ep: WebrsSearchItem) => {
      if (!activeRule || !activeItem || resolvingEp) return;
      sniffTask.current = { rule: activeRule, url: ep.url };
      setResolvingEp(ep.url);
      setPlayErr("");
      setStatusNote(
        activeRule.toLowerCase() === "sorani"
          ? "正在获取青空播放直链"
          : "正在解析视频直链",
      );
      try {
        const r = await invoke<{ url: string; referer: string; ua: string; via: string }>(
          "webrs_resolve",
          { ruleName: activeRule, url: ep.url },
        );
        sniffTask.current = null;
        setStatusNote("正在打开播放器");
        await invoke("webrs_play", {
          url: r.url,
          referer: r.referer,
          ua: r.ua,
          title: activeItem.name,
          episode: ep.name,
          ruleName: activeRule,
          episodeUrl: ep.url,
          poster: poster || undefined,
        });
        setPlayingEp(ep.url);
        setStatusNote(`已起播 ${ep.name}`);
      } catch (e) {
        const msg = String(e);
        if (activeRule.toLowerCase() === "sorani" && msg.includes("登录")) {
          pendingSoraniEp.current = ep;
        }
        setPlayErr(msg);
        setStatusNote("");
      } finally {
        sniffTask.current = null;
        setResolvingEp(null);
      }
    },
    [activeRule, activeItem, resolvingEp, poster],
  );

  const openVerify = async (rule: string) => {
    const url = lastSniffUrl.current[rule] || "";
    try {
      await invoke("webrs_captcha_visible", { ruleName: rule, url });
      setStatusNote(`已打开 ${srcLabel(rule)} 验证窗口，完成后自动重试`);
    } catch (e) {
      setPlayErr(String(e));
    }
  };

  const toggleSource = (r: WebrsRuleInfo) => {
    const isMac = (r.kind ?? "kazumi") === "maccms";
    const pool = viewSrcs.filter((x) => ((x.kind ?? "kazumi") === "maccms") === isMac);
    const cur = (isMac ? enMac : enKaz) ?? pool.map((x) => x.name);
    const next = cur.includes(r.name) ? cur.filter((x) => x !== r.name) : [...cur, r.name];
    if (isMac) setEnMac(next);
    else setEnKaz(next);
    localStorage.setItem(isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY, JSON.stringify(next));
    window.dispatchEvent(new Event("anibox:webrs-changed"));
  };

  const setAll = (on: boolean) => {
    const kaz = viewSrcs.filter((x) => (x.kind ?? "kazumi") !== "maccms").map((x) => x.name);
    const mac = viewSrcs.filter((x) => (x.kind ?? "kazumi") === "maccms").map((x) => x.name);
    if (kaz.length > 0) {
      const next = on ? kaz : [];
      setEnKaz(next);
      localStorage.setItem(WEBRS_ENABLED_KEY, JSON.stringify(next));
    }
    if (mac.length > 0) {
      const next = on ? mac : [];
      setEnMac(next);
      localStorage.setItem(WEBRS_MACCMS_KEY, JSON.stringify(next));
    }
    window.dispatchEvent(new Event("anibox:webrs-changed"));
  };

  const okGroups = (groups ?? []).filter((g) => g.status === "ok" && g.items.length > 0);
  const otherGroups = (groups ?? []).filter((g) => !(g.status === "ok" && g.items.length > 0));
  const activeGroup = okGroups.find((g) => g.name === activeRule) ?? null;
  const currentEps = roads[roadIdx]?.episodes ?? [];
  const soraniNeedLogin =
    activeRule.toLowerCase() === "sorani" && playErr.includes("登录");

  return (
    <div className="pdt-ol">
      {/* 头部：区块标题 + 搜索栏 + 源管理 */}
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
            title="管理在线源"
            aria-label="管理在线源"
          >
            <IcoFilter size={15} strokeWidth={2.1} aria-hidden="true" />
          </button>
        </form>
      </div>

      {/* 源切换胶囊栏（青空置顶；先搜出来的立刻显示，未命中任何源时才展示骨架） */}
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
                {isSorani && soraniLoggedIn === false && (
                  <span className="pdt-ol-tag">需登录</span>
                )}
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

      {/* 折叠的未命中/异常源明细 */}
      {showOther && otherGroups.length > 0 && (
        <div className="pdt-ol-others">
          {otherGroups.map((g) => (
            <div key={g.name} className="pdt-ol-other-item" title={g.error || undefined}>
              <span className={`pdt-ol-dot ${g.status}`} />
              <span className="pdt-ol-other-name">{srcLabel(g.name)}</span>
              <span className="pdt-ol-other-st">
                {g.status === "captcha" ? "需验证" : g.status === "empty" ? "无结果" : "异常"}
              </span>
              {g.status === "captcha" && (
                <button
                  type="button"
                  className="pdt-ol-mini-btn"
                  onClick={() => void openVerify(g.name)}
                >
                  去验证
                </button>
              )}
            </div>
          ))}
        </div>
      )}

      {/* 匹配条目切换（同一源返回多部作品时显示） */}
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

      {/* 选集与线路区域 */}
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
              {soraniNeedLogin ? (
                <button
                  type="button"
                  className="pdt-ol-cta"
                  onClick={() => setSoraniAuthOpen(true)}
                >
                  登录 / 注册青空
                </button>
              ) : (
                <button
                  type="button"
                  className="pdt-ol-mini-btn"
                  onClick={() => void openVerify(activeRule)}
                >
                  打开网页验证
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

      {/* 暗色玻璃源管理浮层 */}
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
                  <button type="button" className="pdt-ol-mini-btn" onClick={() => setAll(true)}>
                    全选
                  </button>
                  <button type="button" className="pdt-ol-mini-btn" onClick={() => setAll(false)}>
                    全不选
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

      {/* 青空登录/注册弹窗 */}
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
