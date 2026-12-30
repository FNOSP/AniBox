/* 经典版式详情页右侧「在线资源」搜索与选集播放面板（Web 端与桌面端对齐）。 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { Check, CheckCircle2, CircleMinus, Settings, X } from "@/components/icons";
import { invoke } from "../../platform";
import {
  launchWebrsPlayer,
  webrsSearchStream,
  type WebrsResolveResponse,
} from "../../lib/webrsStream";
import { PlayGlyph } from "../common/PlayGlyph";
import { SoraniAuthModal } from "./SoraniAuthModal";
import {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  agoOf,
  isWebrsSourceEnabled,
  loadEnabled,
  readEnabledKey,
  writeEnabledKey,
  type MaccmsCatItem,
  type WebrsCatalogItem,
  type WebrsGroup,
  type WebrsRoad,
  type WebrsRuleInfo,
  type WebrsSearchItem,
  type WebrsUpdateItem,
} from "./webrsTypes";

export {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  loadEnabled,
  type MaccmsCatItem,
  type WebrsCatalogItem,
  type WebrsGroup,
  type WebrsRoad,
  type WebrsRuleInfo,
  type WebrsSearchItem,
  type WebrsUpdateItem,
};

function sortGroups(list: WebrsGroup[]): WebrsGroup[] {
  return [...list].sort((a, b) => {
    const rank = (g: WebrsGroup) => {
      const isSorani = g.name.toLowerCase() === "sorani";
      if (isSorani && g.status === "ok") return 0;
      if (g.status === "ok") return 1;
      if (isSorani) return 2;
      if (g.status === "empty") return 3;
      return 4;
    };
    const d = rank(a) - rank(b);
    return d !== 0 ? d : a.name.localeCompare(b.name);
  });
}

export function WebrsPanel({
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
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [sel, setSel] = useState<{ rule: string; item: WebrsSearchItem } | null>(null);
  const [roads, setRoads] = useState<WebrsRoad[]>([]);
  const [roadIdx, setRoadIdx] = useState(0);
  const [subBusy, setSubBusy] = useState("");
  const [resolving, setResolving] = useState(false);
  const [mgrOpen, setMgrOpen] = useState(false);
  const [soraniAuthOpen, setSoraniAuthOpen] = useState(false);
  const [recent, setRecent] = useState<
    { title: string; episode: string; sourceName: string; playedAt?: number }[]
  >([]);

  const pendingSoraniEp = useRef<WebrsSearchItem | null>(null);
  const abortRef = useRef<AbortController | null>(null);
  const autoSearchedRef = useRef("");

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

  const refreshRules = useCallback(async () => {
    try {
      const r = await invoke<WebrsRuleInfo[]>("webrs_rules");
      setSrcs(Array.isArray(r) ? r : []);
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    }
  }, []);

  const loadRecent = useCallback(async () => {
    try {
      const r = await invoke<{
        items?: {
          title?: string;
          episode?: string;
          playedAt?: number;
          source?: string;
          sourceName?: string;
        }[];
      }>("get_watch_history");
      const list = (Array.isArray(r?.items) ? r.items : [])
        .filter((x) => x && x.source === "webrs" && String(x.title ?? "").trim() === title.trim())
        .slice(0, 4);
      setRecent(
        list.map((x) => ({
          title: String(x.title),
          episode: String(x.episode ?? ""),
          sourceName: String(x.sourceName ?? ""),
          playedAt: x.playedAt,
        })),
      );
    } catch {
      /* ignore */
    }
  }, [title]);

  useEffect(() => {
    setKw(title);
  }, [title]);

  useEffect(() => {
    void refreshRules();
    void loadRecent();
    const onWebrs = () => {
      setEnKaz(readEnabledKey(WEBRS_ENABLED_KEY));
      setEnMac(readEnabledKey(WEBRS_MACCMS_KEY));
      void refreshRules();
    };
    window.addEventListener("anibox:webrs-changed", onWebrs);
    return () => {
      window.removeEventListener("anibox:webrs-changed", onWebrs);
      abortRef.current?.abort();
    };
  }, [refreshRules, loadRecent]);

  const doSearch = useCallback(
    async (rawKw: string) => {
      const key = rawKw.trim();
      if (!key) return;
      const picked = viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name);
      if (picked.length === 0) {
        setErr("未启用任何源，请先勾选启用");
        return;
      }
      abortRef.current?.abort();
      const ctrl = new AbortController();
      abortRef.current = ctrl;
      setBusy(true);
      setErr("");
      setSel(null);
      setRoads([]);
      setGroups([]);
      try {
        const res = await webrsSearchStream({
          keyword: key,
          rules: picked,
          signal: ctrl.signal,
          onChunk: ({ group }) => {
            if (ctrl.signal.aborted) return;
            setGroups((prev) => sortGroups([...(prev ?? []).filter((x) => x.name !== group.name), group]));
          },
        });
        if (!ctrl.signal.aborted) setGroups(sortGroups(res));
      } catch (e) {
        if (!ctrl.signal.aborted) setErr(e instanceof Error ? e.message : String(e));
      } finally {
        if (!ctrl.signal.aborted) setBusy(false);
      }
    },
    [viewSrcs, isEnabled],
  );

  useEffect(() => {
    const key = title.trim();
    if (!key || viewSrcs.length === 0 || autoSearchedRef.current === `${kind ?? "all"}:${key}`) return;
    autoSearchedRef.current = `${kind ?? "all"}:${key}`;
    void doSearch(key);
  }, [title, kind, viewSrcs.length, doSearch]);

  const openItem = async (rule: string, item: WebrsSearchItem) => {
    setSel({ rule, item });
    setRoads([]);
    setRoadIdx(0);
    setErr("");
    setSubBusy("加载选集中…");
    try {
      const r = await invoke<{ roads?: WebrsRoad[] }>("webrs_chapters", {
        ruleName: rule,
        url: item.url,
      });
      setRoads(Array.isArray(r?.roads) ? r.roads : []);
      setSubBusy("");
    } catch (e) {
      setSubBusy("");
      setErr(e instanceof Error ? e.message : String(e));
    }
  };

  const playEp = async (ep: WebrsSearchItem) => {
    if (!sel || resolving) return;
    setResolving(true);
    setErr("");
    setSubBusy(sel.rule.toLowerCase() === "sorani" ? "正在获取青空播放直链…" : "正在解析视频直链…");
    try {
      const r = await invoke<WebrsResolveResponse>("webrs_resolve", {
        ruleName: sel.rule,
        url: ep.url,
      });
      launchWebrsPlayer({
        seriesTitle: sel.item.name || title,
        ruleName: sel.rule,
        episode: ep,
        resolved: r,
        roadEpisodes: roads[roadIdx]?.episodes ?? [ep],
        poster,
      });
      setSubBusy("");
      void loadRecent();
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      if (sel.rule.toLowerCase() === "sorani" && msg.includes("登录")) {
        pendingSoraniEp.current = ep;
      }
      setErr(msg);
      setSubBusy("");
    } finally {
      setResolving(false);
    }
  };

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

  const enabledCount = useMemo(
    () => viewSrcs.filter((r) => isEnabled(r.name)).length,
    [viewSrcs, isEnabled],
  );

  const okGroups = (groups ?? []).filter((g) => g.status === "ok" && g.items.length > 0);
  const currentEps = roads[roadIdx]?.episodes ?? [];
  const soraniNeedLogin = sel?.rule.toLowerCase() === "sorani" && err.includes("登录");

  return (
    <div className="webrs">
      <div className="webrs-bar">
        <input
          value={kw}
          onChange={(e) => setKw(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") void doSearch(kw);
          }}
          placeholder="搜索在线资源"
        />
        <button
          type="button"
          className="webrs-go"
          disabled={busy || !kw.trim()}
          onClick={() => void doSearch(kw)}
        >
          {busy ? "搜索中…" : "搜索"}
        </button>
        <button
          type="button"
          className="webrs-gear"
          title="筛选在线源"
          aria-label="筛选在线源"
          onClick={() => (onOpenSettings ? onOpenSettings() : setMgrOpen(true))}
        >
          <Settings size={15} strokeWidth={2} />
        </button>
      </div>

      {recent.length > 0 && !sel && (
        <div className="webrs-recent">
          {recent.map((r, i) => (
            <span key={`${r.sourceName}-${r.episode}-${i}`} className="webrs-recent-chip">
              {r.sourceName} {r.episode} {agoOf(r.playedAt)}
            </span>
          ))}
        </div>
      )}

      {err && (
        <div className="webrs-err">
          <span>{err}</span>
          {soraniNeedLogin && (
            <button
              type="button"
              className="webrs-go"
              style={{ marginLeft: 8 }}
              onClick={() => setSoraniAuthOpen(true)}
            >
              登录 / 注册青空
            </button>
          )}
        </div>
      )}

      {sel ? (
        <div className="webrs-sub">
          <div className="webrs-sub-hd">
            <button
              type="button"
              className="webrs-back"
              onClick={() => {
                setSel(null);
                setRoads([]);
                setErr("");
              }}
            >
              ‹ 返回结果
            </button>
            <span className="webrs-sub-title" title={sel.item.name}>
              {sel.rule.toLowerCase() === "sorani" ? "青空" : sel.rule} / {sel.item.name}
            </span>
          </div>

          {roads.length > 1 && (
            <div className="webrs-roads">
              {roads.map((rd, idx) => (
                <button
                  key={`${rd.name}-${idx}`}
                  type="button"
                  className={`webrs-road${idx === roadIdx ? " on" : ""}`}
                  onClick={() => setRoadIdx(idx)}
                >
                  {rd.name || `线路 ${idx + 1}`}
                </button>
              ))}
            </div>
          )}

          {subBusy && <div className="webrs-hint">{subBusy}</div>}

          {!subBusy && currentEps.length > 0 && (
            <div className="webrs-eps">
              {currentEps.map((ep) => (
                <button
                  key={ep.url}
                  type="button"
                  className="webrs-ep"
                  disabled={resolving}
                  onClick={() => void playEp(ep)}
                  title={ep.name}
                >
                  <PlayGlyph size={11} />
                  <span>{ep.name}</span>
                </button>
              ))}
            </div>
          )}
        </div>
      ) : (
        <div className="webrs-groups">
          {busy && okGroups.length === 0 && <div className="webrs-hint">正在搜索已启用的在线源…</div>}
          {!busy && groups && okGroups.length === 0 && !err && (
            <div className="webrs-hint">未在已启用的在线源中搜到结果，可更换关键词或前往「在线源引擎」管理源</div>
          )}
          {okGroups.map((g) => (
            <div key={g.name} className="webrs-grp">
              <div className="webrs-grp-hd">
                <CheckCircle2 size={14} />
                <span>{g.name.toLowerCase() === "sorani" ? "青空" : g.name}</span>
                <span className="webrs-grp-cnt">{g.items.length}</span>
              </div>
              <div className="webrs-grp-items">
                {g.items.map((it) => (
                  <button
                    key={it.url}
                    type="button"
                    className="webrs-item"
                    onClick={() => void openItem(g.name, it)}
                    title={it.name}
                  >
                    <span>{it.name}</span>
                  </button>
                ))}
              </div>
            </div>
          ))}
          {!busy && groups && groups.length > okGroups.length && (
            <div className="webrs-hint">
              <CircleMinus size={13} style={{ verticalAlign: -2, marginRight: 4 }} />
              另有 {groups.length - okGroups.length} 个源无结果或暂不可用
            </div>
          )}
        </div>
      )}

      {mgrOpen &&
        createPortal(
          <div className="pdt-ol-mask" onClick={() => setMgrOpen(false)}>
            <div className="pdt-ol-modal" onClick={(e) => e.stopPropagation()}>
              <div className="pdt-ol-modal-hd">
                <div>
                  <h3>在线源筛选</h3>
                  <span>
                    已启用 {enabledCount} / {viewSrcs.length}
                  </span>
                </div>
                <div className="pdt-ol-modal-acts">
                  <button
                    type="button"
                    className="pdt-ol-mini-btn"
                    disabled={viewSrcs.length === 0 || enabledCount === viewSrcs.length}
                    onClick={enableAllSources}
                  >
                    一键全部打开
                  </button>
                  <button
                    type="button"
                    className="pdt-ol-mini-btn"
                    disabled={viewSrcs.length === 0 || enabledCount === 0}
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
                    <X size={15} />
                  </button>
                </div>
              </div>
              <div className="pdt-ol-modal-list">
                {viewSrcs.map((r) => {
                  const on = isEnabled(r.name);
                  return (
                    <button
                      key={r.name}
                      type="button"
                      className={`pdt-ol-modal-row${on ? " on" : ""}`}
                      onClick={() => toggleSource(r)}
                    >
                      <span className={`pdt-ol-chk${on ? " on" : ""}`}>
                        {on && <Check size={12} strokeWidth={2.8} />}
                      </span>
                      <span className="pdt-ol-modal-name">{r.name}</span>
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
            setErr("");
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
