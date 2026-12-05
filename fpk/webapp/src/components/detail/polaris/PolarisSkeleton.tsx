/* 新版影院详情页（Polaris）整页首屏骨架屏。
 * 在条目主数据（dataReady）未就位时占位，避免回退渲染旧版两栏浅色骨架屏造成闪烁。 */

export function PolarisSkeleton({
  onBack,
  isSeries = true,
}: {
  onBack: () => void;
  isSeries?: boolean;
}) {
  return (
    <div className="pdt pdt-skeleton" aria-busy="true" aria-label="详情页加载中">
      <div className="pdt-backdrop" aria-hidden="true">
        <div className="pdt-backdrop-gradient" />
      </div>

      <button className="pdt-close" onClick={onBack} title="返回上一页" aria-label="返回上一页">
        <svg viewBox="0 0 24 24" aria-hidden="true">
          <polyline
            points="15 6 9 12 15 18"
            fill="none"
            stroke="currentColor"
            strokeWidth="4"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
      </button>

      <div className="pdt-scroll">
        {/* 首屏 Hero 骨架 */}
        <section className="pdt-hero" aria-hidden="true">
          <div className="pdt-hero-lockup">
            <div className="pdt-hero-info pdt-sk-hero-info">
              <div className="pdt-sk pdt-sk-title" />
              <div className="pdt-sk-meta-row">
                <span className="pdt-sk pdt-sk-meta" />
                <span className="pdt-sk pdt-sk-meta short" />
                <span className="pdt-sk pdt-sk-meta" />
              </div>
              <div className="pdt-sk-lines">
                <div className="pdt-sk pdt-sk-line" />
                <div className="pdt-sk pdt-sk-line" />
                <div className="pdt-sk pdt-sk-line short" />
              </div>
              <div className="pdt-sk-actions">
                <span className="pdt-sk pdt-sk-play" />
                <span className="pdt-sk pdt-sk-icon" />
                <span className="pdt-sk pdt-sk-icon" />
                <span className="pdt-sk pdt-sk-icon" />
              </div>
            </div>
          </div>
        </section>

        {/* 玻璃控制台骨架 */}
        <section className="pdt-console" aria-hidden="true">
          <div className="pdt-glass-stair1" />
          <div className="pdt-glass-stair2" />
          <div className="pdt-console-inner">
            {isSeries && (
              <div className="pdt-episodes pdt-episodes-first">
                <div className="pdt-episodes-head">
                  <div className="pdt-sk pdt-sk-heading" />
                </div>
                <div className="pdt-episodes-scroller">
                  {Array.from({ length: 5 }, (_, i) => (
                    <div className="pdt-ep-card pdt-ep-card-sk" key={i}>
                      <div className="pdt-ep-thumb" />
                    </div>
                  ))}
                </div>
              </div>
            )}

            <div className="pdt-specs">
              <div className="pdt-specs-grid">
                {Array.from({ length: 4 }, (_, i) => (
                  <div key={i} className="pdt-spec-group is-sk">
                    <div className="pdt-sk pdt-sk-spec-head" />
                    <div className="pdt-sk pdt-sk-spec-val" />
                    <div className="pdt-sk pdt-sk-spec-lbl" />
                  </div>
                ))}
              </div>
            </div>

            <div className="pdt-artwork is-loading">
              <div className="pdt-section-head pdt-artwork-toolbar">
                <div className="pdt-sk pdt-sk-heading" />
                <div className="pdt-artwork-cats">
                  <span className="pdt-sk pdt-sk-pill" />
                  <span className="pdt-sk pdt-sk-pill" />
                  <span className="pdt-sk pdt-sk-pill" />
                </div>
              </div>
              <div className="pdt-art-rail pdt-art-rail-sk">
                {Array.from({ length: 7 }, (_, i) => (
                  <div key={i} className="pdt-art-card pdt-art-card-poster pdt-art-card-sk">
                    <div className="pdt-sk pdt-art-sk-box" />
                  </div>
                ))}
              </div>
            </div>

            <div className="pdt-cast">
              <div className="pdt-section-head">
                <div className="pdt-sk pdt-sk-heading" />
              </div>
              <div className="pdt-cast-scroller">
                {Array.from({ length: 8 }, (_, i) => (
                  <div key={i} className="pdt-c-unit pdt-c-unit-sk">
                    <span className="pdt-sk pdt-c-img-sk" />
                    <span className="pdt-sk pdt-c-name-sk" />
                  </div>
                ))}
              </div>
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
