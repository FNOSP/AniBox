/* [lc-1629] 飞牛「每集/条目自定义元数据」操作弹层。
   背景：飞牛有时把集数/条目识别错，用户在飞牛网页端可「编辑元数据 / 手动匹配影片 /
   解除匹配影片 / 刷新元数据」，改完飞牛侧会重新匹配成正确元数据。本弹层把这几件事搬进 App。
   [lc-1632] 「手动匹配影片」已按飞牛网页端 F12 实测请求逐字段对齐：
     POST /scrap/rescrap body = {item_guid, source_id, source, type, media_guids,
                                 season_number, episode_number, scrap_tv_type}
     source / source_id 取自选中搜索结果自带字段原样透传，不做映射。 */
import "../../styles/72-meta-edit.css";
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@tauri-apps/api/core";
import {
  Check as IcoCheckL,
  Link2Off as IcoUnlinkL,
  Loader2 as IcoLoaderL,
  RefreshCw as IcoRefreshL,
  X as IcoXL,
} from "@/components/icons";
import { showAppToast, writeMetadataOverride } from "../../lib/metaApply";
import { MetaEditFormTab } from "./metaEdit/MetaEditFormTab";
import { MetaMatchTab } from "./metaEdit/MetaMatchTab";
import {
  enrichScrapHits,
  extractInitialDisplayMeta,
  hitDate,
  type HitDisplayMeta,
  type ScrapHit,
  type ScrapSource,
} from "./metaEdit/scrapMatch";

/** 操作目标：一集、一个季、或整部剧/电影条目 */
export type MetaTarget = {
  guid: string;
  /** 展示用标题 */
  title: string;
  /** rescrap 用的资源类型（飞牛枚举 `Movie` / `TV`） */
  type: "Movie" | "TV";
  /** [lc-1728] 本地元数据覆盖的键（剧/电影 guid）。集/季目标必传父剧 guid；
      缺省回落到 guid（剧/电影根条目时两者本就相同）。 */
  seriesGuid?: string;
  /** 集目标可选：所属剧名，用于手动匹配默认搜索词 */
  seriesTitle?: string;
  /** 集目标才有：用于 rescrap 的 season/episode 号与 scrap_tv_type */
  seasonNumber?: number;
  episodeNumber?: number;
  isEpisode?: boolean;
  /** 打开时默认页签（详情页默认手动匹配，海报卡编辑入口可指定 edit） */
  initialTab?: "match" | "edit";
  /** 是否属于动漫区或命中动画/动漫标签（true 时手动匹配镜像补全优先按 BGM） */
  isAnime?: boolean;
  /** 可选：仅重新匹配指定的版本 media_guid 列表（管理版本内「匹配为其他影片」） */
  mediaGuids?: string[];
};

type MetaTab = "match" | "edit";

const str = (v: unknown): string => (typeof v === "string" ? v : "");

export function MetaEditModal({
  target,
  onClose,
  onDone,
}: {
  target: MetaTarget;
  onClose: () => void;
  /** 任一写操作成功后调用：让详情页带 force 重取，立刻反映飞牛侧的新数据 */
  onDone: () => void;
}) {
  const [tab, setTab] = useState<MetaTab>(target.initialTab ?? "match");
  const [closing, setClosing] = useState(false);

  // ── 编辑元数据 ──
  const [edit, setEdit] = useState<Record<string, unknown> | null>(null);
  const [title, setTitle] = useState("");
  const [overview, setOverview] = useState("");
  const [airDate, setAirDate] = useState("");
  const [loadErr, setLoadErr] = useState("");
  const [saving, setSaving] = useState(false);

  // ── 手动匹配 ──
  const defaultKeyword = (target.isEpisode ? target.seriesTitle || target.title : target.title).trim();
  const [source, setSource] = useState<ScrapSource>("title");
  const [keyword, setKeyword] = useState(defaultKeyword);
  const [hits, setHits] = useState<ScrapHit[] | null>(null);
  const [displayMetas, setDisplayMetas] = useState<HitDisplayMeta[]>([]);
  const [selectedIndex, setSelectedIndex] = useState(-1);
  const [searching, setSearching] = useState(false);
  const [enriching, setEnriching] = useState(false);
  // [lc-1632] 集级匹配的季节/集号：对齐飞牛网页端弹层里的两个输入框（rescrap 实测回传）。
  const [season, setSeason] = useState(target.seasonNumber ?? 0);
  const [episode, setEpisode] = useState(target.episodeNumber ?? 0);

  // ── 辅助操作与反馈 ──
  const [busy, setBusy] = useState("");
  const [confirmUnscrap, setConfirmUnscrap] = useState(false);
  const [msg, setMsg] = useState("");
  const [err, setErr] = useState("");

  const alive = useRef(true);
  const searchSeq = useRef(0);
  const autoSearchedKey = useRef("");
  const prevTargetKey = useRef(`${target.guid}:${target.title}:${target.seriesTitle ?? ""}:${target.isEpisode ? 1 : 0}`);
  const msgTimer = useRef<number | null>(null);
  const unscrapTimer = useRef<number | null>(null);

  const requestClose = useCallback(() => {
    if (closing || saving || busy === "match") return;
    setClosing(true);
    window.setTimeout(() => onClose(), 180);
  }, [closing, saving, busy, onClose]);

  useEffect(() => {
    alive.current = true;
    return () => {
      // 注意：此处不得递增 searchSeq！React StrictMode 开发模式下会模拟一次 unmount+remount，
      // 若清理时递增 searchSeq，首次 mount 已发出的自动搜索结果会被误判为过期而丢弃，
      // 同时 autoSearchedKey 已置位阻止二次请求，导致界面永久卡在「搜索中」。
      alive.current = false;
      if (msgTimer.current) window.clearTimeout(msgTimer.current);
      if (unscrapTimer.current) window.clearTimeout(unscrapTimer.current);
    };
  }, []);

  // 打开即拉一次 getEditDetail 作为编辑初始值（全量对象回传，避免飞牛把未传字段清空）
  useEffect(() => {
    let active = true;
    setEdit(null);
    setLoadErr("");
    invoke<Record<string, unknown>>("get_edit_detail", { guid: target.guid })
      .then((d) => {
        if (!active) return;
        setEdit(d ?? {});
        setTitle(str(d?.title));
        setOverview(str(d?.overview));
        setAirDate(str(d?.air_date).slice(0, 10));
      })
      .catch((e) => active && setLoadErr(String(e)));
    return () => {
      active = false;
    };
  }, [target.guid]);

  useEffect(() => {
    const nextKey = `${target.guid}:${target.title}:${target.seriesTitle ?? ""}:${target.isEpisode ? 1 : 0}`;
    if (prevTargetKey.current === nextKey) return;
    prevTargetKey.current = nextKey;
    searchSeq.current += 1;
    autoSearchedKey.current = "";
    setKeyword((target.isEpisode ? target.seriesTitle || target.title : target.title).trim());
    setHits(null);
    setDisplayMetas([]);
    setSelectedIndex(-1);
    setSearching(false);
    setEnriching(false);
  }, [target.guid, target.title, target.seriesTitle, target.isEpisode]);

  useEffect(() => {
    setSeason(target.seasonNumber ?? 0);
    setEpisode(target.episodeNumber ?? 0);
  }, [target.seasonNumber, target.episodeNumber]);

  // Esc 关闭（若处于解除匹配二次确认态，先退回确认态）
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      if (confirmUnscrap) {
        setConfirmUnscrap(false);
        return;
      }
      requestClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [confirmUnscrap, requestClose]);

  const flash = useCallback((s: string) => {
    setErr("");
    setMsg(s);
    if (msgTimer.current) window.clearTimeout(msgTimer.current);
    msgTimer.current = window.setTimeout(() => {
      if (alive.current) setMsg("");
    }, 2800);
  }, []);

  const fail = useCallback((e: unknown) => {
    setMsg("");
    setErr(String(e));
  }, []);

  const runSearch = useCallback(
    async (kwInput?: string, srcInput?: ScrapSource) => {
      const kw = (kwInput ?? keyword).trim();
      const src = srcInput ?? source;
      if (!kw) return;

      const seq = ++searchSeq.current;
      const isStale = () => !alive.current || searchSeq.current !== seq;

      setSearching(true);
      setEnriching(false);
      setErr("");
      setMsg("");
      setSelectedIndex(-1);
      setHits(null);
      setDisplayMetas([]);

      try {
        const r = await invoke<ScrapHit[] | { list?: ScrapHit[] }>("scrap_search", {
          source: src,
          keyword: kw,
          lan: "zh-CN",
          itemGuid: target.guid,
        });
        if (isStale()) return;

        const list = Array.isArray(r) ? r : Array.isArray(r?.list) ? r.list : [];
        const initial = list.map((h) => extractInitialDisplayMeta(h));
        setHits(list);
        setDisplayMetas(initial);
        setSelectedIndex(list.length > 0 ? 0 : -1);
        setSearching(false);

        if (list.length > 0 && initial.some((m) => !m.poster)) {
          setEnriching(true);
          const enriched = await enrichScrapHits(list, initial, {
            keyword: kw,
            source: src,
            targetType: target.type,
            preferBgm: target.isAnime,
            isStale,
            onProgress: (partial) => {
              if (!isStale()) setDisplayMetas(partial);
            },
          });
          if (!isStale()) {
            setDisplayMetas(enriched);
            setEnriching(false);
          }
        }
      } catch (e) {
        if (!isStale()) {
          setSearching(false);
          setEnriching(false);
          fail(e);
        }
      }
    },
    [keyword, source, target.guid, target.type, target.isAnime, fail],
  );

  // 进入「手动匹配」页签且有可用标题时自动搜一次，省去多余点击（单集无剧名时不乱搜集名）
  useEffect(() => {
    if (tab !== "match") return;
    const autoKw = (target.isEpisode ? target.seriesTitle || "" : target.title).trim();
    if (!autoKw) return;
    const key = `${target.guid}:${autoKw}`;
    if (autoSearchedKey.current === key) return;
    autoSearchedKey.current = key;
    void runSearch(autoKw, "title");
  }, [tab, target.guid, target.title, target.seriesTitle, target.isEpisode, runSearch]);

  // 保存编辑元数据：仅改 title/overview 并置 *_locked（防飞牛下次刮削覆盖），其余原样回传。
  const onSave = useCallback(async () => {
    if (!edit || saving) return;
    setSaving(true);
    setErr("");
    try {
      const body: Record<string, unknown> = { ...edit };
      body.title = title;
      body.title_locked = true;
      body.overview = overview;
      body.overview_locked = true;
      if (target.isEpisode) {
        body.air_date = airDate.trim();
        body.air_date_locked = true;
      }
      await invoke("save_edit_detail", { payload: body });
      onDone();
      flash("已保存到飞牛");
    } catch (e) {
      fail(e);
    } finally {
      if (alive.current) setSaving(false);
    }
  }, [edit, saving, title, overview, airDate, target.isEpisode, onDone, flash, fail]);

  // 应用匹配：
  // 剧/电影目标：本地覆盖先行 + best-effort 飞牛 rescrap；
  // 单集目标：只提交飞牛异步 rescrap（不写剧级覆盖），失败显示具体原因。
  const onApplyIndex = useCallback(
    async (idx: number) => {
      if (!hits || idx < 0 || idx >= hits.length) return;
      const hit = hits[idx];
      const meta = displayMetas[idx];
      const seriesGuid = String(target.seriesGuid || target.guid || "").trim();
      const hitTitle = String(hit.title ?? "").trim() || target.title;
      const dateStr = hitDate(hit);

      const buildArgs = (): Record<string, unknown> => {
        const hitType = String(hit.type || target.type || "");
        const args: Record<string, unknown> = {
          itemGuid: target.guid,
          sourceId: hit.source_id ?? "",
          source: hit.source ?? "",
          type: hitType || "Movie",
          mediaGuids: target.mediaGuids ?? [],
        };
        if (target.isEpisode || /^TV$/i.test(hitType)) {
          args.seasonNumber = target.isEpisode ? season : -1;
          args.episodeNumber = target.isEpisode ? episode : -1;
          args.scrapTvType = "SingleEpisode";
        }
        return args;
      };

      if (target.isEpisode) {
        setBusy("match");
        setErr("");
        try {
          await invoke("scrap_rescrap", buildArgs());
        } catch (e) {
          const m = String(e);
          fail(
            /duplicate/i.test(m)
              ? "飞牛已有刮削任务在进行，请稍后点「刷新元数据」查看结果"
              : `飞牛重新匹配失败：${m}`,
          );
          setBusy("");
          return;
        }
        setBusy("");
        onClose();
        showAppToast("已提交飞牛重新匹配，稍后自动刷新该集");
        window.setTimeout(() => onDone(), 2500);
        window.setTimeout(() => onDone(), 7000);
        return;
      }

      setBusy("match");
      setErr("");
      try {
        await writeMetadataOverride(seriesGuid, {
          source: String(hit.source ?? "").trim() || "trim_id",
          id: String(hit.source_id ?? "").trim() || seriesGuid,
          title: hitTitle,
          originalTitle: meta?.originalTitle,
          date: dateStr,
          year: meta?.year || dateStr.slice(0, 4),
          overview: hit.overview ? String(hit.overview).trim() : undefined,
          poster: meta?.posterFromHit ? meta.poster : undefined,
        });
      } catch (e) {
        fail(e);
        setBusy("");
        return;
      }
      setBusy("");
      onDone();
      onClose();
      try {
        await invoke("scrap_rescrap", buildArgs());
      } catch (e) {
        const m = String(e);
        showAppToast(
          /duplicate/i.test(m)
            ? "本地匹配已生效；飞牛已有刮削任务在进行，稍后刷新查看"
            : `本地匹配已生效；飞牛重新匹配失败：${m}`,
        );
        console.warn("[MetaEditModal] 飞牛 rescrap 失败（本地覆盖已生效）:", e);
      }
    },
    [hits, displayMetas, target, season, episode, onDone, onClose, fail],
  );

  const onRefresh = useCallback(async () => {
    if (busy) return;
    setBusy("refresh");
    setErr("");
    try {
      await invoke("refresh_item", { guid: target.guid, mode: 0 });
      onDone();
      flash("已请求刷新元数据");
    } catch (e) {
      fail(e);
    } finally {
      if (alive.current) setBusy("");
    }
  }, [busy, target.guid, onDone, flash, fail]);

  const onUnscrapClick = useCallback(async () => {
    if (busy) return;
    if (!confirmUnscrap) {
      setConfirmUnscrap(true);
      if (unscrapTimer.current) window.clearTimeout(unscrapTimer.current);
      unscrapTimer.current = window.setTimeout(() => {
        if (alive.current) setConfirmUnscrap(false);
      }, 4000);
      return;
    }
    if (unscrapTimer.current) window.clearTimeout(unscrapTimer.current);
    setConfirmUnscrap(false);
    setBusy("unscrap");
    setErr("");
    try {
      await invoke("scrap_unscrap", { guid: target.guid });
      onDone();
      flash("已解除匹配");
    } catch (e) {
      fail(e);
    } finally {
      if (alive.current) setBusy("");
    }
  }, [busy, confirmUnscrap, target.guid, onDone, flash, fail]);

  const canApplyMatch = Boolean(hits && selectedIndex >= 0 && selectedIndex < hits.length) && busy !== "match";

  return createPortal(
    <div className={`me-mask${closing ? " is-closing" : ""}`} onClick={requestClose}>
      <div
        className={`me-modal${closing ? " is-closing" : ""}`}
        role="dialog"
        aria-modal="true"
        aria-label="元数据"
        onClick={(e) => e.stopPropagation()}
      >
        <header className="me-head">
          <div className="me-head-main">
            <h3 className="me-title">元数据</h3>
            {target.isEpisode && <span className="me-badge">本集</span>}
            <span className="me-sub" title={target.title}>
              {target.title}
            </span>
          </div>
          <button type="button" className="me-close" onClick={requestClose} title="关闭 (Esc)" aria-label="关闭">
            <IcoXL size={15} strokeWidth={1.9} />
          </button>
        </header>

        <div className="me-seg-wrap">
          <div className="me-seg" role="tablist" aria-label="元数据功能">
            <span className={`me-seg-thumb${tab === "edit" ? " is-right" : ""}`} aria-hidden="true" />
            <button
              type="button"
              role="tab"
              aria-selected={tab === "match"}
              className={`me-seg-btn${tab === "match" ? " is-active" : ""}`}
              onClick={() => setTab("match")}
            >
              手动匹配
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={tab === "edit"}
              className={`me-seg-btn${tab === "edit" ? " is-active" : ""}`}
              onClick={() => setTab("edit")}
            >
              编辑信息
            </button>
          </div>
        </div>

        <div className="me-body">
          {tab === "match" ? (
            <MetaMatchTab
              source={source}
              onSourceChange={setSource}
              keyword={keyword}
              onKeywordChange={setKeyword}
              onSearch={() => void runSearch()}
              searching={searching}
              enriching={enriching}
              hits={hits}
              displayMetas={displayMetas}
              selectedIndex={selectedIndex}
              onSelect={setSelectedIndex}
              onApplySelected={(idx) => void onApplyIndex(idx)}
              applying={busy === "match"}
              isEpisode={Boolean(target.isEpisode)}
              season={season}
              episode={episode}
              onSeasonChange={setSeason}
              onEpisodeChange={setEpisode}
              targetType={target.type}
            />
          ) : (
            <MetaEditFormTab
              loading={!edit && !loadErr}
              loadErr={loadErr}
              title={title}
              overview={overview}
              airDate={target.isEpisode ? airDate : undefined}
              onTitleChange={setTitle}
              onOverviewChange={setOverview}
              onAirDateChange={target.isEpisode ? setAirDate : undefined}
            />
          )}
        </div>

        {(msg || err) && (
          <div className={`me-status${err ? " is-err" : " is-ok"}`} role="status">
            {err ? (
              <span>{err}</span>
            ) : (
              <>
                <IcoCheckL size={13} strokeWidth={2.4} />
                <span>{msg}</span>
              </>
            )}
          </div>
        )}

        <footer className="me-foot">
          <div className="me-foot-left">
            <button
              type="button"
              className="me-btn"
              disabled={Boolean(busy)}
              onClick={() => void onRefresh()}
            >
              <IcoRefreshL size={13} strokeWidth={2} className={busy === "refresh" ? "me-spin" : ""} />
              <span>{busy === "refresh" ? "刷新中" : "刷新元数据"}</span>
            </button>

            {confirmUnscrap ? (
              <div className="me-confirm-inline">
                <button
                  type="button"
                  className="me-btn is-danger-solid"
                  disabled={Boolean(busy)}
                  onClick={() => void onUnscrapClick()}
                >
                  确认解除
                </button>
                <button
                  type="button"
                  className="me-btn is-ghost"
                  onClick={() => setConfirmUnscrap(false)}
                >
                  取消
                </button>
              </div>
            ) : (
              <button
                type="button"
                className="me-btn is-danger"
                disabled={Boolean(busy)}
                onClick={() => void onUnscrapClick()}
              >
                <IcoUnlinkL size={13} strokeWidth={2} />
                <span>{busy === "unscrap" ? "处理中" : "解除匹配"}</span>
              </button>
            )}
          </div>

          <div className="me-foot-right">
            {tab === "match" ? (
              <button
                type="button"
                className="me-btn is-primary"
                disabled={!canApplyMatch}
                onClick={() => void onApplyIndex(selectedIndex)}
              >
                {busy === "match" && <IcoLoaderL size={13} strokeWidth={2.2} className="me-spin" />}
                <span>{busy === "match" ? "匹配中" : "应用匹配"}</span>
              </button>
            ) : (
              <button
                type="button"
                className="me-btn is-primary"
                disabled={!edit || saving}
                onClick={() => void onSave()}
              >
                {saving && <IcoLoaderL size={13} strokeWidth={2.2} className="me-spin" />}
                <span>{saving ? "保存中" : "保存到飞牛"}</span>
              </button>
            )}
          </div>
        </footer>
      </div>
    </div>,
    document.body,
  );
}
