/** [lc-2629] 「资源搜索」tab：PanHub 聚合搜索 + 热搜 + 结果卡片墙。
 *
 *  设计取舍（对照 BoxPlayer 的 PageGlobalSearch / PanHub*）：
 *   · **不做流式增量**：我们把「71 插件 + 111 频道」并在后端一次并发，6–7s 出全量。
 *     上游的流式（每个插件一个请求）在浏览器里要发 180+ 个请求，收益只是「先看到几条」，
 *     代价是并发上限、重复渲染、中断管理，不划算。
 *   · **保留热搜标签云的位置**，但用普通标签行渲染（上游那个 3D 球要引第三方
 *     TagCloud 库，且中文标签在小球里挤成一坨）。
 *   · **结果按平台分组 + 卡片网格**：与上游一致（分组色条 + 标题 + 时间 + 提取码 +
 *     复制/浏览器打开）。上游的「保存到网盘」按钮我们不做 —— 网盘侧没有转存命令，
 *     摆个假按钮不如不摆（NOT IMPLEMENTED，见后端模块头）。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check,
  Copy,
  ExternalLink,
  Flame,
  Link2,
  Loader2,
  Lock,
  RefreshCw,
  Search,
  X,
} from "lucide-react";
import { hotSearches, searchResources } from "./api";
import {
  platformColor,
  platformName,
  sortPlatformKeys,
  totalLinks,
  type HotSearch,
  type ResourceLink,
  type ResourcePlatforms,
} from "./types";

/** 相对时间（上游 datetime 常见「今天/昨天/N 天前」，卡片上比绝对日期好读）。 */
function relativeDate(iso?: string): string {
  if (!iso) return "";
  const t = Date.parse(iso);
  if (!Number.isFinite(t)) return iso;
  const days = Math.floor((Date.now() - t) / 86_400_000);
  if (days <= 0) return "今天";
  if (days === 1) return "昨天";
  if (days < 30) return `${days} 天前`;
  if (days < 365) return `${Math.floor(days / 30)} 个月前`;
  const d = new Date(t);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;
}

/** 链接归属平台（用于卡片上那行小字）：磁力直接写「磁力下载」，否则取域名。 */
function hostOf(url: string): string {
  if (/^magnet:/i.test(url)) return "磁力下载";
  if (/^ed2k:/i.test(url)) return "电驴链接";
  try {
    return new URL(url).host.replace(/^www\./, "");
  } catch {
    return url.split("/")[0] || "分享链接";
  }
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
  const abortRef = useRef(0);

  useEffect(() => {
    void hotSearches(25).then(setHot);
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
                          target="_blank"
                          rel="noreferrer noopener nofollow"
                          title={item.url}
                        >
                          <span className="rs-card-host">{hostOf(item.url)}</span>
                          <span className="rs-card-title">{item.note || item.url}</span>
                          {isMagnet(item.url) ? (
                            <Link2 size={13} className="rs-card-ico" />
                          ) : (
                            <ExternalLink size={13} className="rs-card-ico" />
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
