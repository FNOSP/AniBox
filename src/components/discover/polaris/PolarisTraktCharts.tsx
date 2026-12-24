/* Polaris 双栏榜单卡（.pw-disc-charts）：
   左「Trakt 实时热门剧集 Top 10」、右「Trakt 热门电影 Top 10」（2 列 × 5 行紧凑编号列表）。 */
import { Film as IcoFilm } from "@/components/icons";
import { tmdbImg } from "../../../lib/images";
import type { TmdbDiscoverItem } from "../../../types";

function ChartCard({
  title,
  sub,
  items,
  loading,
  libChecker,
  onOpen,
}: {
  title: string;
  sub: string;
  items: TmdbDiscoverItem[];
  loading: boolean;
  libChecker: (it: TmdbDiscoverItem) => boolean;
  onOpen: (it: TmdbDiscoverItem) => void;
}) {
  const top10 = items.slice(0, 10);
  const headArt = top10.find((x) => x.backdropPath || x.poster);
  const headImg = headArt ? tmdbImg(headArt.backdropPath || headArt.poster, "w780") : "";

  return (
    <div className="pdisc-chart">
      <div className="pdisc-chart-hd">
        {headImg && <img src={headImg} alt="" draggable={false} />}
        <div className="pdisc-chart-hd-t">
          <b>{title}</b>
          <small>{sub}</small>
        </div>
      </div>

      {loading && top10.length === 0 ? (
        <div className="pdisc-chart-empty">加载榜单中…</div>
      ) : top10.length === 0 ? (
        <div className="pdisc-chart-empty">暂无榜单数据</div>
      ) : (
        <div className="pdisc-chart-list">
          {top10.map((it, i) => {
            const p = tmdbImg(it.poster, "w185");
            const inLib = libChecker(it);
            return (
              <div
                key={it.tmdbId}
                className="pdisc-cr"
                role="button"
                tabIndex={0}
                onClick={() => onOpen(it)}
                onKeyDown={(e) => {
                  if (e.key === "Enter" || e.key === " ") {
                    e.preventDefault();
                    onOpen(it);
                  }
                }}
              >
                <span className="pdisc-cr-n">{i + 1}</span>
                <span className="pdisc-cr-p">
                  {p ? <img src={p} alt="" loading="lazy" draggable={false} /> : <IcoFilm size={14} />}
                </span>
                <div className="pdisc-cr-t">
                  <b>{it.title}</b>
                  <small>
                    {inLib ? "已在库" : it.year ? `${it.year} 年` : ""}
                    {it.genres?.length ? ` ${it.genres[0]}` : ""}
                  </small>
                </div>
                <span className="pdisc-cr-s">
                  {it.rating > 0 ? it.rating.toFixed(1) : "—"}
                </span>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

export function PolarisTraktCharts({
  shows,
  movies,
  loading,
  libChecker,
  onOpenShow,
  onOpenMovie,
}: {
  shows: TmdbDiscoverItem[];
  movies: TmdbDiscoverItem[];
  loading: boolean;
  libChecker: (it: TmdbDiscoverItem) => boolean;
  onOpenShow: (it: TmdbDiscoverItem) => void;
  onOpenMovie: (it: TmdbDiscoverItem) => void;
}) {
  return (
    <section className="pdisc-mod">
      <div className="pdisc-head">
        <h3 className="pdisc-title">Trakt 实时风向标</h3>
      </div>
      <div className="pdisc-charts">
        <ChartCard
          title="Trakt 热门剧集"
          sub="全球正在追看 Top 10"
          items={shows}
          loading={loading}
          libChecker={libChecker}
          onOpen={onOpenShow}
        />
        <ChartCard
          title="Trakt 热门电影"
          sub="全球正在观看 Top 10"
          items={movies}
          loading={loading}
          libChecker={libChecker}
          onOpen={onOpenMovie}
        />
      </div>
    </section>
  );
}
