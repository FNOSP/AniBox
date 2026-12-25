import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { AlertTriangle as IcoWarn, Ban as IcoBan, CheckCircle2 as IcoOk } from "@/components/icons";
import { SetSelect } from "./SetSelect";
import type { AppSettings } from "../../types";

/** [bili-account] B 站账号体检结果（Rust `bili_account_status` 返回）。 */
type BiliStatus = {
  loggedIn: boolean;
  /** missing | valid | expired | error | unknown | no_script_dir */
  status: string;
  uname?: string | null;
  reason?: string | null;
  cookiePresent: boolean;
};

/** [bili-qr] 扫码登录二维码（Rust `bili_qr_generate` 返回）。 */
type BiliQr = { url: string; qrcodeKey: string; image: string };

/** [bili-qr] 扫码轮询结果（Rust `bili_qr_poll` 返回）。 */
type BiliQrPoll = {
  /** 0=成功 / 86101=未扫码 / 86090=已扫码待确认 / 86038=已过期 */
  code: number;
  message: string;
  ok: boolean;
  uname?: string | null;
  cookieSaved?: boolean;
};

/** [bili-qr] 扫码登录的界面状态机。 */
type BiliQrPhase = "idle" | "loading" | "waiting" | "scanned" | "success" | "expired" | "error";

/** [danmaku-diagnose] 单项诊断结果（Rust `danmaku_diagnose` 返回）。 */
type DiagStatus = "ok" | "warn" | "fail";
type DiagCheck = {
  id: string;
  label: string;
  ok: boolean;
  status: DiagStatus;
  detail: string;
  timeMs: number;
};
type DiagResult = {
  keyword: string;
  /** custom（用户输入）/ playing（当前播放标题）/ builtin（内置测试词） */
  keywordSource: string;
  enabled: boolean;
  checks: DiagCheck[];
};

type DdSource = { name: string; baseUrl: string; enabled: boolean };
/** 带稳定本地渲染 key 的弹弹play 源，防止编辑 baseUrl 输入框时重建节点导致丢焦点。 */
type DdSourceItem = DdSource & { _uid: number };

type FilterState = {
  blockTypes: string[];
  availableTypes: string[];
  blacklist: string[];
};

const DIAG_SOURCE_LABEL: Record<string, string> = {
  custom: "手动输入",
  playing: "当前播放标题",
  builtin: "内置测试词",
};

const MULTI_AGG_PLATFORMS: ReadonlyArray<{ key: string; label: string }> = [
  { key: "bilibili", label: "哔哩哔哩" },
  { key: "tencent", label: "腾讯视频" },
  { key: "youku", label: "优酷" },
  { key: "iqiyi", label: "爱奇艺" },
  { key: "mango", label: "芒果TV" },
  { key: "migu", label: "咪咕视频" },
  { key: "renren", label: "人人视频" },
];
const ALL_MULTI_AGG_KEYS = MULTI_AGG_PLATFORMS.map((p) => p.key);

const BLOCK_TYPE_LABELS: Record<string, string> = {
  scroll: "滚动弹幕",
  top: "顶部弹幕",
  bottom: "底部弹幕",
  reverse: "逆向弹幕",
  advanced: "高级弹幕",
  color: "彩色弹幕",
};

const diagIcon = (status: DiagStatus) =>
  status === "ok" ? "[OK]" : status === "warn" ? "[WARN]" : "[FAIL]";

const renderDiagIcon = (status: DiagStatus) =>
  status === "ok" ? <IcoOk size={14} /> : status === "warn" ? <IcoWarn size={14} /> : <IcoBan size={14} />;

const parseBases = (text: string) =>
  text
    .split(/[\n;；]/)
    .map((s) => s.trim().replace(/\/+$/, ""))
    .filter(Boolean)
    .slice(0, 4);

const stripDdUid = (list: DdSourceItem[]): DdSource[] =>
  list.map(({ name, baseUrl, enabled }) => ({ name, baseUrl, enabled }));

export function DanmuSettingsTab({
  settings,
  onSettings,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const mountedRef = useRef(true);
  const ddUidRef = useRef(1);
  const nextDdUid = () => ddUidRef.current++;

  const [dmBases, setDmBases] = useState(() => (settings.danmuApiBases || []).join("\n"));
  const [dmNote, setDmNote] = useState("");
  const [dmTesting, setDmTesting] = useState(false);

  /* [lc-2358/lc-2362] 搁置隐藏的 Pixiv 凭据与代理（保持原代码可恢复） */
  const [pixivCookie, setPixivCookie] = useState(() => settings.pixivCookie ?? "");
  const [pixivNote, setPixivNote] = useState("");
  const [pixivProxy, setPixivProxy] = useState(() => settings.pixivProxy ?? "");
  const [pixivTestBusy, setPixivTestBusy] = useState(false);
  const [pixivTestResult, setPixivTestResult] = useState<{
    ok: boolean; ms: number; items?: number; error?: string; via: string; proxy: string;
  } | null>(null);

  /* [lc-1780] 弹弹play 兼容源 */
  const [ddSources, setDdSources] = useState<DdSourceItem[]>([]);
  const [ddNewName, setDdNewName] = useState("");
  const [ddNewUrl, setDdNewUrl] = useState("");
  const [ddCredId, setDdCredId] = useState("");
  const [ddCredSecret, setDdCredSecret] = useState("");
  const [ddNote, setDdNote] = useState("");

  /* [danmaku-diagnose] 手动诊断 */
  const [diagKeyword, setDiagKeyword] = useState("");
  const [diagRunning, setDiagRunning] = useState(false);
  const [diagResult, setDiagResult] = useState<DiagResult | null>(null);
  const [diagError, setDiagError] = useState("");
  const [diagCopied, setDiagCopied] = useState(false);
  const diagCopyTimerRef = useRef<number | null>(null);

  /* [lc-2348] 弹幕屏蔽 */
  const [filterState, setFilterState] = useState<FilterState | null>(null);
  const [filterText, setFilterText] = useState("");
  const [filterNote, setFilterNote] = useState("");
  const [filterBusy, setFilterBusy] = useState(false);

  /* [bili-account & bili-qr] B 站账号与扫码登录 */
  const [bili, setBili] = useState<BiliStatus | null>(null);
  const [biliCookie, setBiliCookie] = useState("");
  const [biliBusy, setBiliBusy] = useState(false);
  const [biliNote, setBiliNote] = useState("");
  const [biliQr, setBiliQr] = useState<BiliQr | null>(null);
  const [biliQrPhase, setBiliQrPhase] = useState<BiliQrPhase>("idle");
  const [biliQrNote, setBiliQrNote] = useState("");
  const qrTimer = useRef<number | null>(null);
  const qrSeq = useRef(0);

  const onSettingsRef = useRef(onSettings);
  onSettingsRef.current = onSettings;

  const stopQrPoll = useCallback(() => {
    if (qrTimer.current !== null) {
      window.clearTimeout(qrTimer.current);
      qrTimer.current = null;
    }
  }, []);

  const refreshBili = useCallback(async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_account_status");
      if (mountedRef.current) setBili(s);
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  }, []);

  // 按需加载：仅挂载「弹幕与屏蔽」页签时拉取 B 站状态、弹弹play 源与屏蔽配置，并监听播放器端聚合同步
  useEffect(() => {
    mountedRef.current = true;
    void refreshBili();
    invoke<{ sources: DdSource[] }>("danmaku_sources_get")
      .then((r) => {
        if (!mountedRef.current) return;
        if (Array.isArray(r?.sources)) {
          setDdSources(r.sources.map((s) => ({ ...s, _uid: nextDdUid() })));
        }
      })
      .catch((e) => {
        if (mountedRef.current) setDdNote(String(e));
      });
    invoke<FilterState & { ok: boolean }>("danmaku_filter_get")
      .then((r) => {
        if (!mountedRef.current) return;
        setFilterState({
          blockTypes: r.blockTypes ?? [],
          availableTypes: r.availableTypes ?? [],
          blacklist: r.blacklist ?? [],
        });
        setFilterText((r.blacklist ?? []).join("\n"));
      })
      .catch((e) => {
        if (mountedRef.current) setFilterNote(`读取失败：${String(e)}`);
      });

    let alive = true;
    let unlisten: (() => void) | null = null;
    void listen<{
      danmuMultiAggregate?: boolean;
      danmuMultiPlatforms?: string[];
      danmuMultiMaxCount?: number;
    }>("danmu-settings-changed", (ev) => {
      if (!alive) return;
      const patch: Partial<AppSettings> = {};
      if (typeof ev.payload?.danmuMultiAggregate === "boolean") {
        patch.danmuMultiAggregate = ev.payload.danmuMultiAggregate;
      }
      if (Array.isArray(ev.payload?.danmuMultiPlatforms)) {
        patch.danmuMultiPlatforms = ev.payload.danmuMultiPlatforms;
      }
      if (typeof ev.payload?.danmuMultiMaxCount === "number") {
        patch.danmuMultiMaxCount = ev.payload.danmuMultiMaxCount;
      }
      if (Object.keys(patch).length > 0) {
        onSettingsRef.current(patch);
      }
    })
      .then((fn) => {
        if (alive) unlisten = fn;
        else fn();
      })
      .catch(() => {});

    return () => {
      alive = false;
      mountedRef.current = false;
      qrSeq.current += 1;
      stopQrPoll();
      if (diagCopyTimerRef.current !== null) {
        window.clearTimeout(diagCopyTimerRef.current);
        diagCopyTimerRef.current = null;
      }
      if (unlisten) unlisten();
    };
  }, [refreshBili, stopQrPoll]);

  const saveDdSources = async (list: DdSourceItem[]) => {
    try {
      await invoke("danmaku_sources_set", { sources: stripDdUid(list) });
      if (mountedRef.current) setDdNote(`已保存 ${list.length} 条（重启播放器生效）`);
    } catch (e) {
      if (mountedRef.current) setDdNote(String(e));
    }
  };

  const addDdSource = async () => {
    const url = ddNewUrl.trim().replace(/\/+$/, "");
    if (!url) return;
    if (!/^https?:\/\//.test(url)) {
      setDdNote("地址必须以 http(s):// 开头");
      return;
    }
    if (ddSources.some((s) => s.baseUrl === url)) {
      setDdNote("该地址已在列表中");
      return;
    }
    if (ddSources.length >= 12) {
      setDdNote("最多 12 条");
      return;
    }
    const next: DdSourceItem[] = [
      ...ddSources,
      { name: ddNewName.trim() || url, baseUrl: url, enabled: true, _uid: nextDdUid() },
    ];
    setDdSources(next);
    setDdNewName("");
    setDdNewUrl("");
    await saveDdSources(next);
  };

  const saveFilter = async (patch: { blockTypes?: string[]; blacklist?: string }) => {
    setFilterBusy(true);
    setFilterNote("");
    try {
      const r = await invoke<{ ok: boolean; blockTypes: string[]; blacklist: string[] }>(
        "danmaku_filter_set",
        patch,
      );
      if (!mountedRef.current) return;
      setFilterState((prev) =>
        prev
          ? { ...prev, blockTypes: r.blockTypes ?? [], blacklist: r.blacklist ?? [] }
          : prev,
      );
      setFilterNote("已保存，下次加载弹幕时生效");
    } catch (e) {
      if (mountedRef.current) setFilterNote(`保存失败：${String(e)}`);
    } finally {
      if (mountedRef.current) setFilterBusy(false);
    }
  };

  const toggleBlockType = (key: string) => {
    if (!filterState) return;
    const has = filterState.blockTypes.includes(key);
    const next = has
      ? filterState.blockTypes.filter((k) => k !== key)
      : [...filterState.blockTypes, key];
    void saveFilter({ blockTypes: next });
  };

  const saveDanmu = (enabled: boolean, text: string, engine?: "node" | "rust") => {
    onSettings({
      danmuApiEnabled: enabled,
      danmuApiBases: parseBases(text),
      danmuEngine: engine ?? "rust",
    });
  };

  const testDanmu = async () => {
    setDmTesting(true);
    setDmNote("");
    try {
      const list = parseBases(dmBases);
      if (!list.length) {
        const res = await invoke<string>("test_danmu_api", { url: "" });
        if (mountedRef.current) setDmNote(res);
        return;
      }
      const out: string[] = [];
      for (const b of list) {
        out.push(await invoke<string>("test_danmu_api", { url: b }));
      }
      if (mountedRef.current) setDmNote(out.join("　"));
    } catch (e) {
      if (mountedRef.current) setDmNote(String(e));
    } finally {
      if (mountedRef.current) setDmTesting(false);
    }
  };

  const runDiagnose = async () => {
    setDiagRunning(true);
    setDiagError("");
    setDiagCopied(false);
    try {
      const kw = diagKeyword.trim();
      const r = await invoke<DiagResult>("danmaku_diagnose", {
        keyword: kw || null,
      });
      if (mountedRef.current) setDiagResult(r);
    } catch (e) {
      if (mountedRef.current) setDiagError(String(e));
    } finally {
      if (mountedRef.current) setDiagRunning(false);
    }
  };

  const diagPlainText = (r: DiagResult): string => {
    const src = DIAG_SOURCE_LABEL[r.keywordSource] ?? r.keywordSource;
    return [
      `AniBox 弹幕诊断 · 关键词：${r.keyword}（${src}）`,
      `自建接口：${r.enabled ? "已启用" : "未启用"}`,
      ...r.checks.map(
        (c) => `${diagIcon(c.status)} ${c.label}（${c.timeMs}ms）：${c.detail}`,
      ),
    ].join("\n");
  };

  const markDiagCopied = () => {
    setDiagCopied(true);
    if (diagCopyTimerRef.current !== null) window.clearTimeout(diagCopyTimerRef.current);
    diagCopyTimerRef.current = window.setTimeout(() => {
      diagCopyTimerRef.current = null;
      if (mountedRef.current) setDiagCopied(false);
    }, 1800);
  };

  const copyDiag = async () => {
    if (!diagResult) return;
    const text = diagPlainText(diagResult);
    try {
      await navigator.clipboard.writeText(text);
      markDiagCopied();
    } catch {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      try {
        document.execCommand("copy");
        markDiagCopied();
      } finally {
        document.body.removeChild(ta);
      }
    }
  };

  const saveBili = async () => {
    const c = biliCookie.trim();
    if (!c) {
      setBiliNote("请先粘贴 Cookie");
      return;
    }
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_set_cookie", { cookie: c });
      if (!mountedRef.current) return;
      setBili(s);
      setBiliCookie("");
      setBiliNote(
        s.loggedIn
          ? `已登录${s.uname ? `：${s.uname}` : ""}`
          : `Cookie 已保存，但校验未通过：${s.reason || s.status}`,
      );
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  };

  const clearBili = async () => {
    setBiliBusy(true);
    setBiliNote("");
    try {
      const s = await invoke<BiliStatus>("bili_clear_cookie");
      if (!mountedRef.current) return;
      setBili(s);
      setBiliNote("已清除 B 站 Cookie（退出登录）");
    } catch (e) {
      if (mountedRef.current) setBiliNote(String(e));
    } finally {
      if (mountedRef.current) setBiliBusy(false);
    }
  };

  const cancelQrLogin = () => {
    qrSeq.current += 1;
    stopQrPoll();
    setBiliQr(null);
    setBiliQrPhase("idle");
    setBiliQrNote("");
  };

  /** [bili-qr] 串行轮询：上一次请求结束后再隔 2s 发起下一次，避免弱网时与 setInterval 叠加并发。 */
  const scheduleNextQrPoll = (qrcodeKey: string, seq: number) => {
    stopQrPoll();
    if (seq !== qrSeq.current || !mountedRef.current) return;
    qrTimer.current = window.setTimeout(() => {
      qrTimer.current = null;
      void pollQr(qrcodeKey, seq);
    }, 2000);
  };

  const pollQr = async (qrcodeKey: string, seq: number) => {
    if (seq !== qrSeq.current || !mountedRef.current) return;
    let shouldContinue = true;
    try {
      const p = await invoke<BiliQrPoll>("bili_qr_poll", { qrcodeKey });
      if (seq !== qrSeq.current || !mountedRef.current) return;
      if (p.ok && p.code === 0) {
        shouldContinue = false;
        stopQrPoll();
        setBiliQrPhase("success");
        setBiliQrNote(
          p.cookieSaved === false
            ? p.message
            : `登录成功${p.uname ? `：${p.uname}` : ""}`,
        );
        setBiliQr(null);
        await refreshBili();
      } else if (p.code === 86090) {
        setBiliQrPhase("scanned");
        setBiliQrNote("已扫码，请在手机上确认登录");
      } else if (p.code === 86038) {
        shouldContinue = false;
        stopQrPoll();
        setBiliQrPhase("expired");
        setBiliQrNote("二维码已过期，请刷新");
      } else if (p.code === 86101) {
        setBiliQrPhase("waiting");
        setBiliQrNote("等待扫码…");
      } else {
        setBiliQrNote(p.message || "登录状态异常");
      }
    } catch (e) {
      if (seq === qrSeq.current && mountedRef.current) setBiliQrNote(String(e));
    }
    if (shouldContinue && seq === qrSeq.current && mountedRef.current) {
      scheduleNextQrPoll(qrcodeKey, seq);
    }
  };

  const startQrLogin = async () => {
    stopQrPoll();
    const seq = ++qrSeq.current;
    setBiliQr(null);
    setBiliQrPhase("loading");
    setBiliQrNote("正在获取二维码…");
    try {
      const r = await invoke<BiliQr>("bili_qr_generate");
      if (seq !== qrSeq.current || !mountedRef.current) return;
      setBiliQr(r);
      setBiliQrPhase("waiting");
      setBiliQrNote("请使用 B 站手机客户端扫码");
      scheduleNextQrPoll(r.qrcodeKey, seq);
    } catch (e) {
      if (seq === qrSeq.current && mountedRef.current) {
        setBiliQrPhase("error");
        setBiliQrNote(String(e));
      }
    }
  };

  return (
    <>
      {/* ── B 站账号 ── */}
      <div className="set-sec">B 站弹幕</div>
      <div className="set-row">
        <span className="set-k">B 站账号</span>
        <span className="set-v">
          {bili === null
            ? "检测中…"
            : bili.loggedIn
              ? `已登录${bili.uname ? `（${bili.uname}）` : ""}`
              : bili.cookiePresent
                ? `未登录（Cookie ${bili.status === "expired" ? "已过期" : "无效"}）`
                : "未登录"}
        </span>
      </div>
      <div className="set-row set-row-col">
        <span className="set-k">Cookie / SESSDATA</span>
        <textarea
          className="set-ta"
          rows={2}
          placeholder="粘贴完整 Cookie（含 SESSDATA=…），或只粘贴 SESSDATA 的值"
          value={biliCookie}
          disabled={biliBusy}
          onChange={(e) => setBiliCookie(e.target.value)}
        />
        <div className="set-actions">
          <button
            className="set-btn"
            disabled={biliBusy || !biliCookie.trim()}
            onClick={saveBili}
          >
            {biliBusy ? "处理中…" : "保存并验证"}
          </button>
          <button className="set-btn" disabled={biliBusy} onClick={() => void refreshBili()}>
            刷新状态
          </button>
          <button
            className="set-btn primary"
            disabled={biliQrPhase === "loading"}
            onClick={() => void startQrLogin()}
          >
            {biliQrPhase === "loading" ? "获取二维码…" : "扫码登录"}
          </button>
          {bili?.cookiePresent && (
            <button className="set-btn danger" disabled={biliBusy} onClick={clearBili}>
              退出登录
            </button>
          )}
          {biliNote && <span className="set-note">{biliNote}</span>}
        </div>
        {biliQrPhase !== "idle" && (
          <div className="set-qr">
            {(biliQrPhase === "waiting" || biliQrPhase === "scanned") && biliQr ? (
              <>
                <img className="set-qr-img" src={biliQr.image} alt="B 站登录二维码" />
                <div className={`set-qr-tip${biliQrPhase === "scanned" ? " ok" : ""}`}>
                  {biliQrNote}
                </div>
                <button className="set-btn" onClick={cancelQrLogin}>
                  取消
                </button>
              </>
            ) : biliQrPhase === "expired" || biliQrPhase === "error" ? (
              <>
                <div className="set-qr-tip err">{biliQrNote}</div>
                <div className="set-qr-actions">
                  <button className="set-btn primary" onClick={() => void startQrLogin()}>
                    刷新二维码
                  </button>
                  <button className="set-btn" onClick={cancelQrLogin}>
                    关闭
                  </button>
                </div>
              </>
            ) : biliQrPhase === "success" ? (
              <>
                <div className="set-qr-tip ok">{biliQrNote}</div>
                <button className="set-btn" onClick={cancelQrLogin}>
                  完成
                </button>
              </>
            ) : (
              <div className="set-qr-tip">{biliQrNote}</div>
            )}
          </div>
        )}
        <div className="set-desc">
          登录态可绕过 B 站匿名风控、提升弹幕获取成功率。浏览器登录 bilibili.com 后，
          在开发者工具 → Application → Cookies 复制 SESSDATA（或整段 Cookie）。
          Cookie 仅保存在本机 mpv 脚本目录（bili_cookie.txt），不会写入日志。
        </div>
      </div>

      <div className="set-sec">接口与引擎</div>

      <div className="set-row">
        <div>
          <span className="set-k">自建弹幕接口</span>
          <div className="set-desc">
            填写自部署 danmu_api 地址（若在「NAS 服务」开启共享内置弹幕源会自动合并）；留空时自动使用纯 Rust 的 B站、腾讯、爱奇艺、弹弹play 弹幕。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuApiEnabled ? " on" : ""}`}
          aria-pressed={settings.danmuApiEnabled}
          aria-label="自建弹幕接口"
          onClick={() => saveDanmu(!settings.danmuApiEnabled, dmBases)}
        />
      </div>

      <div className="set-row set-row-col">
        <span className="set-k">自定义服务地址</span>
        <textarea
          className="set-ta"
          rows={2}
          placeholder={"每行一条（最多 4 条，故障转移）；留空时自动使用 NAS 内置源或纯 Rust 多源\n示例：http://192.168.31.170:22350/danmu-api"}
          value={dmBases}
          disabled={!settings.danmuApiEnabled}
          onChange={(e) => setDmBases(e.target.value)}
          onBlur={() => saveDanmu(settings.danmuApiEnabled, dmBases)}
        />
        <div className="set-actions">
          <input
            className="set-input set-diag-kw"
            placeholder="测试关键词（留空=当前播放标题/内置词）"
            value={diagKeyword}
            disabled={diagRunning}
            onChange={(e) => setDiagKeyword(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !diagRunning) void runDiagnose();
            }}
          />
          <button
            className="set-btn"
            disabled={diagRunning}
            onClick={() => void runDiagnose()}
          >
            {diagRunning ? "诊断中…" : "诊断"}
          </button>
          <button
            className="set-btn"
            disabled={dmTesting}
            onClick={() => void testDanmu()}
          >
            {dmTesting ? "测试中…" : "测试连接"}
          </button>
          <button
            className="set-btn"
            onClick={() => saveDanmu(settings.danmuApiEnabled, dmBases)}
          >
            保存
          </button>
          <span className="set-note">{dmNote}</span>
        </div>
        {(diagRunning || diagResult || diagError) && (
          <div className="set-diag">
            <div className="set-diag-head">
              <span className="set-k">诊断结果</span>
              {diagResult && (
                <span className="set-diag-src">
                  关键词：{diagResult.keyword}（
                  {DIAG_SOURCE_LABEL[diagResult.keywordSource] ?? diagResult.keywordSource}）
                </span>
              )}
              <button
                className="set-btn"
                disabled={!diagResult}
                onClick={() => void copyDiag()}
              >
                {diagCopied ? "已复制" : "复制诊断信息"}
              </button>
            </div>
            {diagError && <div className="set-diag-err">诊断失败：{diagError}</div>}
            {diagResult && (
              <ul className="set-diag-list">
                {diagResult.checks.map((c) => (
                  <li key={c.id} className={`set-diag-item ${c.status}`}>
                    <span className="set-diag-ico">{renderDiagIcon(c.status)}</span>
                    <span className="set-diag-label">{c.label}</span>
                    <span className="set-diag-time">{c.timeMs}ms</span>
                    <span className="set-diag-detail">{c.detail}</span>
                  </li>
                ))}
              </ul>
            )}
            {diagRunning && <div className="set-diag-run">正在检查…（每项最长 5s）</div>}
          </div>
        )}
      </div>

      <div className="set-row">
        <div>
          <span className="set-k">自建源多元聚合</span>
          <div className="set-desc">
            同时拉取腾讯、哔哩哔哩、优酷、爱奇艺等已命中的官方弹幕并去重合并，关闭则只取首个命中源。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuMultiAggregate !== false ? " on" : ""}`}
          aria-pressed={settings.danmuMultiAggregate !== false}
          aria-label="自建源多元聚合"
          disabled={!settings.danmuApiEnabled}
          onClick={() =>
            onSettings({ danmuMultiAggregate: settings.danmuMultiAggregate === false })
          }
        />
      </div>
      {settings.danmuMultiAggregate !== false && (
        <div className="set-row set-row-col">
          <span className="set-k">聚合平台</span>
          <div className="set-desc">
            勾选参与自建源多元聚合的官方平台，与播放器弹幕聚合设置双向同步。
          </div>
          <div className="set-chips">
            {MULTI_AGG_PLATFORMS.map((p) => {
              const cur =
                settings.danmuMultiPlatforms && settings.danmuMultiPlatforms.length > 0
                  ? settings.danmuMultiPlatforms
                  : ALL_MULTI_AGG_KEYS;
              const on = cur.includes(p.key);
              return (
                <button
                  key={p.key}
                  type="button"
                  className={`set-chip${on ? " on" : ""}`}
                  aria-pressed={on}
                  disabled={!settings.danmuApiEnabled}
                  onClick={() => {
                    const next = on
                      ? cur.filter((k) => k !== p.key)
                      : ALL_MULTI_AGG_KEYS.filter((k) => k === p.key || cur.includes(k));
                    if (next.length === 0) return;
                    onSettings({ danmuMultiPlatforms: next });
                  }}
                >
                  {p.label}
                </button>
              );
            })}
          </div>
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">单集聚合上限</span>
          <div className="set-desc">
            限制单集聚合合并后的最高弹幕条数（按时间轴均匀采样保留，避免卡顿或内存过高）。
          </div>
        </div>
        <div style={{ minWidth: 168, flexShrink: 0 }}>
          <SetSelect
            label="单集聚合上限"
            value={String(settings.danmuMultiMaxCount ?? 50000)}
            disabled={!settings.danmuApiEnabled}
            options={[
              { value: "0", label: "不限" },
              { value: "10000", label: "10000 条" },
              { value: "30000", label: "30000 条" },
              { value: "50000", label: "50000 条（默认）" },
              { value: "100000", label: "100000 条" },
            ]}
            onChange={(v) => onSettings({ danmuMultiMaxCount: Number(v) })}
          />
        </div>
      </div>

      {/* [lc-1780] 弹弹play 兼容源 */}
      <div className="set-row set-row-col">
        <span className="set-k">弹弹play 兼容源</span>
        <div className="set-desc">
          弹弹play 弹幕库来源（弹弹play API 兼容端点），与自建弹幕接口、B 站三源叠加。
          自上而下为优先级，请求失败自动切下一个；自定义源需兼容 dandanplay 开放 API。
          修改后需重启播放器（mpv）生效。列表存本机 danmaku-api-sources.json。
        </div>
        {ddSources.map((s, i) => (
          <div
            key={s._uid}
            style={{ display: "flex", alignItems: "center", gap: 8, width: "100%" }}
          >
            <button
              type="button"
              className={`set-sw${s.enabled ? " on" : ""}`}
              aria-pressed={s.enabled}
              aria-label={`${s.name} 启停`}
              style={{ flexShrink: 0 }}
              onClick={() => {
                const next = ddSources.map((x, j) => (j === i ? { ...x, enabled: !x.enabled } : x));
                setDdSources(next);
                void saveDdSources(next);
              }}
            />
            <input
              className="set-input"
              style={{ width: 136, flexShrink: 0 }}
              value={s.name}
              placeholder="名称"
              onChange={(e) => {
                const next = ddSources.map((x, j) => (j === i ? { ...x, name: e.target.value } : x));
                setDdSources(next);
              }}
              onBlur={() => void saveDdSources(ddSources)}
            />
            <input
              className="set-input"
              style={{ flex: 1, minWidth: 0 }}
              value={s.baseUrl}
              placeholder="https://…（dandanplay 兼容 API）"
              onChange={(e) => {
                const next = ddSources.map((x, j) => (j === i ? { ...x, baseUrl: e.target.value } : x));
                setDdSources(next);
              }}
              onBlur={() => void saveDdSources(ddSources)}
            />
            <button
              className="set-btn"
              style={{ flexShrink: 0 }}
              title="上移（提高优先级）"
              disabled={i === 0}
              onClick={() => {
                const next = ddSources.slice();
                [next[i - 1], next[i]] = [next[i], next[i - 1]];
                setDdSources(next);
                void saveDdSources(next);
              }}
            >
              ↑
            </button>
            <button
              className="set-btn"
              style={{ flexShrink: 0 }}
              title="删除此源"
              onClick={() => {
                const next = ddSources.filter((_, j) => j !== i);
                setDdSources(next);
                void saveDdSources(next);
              }}
            >
              ✕
            </button>
          </div>
        ))}
        <div className="set-actions">
          <input
            className="set-input"
            style={{ flex: "0 0 150px" }}
            placeholder="新源名称"
            value={ddNewName}
            onChange={(e) => setDdNewName(e.target.value)}
          />
          <input
            className="set-input"
            style={{ flex: 1 }}
            placeholder="https://…（dandanplay 兼容 API 根地址）"
            value={ddNewUrl}
            onChange={(e) => setDdNewUrl(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") void addDdSource();
            }}
          />
          <button
            className="set-btn"
            disabled={!ddNewUrl.trim()}
            onClick={() => void addDdSource()}
          >
            添加
          </button>
          <span className="set-note">{ddNote}</span>
        </div>
        {/* [lc-1788] 弹弹play 自定义凭证：受控输入 + 成对校验未通过时不覆盖已保存凭证 */}
        <div className="set-row" style={{ flexWrap: "wrap" }}>
          <span className="set-k" style={{ flex: "0 0 100%" }}>
            弹弹play 自定义凭证
          </span>
          <input
            className="set-input"
            style={{ flex: 1 }}
            value={ddCredId}
            placeholder={
              settings.danmuDdAppIdSet
                ? "AppId 已设置（清空两个框并保存 = 恢复内置）"
                : "AppId（留空 = 使用内置共享凭证）"
            }
            onChange={(e) => setDdCredId(e.target.value)}
          />
          <input
            className="set-input"
            style={{ flex: 1 }}
            value={ddCredSecret}
            placeholder={settings.danmuDdSecretSet ? "Secret 已设置" : "Secret（留空 = 内置）"}
            onChange={(e) => setDdCredSecret(e.target.value)}
          />
          <button
            className="set-btn"
            onClick={() => {
              const id = ddCredId.trim();
              const secret = ddCredSecret.trim();
              if ((id && !secret) || (!id && secret)) {
                setDdNote("AppId 与 Secret 需成对填写；本次未保存");
                return;
              }
              onSettings({ danmuDdAppId: id, danmuDdSecret: secret });
              setDdCredId("");
              setDdCredSecret("");
              setDdNote(
                id && secret
                  ? "已启用自定义凭证（优先于内置，重启播放器生效）"
                  : "已清空自定义凭证，恢复内置共享（重启播放器生效）",
              );
            }}
          >
            保存凭证
          </button>
        </div>
      </div>

      <div className="set-row">
        <div>
          <span className="set-k">弹幕引擎</span>
          <div className="set-desc">
            纯 Rust 原生引擎（已移除 Node.js 运行时）。
          </div>
        </div>
        <span className="set-v">Rust</span>
      </div>

      {/* [lc-2364] Pixiv 相关设置已随图库页一起搁置隐藏（保留代码以便按需恢复） */}
      <div style={{ display: "none" }}>
        <div className="set-sec">Pixiv 登录（可选）</div>
        <div className="set-row set-row-col">
          <span className="set-k">登录凭据</span>
          <div className="set-desc">
            排行、搜索、详情无需登录即可浏览。关注新作需要你自己的 Pixiv 登录状态。
            在浏览器登录 pixiv 后，从开发者工具 → Application → Cookies 复制整段
            Cookie 粘到下面。仅保存在本机，不会上传也不会写进日志。
          </div>
          <input
            className="set-input"
            type="password"
            placeholder="粘贴 Cookies（含 PHPSESSID=… 的整段）"
            value={pixivCookie}
            onChange={(e) => setPixivCookie(e.target.value)}
            onBlur={() => {
              const v = pixivCookie.trim();
              if (v !== (settings.pixivCookie ?? "")) {
                onSettings({ pixivCookie: v });
              }
            }}
          />
          <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
            <button
              className="set-btn"
              onClick={async () => {
                try {
                  const r = await invoke<{ ok: boolean; hint: string }>("pixiv_login_window");
                  setPixivNote(r.hint || "已打开登录窗口");
                } catch (e) {
                  setPixivNote(String(e));
                }
              }}
            >
              一键登录（推荐）
            </button>
            <button
              className="set-btn"
              disabled={!settings.pixivCookie}
              onClick={() => {
                void invoke("pixiv_logout").then(() => {
                  setPixivCookie("");
                  onSettings({ pixivCookie: "" });
                  setPixivNote("已退出");
                });
              }}
            >
              退出
            </button>
          </div>
          {pixivNote && <div className="set-note">{pixivNote}</div>}
        </div>
        <div className="set-row set-row-col">
          <span className="set-k">访问代理</span>
          <div className="set-desc">
            本机到 pixiv 的连接可能在 TLS 握手阶段被中断，此时需要代理才能加载排行与搜索。
            图片不需要代理（走自建镜像）。格式：http://127.0.0.1:端口 或 socks5://…
            留空则不启用。
          </div>
          <input
            className="set-input"
            placeholder="http://127.0.0.1:7890"
            value={pixivProxy}
            onChange={(e) => setPixivProxy(e.target.value)}
            onBlur={() => {
              const v = pixivProxy.trim();
              if (v !== (settings.pixivProxy ?? "")) {
                onSettings({ pixivProxy: v });
              }
            }}
          />
          <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
            <button
              className="set-btn"
              disabled={pixivTestBusy}
              onClick={async () => {
                setPixivTestBusy(true);
                setPixivTestResult(null);
                try {
                  const r = await invoke<{
                    ok: boolean; ms: number; items?: number; error?: string; via: string; proxy: string;
                  }>("pixiv_test", { proxyOverride: pixivProxy.trim() || null });
                  setPixivTestResult(r);
                } catch (e) {
                  setPixivTestResult({
                    ok: false, ms: 0, error: String(e), via: "未知", proxy: "",
                  });
                } finally {
                  setPixivTestBusy(false);
                }
              }}
            >
              {pixivTestBusy ? "测试中…" : "测试连通性"}
            </button>
            {pixivTestResult && (
              <span
                className="set-desc"
                style={{ color: pixivTestResult.ok ? "var(--accent)" : "var(--danger)" }}
              >
                {pixivTestResult.ok ? (
                  <>
                    <IcoOk size={13} style={{ marginRight: 4 }} />
                    通（{pixivTestResult.via}，{pixivTestResult.ms}ms，{pixivTestResult.items ?? 0} 条）
                  </>
                ) : (
                  <>
                    <IcoBan size={13} style={{ marginRight: 4 }} />
                    不通（{pixivTestResult.via}，{pixivTestResult.ms}ms）
                  </>
                )}
              </span>
            )}
          </div>
          {pixivTestResult && !pixivTestResult.ok && pixivTestResult.error && (
            <div className="set-desc" style={{ color: "var(--muted)", wordBreak: "break-all" }}>
              {pixivTestResult.error}
            </div>
          )}
        </div>
      </div>

      {/* ── [lc-2353] 外部平台弹幕源 ── */}
      <div className="set-sec">外部平台弹幕源</div>
      <div className="set-row">
        <div>
          <span className="set-k">腾讯视频</span>
          <div className="set-desc">
            经 360kan 检索腾讯播放页并拉取弹幕，与自建源、B 站、弹弹play 合并去重。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuTencentEnabled !== false ? " on" : ""}`}
          aria-pressed={settings.danmuTencentEnabled !== false}
          aria-label="腾讯视频弹幕源"
          onClick={() =>
            onSettings({ danmuTencentEnabled: settings.danmuTencentEnabled === false })
          }
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">爱奇艺</span>
          <div className="set-desc">
            按集检索爱奇艺并拉取该集弹幕，覆盖国产剧与独播番剧。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuIqiyiEnabled !== false ? " on" : ""}`}
          aria-pressed={settings.danmuIqiyiEnabled !== false}
          aria-label="爱奇艺弹幕源"
          onClick={() =>
            onSettings({ danmuIqiyiEnabled: settings.danmuIqiyiEnabled === false })
          }
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">优酷</span>
          <div className="set-desc">
            仅支持按视频 ID 手动拉取，自动播放链路默认不启用。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuYoukuEnabled === true ? " on" : ""}`}
          aria-pressed={settings.danmuYoukuEnabled === true}
          aria-label="优酷弹幕源"
          onClick={() =>
            onSettings({ danmuYoukuEnabled: settings.danmuYoukuEnabled !== true })
          }
        />
      </div>

      {/* ── [lc-2348] 弹幕屏蔽 ── */}
      <div className="set-sec">弹幕屏蔽</div>
      <div className="set-row set-row-col">
        <span className="set-k">屏蔽类型</span>
        <div className="set-desc">
          勾选的类型在加载时整类丢弃。与 MPV 侧 Ctrl+K 快捷键菜单写同一份文件。
        </div>
        <div className="set-chips">
          {(filterState?.availableTypes ?? []).map((key) => {
            const on = (filterState?.blockTypes ?? []).includes(key);
            return (
              <button
                key={key}
                type="button"
                className={`set-chip${on ? " on" : ""}`}
                aria-pressed={on}
                disabled={filterBusy || !filterState}
                onClick={() => toggleBlockType(key)}
              >
                {BLOCK_TYPE_LABELS[key] ?? key}
              </button>
            );
          })}
        </div>
      </div>
      <div className="set-row set-row-col">
        <span className="set-k">屏蔽词</span>
        <textarea
          className="set-ta"
          rows={5}
          placeholder={"每行一条，按 Lua pattern 匹配\n例如：\n广告\n%d+集\n%s*第%s*%d+%s*集"}
          value={filterText}
          disabled={filterBusy || !filterState}
          onChange={(e) => setFilterText(e.target.value)}
          onBlur={() => {
            const next = filterText.trim();
            const cur = (filterState?.blacklist ?? []).join("\n");
            if (next !== cur) void saveFilter({ blacklist: filterText });
          }}
        />
        <div className="set-desc">
          用 Lua pattern 而非正则：数字写 <code>%d</code>、空白写 <code>%s</code>、
          任意字符写 <code>.</code>、重复写 <code>+</code> / <code>*</code>。
          不支持 <code>\b</code>、<code>(?=)</code>、<code>{"{n,m}"}</code>。
          失去焦点时自动保存，下次加载弹幕生效。
        </div>
      </div>
      {filterNote && (
        <div className="set-row">
          <span className="set-desc">{filterNote}</span>
        </div>
      )}
    </>
  );
}
