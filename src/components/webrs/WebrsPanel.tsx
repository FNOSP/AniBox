/* 在线资源搜索与选集播放主面板（分层拆解后保留核心检索、选集二级视图与 Tauri 嗅探/验证通道；
   源管理弹窗与图片验证码弹窗分别拆至 WebrsSourceManagerModal / WebrsCaptchaModal 按需挂载）。 */import "../../styles/28-webrs.css";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { ReactNode } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { CheckCircle2, CircleMinus, Lock, Settings, X } from "@/components/icons";
import { useDelayedUnmount } from "../../hooks/useDelayedUnmount";
import { PlayGlyph } from "../common/PlayGlyph";
import { SoraniAuthModal } from "./SoraniAuthModal";
import { ManualVerifyButton, WebrsCaptchaModal } from "./WebrsCaptchaModal";
import { WebrsSourceManagerModal } from "./WebrsSourceManagerModal";
import {
  WEBRS_ENABLED_KEY,
  WEBRS_MACCMS_KEY,
  agoOf,
  loadEnabled,
  readEnabledKey,
  type MaccmsCatItem,
  type SniffStatus,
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

/** [lc-1754] kind：按条目来源分源——有 BGM 编号（番剧）挂 kazumi 规则源，
 *  无编号（TMDB 剧集/电影）挂 maccms 采集源；undefined = 不过滤（全源，兼容旧调用）。 */
export function WebrsPanel({
  title,
  kind,
  poster,
}: {
  title: string;
  kind?: "kazumi" | "maccms";
  /** [lc-1769] 详情页竖版海报（代理 URL）——随播放写入观影记录，在线源条目不再缺封面 */
  poster?: string;
}) {
  const mountedRef = useRef(true);
  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const [groups, setGroups] = useState<WebrsGroup[] | null>(null);
  const [kw, setKw] = useState(title);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [srcHint, setSrcHint] = useState("");
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [soraniAuthOpen, setSoraniAuthOpen] = useState(false);
  const pendingSoraniEp = useRef<WebrsSearchItem | null>(null);

  // 源列表与按类型分家存储的勾选态
  const [srcs, setSrcs] = useState<WebrsRuleInfo[]>([]);
  const viewSrcs = useMemo(
    () => (kind ? srcs.filter((s) => (s.kind ?? "kazumi") === kind) : srcs),
    [srcs, kind],
  );
  const [enKaz, setEnKaz] = useState<string[] | null>(null);
  const [enMac, setEnMac] = useState<string[] | null>(null);
  const [settingsOpen, setSettingsOpen] = useState(false);

  // 最近在线观看记录（仅当前作品）
  const [recent, setRecent] = useState<
    { title: string; episode: string; sourceName: string; playedAt?: number }[]
  >([]);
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
      if (!mountedRef.current) return;
      const list = (Array.isArray(r?.items) ? r.items : [])
        .filter(
          (x) =>
            x && x.source === "webrs" && String(x.title ?? "").trim() === title.trim(),
        )
        .slice(0, 5);
      setRecent(
        list.map((x) => ({
          title: String(x.title),
          episode: String(x.episode ?? ""),
          sourceName: String(x.sourceName ?? ""),
          playedAt: x.playedAt,
        })),
      );
    } catch {
      /* 记录是锦上添花，失败静默 */
    }
  }, [title]);

  // 二级视图：选集
  const [sel, setSel] = useState<{ rule: string; item: WebrsSearchItem } | null>(null);
  const [roads, setRoads] = useState<WebrsRoad[]>([]);
  const [roadIdx, setRoadIdx] = useState(0);
  const [subBusy, setSubBusy] = useState("");
  const [subMounted, subClosing] = useDelayedUnmount(!!sel);
  const chaptersReqIdRef = useRef(0);

  // 反爬验证与嗅探解析状态
  const [captcha, setCaptcha] = useState<{ rule: string; image: string } | null>(null);
  const [captchaMsg, setCaptchaMsg] = useState<{
    rule: string;
    status: "loading" | "verified" | "failed";
    error: string;
  } | null>(null);
  const [code, setCode] = useState("");
  const captchaAttempts = useRef<Record<string, number>>({});
  const captchaBusyRef = useRef(false);

  const sniffTask = useRef<{ rule: string; url: string } | null>(null);
  const lastSniffUrl = useRef<Record<string, string>>({});
  const [resolving, setResolving] = useState(false);
  const [manualVerify, setManualVerify] = useState<{ rule: string } | null>(null);
  const lastPlayAt = useRef(0);
  const activeSearchIdRef = useRef("");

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

  const writeEnabled = useCallback((isMac: boolean, next: string[] | null) => {
    if (isMac) setEnMac(next);
    else setEnKaz(next);
    if (next != null) {
      localStorage.setItem(
        isMac ? WEBRS_MACCMS_KEY : WEBRS_ENABLED_KEY,
        JSON.stringify(next),
      );
    }
  }, []);

  const enabledNames = useMemo(
    () => viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name),
    [viewSrcs, isEnabled],
  );

  const refreshRules = useCallback(async () => {
    try {
      const r = await invoke<WebrsRuleInfo[]>("webrs_rules");
      if (mountedRef.current) setSrcs(r);
      return r;
    } catch (e) {
      if (mountedRef.current) setErr(String(e));
      return [];
    }
  }, []);

  const startCaptcha = useCallback(async (rule: string, keyword: string) => {
    if (captchaBusyRef.current) return;
    captchaBusyRef.current = true;
    setCaptcha(null);
    setCode("");
    setCaptchaMsg({ rule, status: "loading", error: "" });
    try {
      await invoke("webrs_captcha_start", { ruleName: rule, keyword });
    } catch (e) {
      captchaBusyRef.current = false;
      if (mountedRef.current) setCaptchaMsg({ rule, status: "failed", error: String(e) });
    }
  }, []);

  const submitCaptcha = useCallback(async () => {
    if (!captcha) return;
    const c = code.trim();
    if (!c) return;
    try {
      await invoke("webrs_captcha_submit", { ruleName: captcha.rule, code: c });
      if (!mountedRef.current) return;
      setCode("");
      setCaptcha(null);
      setCaptchaMsg({ rule: captcha.rule, status: "loading", error: "" });
    } catch (e) {
      if (mountedRef.current) setCaptchaMsg({ rule: captcha.rule, status: "failed", error: String(e) });
    }
  }, [captcha, code]);

  const cancelCaptcha = useCallback(async () => {
    captchaBusyRef.current = false;
    setCaptcha(null);
    setCode("");
    setCaptchaMsg(null);
    setManualVerify(null);
    try {
      await invoke("webrs_captcha_cancel");
    } catch {
      /* 忽略：窗口可能已自行销毁 */
    }
  }, []);

  const manualVerifyUrlFor = useCallback(
    (rule: string): string | null => {
      const sniffed = lastSniffUrl.current[rule];
      if (sniffed && /^https?:\/\//i.test(sniffed)) return sniffed;
      if (sel?.rule === rule && /^https?:\/\//i.test(sel.item.url)) return sel.item.url;
      return null;
    },
    [sel],
  );

  const openManualVerify = useCallback(
    async (rule: string) => {
      if (captchaBusyRef.current && manualVerify?.rule === rule) return;
      const url = manualVerifyUrlFor(rule);
      if (!url) return;
      captchaBusyRef.current = true;
      setCaptcha(null);
      setCode("");
      setManualVerify({ rule });
      setCaptchaMsg({ rule, status: "loading", error: "" });
      try {
        await invoke("webrs_captcha_visible", { ruleName: rule, url });
        if (!mountedRef.current) return;
        captchaBusyRef.current = true;
        setManualVerify({ rule });
        setCaptchaMsg({ rule, status: "loading", error: "" });
      } catch (e) {
        captchaBusyRef.current = false;
        if (!mountedRef.current) return;
        setManualVerify(null);
        setCaptchaMsg({ rule, status: "failed", error: String(e) });
      }
    },
    [manualVerify, manualVerifyUrlFor],
  );

  // 搜索流式分片事件
  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<{ searchId: string; group: WebrsGroup }>("webrs-search-chunk", (ev) => {
      if (!alive) return;
      const p = ev.payload;
      if (!p || p.searchId !== activeSearchIdRef.current || !p.group) return;
      setGroups((prev) => {
        const base = prev ?? [];
        const merged = [...base.filter((x) => x.name !== p.group.name), p.group];
        return merged.sort((a, b) => {
          const rank = (g: WebrsGroup) => {
            const isSorani = g.name.toLowerCase() === "sorani";
            if (isSorani && g.status === "ok") return 0;
            if (g.status === "ok") return 1;
            if (isSorani) return 2;
            return 3;
          };
          const d = rank(a) - rank(b);
          return d !== 0 ? d : a.name.localeCompare(b.name);
        });
      });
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

  const doSearch = useCallback(
    async (k: string, overrideRules?: string[]) => {
      const key = k.trim();
      if (!key) return;
      const picked = overrideRules ?? viewSrcs.filter((r) => isEnabled(r.name)).map((r) => r.name);
      if (picked.length === 0) {
        setSrcHint("还没有勾选任何源，点右侧 ⚙ 选择要用的源");
        return;
      }
      const sid = `webrs-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
      activeSearchIdRef.current = sid;
      chaptersReqIdRef.current += 1;
      setSrcHint("");
      setBusy(true);
      setErr("");
      setSel(null);
      setRoads([]);
      setGroups([]);
      setExpanded({});
      try {
        const r = await invoke<WebrsGroup[]>("webrs_search_multi", {
          keyword: key,
          rules: picked,
          searchId: sid,
        });
        if (!mountedRef.current || activeSearchIdRef.current !== sid) return;
        setGroups(r);
        setExpanded({});
        const need = r.filter((g) => g.status === "captcha");
        if (need.length > 0 && !captchaBusyRef.current) {
          const target = need.find((g) => (captchaAttempts.current[g.name] ?? 0) < 2) ?? need[0];
          const n = captchaAttempts.current[target.name] ?? 0;
          if (n < 2) {
            captchaAttempts.current[target.name] = n + 1;
            await startCaptcha(target.name, key);
          } else {
            setSrcHint(`源「${target.name}」需要人机验证（已尝试多次），可点该行「去验证」重试`);
          }
        }
      } catch (e) {
        if (!mountedRef.current || activeSearchIdRef.current !== sid) return;
        setErr(String(e));
        setGroups([]);
      } finally {
        if (mountedRef.current && activeSearchIdRef.current === sid) setBusy(false);
      }
    },
    [viewSrcs, isEnabled, startCaptcha],
  );

  // 反爬验证事件监听
  const doSearchRef = useRef(doSearch);
  doSearchRef.current = doSearch;
  const kwRef = useRef(kw);
  kwRef.current = kw;
  useEffect(() => {
    let alive = true;
    let un1: (() => void) | undefined;
    let un2: (() => void) | undefined;
    listen<{ rule: string; image: string }>("webrs-captcha", (e) => {
      if (!alive) return;
      setCaptcha({ rule: e.payload.rule, image: e.payload.image });
    }).then((u) => {
      if (alive) un1 = u;
      else u();
    });
    listen<{ rule: string; status: string; error: string }>("webrs-captcha-status", (e) => {
      if (!alive) return;
      const p = e.payload;
      if (p.status === "loading") {
        captchaBusyRef.current = true;
        setCaptcha(null);
        setCaptchaMsg({ rule: p.rule, status: "loading", error: "" });
        return;
      }
      if (p.status === "verified") {
        captchaBusyRef.current = false;
        setCaptcha(null);
        setManualVerify(null);
        setCaptchaMsg({ rule: p.rule, status: "verified", error: "" });
        void doSearchRef.current(kwRef.current);
      } else if (p.status === "failed") {
        captchaBusyRef.current = false;
        setCaptcha(null);
        setManualVerify(null);
        setCaptchaMsg({ rule: p.rule, status: "failed", error: p.error });
      } else if (p.status === "cancelled") {
        captchaBusyRef.current = false;
        setCaptcha(null);
        setManualVerify(null);
        setCaptchaMsg(null);
      }
    }).then((u) => {
      if (alive) un2 = u;
      else u();
    });
    return () => {
      alive = false;
      un1?.();
      un2?.();
    };
  }, []);

  // 嗅探进度事件
  useEffect(() => {
    let alive = true;
    let un: (() => void) | undefined;
    listen<SniffStatus>("webrs-sniff-status", (e) => {
      if (!alive) return;
      const p = e.payload;
      if (p.rule && /^https?:\/\//i.test(p.url)) lastSniffUrl.current[p.rule] = p.url;
      const task = sniffTask.current;
      const matched =
        !!task &&
        task.rule === p.rule &&
        (task.url === p.url || p.url.endsWith(task.url) || task.url.endsWith(p.url));
      if (!matched) return;
      switch (p.status) {
        case "loading":
          setSubBusy("正在解析直链…");
          break;
        case "hooked":
          setSubBusy("已挂钩，等待命中…");
          break;
        case "hit":
          sniffTask.current = null;
          break;
        case "timeout":
          setSubBusy("解析超时，可稍后重试");
          break;
        case "failed":
          setSubBusy(p.message || "解析失败");
          break;
      }
    }).then((u) => {
      if (alive) un = u;
      else u();
    });
    return () => {
      alive = false;
      un?.();
    };
  }, []);

  // 播放器 60s 内失败行内回显（mpv + PotPlayer relay）
  useEffect(() => {
    let alive = true;
    const unsubs: (() => void)[] = [];
    const onFail = (errMsg: string | undefined, fallback: string) => {
      if (!alive) return;
      if (Date.now() - lastPlayAt.current > 60_000) return;
      lastPlayAt.current = 0;
      setSubBusy(`播放器报告播放失败：${errMsg || fallback}`);
    };
    listen<{ reason?: string; error?: string }>("mpv-end", (e) => {
      onFail(e.payload?.error || e.payload?.reason, "未知错误");
    }).then((u) => {
      if (alive) unsubs.push(u);
      else u();
    });
    listen<{ url?: string; error?: string }>("potplayer-relay-error", (e) => {
      onFail(e.payload?.error, "PotPlayer 转发失败");
    }).then((u) => {
      if (alive) unsubs.push(u);
      else u();
    });
    return () => {
      alive = false;
      unsubs.forEach((u) => u());
    };
  }, []);

  // 监听设置页「源」标签页的增删/勾选变更
  useEffect(() => {
    const sync = () => {
      setEnKaz(readEnabledKey(WEBRS_ENABLED_KEY));
      setEnMac(readEnabledKey(WEBRS_MACCMS_KEY));
      void refreshRules();
    };
    window.addEventListener("anibox:webrs-changed", sync);
    return () => window.removeEventListener("anibox:webrs-changed", sync);
  }, [refreshRules]);

  // 首次进入或父组件复用切换 title / kind 时：重置搜索态、同步勾选、拉源并自动按标题首搜
  const lastAutoSigRef = useRef("");
  useEffect(() => {
    const sig = `${title}::${kind ?? ""}`;
    if (lastAutoSigRef.current === sig) return;
    lastAutoSigRef.current = sig;
    let alive = true;
    setKw(title);
    setSel(null);
    setRoads([]);
    setGroups(null);
    setErr("");
    setSubBusy("");
    setSrcHint("");
    chaptersReqIdRef.current += 1;
    captchaAttempts.current = {};
    void loadRecent();
    const k = readEnabledKey(WEBRS_ENABLED_KEY);
    const m = readEnabledKey(WEBRS_MACCMS_KEY);
    setEnKaz(k);
    setEnMac(m);
    void refreshRules().then((r) => {
      if (!alive) return;
      const scope = kind ? r.filter((x) => (x.kind ?? "kazumi") === kind) : r;
      const picked = scope
        .filter((x) => {
          const list = (x.kind ?? "kazumi") === "maccms" ? m : k;
          return list == null || list.includes(x.name);
        })
        .map((x) => x.name);
      if (scope.length > 0 && picked.length > 0) {
        void doSearchRef.current(title, picked);
      } else {
        setSrcHint(
          scope.length > 0
            ? "还没有勾选任何源，点右侧 ⚙ 选择要用的源"
            : kind === "maccms"
              ? "还没有可用采集源，点 ⚙ 用「＋ 采集源」添加"
              : "还没有可用规则源，点 ⚙ 添加或到规则目录安装",
        );
      }
    });
    return () => {
      alive = false;
    };
  }, [title, kind, loadRecent, refreshRules]);

  const toggleSource = useCallback(
    (name: string) => {
      const isMac = kindOf(name) === "maccms";
      const list = isMac ? enMac : enKaz;
      const cur =
        list ??
        srcs
          .filter((r) => (r.kind ?? "kazumi") === (isMac ? "maccms" : "kazumi"))
          .map((r) => r.name);
      const next = cur.includes(name) ? cur.filter((x) => x !== name) : [...cur, name];
      writeEnabled(isMac, next);
    },
    [kindOf, enMac, enKaz, srcs, writeEnabled],
  );

  const setAllSources = useCallback(
    (on: boolean) => {
      for (const t of ["kazumi", "maccms"] as const) {
        const viewNames = new Set(
          viewSrcs.filter((r) => (r.kind ?? "kazumi") === t).map((r) => r.name),
        );
        if (viewNames.size === 0) continue;
        const list = t === "maccms" ? enMac : enKaz;
        const cur = list ?? srcs.filter((r) => (r.kind ?? "kazumi") === t).map((r) => r.name);
        const kept = cur.filter((x) => !viewNames.has(x));
        const next = on ? Array.from(new Set([...kept, ...viewNames])) : kept;
        writeEnabled(t === "maccms", next);
      }
    },
    [viewSrcs, enMac, enKaz, srcs, writeEnabled],
  );

  const removeRule = useCallback(
    async (name: string) => {
      if (!window.confirm(`删除源「${name}」？（内置源会在下次启动时恢复）`)) return;
      try {
        await invoke("webrs_remove_rule", { ruleName: name });
        await refreshRules();
        if (!mountedRef.current) return;
        const isMac = kindOf(name) === "maccms";
        const list = isMac ? enMac : enKaz;
        if (list != null) writeEnabled(isMac, list.filter((x) => x !== name));
        setGroups((g) => (g ? g.filter((x) => x.name !== name) : g));
      } catch (e) {
        if (mountedRef.current) setErr(String(e));
      }
    },
    [refreshRules, kindOf, enMac, enKaz, writeEnabled],
  );

  const openChapters = async (rule: string, item: WebrsSearchItem) => {
    const reqId = ++chaptersReqIdRef.current;
    setSel({ rule, item });
    setRoads([]);
    setRoadIdx(0);
    setSubBusy("拉取选集…");
    try {
      const r = await invoke<{ roads: WebrsRoad[] }>("webrs_chapters", {
        ruleName: rule,
        url: item.url,
      });
      if (!mountedRef.current || chaptersReqIdRef.current !== reqId) return;
      setRoads(r.roads ?? []);
    } catch (e) {
      if (!mountedRef.current || chaptersReqIdRef.current !== reqId) return;
      setErr(String(e));
      setSel(null);
    } finally {
      if (mountedRef.current && chaptersReqIdRef.current === reqId) setSubBusy("");
    }
  };

  const playEp = async (ep: WebrsSearchItem) => {
    if (!sel || resolving) return;
    sniffTask.current = { rule: sel.rule, url: ep.url };
    setResolving(true);
    setErr("");
    setSubBusy("解析视频直链…（页面藏得深时拉起嗅探，最多约 20s）");
    try {
      const r = await invoke<{ url: string; referer: string; ua: string; via: string }>(
        "webrs_resolve",
        { ruleName: sel.rule, url: ep.url },
      );
      if (!mountedRef.current) return;
      sniffTask.current = null;
      setSubBusy("正在拉起独立播放器…");
      await invoke("webrs_play", {
        url: r.url,
        referer: r.referer,
        ua: r.ua,
        title: sel.item.name,
        episode: ep.name,
        ruleName: sel.rule,
        episodeUrl: ep.url,
        poster: poster || undefined,
      });
      if (!mountedRef.current) return;
      console.debug("[webrs] play 记录封面:", poster ? `${poster.slice(0, 48)}…` : "(空)");
      void loadRecent();
      lastPlayAt.current = Date.now();
      setSubBusy(
        `已在独立播放器窗口播放 · ${sel.item.name} · ${ep.name}（${
          r.via === "webview" ? "嗅探直链" : "页面直解"
        }）`,
      );
    } catch (e) {
      if (!mountedRef.current) return;
      const msg = String(e);
      if (sel.rule.toLowerCase() === "sorani" && msg.includes("登录")) {
        pendingSoraniEp.current = ep;
      }
      setErr(msg);
      setSubBusy("");
    } finally {
      sniffTask.current = null;
      if (mountedRef.current) setResolving(false);
    }
  };

  const statusMeta = (g: WebrsGroup): { icon: ReactNode; label: string; cls: string } => {
    switch (g.status) {
      case "ok":
        return {
          icon: <CheckCircle2 size={14} />,
          label: `可直接播放 · ${g.items.length} 个结果${g.via === "harvest" ? "（验证缓存）" : ""}`,
          cls: "ok",
        };
      case "captcha":
        return { icon: <Lock size={14} />, label: "需要验证", cls: "captcha" };
      case "empty":
        return { icon: <CircleMinus size={14} />, label: "无结果", cls: "empty" };
      default:
        return { icon: <X size={14} />, label: "检索失败", cls: "error" };
    }
  };

  return (
    <div className="webrs">
      <div className="webrs-hint">
        资源来自第三方网站，本软件不提供、不存储任何资源 · 详见「设置 → 关于 → 免责声明」
      </div>
      <div className="webrs-bar">
        <input
          value={kw}
          onChange={(e) => setKw(e.target.value)}
          onKeyDown={(e) => e.key === "Enter" && !busy && void doSearch(kw)}
          placeholder="搜索资源关键词"
        />
        <button className="webrs-go" disabled={busy} onClick={() => void doSearch(kw)}>
          {busy ? "搜索中" : "搜索"}
        </button>
        <button
          className="webrs-gear"
          title={`源管理（已勾选 ${enabledNames.length}/${viewSrcs.length}）`}
          onClick={() => setSettingsOpen(true)}
        >
          <Settings size={15} />
        </button>
      </div>

      {recent.length > 0 && (
        <div className="webrs-recent">
          <div className="webrs-recent-head">
            <span className="webrs-recent-title">上次观看</span>
            <span className="webrs-recent-sub">共 {recent.length} 条在线观看记录</span>
          </div>
          <div className="webrs-recent-list">
            {recent.map((r) => (
              <button
                key={(r.playedAt ?? 0) + r.episode}
                className="webrs-recent-chip"
                title={`${r.episode || r.title} · ${r.sourceName || "在线源"} · ${agoOf(r.playedAt)}`}
                onClick={() => {
                  setKw(r.title);
                  void doSearch(r.title);
                }}
              >
                <span className="webrs-recent-ep">{r.episode || r.title}</span>
                {r.sourceName && <span className="webrs-recent-src">{r.sourceName}</span>}
                <span className="webrs-recent-ago">{agoOf(r.playedAt)}</span>
              </button>
            ))}
          </div>
        </div>
      )}

      {busy && <div className="webrs-note">正在搜索 {enabledNames.length} 个已勾选源…</div>}
      {err && (
        <div className="webrs-err">
          {err}
          {sel && sel.rule.toLowerCase() === "sorani" && err.includes("登录") ? (
            <button className="webrs-manual" onClick={() => setSoraniAuthOpen(true)}>
              登录 / 注册青空
            </button>
          ) : (
            sel && (
              <ManualVerifyButton
                rule={sel.rule}
                urlFor={manualVerifyUrlFor}
                onOpen={openManualVerify}
              />
            )
          )}
        </div>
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

      {srcHint && !err && <div className="webrs-hint">{srcHint}</div>}
      {subBusy && <div className="webrs-note">{subBusy}</div>}

      {captchaMsg?.status === "loading" && (
        <div className="webrs-note">
          {manualVerify?.rule === captchaMsg.rule
            ? `已打开验证窗口 · ${captchaMsg.rule} —— 请在弹出的网页里手动完成验证，过完自动继续…`
            : `人机验证 · ${captchaMsg.rule} —— 正在等待网站响应…`}
        </div>
      )}
      {captchaMsg?.status === "verified" && (
        <div className="webrs-captcha-ok">✓ 验证通过 · {captchaMsg.rule} —— 正在重新检索…</div>
      )}
      {captchaMsg?.status === "failed" && (
        <div className="webrs-err webrs-err-acts">
          <span>
            人机验证失败 · {captchaMsg.rule}：{captchaMsg.error}
          </span>
          <ManualVerifyButton
            rule={captchaMsg.rule}
            urlFor={manualVerifyUrlFor}
            onOpen={openManualVerify}
          />
        </div>
      )}

      {/* 二级视图：选集 */}
      {(sel || subMounted) && (
        <div className={`webrs-sub${subClosing ? " view-out" : " view-in"}`}>
          <div className="webrs-crumbs">
            <span className="webrs-cur">{sel?.item.name ?? ""}</span>
            <span className="webrs-src">来源：{sel?.rule ?? ""}</span>
            <button
              className="webrs-back"
              onClick={() => {
                chaptersReqIdRef.current += 1;
                setSel(null);
              }}
              title="返回搜索结果"
            >
              ‹ 返回结果
            </button>
          </div>
          {roads.length > 1 && (
            <div className="webrs-roads">
              {roads.map((rd, i) => (
                <button
                  key={`${rd.name}-${i}`}
                  className={i === roadIdx ? "on" : ""}
                  onClick={() => setRoadIdx(i)}
                >
                  {rd.name}
                </button>
              ))}
            </div>
          )}
          <div className="webrs-eps">
            {(roads[roadIdx]?.episodes ?? []).map((ep) => (
              <button key={ep.url} disabled={resolving} onClick={() => void playEp(ep)} title={ep.url}>
                {ep.name}
              </button>
            ))}
          </div>
        </div>
      )}

      {/* 一级视图：按源分组的搜索结果 */}
      {!sel && groups !== null && (
        <div className="webrs-groups">
          {groups.map((g) => {
            const meta = statusMeta(g);
            const open = expanded[g.name] !== false;
            return (
              <div key={g.name} className={`webrs-g ${meta.cls}`}>
                <div className="webrs-g-hd">
                  <button
                    className="webrs-g-toggle"
                    onClick={() => setExpanded((m) => ({ ...m, [g.name]: !open }))}
                    title={g.error || g.name}
                    aria-expanded={open}
                  >
                    <span className="webrs-g-st" aria-hidden>
                      {meta.icon}
                    </span>
                    <span className="webrs-g-name">{g.name}</span>
                    <span className={`webrs-g-badge ${meta.cls}`}>{meta.label}</span>
                    <span className="webrs-g-arrow">{open ? "⌃" : "⌄"}</span>
                  </button>
                  {g.status === "captcha" && (
                    <button
                      className="webrs-g-verify"
                      onClick={() => void startCaptcha(g.name, kw)}
                      title="重新发起人机验证"
                    >
                      去验证
                    </button>
                  )}
                </div>
                {open && g.status === "ok" && (
                  <div className="webrs-g-items">
                    {g.items.map((it) => (
                      <button
                        key={it.url}
                        onClick={() => void openChapters(g.name, it)}
                        title={it.url}
                      >
                        <span className="webrs-g-ep">{it.name}</span>
                        <span className="webrs-g-play" aria-hidden>
                          <PlayGlyph size={12} />
                        </span>
                      </button>
                    ))}
                  </div>
                )}
                {open && g.status === "captcha" && (
                  <div className="webrs-g-tip">
                    需要完成网站验证后才能检索 —— 点右上「去验证」。
                  </div>
                )}
                {open && g.status === "empty" && (
                  <div className="webrs-g-tip">没有找到匹配结果。</div>
                )}
                {open && g.status === "error" && (
                  <div className="webrs-g-tip">{g.error || "检索失败。"}</div>
                )}
              </div>
            );
          })}
          {groups.every((g) => g.status !== "ok") && (
            <div className="webrs-note">
              勾选的源都没有结果：换个关键词、换个源，或 ⚙ 里添加规则
            </div>
          )}
        </div>
      )}

      {settingsOpen && (
        <WebrsSourceManagerModal
          kind={kind}
          kw={kw}
          srcs={srcs}
          viewSrcs={viewSrcs}
          enabledNames={enabledNames}
          isEnabled={isEnabled}
          onToggleSource={toggleSource}
          onSetAllSources={setAllSources}
          onRemoveRule={removeRule}
          onRefreshRules={refreshRules}
          onHint={setSrcHint}
          onClearErr={() => setErr("")}
          onClose={() => setSettingsOpen(false)}
        />
      )}

      {captcha && (
        <WebrsCaptchaModal
          captcha={captcha}
          code={code}
          onCodeChange={setCode}
          onSubmit={() => void submitCaptcha()}
          onCancel={() => void cancelCaptcha()}
          manualVerifyUrl={manualVerifyUrlFor(captcha.rule)}
          onOpenManualVerify={(rule) => void openManualVerify(rule)}
        />
      )}
    </div>
  );
}
