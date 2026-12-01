// player/EpisodePanel.tsx —— 选集面板（照飞牛网页播放器）。
//
// 飞牛的结构（用户截图）：
//   · 贴左侧整块的深色面板，宽约 340（视觉稿 800 宽里占 ~340）
//   · 头部：「剧名 - 第 N 季」+ 右侧两个切换按钮（列表 / 网格）
//   · 列表行：左侧 16:9 缩略图（约 232×130）、右侧两行
//       第 1 行「01. 集名」—— 当前集是蓝色
//       第 2 行「23 分钟 40 秒」（次要色）
//   · 网格模式：海报墙（竖版封面）
//
// 数据来自 episode/list：poster / duration / title / episode_number / watched / ts。

import { imgUrl } from "../lib/images";

export interface EpisodeItem {
  guid: string;
  title?: string;
  episode_number?: number;
  duration?: number;
  /** 飞牛集封面：单张相对路径（不是 poster_list，那是剧级的数组）。 */
  poster?: string;
  watched?: number;
  ts?: number;
}

export type EpisodeView = "list" | "grid";

/** 秒 → 「23 分钟 40 秒」/「1 小时 2 分钟」（飞牛口径，不显示秒为 0 的部分）。 */
export function formatDuration(sec: number | undefined): string {
  const total = Math.max(0, Math.floor(Number(sec) || 0));
  if (total <= 0) return "";
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const s = total % 60;
  const parts: string[] = [];
  if (h > 0) parts.push(`${h} 小时`);
  if (m > 0) parts.push(`${m} 分钟`);
  if (s > 0 && h === 0) parts.push(`${s} 秒`);
  return parts.join(" ");
}

/** 集封面 URL：飞牛返回 /xx/yy/xxx.webp 相对路径，走 lib/images 的统一图轨
 *  （NAS 轨 = `/app/fntvplus/img/nas/…`，会注入桌面同款鉴权头）。
 *  直接手拼 `/bridge/fnos/img` 是错的 —— 那个路由不存在，全是裂图。 */
export function episodePosterUrl(poster: string | undefined): string {
  return imgUrl(poster);
}

/** 集序号补零：1 → "01"（飞牛两位）。 */
export function padEp(no: number | undefined): string {
  const n = Number(no) || 0;
  return n < 10 ? `0${n}` : String(n);
}

/** 选集面板本体。受控：view/onViewChange 由父级持有，切换不丢状态。 */
export function EpisodePanel({
  title,
  episodes,
  currentGuid,
  view,
  onViewChange,
  onPick,
  onClose,
}: {
  /** 头部标题，飞牛是「剧名 - 第 N 季」。 */
  title: string;
  episodes: EpisodeItem[];
  currentGuid: string;
  view: EpisodeView;
  onViewChange: (v: EpisodeView) => void;
  onPick: (ep: EpisodeItem) => void;
  onClose: () => void;
}) {
  return (
    <div className="ep-panel" role="dialog" aria-label="选集">
      <div className="ep-head">
        <span className="ep-title">{title}</span>
        <div className="ep-views">
          {/* 两个切换键：列表 / 网格。飞牛的图标是「一块屏」与「四宫格」。 */}
          <button
            type="button"
            className={`ep-view-btn${view === "list" ? " on" : ""}`}
            aria-label="列表视图"
            aria-pressed={view === "list"}
            onClick={() => onViewChange("list")}
          >
            <svg viewBox="0 0 24 24" aria-hidden>
              <rect x="2.5" y="5.5" width="19" height="13" rx="2.2" />
              <line x1="2.5" y1="19.2" x2="21.5" y2="19.2" />
            </svg>
          </button>
          <button
            type="button"
            className={`ep-view-btn${view === "grid" ? " on" : ""}`}
            aria-label="网格视图"
            aria-pressed={view === "grid"}
            onClick={() => onViewChange("grid")}
          >
            <svg viewBox="0 0 24 24" aria-hidden>
              <rect x="3" y="3.5" width="7.2" height="7.2" rx="1.6" />
              <rect x="13.8" y="3.5" width="7.2" height="7.2" rx="1.6" />
              <rect x="3" y="13.3" width="7.2" height="7.2" rx="1.6" />
              <rect x="13.8" y="13.3" width="7.2" height="7.2" rx="1.6" />
            </svg>
          </button>
          {/* 关闭键：飞牛靠再点一次「选集」收起，但我们的面板贴左占 42% 画面，
              给一个明确出口更稳妥。 */}
          <button type="button" className="ep-view-btn ep-close" aria-label="关闭选集" onClick={onClose}>
            <svg viewBox="0 0 24 24" aria-hidden>
              <line x1="6.5" y1="6.5" x2="17.5" y2="17.5" />
              <line x1="17.5" y1="6.5" x2="6.5" y2="17.5" />
            </svg>
          </button>
        </div>
      </div>

      <div className={`ep-body ep-body-${view}`}>
        {episodes.length === 0 ? (
          <div className="ep-empty">暂无分集</div>
        ) : view === "list" ? (
          episodes.map((ep) => {
            const on = ep.guid === currentGuid;
            const dur = formatDuration(ep.duration);
            return (
              <button
                type="button"
                key={ep.guid}
                className={`ep-row${on ? " on" : ""}`}
                onClick={() => onPick(ep)}
              >
                <span className="ep-thumb">
                  {ep.poster ? (
                    <img src={episodePosterUrl(ep.poster)} alt="" loading="lazy" decoding="async" />
                  ) : null}
                  {/* 看过进度：飞牛在缩略图下沿有一条进度条 */}
                  {ep.duration && ep.ts && ep.ts > 0 ? (
                    <span className="ep-progress">
                      <span style={{ width: `${Math.min(100, (ep.ts / ep.duration) * 100)}%` }} />
                    </span>
                  ) : null}
                </span>
                <span className="ep-info">
                  <span className="ep-name">
                    {padEp(ep.episode_number)}. {ep.title || `第 ${ep.episode_number} 集`}
                  </span>
                  {dur ? <span className="ep-dur">{dur}</span> : null}
                </span>
              </button>
            );
          })
        ) : (
          episodes.map((ep) => {
            const on = ep.guid === currentGuid;
            return (
              <button
                type="button"
                key={ep.guid}
                className={`ep-cell${on ? " on" : ""}`}
                onClick={() => onPick(ep)}
                title={ep.title || `第 ${ep.episode_number} 集`}
              >
                <span className="ep-cell-img">
                  {ep.poster ? (
                    <img src={episodePosterUrl(ep.poster)} alt="" loading="lazy" decoding="async" />
                  ) : null}
                </span>
                <span className="ep-cell-no">{padEp(ep.episode_number)}</span>
              </button>
            );
          })
        )}
      </div>
    </div>
  );
}
