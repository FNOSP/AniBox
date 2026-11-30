/* Bangumi 扩展资料区块：仅在检测到有效 bgmSub 详情数据时渲染。 */
import type { BgmDetailMeta } from "./bgmMeta";

type Props = {
  meta: BgmDetailMeta;
  onRematch?: () => void;
};

export function BgmDetailSection({ meta, onRematch }: Props) {
  const { staffRows, collection, platform, rank, score, votes, eps, bgmUrl, officialSite } = meta;
  const hasStats = collection.total > 0;
  const hasAny = staffRows.length > 0 || hasStats || rank != null || Boolean(platform);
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
