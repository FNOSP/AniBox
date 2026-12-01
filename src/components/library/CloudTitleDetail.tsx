/** [lc-2579] 网盘「剧」详情页（独立组件，不进 DetailView）。
 *
 *  为什么独立：
 *    · `DetailView.tsx` 有 2000+ 行、深度耦合飞牛的 `get_item_detail / season/list /
 *      episode/list` 三条命令，往里加网盘分支会同时污染两条链路；
 *    · 网盘条目的数据面简单得多（本地索引 + TMDB 元数据），另起一页反而更清楚；
 *    · 这也符合项目「不往旧大文件里继续追加」的硬规定。
 *
 *  视觉遵循用户级 UI 规范：
 *    · 只有 3 个字号层级；颜色全走 tokens；圆角与既有卡片同心；
 *    · 不用「·」当分隔符；不进不必要的解释性文案；
 *    · 动画 ease-out 250ms 进入，支持 reduced-motion。
 */
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { MediaItem } from "../../types";
import {
  fetchTitle,
  playCloudFile,
  posterUrl,
  type CloudLibItem,
  type CloudMeta,
} from "../../lib/cloudLibrary";
import { parseCloudGuid } from "../../lib/cloudAdapter";
import { CloudEpisodePicker } from "./CloudLibraryView";

export function CloudTitleDetail({
  base,
  rootName,
  onBack,
}: {
  base: MediaItem;
  /** [lc-2585] 当前媒体根：同名作品在不同库里可能都存在，取详情要限定目录 */
  rootName?: string;
  onBack: () => void;
}) {
  const parsed = useMemo(() => parseCloudGuid(base.guid), [base.guid]);
  const [meta, setMeta] = useState<CloudMeta | null>(null);
  const [files, setFiles] = useState<CloudLibItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState("");
  const [playErr, setPlayErr] = useState("");
  // 竞态：base 变了旧回包不能覆盖
  const seq = useRef(0);

  useEffect(() => {
    if (!parsed) {
      setErr("网盘条目标识无效");
      setLoading(false);
      return;
    }
    const mine = ++seq.current;
    setLoading(true);
    setErr("");
    fetchTitle(parsed.provider, parsed.title, base.tmdb_id, rootName)
      .then((r) => {
        if (mine !== seq.current) return;
        setMeta(r.meta);
        setFiles(r.files);
      })
      .catch((e) => {
        if (mine === seq.current) setErr(String(e));
      })
      .finally(() => {
        if (mine === seq.current) setLoading(false);
      });
  }, [parsed, base.tmdb_id, rootName]);

  const play = useCallback(
    async (f: CloudLibItem) => {
      if (!parsed) return;
      setPlayErr("");
      try {
        await playCloudFile(parsed.provider, f.fileId, f.name);
      } catch (e) {
        setPlayErr(String(e));
      }
    },
    [parsed],
  );

  if (!parsed) {
    return (
      <main className="content lib-root">
        <div className="page-head">
          <button className="back" onClick={onBack}>
            ‹
          </button>
          <h3>网盘条目</h3>
        </div>
        <div className="err">{err || "无法识别的条目"}</div>
      </main>
    );
  }

  const isTv = (meta?.mediaType || base.type === "TV" ? "tv" : "movie") === "tv";
  const poster = meta?.poster || "";
  const backdrop = meta?.backdrop || "";
  const rating = meta?.rating || 0;
  const year = meta?.year || Number(String(base.release_date ?? "").slice(0, 4)) || 0;
  // 剧集的「继续看」= 第一集；电影就是唯一那个文件
  const firstFile = files[0];

  return (
    <main className="content lib-root detail-full cloud-detail">
      <div className="page-head">
        <button className="back" onClick={onBack}>
          ‹
        </button>
        <h3>{meta?.title || base.title}</h3>
      </div>

      {loading && <div className="empty">加载中…</div>}
      {err && <div className="err">{err}</div>}

      {!loading && !err && (
        <>
          <div className="cloud-detail-hero">
            {backdrop ? (
              <img className="cloud-detail-bg" src={posterUrl(backdrop, "w500")} alt="" aria-hidden="true" />
            ) : null}
            <div className="cloud-detail-hero-inner">
              <div className="cloud-detail-poster">
                {poster ? (
                  <img src={posterUrl(poster, "w342")} alt={meta?.title || base.title} />
                ) : (
                  <div className="poster-empty" />
                )}
              </div>
              <div className="cloud-detail-info">
                <h2 className="cloud-detail-title">{meta?.title || base.title}</h2>
                <div className="cloud-detail-meta">
                  {year > 0 && <span>{year}</span>}
                  {rating > 0 && <span>{rating.toFixed(1)} 分</span>}
                  {isTv && (
                    <span>
                      {files.length > 0
                        ? `${new Set(files.map((f) => f.season || 1)).size} 季 ${files.length} 集`
                        : "暂无文件"}
                    </span>
                  )}
                  <span>{parsed.provider}</span>
                </div>
                {meta?.overview && <p className="cloud-detail-overview">{meta.overview}</p>}
                {firstFile && (
                  <button className="cloud-detail-play pl-pill" onClick={() => void play(firstFile)}>
                    播放
                  </button>
                )}
                {playErr && <div className="err">{playErr}</div>}
              </div>
            </div>
          </div>

          {isTv ? (
            <section className="cloud-detail-section">
              <h4>选集</h4>
              <CloudEpisodePicker
                meta={meta}
                files={files}
                onPlay={(f) => void play(f)}
              />
            </section>
          ) : (
            <section className="cloud-detail-section">
              <h4>文件</h4>
              <div className="cloud-detail-files">
                {files.map((f) => (
                  <button key={f.fileId} className="cloud-ep" onClick={() => void play(f)} title={f.name}>
                    <span className="cloud-ep-no">1</span>
                    <span className="cloud-ep-name">{f.name}</span>
                  </button>
                ))}
                {files.length === 0 && <div className="empty">这个条目没有可播文件</div>}
              </div>
            </section>
          )}
        </>
      )}
    </main>
  );
}
