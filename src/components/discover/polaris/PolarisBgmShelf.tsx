/* Polaris 横向新番书架：保留 Bangumi 周表 + AniList 精确话数/时刻 + 往季表弹窗，
   从原本窄右栏垂直列表改造成符合 Polaris 发现流的横向书架（已在库排最前）。 */
import { useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { CalendarDays as IcoCal, ChevronLeft as IcoLeft, ChevronRight as IcoRight, Film as IcoFilm } from "@/components/icons";
import { bgmImg } from "../../../lib/images";
import { readPersist, writePersist } from "../../../lib/discoverCache";
import { useCapsuleLens } from "../../../lib/liquid/useCapsuleLens";
import { useHorizontalFade } from "../../../hooks/useHorizontalFade";
import { libHasTitle, normTitle, resolveLibItem, type LibIndex } from "../../../hooks/useLibIndex";
import type { BgmCalendarDay, BgmCalendarItem, MediaItem } from "../../../types";
import { SeasonArchive } from "../SeasonArchive";
import { WEEKDAYS, localDay, localWeekdayId } from "../shared";

export function PolarisBgmShelf({
  active,
  lib,
  onOpenBgm,
  onOpenLib,
}: {
  active: boolean;
  lib: LibIndex;
  onOpenBgm: (it: BgmCalendarItem) => void;
  onOpenLib: (item: MediaItem) => void;
}) {
  const todayId = localWeekdayId();
  const [days, setDays] = useState<BgmCalendarDay[]>(
    () => readPersist<BgmCalendarDay[]>("bgm.calendar").data ?? [],
  );
  const [wd, setWd] = useState<number>(todayId);
  const [busy, setBusy] = useState(false);
  const [airMap, setAirMap] = useState<Record<string, { ep: number; at: number }>>(
    () => readPersist<Record<string, { ep: number; at: number }>>(`bgm.air.${todayId}`).data ?? {},
  );
  const [arcOpen, setArcOpen] = useState(false);
  const shelfRef = useRef<HTMLDivElement | null>(null);
  /* [lc-2641] 星期胶囊的玻璃透镜（按自身尺寸注册，见 useCapsuleLens） */
  const weekSegRef = useRef<HTMLDivElement | null>(null);
  const weekLens = useCapsuleLens(weekSegRef);

  const loadCal = (force = false) => {
    if (!force) {
      const snap = readPersist<BgmCalendarDay[]>("bgm.calendar");
      if (snap.fresh && snap.data && snap.data.length > 0) {
        if (days.length === 0) setDays(snap.data);
        return;
      }
    }
    setBusy(true);
    invoke<{ days?: BgmCalendarDay[] }>("bgm_calendar", {
      force,
      noEtag: false,
      day: localDay(),
    })
      .then((d) => {
        if (Array.isArray(d?.days) && d.days.length > 0) {
          writePersist("bgm.calendar", d.days);
          setDays(d.days);
        }
      })
      .catch(() => {})
      .finally(() => setBusy(false));
  };

  useEffect(() => {
    if (!active) return;
    loadCal(false);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active]);

  const dayItems = useMemo(() => days.find((g) => g.id === wd)?.items ?? [], [days, wd]);

  // AniList 当日精确放送时间（3 天持久化，切星期优先读快照）
  useEffect(() => {
    if (!active || !dayItems.length) return;
    const airKey = `bgm.air.${wd}`;
    const snap = readPersist<Record<string, { ep: number; at: number }>>(airKey);
    if (snap.fresh && snap.data) {
      setAirMap(snap.data);
      return;
    }
    let alive = true;
    const d = new Date();
    d.setDate(d.getDate() + (wd - todayId));
    d.setHours(0, 0, 0, 0);
    const start = Math.floor(d.getTime() / 1000);
    invoke<{ items?: { episode: number; airingAt: number; titles: string[] }[] }>(
      "anilist_day_schedule",
      { start, end: start + 86400 },
    )
      .then((res) => {
        if (!alive) return;
        const idx = new Map<string, { ep: number; at: number }>();
        for (const s of res?.items ?? []) {
          for (const t of s.titles ?? []) {
            const n = normTitle(t);
            if (n.length >= 2 && !idx.has(n)) idx.set(n, { ep: s.episode, at: s.airingAt });
          }
        }
        const next: Record<string, { ep: number; at: number }> = {};
        for (const it of dayItems) {
          const keys = [normTitle(it.name_cn || it.name), normTitle(it.name)].filter((k) => k.length >= 2);
          let hit = keys.map((k) => idx.get(k)).find(Boolean);
          if (!hit) {
            const kk = keys.filter((k) => k.length >= 3);
            for (const [t, v] of idx) {
              if (t.length >= 3 && kk.some((k) => t.startsWith(k) || k.startsWith(t))) {
                hit = v;
                break;
              }
            }
          }
          if (hit) next[String(it.id)] = hit;
        }
        writePersist(airKey, next);
        setAirMap(next);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [active, wd, todayId, dayItems]);

  const sortedRows = useMemo(() => {
    const withLib = lib.state === "ok" || lib.state === "partial";
    const list = dayItems.map((it) => {
      const inLib =
        withLib &&
        (libHasTitle(lib.titles, it.name_cn || it.name) ||
          (!!it.name_cn && libHasTitle(lib.titles, it.name)));
      return { it, inLib };
    });
    // 已在库优先排在前面
    return [...list.filter((r) => r.inLib), ...list.filter((r) => !r.inLib)];
  }, [dayItems, lib]);
  const fade = useHorizontalFade(shelfRef, [wd, sortedRows.length]);

  const openItem = (it: BgmCalendarItem) => {
    const hit =
      resolveLibItem(lib.byTitle, it.name_cn || it.name) ||
      (it.name_cn ? resolveLibItem(lib.byTitle, it.name) : null);
    if (hit) onOpenLib(hit);
    else onOpenBgm(it);
  };

  const wdIdx = Math.max(0, WEEKDAYS.findIndex((w) => w.id === wd));

  return (
    <section className="pdisc-mod">
      <div className="pdisc-head">
        <h3 className="pdisc-title">每日新番放送</h3>
        <div ref={weekSegRef} className={`dwseg pdisc-bgm-seg ${weekLens.cls}`} style={weekLens.style}>
          <div className="dwseg-group">
            <span
              className="dwseg-ind ctab-ind"
              aria-hidden="true"
              style={{ transform: `translateX(${wdIdx * 100}%)` }}
            >
              <i key={wdIdx} />
            </span>
            {WEEKDAYS.map((w) => {
              const g = days.find((x) => x.id === w.id);
              const on = wd === w.id;
              const today = todayId === w.id;
              return (
                <button
                  key={w.id}
                  type="button"
                  className={`dwseg-btn ctab-btn${on ? " on" : ""}${today ? " today" : ""}`}
                  onClick={() => setWd(w.id)}
                >
                  {today && <span className="dwseg-dot" aria-hidden="true" />}
                  <span className="dwseg-d">{w.cn}</span>
                  <span className="dwseg-n">{g ? `${g.count}` : "…"}</span>
                </button>
              );
            })}
          </div>
          <span className="dwseg-div" aria-hidden="true" />
          <button type="button" className="darc-btn" onClick={() => setArcOpen(true)}>
            <IcoCal size={14} strokeWidth={2} />
            往季表
          </button>
        </div>
        <span className="pdisc-head-sp" />
        <button
          type="button"
          className={`pdisc-refresh-btn${busy ? " loading" : ""}`}
          title="刷新新番表"
          onClick={() => loadCal(true)}
        >
          <i className="wave-bar" />
          <i className="wave-bar" />
          <i className="wave-bar" />
          <i className="wave-bar" />
        </button>
        <div className="pdisc-arrows">
          <button
            type="button"
            className="pdisc-arrow"
            onClick={() => shelfRef.current?.scrollBy({ left: -600, behavior: "smooth" })}
            aria-label="向左滚动"
          >
            <IcoLeft size={16} />
          </button>
          <button
            type="button"
            className="pdisc-arrow"
            onClick={() => shelfRef.current?.scrollBy({ left: 600, behavior: "smooth" })}
            aria-label="向右滚动"
          >
            <IcoRight size={16} />
          </button>
        </div>
      </div>

      <div ref={shelfRef} key={`bgm-${wd}`} data-hfade={fade} className="pdisc-shelf pdisc-shelf--bgm is-swap">
        {sortedRows.map(({ it, inLib }, i) => {
          const title = it.name_cn || it.name;
          const a = airMap[String(it.id)];
          const hm = a
            ? `${String(new Date(a.at * 1000).getHours()).padStart(2, "0")}:${String(
                new Date(a.at * 1000).getMinutes(),
              ).padStart(2, "0")}`
            : "";
          const epTag = a ? (a.ep > 0 ? `第 ${a.ep} 话 ${hm}` : hm) : "";
          return (
            <div
              key={it.id}
              className="pdisc-bgm-card"
              style={{ ["--i" as string]: i }}
              role="button"
              tabIndex={0}
              onClick={() => openItem(it)}
              onKeyDown={(e) => {
                if (e.key === "Enter" || e.key === " ") {
                  e.preventDefault();
                  openItem(it);
                }
              }}
            >
              <div className="pdisc-pc-art">
                {it.coverLarge || it.cover ? (
                  <img
                    src={bgmImg(it.coverLarge || it.cover)}
                    alt=""
                    loading="lazy"
                    draggable={false}
                    onError={(e) => {
                      const img = e.currentTarget;
                      if (img.dataset.fb !== "1" && it.cover && it.coverLarge && it.cover !== it.coverLarge) {
                        img.dataset.fb = "1";
                        img.src = bgmImg(it.cover);
                      } else {
                        img.style.display = "none";
                      }
                    }}
                  />
                ) : (
                  <span className="pdisc-ph"><IcoFilm size={20} /></span>
                )}
                {inLib && <span className="pdisc-lib-tag">已在库</span>}
                {typeof it.score === "number" && it.score > 0 && (
                  <span className="pdisc-score-pill">{it.score.toFixed(1)}</span>
                )}
                {epTag && <span className="pdisc-ep-pill">{epTag}</span>}
              </div>
              <div className="pdisc-mini-info">
                <div className="pdisc-mini-title">{title}</div>
                <div className="pdisc-mini-meta">
                  {(it.air_date || "").slice(0, 4) ? `${it.air_date.slice(0, 4)} 年` : "新番"}
                </div>
              </div>
            </div>
          );
        })}
      </div>

      {arcOpen && <SeasonArchive onClose={() => setArcOpen(false)} onOpenItem={openItem} />}
    </section>
  );
}
