/** [lc-2629] 「资源搜索」tab：PanHub 聚合搜索 + 热搜 + 结果卡片墙。
 *
 *  设计取舍（对照 BoxPlayer 的 PageGlobalSearch / PanHub*）：
 *   · **不做流式增量**：我们把「71 插件 + 111 频道」并在后端一次并发，6–7s 出全量。
 *     上游的流式（每个插件一个请求）在浏览器里要发 180+ 个请求，收益只是「先看到几条」，
 *     代价是并发上限、重复渲染、中断管理，不划算。
 *   · **保留热搜标签云的位置**，但用普通标签行渲染（上游那个 3D 球要引第三方
 *     TagCloud 库，且中文标签在小球里挤成一坨）。
 *   · **结果按平台分组 + 卡片网格**：与上游一致（分组色条 + 标题 + 时间 + 提取码 +
 *     复制/打开）。上游的「保存到网盘」按钮我们不做 —— 网盘侧没有转存命令，
 *     摆个假按钮不如不摆（NOT IMPLEMENTED，见后端模块头）。
 *
 *  [lc-2633] **点开分享页走软件内嵌视图**（用户明确要求「搜索出来也能在软件浏览器里打开，
 *  不要弹外置浏览器」）：复用 `InlineSiteView`（就是「资源站点」tab 用的那个原生子
 *  webview）。`magnet:` / `ed2k:` 不是网页，仍按原样交给系统协议处理（磁力客户端）。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ArrowUpRight,
  Check,
  Copy,
  Flame,
  Link2,
  Loader2,
  Lock,
  RefreshCw,
  Search,
  X,
} from "@/components/icons";
import { hotSearches, prewarmSources, searchResources } from "./api";
import { InlineSiteView } from "./InlineSiteView";
import {
  isWebUrl,
  linkHost,
  platformColor,
  platformName,
  sortPlatformKeys,
  totalLinks,
  type HotSearch,
  type ResourceLink,
  type ResourcePlatforms,
} from "./types";

/** 早于这个时间的一律当「无时间」：上游偶有 Go 零值时间（`0001-01-01T00:00:00Z`）
 *  这类占位脏值，不拦的话会被格式化成「1-01」这种看不懂的文字。 */
const MIN_PLAUSIBLE_MS = Date.UTC(1980, 0, 1);

/** 相对时间（上游 datetime 常见「今天/昨天/N 天前」，卡片上比绝对日期好读）。
 *
 *  [lc-2636] 排序改由后端做（每个平台内按时间降序），前端只负责显示，不重排。
 */
function relativeDate(iso?: string): string {
  if (!iso) return "";
  const t = Date.parse(iso);
  if (!Number.isFinite(t)) return "";
  if (t < MIN_PLAUSIBLE_MS) return "";
  const days = Math.floor((Date.now() - t) / 86_400_000);
  if (days <= 0) return "今天";
  if (days === 1) return "昨天";
  if (days < 30) return `${days} 天前`;
  if (days < 365) return `${Math.floor(days / 30)} 个月前`;
  const d = new Date(t);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;
}

function isMagnet(url: string): boolean {
  return /^magnet:/i.test(url);
}

/** 从 URL 里猜提取码（上游有的把 `?pwd=xxxx` 拼在链接里，password 字段是空的）。 */
function passwordOf(item: ResourceLink): string {
  if (item.password) return item.password;
  const m = item.url.match(/[?&#]pwd=([0-9a-zA-Z]{4,8})/i);
  return m?.[1] ?? "";
}

type Props = {
  /** 外部塞进来的搜索词（例如从详情页「找资源」跳过来）。 */
  initialQuery?: string;
  onToast: (msg: string) => void;
};

/** 正在内嵌查看的分享页。 */
type Viewing = { title: string; url: string };

export function ResourceSearchPane({ initialQuery = "", onToast }: Props) {
  const [keyword, setKeyword] = useState(initialQuery);
  const [committed, setCommitted] = useState(initialQuery.trim());
  const [platforms, setPlatforms] = useState<ResourcePlatforms>({});
  const [loading, setLoading] = useState(false);
  const [elapsed, setElapsed] = useState(0);
  const [error, setError] = useState("");
  const [searched, setSearched] = useState(false);
  const [hot, setHot] = useState<HotSearch[]>([]);
  const [copied, setCopied] = useState("");
  const [activePlatform, setActivePlatform] = useState("all");
  /** [lc-2633] 内嵌查看中的分享页（用户要求「不要弹外置浏览器」）。 */
  const [viewing, setViewing] = useState<Viewing | null>(null);
  const abortRef = useRef(0);

  useEffect(() => {
    void hotSearches(25).then(setHot);
    // [lc-2636] 与热搜并行预热源列表：`/health` 的 0.8–1.3s 不能与搜索并发
    // （得先有源列表才能发搜索），只能串在搜索前面。放在这里就等于把它挪到
    // 「用户还在读热搜 / 打字」的空档里。
    void prewarmSources();
  }, []);

  useEffect(() => {
    if (initialQuery.trim()) {
      setKeyword(initialQuery);
      setCommitted(initialQuery.trim());
    }
  }, [initialQuery]);

  const run = useCallback(
    async (raw: string) => {
      const kw = raw.trim();
      if (!kw) {
        setPlatforms({});
        setSearched(false);
        setError("");
        return;
      }
      const seq = ++abortRef.current;
      setLoading(true);
      setError("");
      setSearched(true);
      setPlatforms({});
      setActivePlatform("all");
      const t0 = Date.now();
      try {
        const r = await searchResources(kw);
        if (seq !== abortRef.current) return;
        setPlatforms(r.platforms);
        setElapsed(Date.now() - t0);
        if (r.total === 0) setError("没有搜到结果，换个关键词试试（上游索引覆盖不稳定）");
      } catch (e) {
        if (seq !== abortRef.current) return;
        setError(String(e).replace(/^Error:\s*/, "") || "搜索失败");
      } finally {
        if (seq === abortRef.current) setLoading(false);
      }
    },
    [],
  );

  const total = useMemo(() => totalLinks(platforms), [platforms]);
  const platformKeys = useMemo(() => sortPlatformKeys(Object.keys(platforms)), [platforms]);
  const shownKeys = useMemo(
    () => (activePlatform === "all" ? platformKeys : platformKeys.filter((k) => k === activePlatform)),
    [platformKeys, activePlatform],
  );

  const copy = useCallback(
    async (text: string, label: string) => {
      try {
        await navigator.clipboard.writeText(text);
        setCopied(text);
        onToast(`${label}已复制`);
        window.setTimeout(() => setCopied((c) => (c === text ? "" : c)), 1500);
      } catch {
        onToast("复制失败，请手动选中");
      }
    },
    [onToast],
  );

  function submit() {
    const kw = keyword.trim();
    if (kw === committed && searched) return;
    setCommitted(kw);
    void run(kw);
  }

  function reset() {
    abortRef.current++;
    setKeyword("");
    setCommitted("");
    setPlatforms({});
    setSearched(false);
    setError("");
    setLoading(false);
    setActivePlatform("all");
  }

  // ── 内嵌查看分享页（子 webview 由 InlineSiteView 建/复用）──
  // 早返回而不是叠在结果上：子 webview 画在 WebView2 之上，会整块盖住结果区，
  // 留个「看不见的列表」在下面既费渲染又容易让人误以为还能点。搜索结果状态保留在
  // 本组件的 state 里，关闭视图即原样回到结果列表。
  if (viewing) {
    return (
      <div className="rs-pane">
        <InlineSiteView
          title={viewing.title}
          url={viewing.url}
          onClose={() => setViewing(null)}
          onToast={onToast}
        />
      </div>
    );
  }

  return (
    <div className="rs-pane">
      {/* 搜索框 + 热搜 */}
      <div className="rs-hero">
        <div className="rs-searchrow">
          <Search size={17} strokeWidth={1.9} className="rs-search-ico" />
          <input
            value={keyword}
            onChange={(e) => setKeyword(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter") submit();
            }}
            placeholder="搜索全网公开网盘资源，回车开始"
            spellCheck={false}
            aria-label="资源搜索关键词"
          />
          {keyword && (
            <button type="button" className="rs-clear" title="清空" onClick={reset}>
              <X size={15} strokeWidth={2} />
            </button>
          )}
          <button type="button" className="rs-go" onClick={submit} disabled={loading || !keyword.trim()}>
            {loading ? <Loader2 size={15} className="rs-spin" /> : <Search size={15} />}
            {loading ? "搜索中" : "搜索"}
          </button>
        </div>

        {/* 热门标签只在「还没搜过」时展示：搜出结果后它只是占一整行空间，
            且用户此刻要的是结果，不是发现新词（用 × 清空后才回来）。 */}
        {hot.length > 0 && !searched && (
          <div className="rs-hot">
            <span className="rs-hot-head">
              <Flame size={13} strokeWidth={1.9} />
              热门
            </span>
            {hot.slice(0, 18).map((h) => (
              <button
                key={h.term}
                type="button"
                className="rs-hot-tag"
                onClick={() => {
                  setKeyword(h.term);
                  setCommitted(h.term);
                  void run(h.term);
                }}
              >
                {h.term}
              </button>
            ))}
          </div>
        )}
      </div>

      {/* 状态条：平台筛选 + 计数 */}
      {searched && (
        <div className="rs-bar">
          {platformKeys.length > 0 && (
            <div className="rs-filters">
              <button
                type="button"
                className={`rs-chip${activePlatform === "all" ? " on" : ""}`}
                onClick={() => setActivePlatform("all")}
              >
                全部 <em>{total}</em>
              </button>
              {platformKeys.map((k) => (
                <button
                  key={k}
                  type="button"
                  className={`rs-chip${activePlatform === k ? " on" : ""}`}
                  onClick={() => setActivePlatform(k)}
                  style={{ ["--pc" as string]: platformColor(k) }}
                >
                  <i className="rs-chip-dot" />
                  {platformName(k)} <em>{platforms[k]?.length ?? 0}</em>
                </button>
              ))}
            </div>
          )}
          <div className="rs-meta">
            {!loading && total > 0 && (
              <span>
                {total} 条结果 · 用时 {(elapsed / 1000).toFixed(1)}s
              </span>
            )}
            {searched && !loading && (
              <button type="button" className="rs-again" title="重新搜索" onClick={() => void run(committed)}>
                <RefreshCw size={13} />
                重搜
              </button>
            )}
          </div>
        </div>
      )}

      {/* 结果区 */}
      <div className="rs-body">
        {loading && (
          <div className="rs-loading">
            <Loader2 size={22} className="rs-spin" />
            <p>正在聚合 71 个插件源与 111 个频道源…</p>
            <span>首次通常 6–8 秒，请稍候</span>
          </div>
        )}

        {!loading && error && (
          <div className="rs-empty">
            <p>{error}</p>
            {committed && (
              <button type="button" className="rs-btn" onClick={() => void run(committed)}>
                <RefreshCw size={14} /> 重试
              </button>
            )}
          </div>
        )}

        {!loading && !error && !searched && (
          <div className="rs-empty rs-empty-idle">
            <Link2 size={26} strokeWidth={1.5} />
            <p>搜一次全网网盘资源</p>
            <span>聚合阿里云盘、夸克、百度、115、迅雷等平台的公开分享</span>
          </div>
        )}

        {!loading &&
          !error &&
          shownKeys.map((key) => {
            const items = platforms[key] ?? [];
            if (!items.length) return null;
            return (
              <section className="rs-group" key={key}>
                <header className="rs-group-head">
                  <span className="rs-group-mark" style={{ background: platformColor(key) }} />
                  <h4>{platformName(key)}</h4>
                  <em>{items.length}</em>
                </header>
                <div className="rs-grid">
                  {items.map((item) => {
                    const pwd = passwordOf(item);
                    const copiedNow = copied === item.url;
                    return (
                      <article className="rs-card" key={item.url} style={{ ["--pc" as string]: platformColor(key) }}>
                        <a
                          className="rs-card-main"
                          href={item.url}
                          /* [lc-2633] 分享页走**软件内嵌视图**（用户要求「不要弹外置浏览器」）。
                             仍保留 href 以便右键「复制链接地址」、中键/悬停看状态栏；
                             普通左键一律 preventDefault 后委托给内嵌视图。
                              `target` 必须保留 `_blank`：一旦去掉，Ctrl/中键点击会让
                             **主窗整页跳走**（应用 UI 被外部页面替换）；保留则走系统浏览器，
                             正好是「用户主动要求外链」时的合理出口。
                              磁力/电驴不是网页，进不了子 webview —— 保持原样交给系统协议。 */
                          target="_blank"
                          rel="noreferrer noopener nofollow"
                          onClick={(e) => {
                            if (!isWebUrl(item.url)) return;
                            if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || e.button !== 0) return;
                            e.preventDefault();
                            setViewing({ title: item.note || linkHost(item.url), url: item.url });
                          }}
                          title={item.url}
                        >
                          <span className="rs-card-host">{linkHost(item.url)}</span>
                          <span className="rs-card-title">{item.note || item.url}</span>
                          {/* [lc-2633] 图标语义要跟实际行为一致：网页走软件内嵌打开，
                              不再是「外链」；磁力保持 Link2（不是网页）。 */}
                          {isMagnet(item.url) ? (
                            <Link2 size={13} className="rs-card-ico" />
                          ) : (
                            <ArrowUpRight size={13} className="rs-card-ico" />
                          )}
                        </a>
                        <footer className="rs-card-foot">
                          <span className="rs-card-meta">
                            {item.datetime && <span className="rs-tag">{relativeDate(item.datetime)}</span>}
                            {pwd && (
                              <span className="rs-tag rs-tag-pwd">
                                <Lock size={11} strokeWidth={1.9} />
                                {pwd}
                              </span>
                            )}
                          </span>
                          <span className="rs-card-acts">
                            {pwd && (
                              <button
                                type="button"
                                className="rs-act"
                                title="复制提取码"
                                onClick={() => void copy(pwd, "提取码")}
                              >
                                <Lock size={13} strokeWidth={1.9} />
                              </button>
                            )}
                            <button
                              type="button"
                              className={`rs-act${copiedNow ? " done" : ""}`}
                              title={copiedNow ? "已复制" : "复制链接"}
                              onClick={() => void copy(item.url, "链接")}
                            >
                              {copiedNow ? <Check size={13} strokeWidth={2.2} /> : <Copy size={13} strokeWidth={1.9} />}
                            </button>
                          </span>
                        </footer>
                      </article>
                    );
                  })}
                </div>
              </section>
            );
          })}
      </div>
    </div>
  );
}
