/* 「编辑信息」页签视图：标题、播出时间（单集）与简介编辑表单。 */

export function MetaEditFormTab({
  loading,
  loadErr,
  title,
  overview,
  airDate,
  onTitleChange,
  onOverviewChange,
  onAirDateChange,
}: {
  loading: boolean;
  loadErr: string;
  title: string;
  overview: string;
  airDate?: string;
  onTitleChange: (v: string) => void;
  onOverviewChange: (v: string) => void;
  onAirDateChange?: (v: string) => void;
}) {
  if (loadErr) {
    return <div className="me-alert is-err">读取当前元数据失败：{loadErr}</div>;
  }

  if (loading) {
    return (
      <div className="me-form" aria-busy="true">
        <div className="me-field">
          <span className="me-label">标题</span>
          <span className="me-skel-box h-input" />
        </div>
        {onAirDateChange && (
          <div className="me-field">
            <span className="me-label">播出时间</span>
            <span className="me-skel-box h-input" />
          </div>
        )}
        <div className="me-field">
          <span className="me-label">简介</span>
          <span className="me-skel-box h-area" />
        </div>
      </div>
    );
  }

  return (
    <div className="me-form">
      <label className="me-field">
        <span className="me-label">标题</span>
        <input
          className="me-input"
          value={title}
          onChange={(e) => onTitleChange(e.target.value)}
          placeholder="留空则使用飞牛自动刮削标题"
        />
      </label>
      {onAirDateChange && (
        <label className="me-field">
          <span className="me-label">播出时间</span>
          <input
            className="me-input"
            type="date"
            value={airDate ?? ""}
            onChange={(e) => onAirDateChange(e.target.value)}
          />
        </label>
      )}
      <label className="me-field">
        <span className="me-label">简介</span>
        <textarea
          className="me-textarea"
          value={overview}
          rows={onAirDateChange ? 5 : 7}
          onChange={(e) => onOverviewChange(e.target.value)}
          placeholder="输入自定义简介"
        />
      </label>
    </div>
  );
}
