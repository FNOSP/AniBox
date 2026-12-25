/* 新版影院演职人员页主容器（对齐 PolarisDetail 架构）：
 *   · 全屏暗色覆盖层 + 氛围背景层（代表作横图优先，无则头像柔焦兜底）+ 十段渐变
 *   · 左上角 Polaris 同款返回胶囊（.pdt-close）
 *   · 首屏 Hero（头像 / 姓名与原名 / 信息 / 统计 / 折叠简介）
 *   · 底部液态玻璃控制台（三级渐进模糊 + 噪点 + 19 段遮罩）
 *   · 双分区作品：参演作品（库内已有） + 更多参演作品（库内无） */
import "../../styles/17-comments.css";
import "../../styles/55-polaris-detail.css";
import "../../styles/43-person.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import type { PersonInfo, PersonTarget, PersonWork } from "../../types";
import { PersonHero } from "./PersonHero";
import { PersonErrorState, PersonSkeleton } from "./PersonSkeleton";
import { PersonWorksSection } from "./PersonWorksSection";
import {
  loadPerson,
  matchLibraryWorks,
  partitionWorks,
  pickHeroBackdrop,
  profileUrl,
  type StockMatchState,
} from "./personModel";

export function PersonPage({
  target,
  onBack,
  onOpenWork,
}: {
  target: PersonTarget;
  onBack: () => void;
  /** 点击作品：库内已有作品携带 libraryGuid/libraryItem 直达库内详情，其余走 TMDB/BGM 预览详情 */
  onOpenWork?: (work: PersonWork) => void;
}) {
  const [info, setInfo] = useState<PersonInfo | null>(null);
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);
  const [nonce, setNonce] = useState(0);
  const [stock, setStock] = useState<StockMatchState>({
    state: "idle",
    matches: new Map(),
  });
  const [bgLoaded, setBgLoaded] = useState(false);
  const [scrolling, setScrolling] = useState(false);
  const scrollTimer = useRef<number | null>(null);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    let alive = true;
    setBusy(true);
    setErr("");
    setInfo(null);
    setStock({ state: "idle", matches: new Map() });
    setBgLoaded(false);
    if (scrollRef.current) scrollRef.current.scrollTop = 0;

    loadPerson(target)
      .then((p) => {
        if (!alive) return;
        setInfo(p);
        setBusy(false);
      })
      .catch((e) => {
        if (!alive) return;
        setErr(String(e));
        setBusy(false);
      });
    return () => {
      alive = false;
    };
  }, [target.source, target.id, target.name, nonce]);

  useEffect(() => {
    const list = info?.works ?? [];
    if (!info || list.length === 0) {
      setStock({ state: info ? "ok" : "idle", matches: new Map() });
      return;
    }
    let alive = true;
    setStock({ state: "loading", matches: new Map() });
    matchLibraryWorks(list)
      .then((matches) => {
        if (!alive) return;
        setStock({ state: "ok", matches });
      })
      .catch(() => {
        if (alive) setStock({ state: "fail", matches: new Map() });
      });
    return () => {
      alive = false;
    };
  }, [info]);

  useEffect(
    () => () => {
      if (scrollTimer.current) window.clearTimeout(scrollTimer.current);
    },
    [],
  );

  const onScroll = () => {
    setScrolling(true);
    if (scrollTimer.current) window.clearTimeout(scrollTimer.current);
    scrollTimer.current = window.setTimeout(() => setScrolling(false), 160);
  };

  const displayName = info?.name || target.name;
  const avatar = info?.profile || profileUrl(target.source, target.profile);
  const heroBg = useMemo(() => pickHeroBackdrop(info, avatar), [info, avatar]);
  const { inLibrary, moreWorks } = useMemo(
    () => partitionWorks(info?.works ?? [], stock.matches),
    [info?.works, stock.matches],
  );

  const bgRefCb = useCallback((el: HTMLImageElement | null) => {
    if (el && el.complete && el.naturalWidth > 0) setBgLoaded(true);
  }, []);

  const retry = useCallback(() => setNonce((n) => n + 1), []);

  return (
    <main className="content detail-full pdt-detail pp-host">
      <div className={`pdt pp-shell${scrolling ? " is-scrolling" : ""}`}>
        {/* ── 背景氛围层：代表作横图优先，无则头像柔焦兜底 ── */}
        <div className="pdt-backdrop pp-backdrop" aria-hidden="true">
          {heroBg.src && (
            <img
              key={heroBg.src}
              ref={bgRefCb}
              className={`pdt-backdrop-img${bgLoaded ? " is-loaded" : ""}${heroBg.isAvatarFallback ? " is-avatar-bg" : ""}`}
              src={heroBg.src}
              alt=""
              decoding="async"
              draggable={false}
              onLoad={() => setBgLoaded(true)}
            />
          )}
          <div className="pdt-backdrop-gradient pp-backdrop-gradient" />
        </div>

        {/* ── 返回胶囊（与 PolarisDetail 同款 .pdt-close） ── */}
        <button
          type="button"
          className="pdt-close"
          onClick={onBack}
          title="返回上一页"
          aria-label="返回上一页"
        >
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

        {/* ── 主滚动容器 ── */}
        <div className="pdt-scroll pp-scroll" ref={scrollRef} onScroll={onScroll}>
          {busy && !info && !err && (
            <PersonSkeleton displayName={displayName} avatar={avatar} />
          )}

          {err && !info && (
            <PersonErrorState name={displayName} error={err} onRetry={retry} />
          )}

          {info && (
            <>
              <PersonHero
                info={info}
                displayName={displayName}
                avatar={avatar}
                inLibraryCount={inLibrary.length}
                moreWorksCount={moreWorks.length}
                totalCount={info.works.length}
                stockReady={stock.state === "ok"}
              />

              <section className="pdt-console pp-console">
                <div className="pdt-glass-stair1" aria-hidden="true" />
                <div className="pdt-glass-stair2" aria-hidden="true" />
                <div className="pdt-console-inner pp-console-inner">
                  <PersonWorksSection
                    source={info.source}
                    inLibrary={inLibrary}
                    moreWorks={moreWorks}
                    stockState={stock.state}
                    onOpenWork={onOpenWork}
                  />
                </div>
              </section>
            </>
          )}
        </div>
      </div>
    </main>
  );
}
