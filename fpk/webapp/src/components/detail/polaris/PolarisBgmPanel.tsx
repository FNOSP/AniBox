/* 新版影院详情页（Polaris）Bangumi 资料面板：
 * 仅在检测到有效 Bangumi 条目（bgmMeta）时渲染，统一采用新版暗色液态玻璃语言，
 * 聚合展示平台/话数/排名、制作班底、原名别名、热门标签、1–10 分评分分布与收藏统计，
 * 并提供「纠正匹配」与词条/官网入口。 */
import type { BgmTag } from "../../../types";
import type { BgmDetailMeta } from "../bgmMeta";

type Props = {
  meta: BgmDetailMeta | null;
  ratingCounts: Record<string, number> | null;
  tags: BgmTag[];
  isAnime?: boolean;
  busy?: boolean;
  error?: string;
  onRetry?: () => void;
  onRematch?: () => void;
};

const SCORE_LEVELS = ["10", "9", "8", "7", "6", "5", "4", "3", "2", "1"] as const;

export function PolarisBgmPanel({
  meta,
  ratingCounts,
  tags,
  isAnime = false,
  busy = false,
  error = "",
  onRetry,
  onRematch,
}: Props) {
  if (!meta) {
    if (!isAnime) return null;
    return (
      <section className="pdt-bgm" aria-label="Bangumi 资料">
        <div className="pdt-bgm-head">
          <div className="pdt-bgm-head-l">
            <span className="pdt-heading">Bangumi 资料</span>
          </div>
          <div className="pdt-bgm-head-r">
            {onRetry && (
              <button type="button" className="pdt-bgm-action" disabled={busy} onClick={onRetry}>
                {busy ? "匹配中…" : "重新匹配"}
              </button>
            )}
            {onRematch && (
              <button type="button" className="pdt-bgm-action" onClick={onRematch}>
                手动匹配
              </button>
            )}
          </div>
        </div>
        <div className="pdt-bgm-empty-bar" title={error || undefined}>
          {busy ? "正在检索 Bangumi 资料…" : "暂未匹配到 Bangumi 条目，可重试或手动匹配"}
        </div>
      </section>
    );
  }

  const {
    name,
    platform,
    eps,
    score,
    rank,
    votes,
    staffRows,
    aliases,
    officialSite,
    bgmUrl,
    collection,
  } = meta;

  const statItems = [
    { label: "在看", value: collection.doing },
    { label: "想看", value: collection.wish },
    { label: "看过", value: collection.collect },
    { label: "搁置", value: collection.onHold },
    { label: "抛弃", value: collection.dropped },
  ].filter((x) => x.value > 0);

  const histRows = ratingCounts
    ? SCORE_LEVELS.map((k) => ({
        score: k,
        count: Number(ratingCounts[k] ?? 0) || 0,
      }))
    : [];
  const histMax = histRows.reduce((m, r) => Math.max(m, r.count), 0);
  const hasHist = histMax > 0;
  const visibleTags = tags.filter((t) => String(t?.name ?? "").trim()).slice(0, 14);
  const hasRightCol = score != null || hasHist || statItems.length > 0;
  const hasLeftCol =
    staffRows.length > 0 || Boolean(name) || aliases.length > 0 || visibleTags.length > 0;

  if (!hasLeftCol && !hasRightCol) return null;

  return (
    <section className="pdt-bgm" aria-label="Bangumi 资料">
      <div className="pdt-bgm-head">
        <div className="pdt-bgm-head-l">
          <span className="pdt-heading">Bangumi 资料</span>
          <div className="pdt-bgm-pills">
            {platform && <span className="pdt-bgm-pill">{platform}</span>}
            {eps > 0 && <span className="pdt-bgm-pill">{eps} 话</span>}
            {rank != null && <span className="pdt-bgm-pill is-rank">#{rank}</span>}
          </div>
        </div>
        <div className="pdt-bgm-head-r">
          {onRematch && (
            <button type="button" className="pdt-bgm-action" onClick={onRematch}>
              纠正匹配
            </button>
          )}
          <a
            className="pdt-bgm-action"
            href={bgmUrl}
            target="_blank"
            rel="noreferrer"
            onClick={(e) => e.stopPropagation()}
          >
            词条
          </a>
          {officialSite && (
            <a
              className="pdt-bgm-action"
              href={officialSite}
              target="_blank"
              rel="noreferrer"
              onClick={(e) => e.stopPropagation()}
            >
              官网
            </a>
          )}
        </div>
      </div>

      <div className={`pdt-bgm-card${hasLeftCol && hasRightCol ? " has-two-cols" : ""}`}>
        {hasLeftCol && (
          <div className="pdt-bgm-left">
            {staffRows.length > 0 && (
              <div className="pdt-bgm-staff">
                {staffRows.map((row) => (
                  <div key={row.label} className="pdt-bgm-kv">
                    <span className="pdt-bgm-k">{row.label}</span>
                    <span className="pdt-bgm-v">{row.value}</span>
                  </div>
                ))}
              </div>
            )}

            {(name || aliases.length > 0) && (
              <div className="pdt-bgm-names">
                {name && (
                  <div className="pdt-bgm-name-row">
                    <span className="pdt-bgm-k">原名</span>
                    <span className="pdt-bgm-v">{name}</span>
                  </div>
                )}
                {aliases.length > 0 && (
                  <div className="pdt-bgm-name-row">
                    <span className="pdt-bgm-k">别名</span>
                    <span className="pdt-bgm-v">{aliases.slice(0, 6).join(" / ")}</span>
                  </div>
                )}
              </div>
            )}

            {visibleTags.length > 0 && (
              <div className="pdt-bgm-tags" aria-label="Bangumi 标签">
                {visibleTags.map((t) => (
                  <span key={t.name} className="pdt-bgm-tag">
                    <span>{t.name}</span>
                    {Number(t.count ?? 0) > 0 && (
                      <span className="pdt-bgm-tag-n">{Number(t.count).toLocaleString("zh-CN")}</span>
                    )}
                  </span>
                ))}
              </div>
            )}
          </div>
        )}

        {hasRightCol && (
          <div className="pdt-bgm-right">
            {(score != null || hasHist) && (
              <div className="pdt-bgm-scorebox">
                {score != null && (
                  <div className="pdt-bgm-score-top">
                    <div className="pdt-bgm-score-num">{score.toFixed(1)}</div>
                    <div className="pdt-bgm-score-meta">
                      {votes > 0 && <span>{votes.toLocaleString("zh-CN")} 人评分</span>}
                      {rank != null && <span className="pdt-bgm-score-rank">全站排名 #{rank}</span>}
                    </div>
                  </div>
                )}
                {hasHist && (
                  <div className="pdt-bgm-hist" aria-label="评分分布">
                    {histRows.map((r) => {
                      const pct = r.count > 0 ? Math.max(4, Math.round((r.count / histMax) * 100)) : 0;
                      return (
                        <div
                          key={r.score}
                          className="pdt-bgm-hist-col"
                          title={`${r.score} 分：${r.count.toLocaleString("zh-CN")} 人`}
                        >
                          <div className="pdt-bgm-hist-track">
                            <span
                              className="pdt-bgm-hist-bar"
                              style={{ height: `${pct}%`, opacity: r.count > 0 ? 1 : 0 }}
                            />
                          </div>
                          <span className="pdt-bgm-hist-lbl">{r.score}</span>
                        </div>
                      );
                    })}
                  </div>
                )}
              </div>
            )}

            {statItems.length > 0 && (
              <div className="pdt-bgm-coll" aria-label="收藏统计">
                {statItems.map((it) => (
                  <div key={it.label} className="pdt-bgm-coll-item">
                    <span className="pdt-bgm-coll-v">{it.value.toLocaleString("zh-CN")}</span>
                    <span className="pdt-bgm-coll-k">{it.label}</span>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
