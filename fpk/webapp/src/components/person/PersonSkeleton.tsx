/* 新版影院演职人员页 · 骨架屏与错误重试态（与 PolarisSkeleton 同套全屏暗色语言）。 */
export function PersonSkeleton({
  displayName,
  avatar,
}: {
  displayName?: string;
  avatar?: string;
}) {
  return (
    <>
      <section className="pdt-hero pp-hero" aria-busy="true" aria-label="演职人员资料加载中">
        <div className="pdt-hero-lockup pp-hero-lockup">
          <div className="pp-portrait-wrap">
            {avatar ? (
              <img className="pp-portrait-img" src={avatar} alt="" draggable={false} />
            ) : (
              <div className="pdt-sk pp-portrait-sk" />
            )}
          </div>
          <div className="pdt-hero-info pp-hero-info">
            {displayName ? (
              <h1 className="pdt-title pp-title">{displayName}</h1>
            ) : (
              <div className="pdt-sk pp-sk-title" />
            )}
            <div className="pp-sk-meta">
              <span className="pdt-sk pp-sk-pill" />
              <span className="pdt-sk pp-sk-pill w2" />
              <span className="pdt-sk pp-sk-pill w3" />
            </div>
            <div className="pp-sk-bio">
              <span className="pdt-sk pp-sk-line" />
              <span className="pdt-sk pp-sk-line w82" />
              <span className="pdt-sk pp-sk-line w58" />
            </div>
          </div>
        </div>
      </section>

      <section className="pdt-console pp-console" aria-hidden="true">
        <div className="pdt-glass-stair1" />
        <div className="pdt-glass-stair2" />
        <div className="pdt-console-inner pp-console-inner">
          <div className="pp-section">
            <div className="pdt-sk pp-sk-head" />
            <div className="pp-grid pp-grid-sk">
              {Array.from({ length: 10 }, (_, i) => (
                <div className="pp-sk-card-wrap" key={i}>
                  <div className="pdt-sk pp-sk-poster" />
                  <div className="pdt-sk pp-sk-line" />
                </div>
              ))}
            </div>
          </div>
        </div>
      </section>
    </>
  );
}

export function PersonErrorState({
  name,
  error,
  onRetry,
}: {
  name?: string;
  error: string;
  onRetry: () => void;
}) {
  return (
    <div className="pp-error-stage">
      <div className="pp-error-card">
        <div className="pp-error-title">
          {name ? `「${name}」资料加载失败` : "演职人员资料加载失败"}
        </div>
        <div className="pp-error-desc">{error}</div>
        <button type="button" className="pp-retry-btn" onClick={onRetry}>
          重试
        </button>
      </div>
    </div>
  );
}
