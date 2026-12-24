/* 「手动匹配」页签视图：单行搜索栏 + 带封面/简介/评分的候选卡片网格。 */
import { useEffect, useState } from "react";
import {
  Check as IcoCheckL,
  Film as IcoFilmL,
  Loader2 as IcoLoaderL,
  Search as IcoSearchL,
  Star as IcoStarL,
  Tv as IcoTvL,
  X as IcoXL,
} from "@/components/icons";
import {
  hitTypeLabel,
  hitYear,
  type HitDisplayMeta,
  type ScrapHit,
  type ScrapSource,
} from "./scrapMatch";

function HitPoster({
  poster,
  fallbackPoster,
  isMovie,
  enriching,
  selected,
}: {
  poster?: string;
  fallbackPoster?: string;
  isMovie: boolean;
  enriching: boolean;
  selected: boolean;
}) {
  const [src, setSrc] = useState(poster || "");
  const [usedFallback, setUsedFallback] = useState(false);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    setSrc(poster || "");
    setUsedFallback(false);
    setFailed(false);
  }, [poster, fallbackPoster]);

  const handleError = () => {
    if (!usedFallback && fallbackPoster && fallbackPoster !== src) {
      setUsedFallback(true);
      setSrc(fallbackPoster);
      return;
    }
    setFailed(true);
  };

  const showImg = Boolean(src) && !failed;
  const showSkel = !showImg && enriching;

  return (
    <div className={`me-poster${showSkel ? " is-loading" : ""}`}>
      {showImg ? (
        <img src={src} alt="" loading="lazy" draggable={false} onError={handleError} />
      ) : showSkel ? (
        <span className="me-poster-skel" aria-hidden="true" />
      ) : (
        <span className="me-poster-empty" aria-hidden="true">
          {isMovie ? <IcoFilmL size={20} strokeWidth={1.6} /> : <IcoTvL size={20} strokeWidth={1.6} />}
        </span>
      )}
      {selected && (
        <span className="me-poster-check" aria-hidden="true">
          <IcoCheckL size={12} strokeWidth={2.8} />
        </span>
      )}
    </div>
  );
}

export function MetaMatchTab({
  source,
  onSourceChange,
  keyword,
  onKeywordChange,
  onSearch,
  searching,
  enriching,
  hits,
  displayMetas,
  selectedIndex,
  onSelect,
  onApplySelected,
  applying,
  isEpisode,
  season,
  episode,
  onSeasonChange,
  onEpisodeChange,
  targetType,
}: {
  source: ScrapSource;
  onSourceChange: (s: ScrapSource) => void;
  keyword: string;
  onKeywordChange: (k: string) => void;
  onSearch: () => void;
  searching: boolean;
  enriching: boolean;
  hits: ScrapHit[] | null;
  displayMetas: HitDisplayMeta[];
  selectedIndex: number;
  onSelect: (idx: number) => void;
  onApplySelected: (idx: number) => void;
  applying: boolean;
  isEpisode: boolean;
  season: number;
  episode: number;
  onSeasonChange: (n: number) => void;
  onEpisodeChange: (n: number) => void;
  targetType: "Movie" | "TV";
}) {
  const placeholder =
    source === "title" ? "输入片名" : source === "tmdb_id" ? "输入 TMDB ID（如 12345）" : "输入 IMDB ID（如 tt1234567）";

  return (
    <div className="me-match">
      <div className="me-search-bar">
        <select
          className="me-select"
          aria-label="搜索方式"
          value={source}
          onChange={(e) => onSourceChange(e.target.value as ScrapSource)}
        >
          <option value="title">按标题</option>
          <option value="tmdb_id">TMDB ID</option>
          <option value="imdb_id">IMDB ID</option>
        </select>

        <div className="me-input-wrap">
          <input
            className="me-input"
            value={keyword}
            onChange={(e) => onKeywordChange(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !searching && keyword.trim()) onSearch();
            }}
            placeholder={placeholder}
            autoFocus
          />
          {keyword && (
            <button
              type="button"
              className="me-input-clear"
              aria-label="清空"
              onClick={() => onKeywordChange("")}
            >
              <IcoXL size={13} strokeWidth={2} />
            </button>
          )}
        </div>

        <button
          type="button"
          className="me-btn me-btn-search"
          disabled={searching || !keyword.trim()}
          onClick={onSearch}
        >
          {searching ? (
            <IcoLoaderL size={14} strokeWidth={2} className="me-spin" />
          ) : (
            <IcoSearchL size={14} strokeWidth={2} />
          )}
          <span>{searching ? "搜索中" : "搜索"}</span>
        </button>
      </div>

      {isEpisode && (
        <div className="me-ep-bar">
          <label className="me-ep-field">
            <span>目标季</span>
            <input
              type="number"
              min={0}
              value={season}
              onChange={(e) => onSeasonChange(Math.max(0, Number(e.target.value) || 0))}
            />
          </label>
          <label className="me-ep-field">
            <span>目标集</span>
            <input
              type="number"
              min={0}
              value={episode}
              onChange={(e) => onEpisodeChange(Math.max(0, Number(e.target.value) || 0))}
            />
          </label>
        </div>
      )}

      {searching ? (
        <div className="me-hit-grid" aria-busy="true">
          {[0, 1, 2, 3].map((k) => (
            <div className="me-hit-card is-skeleton" key={k}>
              <div className="me-poster is-loading">
                <span className="me-poster-skel" />
              </div>
              <div className="me-hit-body">
                <span className="me-skel-line w-75" />
                <span className="me-skel-line w-45" />
                <span className="me-skel-line w-90" />
                <span className="me-skel-line w-60" />
              </div>
            </div>
          ))}
        </div>
      ) : hits === null ? (
        <div className="me-empty">
          <IcoSearchL size={24} strokeWidth={1.6} />
          <span>输入片名或编号后点击搜索</span>
        </div>
      ) : hits.length === 0 ? (
        <div className="me-empty">
          <IcoFilmL size={24} strokeWidth={1.6} />
          <span>未找到匹配影片，请调整关键词或切换搜索方式</span>
        </div>
      ) : (
        <>
          <div className="me-results-head">
            <span>{hits.length} 个匹配结果</span>
            {enriching && (
              <span className="me-enrich-tip">
                <IcoLoaderL size={12} strokeWidth={2} className="me-spin" />
                <span>补全封面中</span>
              </span>
            )}
          </div>
          <div className="me-hit-grid" role="listbox" aria-label="匹配结果">
            {hits.map((h, i) => {
              const meta = displayMetas[i] ?? {};
              const selected = selectedIndex === i;
              const typeText = hitTypeLabel(h.type || targetType);
              const yearText = meta.year || hitYear(h);
              const seasonsCount = typeof h.number_of_seasons === "number" && h.number_of_seasons > 0 ? h.number_of_seasons : 0;
              const isMovie = String(h.type || targetType).toLowerCase() === "movie";
              const titleText = String(h.title ?? "").trim() || "未命名";
              const showOrig = Boolean(meta.originalTitle && meta.originalTitle !== titleText);

              return (
                <button
                  key={`${h.source_id || "hit"}-${i}`}
                  type="button"
                  role="option"
                  aria-selected={selected}
                  disabled={applying}
                  className={`me-hit-card${selected ? " is-selected" : ""}`}
                  onClick={() => onSelect(i)}
                  onDoubleClick={() => {
                    onSelect(i);
                    onApplySelected(i);
                  }}
                  title={h.source_id ? `${titleText} (${h.source_id})` : titleText}
                >
                  <HitPoster
                    poster={meta.poster}
                    fallbackPoster={meta.fallbackPoster}
                    isMovie={isMovie}
                    enriching={enriching}
                    selected={selected}
                  />
                  <div className="me-hit-body">
                    <div className="me-hit-title">{titleText}</div>
                    {showOrig && <div className="me-hit-orig">{meta.originalTitle}</div>}
                    <div className="me-hit-tags">
                      {typeText && <span className="me-chip">{typeText}</span>}
                      {yearText && <span className="me-meta-item">{yearText}</span>}
                      {seasonsCount > 0 && <span className="me-meta-item">{seasonsCount} 季</span>}
                      {typeof meta.rating === "number" && meta.rating > 0 && (
                        <span className="me-meta-rating">
                          <IcoStarL size={11} strokeWidth={2} className="fill" />
                          <span>{meta.rating.toFixed(1)}</span>
                        </span>
                      )}
                    </div>
                    {meta.overview ? (
                      <p className="me-hit-overview">{meta.overview}</p>
                    ) : h.source_id ? (
                      <span className="me-hit-id">{h.source_id}</span>
                    ) : null}
                  </div>
                </button>
              );
            })}
          </div>
        </>
      )}
    </div>
  );
}
