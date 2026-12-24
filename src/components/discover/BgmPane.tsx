/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { CalendarDays as IcoCalL } from "@/components/icons";
import { useCapsuleLens } from "../../lib/liquid/useCapsuleLens";
import { BgmAccountCard } from "./BgmAccountCard";
import { BgmCalRow } from "./BgmCalRow";
import { SeasonArchive } from "./SeasonArchive";
import { Dsk, WEEKDAYS, localDay, localWeekdayId } from "./shared";
import { readPersist, writePersist } from "../../lib/discoverCache";
import { libHasTitle, normTitle, resolveLibItem, useLibIndex } from "../../hooks/useLibIndex";
import { useRefresh } from "../../hooks/useRefresh";
import { BgmCalendarDay, BgmCalendarItem, MediaItem } from "../../types";


export function BgmPane({ active, onOpen, onOpenLib }: { active: boolean; onOpen: (it: BgmCalendarItem) => void; onOpenLib: (item: MediaItem) => void }) {
  const todayId = localWeekdayId();
  /* [lc-2641] 星期胶囊的玻璃透镜（按自身尺寸注册，见 useCapsuleLens） */
  const weekSegRef = useRef<HTMLDivElement | null>(null);
  const weekLens = useCapsuleLens(weekSegRef);
  const [days, setDays] = useState<BgmCalendarDay[]>(
    () => readPersist<BgmCalendarDay[]>("bgm.calendar").data ?? [],
  );
  const [wd, setWd] = useState<number>(todayId); // 默认今天（设计稿的"今天"带点，也默认展开）
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [nonce, setNonce] = useState(0);
  const [collect, setCollect] = useState<{ id: string; kind: number; name: string }[]>([]); // [lc-1581] 追番表（含名字）
  // [lc-1582] 精确放送时刻（AniList 官方 API）：条目 id → { ep, at }（一次拿"选中那天"整张表，按标题匹配）
  const [airMap, setAirMap] = useState<Record<string, { ep: number; at: number }>>({});
  // [lc-1589] 「总表查询」弹窗（往季番表，数据走 AniList）
  const [arcOpen, setArcOpen] = useState(false);
  // 强制刷新（顶栏 ⟳）/ 失败重试的语义不同：顶栏刷新 = force（**仍带条件头**）；失败重试 = force + noEtag（全量）
  const forceRef = useRef(false);
  const hardRef = useRef(false);
  /* [lc-1640] 顶栏 ⟳ 走的就是本栏自己的 ⟳ 语义（force 跳过本地 TTL、仍带条件头）：
     refreshingRef 标记"本次取数由顶栏触发"，用于给顶栏 spinning 收尾（普通进页面/探测不上报）。 */
  const { tick: refreshTick, reportBusy } = useRefresh();
  const refreshingRef = useRef(false);
  const lastRefreshTick = useRef(refreshTick);
  const daysRef = useRef<BgmCalendarDay[]>([]);
  useEffect(() => {
    daysRef.current = days;
  }, [days]);
  // [lc-1862] 库索引刷新令牌：手动 ⟳ / 顶栏刷新时自增 → useLibIndex 绕过会话缓存重拉一次
  // （此前索引会话内只拉一次，新入库的剧会被旧索引判成「不在库」）。
  const [libNonce, setLibNonce] = useState(0);
  // 库标题索引：与日历**并行**拉（不阻塞列表；没回来就先按普通列表渲染，回来再补标签/分组）
  const lib = useLibIndex(active, libNonce);
  // [lc-1563] 点开统一入口：先查库索引 —— 命中（已在库）→ 开库内条目（真 guid，可播）；
  // 未命中 → 保持原链路（discover-* 占位详情，无源时右栏为在线资源面板）。
  // [lc-1862] 中文名优先；中文名没命中再试日文原名（库标题偶尔直接存原名）。
  const openBgm = (it: BgmCalendarItem) => {
    const hit =
      resolveLibItem(lib.byTitle, it.name_cn || it.name) ||
      (it.name_cn ? resolveLibItem(lib.byTitle, it.name) : null);
    // [lc-1564] onOpenLib 兜底：极端混版（热更半套）下缺回调也不让点击抛错，退原链路
    if (hit && onOpenLib) onOpenLib(hit);
    else onOpen(it);
  };

  useEffect(() => {
    if (!active) return;
    const force = forceRef.current;
    const noEtag = hardRef.current;
    forceRef.current = false;
    hardRef.current = false;

    if (!force && !noEtag) {
      const snap = readPersist<BgmCalendarDay[]>("bgm.calendar");
      if (snap.fresh && snap.data && snap.data.length > 0) {
        if (!daysRef.current.length) setDays(snap.data);
        return;
      }
    }

    let alive = true;
    setBusy(true);
    setErr("");
    invoke<{ days?: BgmCalendarDay[]; changed?: boolean }>("bgm_calendar", {
      force,
      noEtag,
      day: localDay(),
    })
      .then((d) => {
        if (!alive) return;
        if (d?.changed === false && daysRef.current.length) return;
        const nextDays = Array.isArray(d?.days) ? d.days : [];
        if (nextDays.length > 0) writePersist("bgm.calendar", nextDays);
        setDays(nextDays);
      })
      .catch((e) => {
        if (alive) setErr(String(e));
      })
      .finally(() => {
        if (alive) setBusy(false);
        if (refreshingRef.current) {
          refreshingRef.current = false;
          reportBusy("bgm", false);
        }
      });
    return () => {
      alive = false;
    };
  }, [active, nonce, reportBusy]);

  /* [lc-1640] 顶栏 ⟳ 消费：等价于点本栏的 ⟳（force 跳过本地 TTL、仍带条件头）。
     仅在本栏激活时响应（tick 在 lib/history/detail 页也会自增，本栏常驻挂载，靠 active 挡掉）。 */
  useEffect(() => {
    if (!active || refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    refreshingRef.current = true;
    reportBusy("bgm", true);
    forceRef.current = true;
    setNonce((n) => n + 1);
    setLibNonce((n) => n + 1); // [lc-1862] 顺带重拉库索引（新入库的剧要能立刻判「在库」）
  }, [active, refreshTick, reportBusy]);

  // [lc-1580] 本地追番表（subject_id → 收藏类型）：算「今日已追订阅更新」用。
  // 与日历**同频**刷新（进页面 / ⟳ / 10 分钟探测）—— 表是本地文件、读取近乎零成本；
  // 在详情页改了收藏、切回发现页（active 变化）就会重跑本 effect ⇒ 提醒实时跟上。
  useEffect(() => {
    if (!active) return;
    let alive = true;
    invoke<{ list?: { id: string; kind: number; name: string }[] }>("bgm_collect_stats")
      .then((d) => {
        if (alive) setCollect(Array.isArray(d?.list) ? d.list : []);
      })
      .catch(() => {
        /* 未绑定 / 读取失败：保持空表（提醒显示「暂无更新」，不报错） */
      });
    return () => {
      alive = false;
    };
  }, [active, nonce]);

  // 按 **weekday.id** 取组（不是数组下标）；找不到就当这天空（不拿别的天凑）
  const day = days.find((g) => g.id === wd) ?? null;
  const dayItems = day?.items ?? [];
  // 星期胶囊的迷你占比条：以当周最大值（至少 1）为 100%
  const weekTotal = days.reduce((n, g) => n + (g.count || 0), 0);
  // [lc-2203] 选中日在胶囊里的槽位：滑动指示器按槽位 translateX 搬家
  const wdIdx = Math.max(0, WEEKDAYS.findIndex((w) => w.id === wd));
  // 当天汇总：部数 + 8.0+ 数量 + [lc-1580] 已追订阅更新数（原「热度最高」已按用户要求替换）
  const hiCount = dayItems.filter((x) => typeof x.score === "number" && (x.score ?? 0) >= 8).length;
  // [lc-1581] 「已追订阅」口径 = 本地追番表里 在看(3) / 想看(1) 的条目（排除 看过/搁置/放弃）。
  // ⚠ **必须 id + 标题双匹配**：BGM 把每一季算独立条目 —— 日历里「药屋少女的呢喃 第三季」(568244)、
  // 追番表里「药屋少女的呢喃」(420628)，只按 id 求交集会漏（用户实测「今天应该有一部更新」）。
  // 标题匹配复用库索引那套（normTitle + 全等→前缀兜底，能吃掉「 第三季」这类季/篇后缀）。
  const subIds = useMemo(() => {
    const s = new Set<string>();
    for (const e of collect) if (e.kind === 3 || e.kind === 1) s.add(e.id);
    return s;
  }, [collect]);
  const subNames = useMemo(() => {
    const s = new Set<string>();
    for (const e of collect) if ((e.kind === 3 || e.kind === 1) && e.name) s.add(normTitle(e.name));
    return s;
  }, [collect]);
  const subUpdated = dayItems.filter(
    (it) => subIds.has(String(it.id)) || libHasTitle(subNames, it.name_cn || it.name),
  ).length;

  // [lc-1582] 行的「第 N 话 · HH:MM」角标：**BGM 没有"几点更新"**（infobox 只有 放送星期/放送开始/
  // 电视台），改从 **AniList 官方 API** 的当日放送表拿（`airingSchedules` 带精确到分钟的 `airingAt`）。
  // 一次拿"选中那天"的整张表（Rust 侧 1~4 页 + 按天落盘缓存）⇒ 比"逐条打 bgm_episodes（14~26 次）"
  // 省得多，还多了时刻。匹配按**归一化标题**（全等 → 前缀兜底，与库索引同口径）；匹配不到就不显示，
  // 失败也静默（不影响列表本身）。
  const dayRange = (() => {
    const d = new Date();
    d.setDate(d.getDate() + (wd - todayId)); // 所选星期在本周的那一天（今天 = todayId）
    d.setHours(0, 0, 0, 0);
    const start = Math.floor(d.getTime() / 1000);
    return { start, end: start + 86400 };
  })();
  useEffect(() => {
    if (!active || !dayItems.length) return;
    let alive = true;
    invoke<{ items?: { episode: number; airingAt: number; titles: string[] }[] }>(
      "anilist_day_schedule",
      { start: dayRange.start, end: dayRange.end },
    )
      .then((d) => {
        if (!alive) return;
        // 归一化标题索引（AniList 给 native/romaji/english 三种，全进）
        const idx = new Map<string, { ep: number; at: number }>();
        for (const s of d?.items ?? []) {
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
        setAirMap(next);
      })
      .catch(() => {
        /* 拿不到就静默：行上不显示时刻（列表照常） */
      });
    return () => {
      alive = false;
    };
    // 依赖刻意用 days/wd（dayItems 每次渲染都是新数组，进依赖会每帧重跑）；数据变了才重算。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [active, wd, days]);

  // 行上显示：有集号 → 「第 N 话 · HH:MM」，没集号 → 只给时刻（本地时区）
  const epLabelOf = (id: number): string | undefined => {
    const a = airMap[String(id)];
    if (!a) return undefined;
    const d = new Date(a.at * 1000);
    const hm = `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
    return a.ep > 0 ? `第 ${a.ep} 话 · ${hm}` : hm;
  };
  const wdCn = WEEKDAYS.find((w) => w.id === wd)?.cn ?? "";
  // 逐条匹配：loading/partial 只给"命中"打标；只有 ok（索引完整）才敢分组和标"不在库"
  // [lc-1862] 结果按 (当天条目, 库索引) 记忆：相似度兜底要跑 LCS，避免每次 render 重算。
  const { rows, inRows, outRows } = useMemo(() => {
    const withLib = lib.state === "ok" || lib.state === "partial";
    // [lc-1862] 中文名优先；中文名没命中再试日文原名（库标题偶尔直接存原名）
    const rowInLib = (it: BgmCalendarItem): boolean => {
      if (!withLib) return false;
      if (libHasTitle(lib.titles, it.name_cn || it.name)) return true;
      return !!it.name_cn && libHasTitle(lib.titles, it.name);
    };
    const list = dayItems.map((it, i) => ({
      it,
      rank: i + 1, // 序号 = 该天列表内的位置（分组重排后也保持原序）
      inLib: rowInLib(it),
    }));
    return { rows: list, inRows: list.filter((r) => r.inLib), outRows: list.filter((r) => !r.inLib) };
  }, [dayItems, lib]);
  const renderRow = (r: (typeof rows)[number]) => (
    <BgmCalRow
      key={r.it.id}
      it={r.it}
      today={wd === todayId}
      rank={r.rank}
      libState={r.inLib ? "in" : null}
      epLabel={epLabelOf(r.it.id)}
      onOpen={openBgm}
    />
  );

  return (
    <section className="dpane bgm-pane">
      <header className="dpane-hd">
        <h2>新番更新</h2>
        <span className="dn">{weekTotal > 0 ? `${weekTotal} 部 / 周` : ""}</span>
        {/* [lc-2199] 原「今日状态条」整块去掉，这句汇总直接并入栏头（一行显示）；
            非今天时句首带上星期，保证「N 部新番更新」有归属 */}
        {dayItems.length > 0 && (
          <span className="dsum">
            {wd === todayId ? "今日" : wdCn} {dayItems.length} 部新番更新
            {hiCount > 0 ? ` · ${hiCount} 部评分 8.0+` : ""}
            {subUpdated > 0 ? ` · 已追订阅 ${subUpdated} 部更新` : " · 已追订阅暂无更新"}
          </span>
        )}
        <span className="dsp" />
        {/* [lc-2199] 栏头手动刷新按钮已按用户要求移除（顶栏刷新键仍可强制刷新本栏） */}
      </header>
      {/* [lc-1516] Bangumi 账号面板：紧跟栏头（避开顶部 56px 的胶囊让位区） */}
      <BgmAccountCard onOpen={openBgm} />
      {/* [lc-2203] 星期行改成**胶囊分段控件**（7 段等宽 + 滑动指示器，动效照顶栏「首页|发现」胶囊）。 */}
      <div className="dweeks">
        {/* [lc-2641] 玻璃底换成通用「环境融合胶囊」：与首页浮层胶囊同一套透色折射玻璃 */}
        <div ref={weekSegRef} className={`dwseg ${weekLens.cls}`} style={weekLens.style}>
          {/* [lc-2207] 7 段 + 指示器装在内层 .dwseg-group 里（指示器槽宽按这一组算），
              往季表是**同一条胶囊里的第 8 段**，与左栏「标签 | 竖分隔 | 搜索」同一套结构 */}
          <div className="dwseg-group">
            <span
              className="dwseg-ind ctab-ind"
              aria-hidden="true"
              style={{ transform: `translateX(${wdIdx * 100}%)` }}
            >
              {/* key 换新 → 每次切换重放「水滴」挤压动画；外层负责 translateX 搬家 */}
              <i key={wdIdx} />
            </span>
            {WEEKDAYS.map((w) => {
              const g = days.find((x) => x.id === w.id);
              const on = wd === w.id;
              const today = todayId === w.id;
              return (
                <button
                  key={w.id}
                  className={`dwseg-btn ctab-btn${on ? " on" : ""}${today ? " today" : ""}`}
                  onClick={() => setWd(w.id)}
                  title={g ? `${w.cn}共 ${g.count} 部` : w.cn}
                  aria-pressed={on}
                >
                  {today && <span className="dwseg-dot" aria-hidden="true" />}
                  <span className="dwseg-d">{w.cn}</span>
                  <span className="dwseg-n">{g ? `${g.count} 部` : "…"}</span>
                </button>
              );
            })}
          </div>
          <span className="dwseg-div" aria-hidden="true" />
          <button className="darc-btn" onClick={() => setArcOpen(true)} title="查往季表（选年份 + 季度）">
            <IcoCalL size={14} strokeWidth={2} />
            往季表
          </button>
        </div>
      </div>
      <div className="dscroll">
        {busy && !days.length ? (
          <ul className="dlist">
            {[0, 1, 2, 3].map((i) => (
              <li key={i} className="ditem">
                <Dsk cls="dsk-cv" />
                <div className="dtx">
                  <Dsk cls="dsk-line" />
                  <Dsk cls="dsk-line short" />
                </div>
              </li>
            ))}
          </ul>
        ) : err ? (
          <div className="dstate">
            <div className="dstate-msg">{err}</div>
            <button
              className="dretry"
              onClick={() => {
                // 失败重试：force + noEtag（强制全量重拉，别拿坏缓存反复撞）
                hardRef.current = true;
                setNonce((n) => n + 1);
                setLibNonce((n) => n + 1); // [lc-1862] 库索引一起重试
              }}
            >
              重试
            </button>
          </div>
        ) : !day || !day.items.length ? (
          <div className="dstate">
            {wd === todayId ? "今天没有新番更新" : `${wdCn}没有新番更新`}
          </div>
        ) : (
          <>
            <ul className="dlist">
              {lib.state === "ok" ? (
                <>
                  {inRows.length > 0 && (
                    <li className="dgrp">
                      {/* [lc-2213] 分组头照左栏「2026 年 11 月」那条做：淡蓝胶囊 + 数量 + 下方虚线 */}
                      <span className="dlib-gpill">已在飞牛库</span>
                      <span className="dgrp-n">{inRows.length} 部</span>
                    </li>
                  )}
                  {inRows.map(renderRow)}
                  {outRows.length > 0 && (
                    <li className="dgrp">
                      <span className="dlib-gpill">不在库</span>
                      <span className="dgrp-n">{outRows.length} 部</span>
                    </li>
                  )}
                  {outRows.map(renderRow)}
                </>
              ) : (
                rows.map(renderRow)
              )}
            </ul>
          </>
        )}
      </div>
      {/* [lc-1589] 「总表查询」弹窗（往季番表，[lc-1605] 数据改走 BGM 镜像 /v0/subjects）
          [lc-1862] 点条目必须走 openBgm（先查库索引）——此前直接传 onOpen，在库条目
          也会落成 discover-* 占位详情（看起来就是「不在库」）。 */}
      {arcOpen && (
        <SeasonArchive onClose={() => setArcOpen(false)} onOpenItem={openBgm} />
      )}
    </section>
  );
}
