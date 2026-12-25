import "../../styles/56-multi-ratings.css";
import type { MultiRatingItem, MultiRatingSource } from "./useMultiRatings";

type Props = {
  ratings: MultiRatingItem[];
  /** 本地已拿到的 TMDB 评分（当 MDBList 返回缺失 tmdb 项时自动补位） */
  fallbackTmdb?: number | null;
  fallbackTmdbVotes?: number;
  /** 样式变体：hero（深色全幅背景）| editorial（杂志双栏，自适应浅/深主题） */
  variant?: "hero" | "editorial";
};

function formatVotes(n: number): string {
  if (!Number.isFinite(n) || n <= 0) return "";
  if (n >= 10000) return `${(n / 10000).toFixed(n >= 100000 ? 0 : 1)} 万`;
  return n.toLocaleString("zh-CN");
}

function formatScore(item: MultiRatingItem): string {
  switch (item.source) {
    case "tmdb":
    case "imdb":
    case "letterboxd":
      return item.value.toFixed(1);
    case "tomatoes":
    case "trakt":
      return `${Math.round(item.value)}%`;
  }
}

function formatTitle(item: MultiRatingItem): string {
  const votesText = item.votes > 0 ? `（${formatVotes(item.votes)} 人评分）` : "";
  switch (item.source) {
    case "tmdb":
      return `TMDB ${item.value.toFixed(1)} / 10${votesText}`;
    case "imdb":
      return `IMDb ${item.value.toFixed(1)} / 10${votesText}`;
    case "tomatoes":
      return `烂番茄新鲜度 ${Math.round(item.value)}%${votesText}`;
    case "letterboxd":
      return `Letterboxd ${item.value.toFixed(1)} / 5${votesText}`;
    case "trakt":
      return `Trakt ${Math.round(item.value)}%${votesText}`;
  }
}

function RatingIcon({ source, value }: { source: MultiRatingSource; value: number }) {
  switch (source) {
    case "tmdb":
      return (
        <svg className="mrb-ico mrb-ico-tmdb" viewBox="0 0 28 18" aria-hidden="true">
          <defs>
            <linearGradient id="mrb-tmdb-g" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stopColor="#90cea1" />
              <stop offset="100%" stopColor="#01b4e4" />
            </linearGradient>
          </defs>
          <rect x="0.5" y="1" width="27" height="16" rx="3.5" fill="url(#mrb-tmdb-g)" />
          <text
            x="14"
            y="11.8"
            textAnchor="middle"
            fontSize="7.4"
            fontWeight="800"
            letterSpacing="0.2"
            fill="#032541"
          >
            TMDB
          </text>
        </svg>
      );
    case "imdb":
      return (
        <svg className="mrb-ico mrb-ico-imdb" viewBox="0 0 30 18" aria-hidden="true">
          <rect x="0.5" y="1" width="29" height="16" rx="3.5" fill="#f5c518" />
          <text
            x="15"
            y="12.2"
            textAnchor="middle"
            fontSize="8.8"
            fontWeight="900"
            letterSpacing="-0.2"
            fill="#121212"
          >
            IMDb
          </text>
        </svg>
      );
    case "tomatoes": {
      const rotten = value < 60;
      if (rotten) {
        return (
          <svg className="mrb-ico mrb-ico-rt" viewBox="0 0 18 18" aria-hidden="true">
            <path
              d="M9 2.2c1.1 1.6 3.2.5 3.6 2.1.4 1.5 2.7 1.3 2.7 3.1 0 1.4-1.5 2.2-1.2 3.7.3 1.6-1.3 2.8-2.7 2.4-1.2-.3-2 1.3-3.4 1.1-1.4-.2-1.9-1.7-3.2-1.6-1.5.1-2.5-1.4-1.7-2.7.8-1.2-.8-2.4-.1-3.7.7-1.2 2.4-.9 3.1-2.2.6-1.1 1.9-3.1 2.9-2.2z"
              fill="#62c532"
            />
            <circle cx="7.4" cy="8.2" r="1.1" fill="#2c6f12" opacity="0.45" />
            <circle cx="11.2" cy="10.4" r="1.3" fill="#2c6f12" opacity="0.4" />
          </svg>
        );
      }
      return (
        <svg className="mrb-ico mrb-ico-rt" viewBox="0 0 18 18" aria-hidden="true">
          <circle cx="9" cy="10.4" r="6.4" fill="#fa320a" />
          <ellipse cx="6.8" cy="8.4" rx="1.5" ry="1" transform="rotate(-24 6.8 8.4)" fill="#ff8469" opacity="0.55" />
          <path
            d="M9 4.5c-.6-1.4-2.1-2.1-3.3-1.8 1 .8 1.4 1.6 1.2 2.4-1.2-.3-2.4 0-3.1.8 1.2.1 2.2.5 2.7 1.2.8-.8 1.7-1.2 2.5-1.2s1.7.4 2.5 1.2c.5-.7 1.5-1.1 2.7-1.2-.7-.8-1.9-1.1-3.1-.8-.2-.8.2-1.6 1.2-2.4-1.2-.3-2.7.4-3.3 1.8z"
            fill="#2aa83a"
          />
          <path d="M9 1.7v3" stroke="#2aa83a" strokeWidth="1.4" strokeLinecap="round" />
        </svg>
      );
    }
    case "letterboxd":
      return (
        <svg className="mrb-ico mrb-ico-lb" viewBox="0 0 20 20" aria-hidden="true">
          <circle cx="10" cy="10" r="9.2" fill="#181c22" />
          <circle cx="5.7" cy="10" r="2.75" fill="#ff8000" />
          <circle cx="10" cy="10" r="2.75" fill="#00e054" />
          <circle cx="14.3" cy="10" r="2.75" fill="#40bcf4" />
        </svg>
      );
    case "trakt":
      return (
        <svg className="mrb-ico mrb-ico-trakt" viewBox="0 0 20 20" aria-hidden="true">
          <defs>
            <linearGradient id="mrb-trakt-g" x1="0" y1="1" x2="1" y2="0">
              <stop offset="0%" stopColor="#ed1c24" />
              <stop offset="100%" stopColor="#9f42c6" />
            </linearGradient>
          </defs>
          <circle cx="10" cy="10" r="9.2" fill="url(#mrb-trakt-g)" />
          <path
            d="M6.2 10.3l2.6 2.6 5.4-5.6"
            fill="none"
            stroke="#ffffff"
            strokeWidth="2.1"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
      );
  }
}

export function MultiRatingsBar({
  ratings,
  fallbackTmdb,
  fallbackTmdbVotes = 0,
  variant = "hero",
}: Props) {
  if (!ratings.length) return null;

  const list = [...ratings];
  const hasTmdb = list.some((r) => r.source === "tmdb");
  if (!hasTmdb && fallbackTmdb != null && fallbackTmdb > 0) {
    list.unshift({
      source: "tmdb",
      value: fallbackTmdb,
      votes: fallbackTmdbVotes,
    });
  }

  return (
    <div className={`mrb-bar mrb-${variant}`} role="list" aria-label="多平台评分">
      {list.map((item) => (
        <span className="mrb-item" role="listitem" key={item.source} title={formatTitle(item)}>
          <RatingIcon source={item.source} value={item.value} />
          <span className="mrb-val">{formatScore(item)}</span>
        </span>
      ))}
    </div>
  );
}
