/* Bangumi 扩展资料区块（原版经典/杂志详情页）：
   · 有有效 bgmSub 时展示平台/话数/评分/排名、制作班底、原名/别名、可选 1–10 分评分分布与收藏统计，
     并提供「纠正匹配 / 词条 / 官网」入口；
   · 若条目判定为动画但暂未匹配到，展示轻量级「重新匹配 / 手动匹配」提示条。 */
import type { BgmDetailMeta } from "./bgmMeta";

type Props = {
  meta: BgmDetailMeta | null;
  ratingCounts?: Record<string, number> | null;
  /** 是否在区块内展示 1–10 分评分分布（经典剧集顶部已有 RatingWidget，电影/杂志风开启） */
  showHistogram?: boolean;
  isAnime?: boolean;
  busy?: boolean;
  error?: string;
  onRetry?: () => void;
  onRematch?: () => void;
};

const SCORE_LEVELS = ["10", "9", "8", "7", "6", "5", "4", "3", "2", "1"] as const;

export function BgmDetailSection({
  meta,
  ratingCounts = null,
  showHistogram = false,
  isAnime = false,
  busy = false,
  error = "",
  onRetry,
  onRematch,
}: Props) {
  if (!meta) {
    if (!isAnime) return null;
    return (
      <div className="tmdb-sec bgm-detail-sec">
        <div className="bgm-detail-hd">
          <span className="tmdb-sec-t bgm-detail-title">Bangumi 资料</span>
          <div className="bgm-detail-hd-r">
            {onRetry && (
              <button type="button" className="bgm-rematch-btn" disabled={busy} onClick={onRetry}>
                {busy ? "匹配中…" : "重新匹配"}
              </button>
            )}
            {onRematch && (
              <button type="button" className="bgm-rematch-btn" onClick={onRematch}>
                手动匹配
              </button>
            )}
          </div>
        </div>
        <div className="bgm-empty-bar" title={error || undefined}>
          {busy ? "正在检索 Bangumi 资料…" : "暂未匹配到 Bangumi 条目，可重试或手动匹配"}
        </div>
      </div>
    );
  }

  const { name, staffRows, aliases, collection, platform, rank, score, votes, eps, bgmUrl, officialSite } = meta;
  const hasStats = collection.total > 0;
  const histRows =
    showHistogram && ratingCounts
      ? SCORE_LEVELS.map((k) => ({ score: k, count: Number(ratingCounts[k] ?? 0) || 0 }))
      : [];
  const histMax = histRows.reduce((m, r) => Math.max(m, r.count), 0);
  const hasHist = histMax > 0;
  const hasAny =
    staffRows.length > 0 ||
    hasStats ||
    hasHist ||
    rank != null ||
    Boolean(platform) ||
    Boolean(name) ||
    aliases.length > 0;
  if (!hasAny) return null;

  const statItems = [
    { label: "在看", value: collection.doing },
    { label: "想看", value: collection.wish },
    { label: "看过", value: collection.collect },
    { label: "搁置", value: collection.onHold },
    { label: "抛弃", value: collection.dropped },
  ].filter((x) => x.value > 0);

  return (
    <div className="tmdb-sec bgm-detail-sec">
      <div className="bgm-detail-hd">
        <div className="bgm-detail-hd-l">
          <span className="tmdb-sec-t bgm-detail-title">Bangumi 资料</span>
          <div className="bgm-detail-pills">
            {platform && <span className="bgm-pill">{platform}</span>}
            {eps > 0 && <span className="bgm-pill">{eps} 话</span>}
            {score != null && (
              <span className="bgm-pill score" title={votes > 0 ? `${votes} 人评分` : undefined}>
                {score.toFixed(1)} 分
              </span>
            )}
            {rank != null && <span className="bgm-pill rank">#{rank}</span>}
          </div>
        </div>
        <div className="bgm-detail-hd-r">
          {onRematch && (
            <button type="button" className="bgm-rematch-btn" onClick={onRematch}>
              纠正匹配
            </button>
          )}
          <a
            className="bgm-ext-link"
            href={bgmUrl}
            target="_blank"
            rel="noreferrer"
            onClick={(e) => e.stopPropagation()}
          >
            词条
          </a>
          {officialSite && (
            <a
              className="bgm-ext-link"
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

      {staffRows.length > 0 && (
        <div className="bgm-info-grid">
          {staffRows.map((row) => (
            <div key={row.label} className="bgm-info-item">
              <span className="bgm-info-k">{row.label}</span>
              <span className="bgm-info-v">{row.value}</span>
            </div>
          ))}
        </div>
      )}

      {(name || aliases.length > 0) && (
        <div className="bgm-names-box">
          {name && (
            <div className="bgm-name-row">
              <span className="bgm-info-k">原名</span>
              <span className="bgm-info-v">{name}</span>
            </div>
          )}
          {aliases.length > 0 && (
            <div className="bgm-name-row">
              <span className="bgm-info-k">别名</span>
              <span className="bgm-info-v">{aliases.slice(0, 6).join(" / ")}</span>
            </div>
          )}
        </div>
      )}

      {hasHist && (
        <div className="bgm-hist-box" aria-label="Bangumi 评分分布">
          <div className="bgm-hist-bars">
            {histRows.map((r) => {
              const pct = r.count > 0 ? Math.max(5, Math.round((r.count / histMax) * 100)) : 0;
              return (
                <div
                  key={r.score}
                  className="bgm-hist-col"
                  title={`${r.score} 分：${r.count.toLocaleString("zh-CN")} 人`}
                >
                  <div className="bgm-hist-track">
                    <span
                      className="bgm-hist-bar"
                      style={{ height: `${pct}%`, opacity: r.count > 0 ? 1 : 0 }}
                    />
                  </div>
                  <span className="bgm-hist-lbl">{r.score}</span>
                </div>
              );
            })}
          </div>
        </div>
      )}

      {hasStats && statItems.length > 0 && (
        <div className="bgm-coll-row" aria-label="Bangumi 收藏统计">
          {statItems.map((it) => (
            <div key={it.label} className="bgm-coll-chip">
              <span className="bgm-coll-k">{it.label}</span>
              <span className="bgm-coll-v">{it.value.toLocaleString("zh-CN")}</span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
