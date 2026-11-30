/* 详情页技术规格区 · 弹幕三源卡片（自建源 / B站 / 弹弹play）
 *
 * 与前四张规格卡片（文件信息 / 视频流 / 音频流 / 封装）共用 `.pdt-spec-group` 玻璃板样式，
 * 展示当前分集（或影片）的三源弹幕汇总条数与逐源命中状态，悬停各源标签可看完整匹配详情。 */
import type { DanmakuSourceSummary } from "../../../types";
import type { DanmakuSummaryState } from "./useDanmakuSummary";

const SHORT_LABEL: Record<string, string> = {
  danmu_api: "自建",
  bilibili: "B站",
  dandanplay: "弹弹",
};

/** 主数值格式化：保留千分位，上万自动换算为「x.x 万条」。 */
function fmtDanmakuTotal(n: number): string {
  if (n >= 10000) {
    const w = n / 10000;
    return `${w >= 100 ? Math.round(w) : w.toFixed(1).replace(/\.0$/, "")} 万条`;
  }
  return `${n.toLocaleString("zh-CN")} 条`;
}

/** 单源紧凑数字：1200 → 1.2k，便于三源标签在一行内清晰对齐。 */
function fmtCompactCount(n: number): string {
  if (n >= 10000) return `${(n / 10000).toFixed(1).replace(/\.0$/, "")}w`;
  if (n >= 1000) return `${(n / 1000).toFixed(1).replace(/\.0$/, "")}k`;
  return String(n);
}

function sourceBadgeText(s: DanmakuSourceSummary): string {
  const name = SHORT_LABEL[s.id] ?? s.label;
  if (s.status === "hit" && s.count && s.count > 0) {
    return `${name} ${fmtCompactCount(s.count)}`;
  }
  if (s.status === "mapped") return `${name} 已映射`;
  if (s.status === "ready") return `${name} 就绪`;
  if (s.status === "disabled") return `${name} 关闭`;
  if (s.status === "error") return `${name} 异常`;
  return `${name} 未命中`;
}

function sourceToneClass(status: string): string {
  if (status === "hit") return "is-hit";
  if (status === "mapped") return "is-mapped";
  if (status === "ready") return "is-ready";
  return "is-muted";
}

export function PolarisDanmakuCard({ danmaku }: { danmaku: DanmakuSummaryState }) {
  const { summary, loading, error, episodeLabel, refresh } = danmaku;

  const mainValue = (() => {
    if (loading && !summary) return "查询中…";
    if (error && !summary) return "暂不可用";
    if (!summary) return "—";
    if (summary.totalCount > 0) return fmtDanmakuTotal(summary.totalCount);
    if (summary.readySources > 0) return "待拉取";
    return "暂无弹幕";
  })();

  const subLabel = (() => {
    if (loading && !summary) return episodeLabel ? `${episodeLabel} 检测三源` : "检测三源中";
    if (error && !summary) return "点击右上角重试";
    if (!summary) return "三源弹幕";
    const statusText =
      summary.hitSources > 0
        ? `${summary.hitSources} 源命中`
        : summary.readySources > 0
          ? `${summary.readySources} 源就绪`
          : "三源未命中";
    return episodeLabel ? `${episodeLabel} ${statusText}` : statusText;
  })();

  const extraTip =
    summary && summary.extraCount > 0
      ? `含外部平台额外 ${summary.extraCount.toLocaleString("zh-CN")} 条`
      : undefined;

  return (
    <div className="pdt-spec-group pdt-spec-danmaku">
      <div className="pdt-spec-head pdt-dm-head">
        <span>弹幕</span>
        <button
          type="button"
          className={`pdt-dm-refresh${loading ? " is-spinning" : ""}`}
          onClick={refresh}
          disabled={loading}
          title={loading ? "正在刷新弹幕数据" : "重新检测三源弹幕"}
          aria-label="重新检测三源弹幕"
        >
          <svg viewBox="0 0 24 24" width="13" height="13" aria-hidden="true">
            <path
              d="M21 12a9 9 0 1 1-2.64-6.36M21 3v6h-6"
              fill="none"
              stroke="currentColor"
              strokeWidth="2.2"
              strokeLinecap="round"
              strokeLinejoin="round"
            />
          </svg>
        </button>
      </div>

      <div className="pdt-spec-item">
        <span className="pdt-spec-val" title={extraTip}>
          {mainValue}
        </span>
        <span className="pdt-spec-lbl">{subLabel}</span>
      </div>

      <div className="pdt-spec-item">
        <div className="pdt-dm-pills" aria-label="弹幕三源状态">
          {summary ? (
            summary.sources.map((s) => (
              <span
                key={s.id}
                className={`pdt-dm-pill ${sourceToneClass(s.status)}`}
                title={`${s.label}：${s.detail}`}
              >
                {sourceBadgeText(s)}
              </span>
            ))
          ) : (
            <span className="pdt-dm-pill is-muted">
              {loading ? "自建 / B站 / 弹弹" : "—"}
            </span>
          )}
        </div>
      </div>
    </div>
  );
}
