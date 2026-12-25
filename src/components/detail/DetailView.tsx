/* 详情主视图编排器：组合 useDetailMedia / useDetailExternalMeta / useDetailArtwork 三个领域 Hook，
   按 detailStyle / movieDetailStyle 分发渲染 Polaris、杂志风、经典电影与双栏选集（EpisodeRail）+ 弹窗宿主。 */import "../../styles/17-comments.css";
import "../../styles/42-related-tmdb.css";
import "../../styles/50-movie-editorial.css";
import "../../styles/52-community.css";
import "../../styles/55-polaris-detail.css";
import "../../styles/56-community.css";
import "../../styles/57-discover-hub.css";
import "../../styles/63-trakt-reviews.css";

import "../../styles/40-movie-hero.css";
import { type UIEvent, useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Film as IcoFilmL } from "@/components/icons";
import { DetailSkeleton } from "./DetailSkeleton";
import type { MetaTarget } from "./MetaEditModal";
import type { ManageVersionsTarget } from "../common/ManageVersionsModal";
import type { DeleteMediaTarget } from "../common/DeleteMediaModal";
import { BgmDetailSection } from "./BgmDetailSection";
import { detectIsAnime, resolveDetailSourcePriority } from "./bgmMeta";
import { TAB_LABEL } from "./helpers";
import { showAppToast, writeMetadataOverride } from "../../lib/metaApply";
import { OverviewTab } from "./tabs/OverviewTab";
import { RelatedTab } from "./tabs/RelatedTab";
import { CastTab } from "./tabs/CastTab";
import { ReviewsTab } from "./tabs/ReviewsTab";
import { CommentsTab } from "./tabs/CommentsTab";
import { CommunityTab } from "./tabs/CommunityTab";
import { ExtraTab } from "./tabs/ExtraTab";
import { RatingWidget } from "./RatingWidget";
import { MovieHero } from "./MovieHero";
import { MovieHeroEditorial } from "./MovieHeroEditorial";
import { PolarisDetail } from "./polaris/PolarisDetail";
import { PolarisSkeleton } from "./polaris/PolarisSkeleton";
import { PolarisArtwork } from "./polaris/PolarisArtwork";
import { PolarisOnlinePanel } from "./polaris/PolarisOnlinePanel";
import { EpisodeRail } from "./EpisodeRail";
import { DetailModalsHost } from "./DetailModalsHost";
import { useDetailMedia } from "./useDetailMedia";
import { useDetailExternalMeta } from "./useDetailExternalMeta";
import { useDetailArtwork } from "./useDetailArtwork";
import { pick } from "../../lib/format";
import {
  bgmImg,
  imgUrl,
  NAS_HERO_IMG_WIDTH,
  pickLargestImg,
  syncTmdbBackdropQuality,
  tmdbBackdropSize,
  tmdbImg,
} from "../../lib/images";
import { DUR, prefersReducedMotion } from "../../lib/motion";
import { invalidateDetailArtworkCache } from "../../lib/detailArtwork";
import { getCachedVisualSummary, resolveStableVisual } from "./detailVisualCache";
import { seasonLabelOf, versionMeta } from "./episodeUtils";
import type { BgmTag, MediaItem, PersonTarget, PlayItem } from "../../types";

export function DetailView({
  base,
  onBack,
  onOpenTmdb,
  onOpenPerson,
  continueList = [],
  webrsOn = false,
  movieDetailStyle = "editorial",
  detailStyle = "polaris",
  onAmbientSrc,
}: {
  base: MediaItem;
  onBack: () => void;
  onOpenTmdb?: (tmdbId: number, title: string, year: string, mediaType: "tv" | "movie") => void;
  onOpenPerson?: (t: PersonTarget) => void;
  continueList?: PlayItem[];
  webrsOn?: boolean;
  movieDetailStyle?: "classic" | "editorial";
  detailStyle?: "original" | "polaris";
  onAmbientSrc?: (src: string | null) => void;
}) {
  const [tab, setTab] = useState("overview");
  const [onlineMode, setOnlineMode] = useState(false);
  const [zoom, setZoom] = useState("");
  const [subPickerOpen, setSubPickerOpen] = useState(false);
  const [bgmPickerOpen, setBgmPickerOpen] = useState(false);
  const [metaTarget, setMetaTarget] = useState<MetaTarget | null>(null);
  const [epVersionsTarget, setEpVersionsTarget] = useState<ManageVersionsTarget | null>(null);
  const [epUnscrapItem, setEpUnscrapItem] = useState<MediaItem | null>(null);
  const [epRefreshItem, setEpRefreshItem] = useState<MediaItem | null>(null);
  const [epDeleteTarget, setEpDeleteTarget] = useState<DeleteMediaTarget | null>(null);
  const [artworkTick, setArtworkTick] = useState(0);
  const syncBgmRef = useRef(false);
  const autoBgmOverrideGuidRef = useRef("");

  // 首屏防闪切兜底窗口（450ms）
  const [visualFallbackReady, setVisualFallbackReady] = useState(false);
  useEffect(() => {
    setVisualFallbackReady(false);
    setOnlineMode(false);
    setZoom("");
    const t = window.setTimeout(() => setVisualFallbackReady(true), 450);
    return () => window.clearTimeout(t);
  }, [base.guid]);

  // 切换标签页淡入 + 内容区回顶
  const [tabAnim, setTabAnim] = useState(false);
  const bodyRef = useRef<HTMLDivElement>(null);
  useEffect(() => {
    bodyRef.current?.scrollTo({ top: 0 });
    if (prefersReducedMotion()) return;
    setTabAnim(true);
    const t = window.setTimeout(() => setTabAnim(false), DUR.page + 40);
    return () => window.clearTimeout(t);
  }, [tab]);

  const forceExternalRef = useRef<() => void>(() => {});
  const onExternalRefresh = useCallback(() => {
    syncBgmRef.current = true;
    invalidateDetailArtworkCache();
    setArtworkTick((n) => n + 1);
    forceExternalRef.current();
  }, []);

  /* 1. 飞牛媒体与选集/版本/播放域 */
  const media = useDetailMedia({ base, continueList, onExternalRefresh });
  const {
    isSeries,
    isMovie,
    noFnOS,
    data,
    dataReady,
    seasons,
    seasonIdx,
    handleSeasonChange,
    multiSeason,
    seasonGuid,
    seasonNo,
    bgmSeasonKey,
    episodes,
    setEpisodes,
    epsLoading,
    err,
    tmdbAnchor,
    epWatchedManual,
    localWatched,
    epFavManual,
    mediaVersions,
    mediaVersionLabels,
    versionGuid,
    selectedMediaGuid,
    mediaSpecs,
    specsLoading,
    versionPicker,
    setVersionPicker,
    playNote,
    playing,
    playingGuid,
    resumeTarget,
    resumePct,
    epListRef,
    markUserTouchedList,
    selectVersion,
    playWithVersion,
    playEpisode,
    playResume,
    startPlay,
    toggleEpWatched,
    toggleEpFav,
    refreshAll,
  } = media;

  /* 2. 外部元数据域（TMDB + Bangumi + 懒加载分栏） */
  const ext = useDetailExternalMeta({
    base,
    data,
    dataReady,
    isSeries,
    noFnOS,
    tmdbAnchor,
    seasons,
    seasonIdx,
    multiSeason,
    seasonGuid,
    seasonNo,
    bgmSeasonKey,
    episodes,
    setEpisodes,
    tab,
    syncBgmRef,
  });
  forceExternalRef.current = ext.forceRefreshTmdbAndCredits;

  const {
    tmdb,
    tmdbDone,
    tmdbIdStr,
    genres,
    tmdbHist,
    fetchTmdbHist,
    tmdbRecs,
    credits,
    creditsErr,
    creditsBusy,
    creditsCast,
    showCast,
    crew,
    castFrom,
    fbCast,
    castResolved,
    retryCredits,
    bgm,
    bgmSub,
    bgmMeta,
    bgmMatchBusy,
    bgmMatchErr,
    bgmEpByNum,
    animeBanner,
    currentStillMap,
    comments,
    commentsErr,
    commentsBusy,
    commentsMoreBusy,
    commentsDone,
    loadMoreComments,
    retryComments,
    reviews,
    reviewsErr,
    reviewsBusy,
    reviewsMoreBusy,
    reviewsDone,
    loadMoreReviews,
    retryReviews,
    chars,
    persons,
    moreErr,
    moreBusy,
    moreProbed,
    retryMore,
    related,
    relatedGroups,
    relatedErr,
    relatedBusy,
    retryRelated,
    retryBgm,
    applyManualBgm,
  } = ext;

  const movieStills: string[] = useMemo(
    () =>
      Array.isArray((tmdb ?? {}).stills4k)
        ? ((tmdb ?? {}).stills4k as unknown[]).map((p) => String(p ?? "")).filter((p) => p.length > 0)
        : [],
    [tmdb],
  );

  const persistedVisual = getCachedVisualSummary(base.guid);
  const bumpArtworkTick = useCallback(() => setArtworkTick((t) => t + 1), []);

  /* 3. 艺术图偏好域 */
  const artwork = useDetailArtwork({
    baseGuid: base.guid,
    baseTmdbId: base.tmdb_id,
    isSeries,
    tmdb,
    tmdbAnchorId: tmdbAnchor.tmdbId,
    persistedTmdbId: persistedVisual?.tmdbId,
    artworkTick,
    bumpArtworkTick,
    movieStills,
  });

  const showingWebrs =
    webrsOn &&
    (onlineMode ||
      (noFnOS && !isSeries) ||
      (noFnOS && isSeries && !epsLoading && episodes.length === 0));

  /* 当前选中季元数据与多源裁决 */
  const selSeason = isSeries ? seasons[seasonIdx] : undefined;
  const seasonLabel = selSeason ? seasonLabelOf(selSeason, seasonIdx).no : "";
  const seasonOverview = String(selSeason?.overview ?? "").trim();
  const seasonPosterPath = String(selSeason?.poster ?? "").trim();
  const seasonDate = String(selSeason?.release_date || selSeason?.air_date || "").trim();

  const title = String(pick(data ?? {}, ["tvTitle", "title"]) ?? base.title);
  const tmdbHeroPoster = String((tmdb ?? {}).heroPoster ?? persistedVisual?.heroPoster ?? "");
  const bgmCover = bgmImg(
    bgm?.images?.large ||
      bgm?.images?.common ||
      bgm?.images?.medium ||
      bgm?.images?.grid ||
      String(
        pick(
          ((bgmSub as Record<string, unknown> | null)?.images as Record<string, unknown> | null) ?? {},
          ["large", "common", "medium"],
        ) ?? "",
      ),
  );
  const bgmSummary = String(pick(bgmSub ?? {}, ["summary"]) ?? "").trim();
  const isAnimeItem = detectIsAnime(data, ext.tmdbGenres, base);
  const bgmRawTags: BgmTag[] = Array.isArray((bgmSub as Record<string, unknown> | null)?.tags)
    ? ((bgmSub as Record<string, unknown>).tags as BgmTag[])
    : [];
  const bgmRating = ((bgmSub as Record<string, unknown> | null)?.rating ?? {}) as Record<string, unknown>;
  const bgmScore = Number(bgmRating.score ?? 0) || 0;
  const bgmTotal = Number(bgmRating.total ?? 0) || 0;
  const bgmRank = Number(bgmRating.rank ?? 0) || 0;
  const bgmCounts = (bgmRating.count ?? null) as Record<string, number> | null;
  const tmdbScore = Number((tmdb as Record<string, unknown> | null)?.rating ?? 0) || 0;
  const tmdbVotes = Number((tmdb as Record<string, unknown> | null)?.votes ?? 0) || 0;
  const overrideActive = Boolean(pick(data ?? {}, ["_metadata_override"]));
  const overrideRating = Number(pick(data ?? {}, ["_override_rating"]) ?? 0) || 0;
  const overrideDate = String(pick(data ?? {}, ["_override_date"]) ?? "").trim();
  const seasonVote = Number(selSeason?.vote_average ?? 0) || 0;

  const basePoster =
    (isSeries && seasons.length > 1 && seasonPosterPath ? imgUrl(seasonPosterPath) : "") ||
    (tmdbHeroPoster ? tmdbImg(tmdbHeroPoster, "w500") : "") ||
    pickLargestImg((data ?? {}).posters) ||
    (pick(data ?? {}, ["posters", "poster"]) as string) ||
    base.poster ||
    "";
  const baseOverview =
    String(pick(data ?? {}, ["overview"]) ?? "").trim() || String(base.overview ?? "").trim();

  const sourcePriority = resolveDetailSourcePriority({
    isAnime: isAnimeItem,
    bgmMatchedBy: bgm?.matched_by,
    overrideActive,
    overrideRating,
    overrideDate,
    bgmScore,
    bgmTotal,
    bgmDate: String(pick(bgmSub ?? {}, ["date"]) ?? "").trim(),
    bgmTags: bgmRawTags,
    bgmSummary,
    bgmCover,
    tmdbScore,
    tmdbVotes,
    tmdbDate: String(pick(tmdb ?? {}, ["airDate"]) ?? "").trim(),
    tmdbGenres: genres,
    multiSeason: isSeries && seasons.length > 1,
    seasonVote,
    seasonDate,
    seasonOverview,
    baseOverview,
    basePoster,
  });

  const poster = sourcePriority.poster;
  const overview = sourcePriority.overview;
  const bgmTags = sourcePriority.tags;
  const ratingScore = sourcePriority.ratingScore;
  const ratingSource = sourcePriority.ratingSource;
  const ratingTotal = sourcePriority.ratingTotal;
  const airDate = sourcePriority.airDate;
  const ratingSubjectId = bgm?.subject_id ?? base.bgm_id ?? null;

  useEffect(() => fetchTmdbHist(ratingSource), [fetchTmdbHist, ratingSource]);

  const episodeThumbFallback = useMemo(() => {
    const tb = String((tmdb ?? {}).heroBackdrop ?? "");
    if (tb) return tmdbImg(tb, "w780");
    if (animeBanner) return animeBanner;
    const fnb =
      pickLargestImg((data ?? {}).backdrops) ||
      String(pick(data ?? {}, ["backdrops", "backdrop"]) ?? "");
    if (fnb) return imgUrl(fnb);
    return poster ? imgUrl(poster) : "";
  }, [tmdb, animeBanner, data, poster]);

  const originalTitle = String(
    sourcePriority.bgmPrimary
      ? bgm?.name || pick(data ?? {}, ["originalTitle", "original_title", "originalName"]) || ""
      : pick(data ?? {}, ["originalTitle", "original_title", "originalName"]) || bgm?.name || "",
  ).trim();
  const resumeAt = Boolean(base.ts && base.duration && base.ts > 0 && base.ts < base.duration);

  const movieBackdrop = useMemo(() => {
    const tb = String((tmdb ?? {}).heroBackdrop ?? "");
    if (tb) return tmdbImg(tb, tmdbBackdropSize());
    if (animeBanner) return animeBanner;
    const fnb =
      pickLargestImg((data ?? {}).backdrops) ||
      String(pick(data ?? {}, ["backdrops", "backdrop"]) ?? "");
    if (fnb) return imgUrl(fnb, NAS_HERO_IMG_WIDTH);
    if (tmdbHeroPoster) return tmdbImg(tmdbHeroPoster, "w780");
    if (bgmCover) return bgmCover;
    return poster ? imgUrl(poster, NAS_HERO_IMG_WIDTH) : "";
  }, [tmdb, animeBanner, data, tmdbHeroPoster, bgmCover, poster]);

  const runtimeMin = Math.round(Number(pick(data ?? {}, ["duration"]) ?? 0) / 60) || 0;
  const tmdbHeroLogoLight = (() => {
    const a = String(tmdb?.titleLogoAlt ?? persistedVisual?.titleLogoAlt ?? "").trim();
    const p = String(tmdb?.titleLogo ?? persistedVisual?.titleLogo ?? "").trim();
    const pick1 = a.startsWith("/") ? a : p.startsWith("/") ? p : "";
    return pick1 ? tmdbImg(pick1, "w500") : "";
  })();
  const tmdbHeroLogoDark = (() => {
    const a = String(tmdb?.titleLogoAlt ?? persistedVisual?.titleLogoAlt ?? "").trim();
    const p = String(tmdb?.titleLogo ?? persistedVisual?.titleLogo ?? "").trim();
    const pick1 = p.startsWith("/") ? p : a.startsWith("/") ? a : "";
    return pick1 ? tmdbImg(pick1, "w500") : "";
  })();

  /* 飞牛裸条目自动落本地 BGM 覆盖 */
  useEffect(() => {
    if (noFnOS || !dataReady || overrideActive || !tmdbDone || tmdb || !bgmMeta) return;
    if (base.guid.startsWith("fncloud:")) return;
    if (autoBgmOverrideGuidRef.current === base.guid) return;
    const hasFnosPoster = Boolean(
      pickLargestImg((data ?? {}).posters) || pick(data ?? {}, ["posters", "poster"]),
    );
    const hasFnosOverview = Boolean(String(pick(data ?? {}, ["overview"]) ?? "").trim());
    if (hasFnosPoster || hasFnosOverview) return;
    const ovTitle = (bgmMeta.nameCn || bgmMeta.name || "").trim();
    if (!ovTitle) return;
    autoBgmOverrideGuidRef.current = base.guid;
    void writeMetadataOverride(base.guid, {
      source: "bgm",
      id: String(bgmMeta.subjectId),
      title: ovTitle,
      originalTitle: bgmMeta.name || undefined,
      year: bgmMeta.date ? bgmMeta.date.slice(0, 4) : undefined,
      date: bgmMeta.date || undefined,
      overview: bgmSummary || undefined,
      rating: bgmMeta.score ?? undefined,
      poster: bgmCover || undefined,
      backdrop: animeBanner || undefined,
    })
      .then(() => showAppToast(`已自动应用 Bangumi 资料「${ovTitle}」到本地`))
      .catch(() => {});
  }, [
    noFnOS,
    dataReady,
    overrideActive,
    tmdbDone,
    tmdb,
    bgmMeta,
    base.guid,
    data,
    bgmSummary,
    bgmCover,
    animeBanner,
  ]);

  /* 选集头部统计与缺集检测（useMemo 避免大列表重复扫描） */
  const subjectEps = Number(
    (bgmSub as Record<string, unknown> | null)?.eps ??
      (bgmSub as Record<string, unknown> | null)?.total_episodes ??
      0,
  );
  const totalEps = subjectEps > 0 ? subjectEps : episodes.length;
  const infoBox = ((bgmSub as Record<string, unknown> | null)?.infobox ?? []) as {
    key?: string;
    value?: unknown;
  }[];
  const finished = infoBox.some((b) => String(b?.key ?? "").includes("放送结束"));
  const lastAir = useMemo(() => {
    const airDates = episodes.map((e) => String(e.air_date ?? "")).filter(Boolean).sort();
    if (airDates.length) return airDates[airDates.length - 1];
    if (multiSeason && seasonDate) return seasonDate;
    return String(pick(bgmSub ?? {}, ["date"]) ?? "");
  }, [episodes, multiSeason, seasonDate, bgmSub]);

  const seasonLibraryTotal = (() => {
    if (!multiSeason) return totalEps;
    const local = Number(selSeason?.local_number_of_episodes ?? 0) || 0;
    const remote = Number(selSeason?.number_of_episodes ?? 0) || 0;
    return local > 0 ? local : remote > 0 ? remote : 0;
  })();

  const seasonEpInfo = useMemo(() => {
    if (!isSeries || noFnOS || episodes.length === 0) return null;
    const cur = seasons[seasonIdx];
    const nums = new Set<number>();
    for (const ep of episodes) {
      if (ep.episode_number == null || String(ep.episode_number).trim() === "") continue;
      const n = Number(ep.episode_number);
      if (!Number.isInteger(n) || n < 0) continue;
      nums.add(n);
    }
    const seen = nums.size;
    const maxNum = seen ? Math.max(...nums) : 0;
    const seasonTotalLocal = Number(cur?.local_number_of_episodes);
    const seasonTotalRemote = Number(cur?.number_of_episodes);
    const seasonTotalRaw =
      Number.isFinite(seasonTotalLocal) && seasonTotalLocal > 0 ? seasonTotalLocal : seasonTotalRemote;
    const seasonTotal =
      Number.isFinite(seasonTotalRaw) && seasonTotalRaw > 0 && (maxNum === 0 || seasonTotalRaw >= maxNum)
        ? Math.floor(seasonTotalRaw)
        : 0;
    const bgmTotal =
      seasons.length <= 1 && totalEps > 0 && (maxNum === 0 || totalEps >= maxNum) ? totalEps : 0;
    const expected = seasonTotal || bgmTotal || maxNum;
    const seasonNoRaw = Number(cur?.season_number);
    const special = Number.isFinite(seasonNoRaw) && seasonNoRaw === 0;

    const parts: string[] = [];
    if (cur) {
      const label = seasonLabelOf(cur, seasonIdx).no;
      parts.push(seasons.length > 1 ? `${label} / 共 ${seasons.length} 季` : label);
    }
    if (seen === 0) {
      if (expected > 0) parts.push(`共 ${expected} 集`);
      parts.push("集数未知");
      return { text: parts.join(" · "), title: "" };
    }
    if (expected <= 0) {
      parts.push("集数未知");
      return { text: parts.join(" · "), title: "" };
    }
    parts.push(`共 ${expected} 集`);
    if (special) return { text: parts.join(" · "), title: "" };
    const zeroBased = nums.has(0) && !nums.has(expected) && maxNum < expected;
    const start = zeroBased ? 0 : 1;
    const end = zeroBased ? expected - 1 : expected;
    const missing: number[] = [];
    for (let n = start; n <= end; n++) if (!nums.has(n)) missing.push(n);
    if (!missing.length) {
      parts.push("无缺失");
      return { text: parts.join(" · "), title: "" };
    }
    const short = missing.length <= 5;
    parts.push(short ? `缺 ${missing.length} 集（第 ${missing.join("、")} 集）` : `缺 ${missing.length} 集`);
    return { text: parts.join(" · "), title: `缺失集号：第 ${missing.join("、")} 集` };
  }, [isSeries, noFnOS, episodes, seasons, seasonIdx, totalEps]);

  const seasonComplete = multiSeason && !!seasonEpInfo && seasonEpInfo.text.includes("无缺失");
  const seriesFinished = finished || seasonComplete;

  const hasWatchRecord = useMemo(
    () =>
      (!multiSeason &&
        (Number(pick(data ?? {}, ["watched"]) ?? 0) === 1 ||
          Number(pick(data ?? {}, ["ts"]) ?? 0) > 0)) ||
      episodes.some((e) => Number(e.watched) === 1 || (e.ts ?? 0) > 0),
    [multiSeason, data, episodes],
  );

  /* 标签栏配置与防闪切主图 */
  const hasBgmId = Number(bgm?.subject_id ?? 0) > 0 || Number(base.bgm_id ?? 0) > 0;
  const resolvedCommunityTmdbId = Number(
    (tmdb as { tmdbId?: unknown } | null)?.tmdbId || tmdbAnchor.tmdbId || base.tmdb_id || 0,
  );
  const hasTmdb = resolvedCommunityTmdbId > 0;
  const resolvedCommunityBgmId = Number(bgm?.subject_id || base.bgm_id || 0);
  const communityMediaType: "movie" | "tv" | "bgm" | null = hasTmdb
    ? isMovie
      ? "movie"
      : "tv"
    : resolvedCommunityBgmId > 0
      ? "bgm"
      : null;
  const communityWorkId: number | null = hasTmdb
    ? resolvedCommunityTmdbId
    : resolvedCommunityBgmId > 0
      ? resolvedCommunityBgmId
      : null;
  const communityTabIds = communityWorkId ? ["community"] : [];
  const tabIds: string[] = hasBgmId
    ? ["overview", "reviews", "comments", "related", "more", "extra", ...communityTabIds]
    : ["overview", "related", "more", "extra", ...communityTabIds];
  const activeTab = tabIds.includes(tab) ? tab : "overview";

  const pdtTabIds: string[] = hasBgmId
    ? ["more", "reviews", "comments", "related", ...communityTabIds]
    : [...communityTabIds];
  const pdtActiveTab = pdtTabIds.includes(activeTab) ? activeTab : pdtTabIds[0] ?? "";

  useEffect(() => {
    if (detailStyle === "polaris" && pdtActiveTab && tab !== pdtActiveTab) {
      setTab(pdtActiveTab);
    }
  }, [detailStyle, pdtActiveTab, tab]);

  const onDetailScroll = useCallback(
    (e: UIEvent<HTMLElement>) => {
      const el = e.currentTarget;
      if (el.scrollHeight - el.scrollTop - el.clientHeight >= 200) return;
      if (activeTab === "comments") {
        if (!bgm || commentsDone || commentsErr || commentsMoreBusy) return;
        void loadMoreComments();
      } else if (activeTab === "reviews") {
        if (!bgm || reviewsDone || reviewsErr || reviewsMoreBusy) return;
        void loadMoreReviews();
      }
    },
    [
      activeTab,
      bgm,
      commentsDone,
      commentsErr,
      commentsMoreBusy,
      loadMoreComments,
      reviewsDone,
      reviewsErr,
      reviewsMoreBusy,
      loadMoreReviews,
    ],
  );

  const editorialKeywords = Array.isArray(tmdb?.keywords) ? (tmdb.keywords as string[]) : [];
  const editorialAliases = Array.isArray(tmdb?.aliases) ? (tmdb.aliases as string[]) : [];

  const pdtTabsNavEl =
    pdtTabIds.length === 0 ? null : pdtTabIds.length === 1 ? (
      <div className="pdt-section-head pdt-tabs-single-head">
        <span className="pdt-heading">{TAB_LABEL[pdtTabIds[0]]}</span>
      </div>
    ) : (
      <div className="pdt-tabs-head">
        <nav className="pdt-tabs-seg" role="tablist" aria-label="详情扩展内容">
          {pdtTabIds.map((id) => (
            <button
              key={id}
              type="button"
              role="tab"
              aria-selected={pdtActiveTab === id}
              className={`pdt-tabs-btn${pdtActiveTab === id ? " active" : ""}`}
              onClick={() => setTab(id)}
            >
              {TAB_LABEL[id]}
            </button>
          ))}
        </nav>
      </div>
    );

  const tabsNavEl = (
    <nav className="dseg dv2-seg" role="tablist">
      {tabIds.map((id) => (
        <button
          key={id}
          role="tab"
          aria-selected={activeTab === id}
          className={`dseg-btn${activeTab === id ? " active" : ""}`}
          onClick={() => setTab(id)}
        >
          {TAB_LABEL[id]}
        </button>
      ))}
      <button
        role="button"
        aria-pressed={onlineMode}
        className={`dseg-btn dv2-switch${onlineMode ? " switch-on" : ""}`}
        title="切换右列：本地选集 ↔ 在线资源搜索"
        onClick={() => setOnlineMode((v) => !v)}
      >
        Switch
      </button>
    </nav>
  );

  const renderSharedTabPanels = (
    currentTab: string,
    opts?: { disableRelatedTmdbFallback?: boolean; bgmOnlyCast?: boolean },
  ) => (
    <>
      {currentTab === "related" && (
        <RelatedTab
          related={related}
          relatedGroups={relatedGroups}
          relatedBusy={relatedBusy}
          relatedErr={relatedErr}
          retryRelated={retryRelated}
          tmdbRecs={tmdbRecs}
          tmdbDone={tmdbDone}
          mediaType={isSeries ? "tv" : "movie"}
          onOpenTmdb={onOpenTmdb}
          disableTmdbFallback={opts?.disableRelatedTmdbFallback}
        />
      )}
      {currentTab === "more" && (
        <CastTab
          cast={castResolved}
          castFrom={castFrom}
          showCast={showCast}
          chars={chars}
          credits={credits}
          creditsBusy={creditsBusy}
          creditsCast={creditsCast}
          creditsErr={creditsErr}
          crew={crew}
          fbCast={fbCast}
          moreBusy={moreBusy}
          moreErr={moreErr}
          moreProbed={moreProbed}
          persons={persons}
          retryCredits={retryCredits}
          retryMore={retryMore}
          onOpenPerson={onOpenPerson}
          bgmOnly={opts?.bgmOnlyCast}
        />
      )}
      {currentTab === "extra" && (
        <ExtraTab
          tmdb={tmdb}
          tmdbDone={tmdbDone}
          bgmMeta={bgmMeta}
          onRematchBgm={() => setBgmPickerOpen(true)}
        />
      )}
      {currentTab === "reviews" && (
        <ReviewsTab
          loadMoreReviews={loadMoreReviews}
          retryReviews={retryReviews}
          reviews={reviews}
          reviewsBusy={reviewsBusy}
          reviewsDone={reviewsDone}
          reviewsErr={reviewsErr}
          reviewsMoreBusy={reviewsMoreBusy}
        />
      )}
      {currentTab === "comments" && (
        <CommentsTab
          comments={comments}
          commentsBusy={commentsBusy}
          commentsDone={commentsDone}
          commentsErr={commentsErr}
          commentsMoreBusy={commentsMoreBusy}
          retryComments={retryComments}
        />
      )}
      {currentTab === "community" && (
        <CommunityTab
          mediaType={communityMediaType}
          tmdbId={communityWorkId}
          title={title || base.title || ""}
          itemGuid={base.guid}
          bgmComments={hasBgmId ? comments : null}
          bgmCommentsBusy={commentsBusy}
          bgmCommentsDone={commentsDone}
          bgmCommentsErr={commentsErr}
          bgmCommentsMoreBusy={commentsMoreBusy}
          onBgmMore={loadMoreComments}
          onBgmRetry={retryComments}
        />
      )}
    </>
  );

  const tabsBodyEl = (
    <div ref={bodyRef} className={`dbody dv2-body${tabAnim ? " view-in" : ""}`} onScroll={onDetailScroll}>
      {activeTab === "overview" && (
        <OverviewTab
          bgmTags={bgmTags}
          bgmMeta={bgmMeta}
          bgmCounts={bgmCounts}
          showBgmHistogram={isMovie}
          bgmIsAnime={detectIsAnime(data, genres) === true}
          bgmMatchBusy={bgmMatchBusy}
          bgmMatchErr={bgmMatchErr}
          onRetryBgm={retryBgm}
          onRematchBgm={() => setBgmPickerOpen(true)}
          overview={overview}
          setZoom={setZoom}
          tmdb={tmdb}
          tmdbDone={tmdbDone}
          showStills={!isMovie}
          artwork={artwork.classicArtworkConfig}
        />
      )}
      {renderSharedTabPanels(activeTab)}
    </div>
  );

  const renderEditorialTabsBody = (
    currentTab: string,
    opts?: { disableRelatedTmdbFallback?: boolean; bgmOnlyCast?: boolean },
  ) => (
    <div
      ref={bodyRef}
      className={`dbody dv2-body mved-tabbody${tabAnim ? " view-in" : ""}`}
      onScroll={onDetailScroll}
    >
      {currentTab === "overview" && (
        <div className="dpanel mved-overview">
          {overview ? <p className="mved-lead">{overview}</p> : <div className="empty">暂无简介</div>}
          {editorialKeywords.length > 0 && (
            <div className="mved-ov-sec">
              <div className="mved-ov-t">关键词</div>
              <div className="mved-ov-tags">
                {editorialKeywords.slice(0, 10).map((k) => (
                  <span className="mved-tag" key={k}>
                    {k}
                  </span>
                ))}
              </div>
            </div>
          )}
          {editorialAliases.length > 0 && (
            <div className="mved-ov-sec">
              <div className="mved-ov-t">别名</div>
              <div className="mved-alias">{editorialAliases.join(" / ")}</div>
            </div>
          )}
          <BgmDetailSection
            meta={bgmMeta}
            ratingCounts={bgmCounts}
            showHistogram
            isAnime={detectIsAnime(data, genres) === true}
            busy={bgmMatchBusy}
            error={bgmMatchErr}
            onRetry={retryBgm}
            onRematch={() => setBgmPickerOpen(true)}
          />
          {detailStyle === "original" && (
            <div className="mved-ov-sec">
              <PolarisArtwork
                pools={artwork.artworkImagePools}
                picks={artwork.artworkPicks}
                pickedSources={artwork.artworkSources}
                defaults={artwork.artworkDefaults}
                onSave={artwork.saveArtwork}
                onApplied={artwork.handleArtworkApplied}
                loading={!tmdbDone}
                variant="classic"
              />
            </div>
          )}
        </div>
      )}
      {renderSharedTabPanels(currentTab, opts)}
    </div>
  );

  const renderPdtTabsBody = (currentTab: string) =>
    !currentTab ? null : (
      <div className="pdt-tabs-body">
        <div className="pdt-tabs-card">
          {renderEditorialTabsBody(currentTab, {
            disableRelatedTmdbFallback: true,
            bgmOnlyCast: true,
          })}
        </div>
      </div>
    );

  /* 首屏主图防闪切闸门 */
  const artworkSettled = artwork.artworkOwnerStr
    ? artwork.artworkSettledOwner === artwork.artworkOwnerStr
    : tmdbDone;
  const tmdbBackdropImg = (() => {
    const tb = String((tmdb ?? {}).heroBackdrop ?? persistedVisual?.heroBackdrop ?? "");
    return tb ? tmdbImg(tb, tmdbBackdropSize()) : "";
  })();
  const tmdbPosterImg = tmdbHeroPoster ? tmdbImg(tmdbHeroPoster, "w500") : "";
  const seasonOwnPoster =
    isSeries && seasons.length > 1 && seasonPosterPath ? imgUrl(seasonPosterPath) : "";
  const stableBackdrop = syncTmdbBackdropQuality(
    resolveStableVisual({
      preferred: artwork.prefBackdrop,
      tmdbImage: tmdbBackdropImg,
      fallbackImage: movieBackdrop,
      artworkSettled,
      tmdbDone,
      fallbackTimedOut: visualFallbackReady,
    }),
  );
  const stablePoster = resolveStableVisual({
    preferred: artwork.prefPoster,
    priorityFallback: seasonOwnPoster,
    tmdbImage: tmdbPosterImg,
    fallbackImage: poster,
    artworkSettled,
    tmdbDone,
    fallbackTimedOut: visualFallbackReady,
  });
  const stableLogoLight = resolveStableVisual({
    preferred: artwork.prefLogo,
    tmdbImage: tmdbHeroLogoLight,
    fallbackImage: "",
    artworkSettled,
    tmdbDone,
    fallbackTimedOut: visualFallbackReady,
  });
  const stableLogoDark = resolveStableVisual({
    preferred: artwork.prefLogo,
    tmdbImage: tmdbHeroLogoDark,
    fallbackImage: "",
    artworkSettled,
    tmdbDone,
    fallbackTimedOut: visualFallbackReady,
  });

  // 影院版式（polaris）上报当前主图供动态海报环境光采样
  const ambientTargetSrc =
    detailStyle === "polaris" && dataReady ? stableBackdrop || stablePoster || null : null;
  useEffect(() => {
    onAmbientSrc?.(ambientTargetSrc);
    return () => {
      onAmbientSrc?.(null);
    };
  }, [ambientTargetSrc, onAmbientSrc]);

  // 预计算 MovieHero / MovieHeroEditorial 的版本列表（避免在循环中重复调 versionLabels）
  const movieVersionItems = useMemo(() => {
    if (versionGuid !== base.guid) return undefined;
    return mediaVersions.map((v, i) => ({
      mediaGuid: v.media_guid,
      label: mediaVersionLabels[i] ?? "",
      meta: versionMeta(v),
    }));
  }, [versionGuid, base.guid, mediaVersions, mediaVersionLabels]);

  const bgmCacheKey = multiSeason && seasonNo > 1 ? seasonGuid || `season-${seasonNo}` : base.guid;
  const resolvedTmdbIdNum =
    Number((tmdb as { tmdbId?: unknown } | null)?.tmdbId || tmdbAnchor.tmdbId || base.tmdb_id || 0) ||
    undefined;

  return (
    <main
      className={`content detail-full${
        detailStyle === "polaris"
          ? " pdt-detail"
          : isMovie
            ? movieDetailStyle === "editorial"
              ? " mved-detail"
              : " mv-detail"
            : ""
      }`}
    >
      <div className="dv2-rail" style={isMovie ? { display: "none" } : undefined}>
        <button className="back" onClick={onBack} title="返回上一页">
          ‹ 返回
        </button>
        <h1 className="dv2-rail-title">
          {title || "（无标题）"}
          {isSeries && seasons.length > 1 && seasonLabel && (
            <span className="dv2-rail-season"> · {seasonLabel}</span>
          )}
          {originalTitle && originalTitle !== title && (
            <span className="dv2-rail-orig">（{originalTitle}）</span>
          )}
        </h1>
        {!noFnOS && (
          <button
            className="dv2-meta-btn"
            title="元数据操作（编辑 / 手动匹配 / 解除匹配 / 刷新）"
            onClick={() =>
              setMetaTarget({
                guid: base.guid,
                title: title || base.title,
                type: isSeries ? "TV" : "Movie",
                seriesGuid: base.guid,
                isAnime: isAnimeItem,
              })
            }
          >
            ⋯
          </button>
        )}
      </div>

      {err && <div className="err">{err}</div>}

      {!dataReady && !err && (
        detailStyle === "polaris" ? (
          <PolarisSkeleton onBack={onBack} isSeries={isSeries} />
        ) : (
          <DetailSkeleton />
        )
      )}

      {dataReady && detailStyle === "polaris" && (
        <PolarisDetail
          m={{
            base,
            tmdbId: resolvedTmdbIdNum,
            bgmSubjectId: Number(ratingSubjectId ?? 0) || undefined,
            bgmCover:
              String(
                ((bgmSub as Record<string, unknown> | null)?.images as Record<string, unknown> | undefined)
                  ?.common ||
                  (bgm as { cover?: unknown } | null)?.cover ||
                  "",
              ).trim() || undefined,
            title,
            originalTitle,
            isSeries,
            isMovie,
            noFnOS,
            backdrop: stableBackdrop,
            poster: stablePoster,
            logoLight: stableLogoLight,
            logoDark: stableLogoDark,
            rating: ratingScore,
            ratingSource,
            bgmRank: bgmMeta?.rank ?? (bgmRank > 0 ? bgmRank : null),
            bgmPlatform: bgmMeta?.platform || undefined,
            votes: ratingTotal,
            year: String(pick(tmdb ?? {}, ["year"]) ?? "").trim(),
            runtimeMin,
            genres,
            overview,
            releaseDate:
              String(pick(tmdb ?? {}, ["airDate"]) ?? "").trim() ||
              String(base.release_date ?? "").trim(),
            seasons,
            seasonIdx,
            episodes,
            epsLoading,
            onSeasonChange: handleSeasonChange,
            seasonLibraryTotal,
            seriesFinished,
            lastAir,
            seasonEpInfo,
            playing,
            playingGuid,
            onPlay: startPlay,
            onPlayEpisode: (guid) => void playEpisode(guid),
            resumeTarget,
            resumePct,
            isEpSeen: (ep) => {
              const pct =
                ep.ts && ep.duration && ep.duration > 0 ? Math.min(100, (ep.ts / ep.duration) * 100) : 0;
              return (
                epWatchedManual[ep.guid] ??
                (localWatched.has(ep.guid) || Number(ep.watched) === 1 || pct >= 80)
              );
            },
            onToggleEpWatched: (ep, current) => void toggleEpWatched(ep, current),
            isEpFav: (ep) => epFavManual[ep.guid] ?? Number(ep.is_favorite) === 1,
            onToggleEpFav: (ep, num) => toggleEpFav(ep, num, title || base.title, poster || ""),
            epThumb: (ep, num) =>
              ep.poster
                ? imgUrl(ep.poster)
                : currentStillMap[num]
                  ? imgUrl(tmdbImg(currentStillMap[num], "w300"))
                  : episodeThumbFallback,
            epDesc: (ep, num) => {
              const bgmEp = bgmEpByNum.get(num);
              return String(ep.overview || bgmEp?.desc || "").trim();
            },
            versions: mediaVersions,
            versionsGuid: versionGuid,
            selectedMediaGuid,
            onVersionChange: (mg) => selectVersion(versionGuid, mg),
            filePath:
              mediaVersions.find((v) => v.media_guid === selectedMediaGuid)?.file_path || "",
            specs: mediaSpecs,
            specsLoading,
            tmdbDone,
            imagePools: artwork.artworkImagePools,
            artworkPicks: artwork.artworkPicks,
            artworkSources: artwork.artworkSources,
            artworkDefaults: artwork.artworkDefaults,
            onSaveArtwork: artwork.saveArtwork,
            onArtworkApplied: artwork.handleArtworkApplied,
            cast: castResolved,
            crew,
            recommendations: tmdbRecs,
            tags: bgmTags,
            bgmMeta,
            bgmCounts,
            bgmIsAnime: detectIsAnime(data, genres) === true,
            bgmMatchBusy,
            bgmMatchErr,
            onRetryBgm: retryBgm,
            onRematchBgm: () => setBgmPickerOpen(true),
            tabsNav: pdtTabsNavEl,
            tabsBody: renderPdtTabsBody(pdtActiveTab),
            activeTab: pdtActiveTab,
            onBack,
            onOpenPerson,
            onOpenTmdb,
            onMeta: noFnOS
              ? undefined
              : () =>
                  setMetaTarget({
                    guid: base.guid,
                    title: title || base.title,
                    type: isSeries ? "TV" : "Movie",
                    seriesGuid: base.guid,
                    isAnime: isAnimeItem,
                  }),
            onEpMeta: (ep, num, initialTab) =>
              setMetaTarget({
                guid: ep.guid,
                title: `第 ${num} 集${ep.title ? `. ${ep.title}` : ""}`,
                type: "TV",
                seriesGuid: base.guid,
                seriesTitle: title || base.title,
                seasonNumber: ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1,
                episodeNumber: ep.episode_number ?? num,
                isEpisode: true,
                initialTab: initialTab ?? "match",
                isAnime: isAnimeItem,
              }),
            onEpManageVersions: (ep, num) => {
              const sNo =
                Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
              const epNo = ep.episode_number ?? num;
              const sub = `第 ${sNo} 季 第 ${epNo} 集`;
              const showTitle = title || base.title;
              setEpVersionsTarget({
                guid: ep.guid,
                title: `《${showTitle}》 ${sub}`,
                baseTitle: showTitle,
                subtitle: sub,
                type: "TV",
                isEpisode: true,
                seriesGuid: base.guid,
                seriesTitle: showTitle,
                seasonNumber: sNo,
                episodeNumber: epNo,
                isAnime: isAnimeItem,
              });
            },
            onEpUnscrap: (ep, num) => {
              const sNo =
                Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
              const epNo = ep.episode_number ?? num;
              setEpUnscrapItem({
                guid: ep.guid,
                title: `${title || base.title} 第 ${sNo} 季 第 ${epNo} 集`,
                type: "Episode",
              });
            },
            onEpRefreshMeta: (ep, num) => {
              const sNo =
                Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
              const epNo = ep.episode_number ?? num;
              setEpRefreshItem({
                guid: ep.guid,
                title: `${title || base.title} 第 ${sNo} 季 第 ${epNo} 集`,
                type: "Episode",
              });
            },
            onEpDelete: (ep, num) => {
              const sNo =
                Number(ep.season_number ?? seasons[seasonIdx]?.season_number ?? seasonIdx + 1) || 1;
              const epNo = ep.episode_number ?? num;
              setEpDeleteTarget({
                guid: ep.guid,
                title: title || base.title,
                subtitle: ` 第 ${sNo} 季 第 ${epNo} 集`,
              });
            },
            onSubtitle: () => setSubPickerOpen(true),
            webrsOn,
            onlineMode,
            onToggleOnline: () => setOnlineMode((v) => !v),
            onlineSlot: webrsOn ? (
              <PolarisOnlinePanel
                title={title || base.title}
                kind={
                  Number(base.bgm_id ?? 0) > 0 || Number(bgm?.subject_id ?? 0) > 0 || isAnimeItem
                    ? undefined
                    : "maccms"
                }
                poster={poster || movieBackdrop || undefined}
              />
            ) : undefined,
            favItem: {
              guid: base.guid,
              title,
              tvTitle: String(pick(data ?? {}, ["tv_title", "tvTitle"]) ?? "").trim(),
              poster: String(poster ?? ""),
              type: String(pick(data ?? {}, ["type"]) ?? base.type ?? ""),
              seasonNumber: Number(pick(data ?? {}, ["season_number", "seasonNumber"]) ?? 0) || 0,
              episodeNumber: Number(pick(data ?? {}, ["episode_number", "episodeNumber"]) ?? 0) || 0,
            },
          }}
        />
      )}

      {dataReady && detailStyle === "original" && isMovie && movieDetailStyle === "editorial" && (
        <MovieHeroEditorial
          title={title}
          originalTitle={originalTitle}
          backdrop={stableBackdrop}
          poster={stablePoster}
          rating={ratingScore}
          votes={ratingTotal}
          year={String(pick(tmdb ?? {}, ["year"]) ?? "").trim()}
          runtimeMin={runtimeMin}
          genres={genres}
          overview={overview}
          cast={castResolved}
          stills={movieStills}
          tmdb={tmdb}
          releaseDate={
            String(pick(tmdb ?? {}, ["airDate"]) ?? "").trim() || String(base.release_date ?? "").trim()
          }
          resumeAt={resumeAt}
          playing={playing}
          onPlay={startPlay}
          onBack={onBack}
          onMeta={() =>
            setMetaTarget({
              guid: base.guid,
              title: title || base.title,
              type: "Movie",
              seriesGuid: base.guid,
              isAnime: isAnimeItem,
            })
          }
          onOpenPerson={
            onOpenPerson
              ? (c) =>
                  onOpenPerson({
                    source: "tmdb",
                    id: Number(c.id ?? 0),
                    name: String(c.name ?? ""),
                    profile: c.profile ? String(c.profile) : undefined,
                  })
              : undefined
          }
          favItem={{
            guid: base.guid,
            title,
            tvTitle: "",
            poster: String(poster ?? ""),
            type: String(pick(data ?? {}, ["type"]) ?? base.type ?? ""),
            seasonNumber: 0,
            episodeNumber: 0,
          }}
          versions={movieVersionItems}
          selectedVersion={versionGuid === base.guid ? selectedMediaGuid : undefined}
          onVersionChange={(mg) => selectVersion(versionGuid, mg)}
          filePath={mediaVersions.find((v) => v.media_guid === selectedMediaGuid)?.file_path || ""}
          tabsNav={tabsNavEl}
          tabsBody={renderEditorialTabsBody(activeTab)}
          crew={crew}
          typeLabel={base.type === "Movie" ? "电影" : "剧集"}
          tmdbId={resolvedTmdbIdNum}
        />
      )}

      {dataReady && detailStyle === "original" && isMovie && movieDetailStyle !== "editorial" && (
        <MovieHero
          title={title}
          originalTitle={originalTitle}
          backdrop={stableBackdrop}
          poster={stablePoster}
          rating={ratingScore}
          votes={ratingTotal}
          year={String(pick(tmdb ?? {}, ["year"]) ?? "").trim()}
          runtimeMin={runtimeMin}
          genres={genres}
          overview={overview}
          cast={castResolved}
          stills={movieStills}
          tmdbId={resolvedTmdbIdNum}
          resumeAt={resumeAt}
          playing={playing}
          onPlay={startPlay}
          onBack={onBack}
          onMeta={() =>
            setMetaTarget({
              guid: base.guid,
              title: title || base.title,
              type: "Movie",
              seriesGuid: base.guid,
              isAnime: isAnimeItem,
            })
          }
          onOpenPerson={
            onOpenPerson
              ? (c) =>
                  onOpenPerson({
                    source: "tmdb",
                    id: Number(c.id ?? 0),
                    name: String(c.name ?? ""),
                    profile: c.profile ? String(c.profile) : undefined,
                  })
              : undefined
          }
          favItem={{
            guid: base.guid,
            title,
            tvTitle: "",
            poster: String(poster ?? ""),
            type: String(pick(data ?? {}, ["type"]) ?? base.type ?? ""),
            seasonNumber: 0,
            episodeNumber: 0,
          }}
          versions={movieVersionItems}
          selectedVersion={versionGuid === base.guid ? selectedMediaGuid : undefined}
          onVersionChange={(mg) => selectVersion(versionGuid, mg)}
        />
      )}

      {dataReady && detailStyle === "original" && !(isMovie && movieDetailStyle === "editorial") && (
        <div className={`dv2${isMovie ? " dv2-movie" : ""}`}>
          <div className="dv2-left">
            <div className="dv2-top" style={isMovie ? { display: "none" } : undefined}>
              <div className="dv2-poster">
                {stablePoster || (tmdbDone && bgmCover) ? (
                  <img src={stablePoster ? imgUrl(stablePoster) : bgmCover} alt={title} draggable={false} />
                ) : (
                  <div className="poster-empty">
                    <IcoFilmL size={22} strokeWidth={1.8} />
                  </div>
                )}
              </div>
              <div className="dv2-topinfo">
                <RatingWidget
                  subjectId={ratingSubjectId}
                  date={airDate}
                  score={ratingScore}
                  scoreSource={ratingSource}
                  total={ratingTotal}
                  rank={ratingSource === "bgm" && bgmRank > 0 ? bgmRank : null}
                  tmdbId={tmdbIdStr}
                  counts={ratingSource === "bgm" && bgmCounts ? bgmCounts : tmdbHist}
                  countsSource={ratingSource === "bgm" && bgmCounts ? "bgm" : tmdbHist ? "tmdb" : "none"}
                  autoWatching={hasWatchRecord}
                  favItem={{
                    guid: base.guid,
                    title:
                      String(pick(data ?? {}, ["tv_title", "tvTitle"]) ?? "").trim() ||
                      String(pick(data ?? {}, ["title"]) ?? base.title ?? ""),
                    tvTitle: String(pick(data ?? {}, ["tv_title", "tvTitle"]) ?? "").trim(),
                    poster: String(poster ?? ""),
                    type: String(pick(data ?? {}, ["type"]) ?? base.type ?? ""),
                    seasonNumber: Number(pick(data ?? {}, ["season_number", "seasonNumber"]) ?? 0) || 0,
                    episodeNumber: Number(pick(data ?? {}, ["episode_number", "episodeNumber"]) ?? 0) || 0,
                  }}
                />
                {playNote && <div className="play-note">{playNote}</div>}
              </div>
            </div>

            {tabsNavEl}
            {tabsBodyEl}
          </div>

          <EpisodeRail
            base={base}
            title={title}
            poster={poster}
            movieBackdrop={movieBackdrop}
            isSeries={isSeries}
            isMovie={isMovie}
            noFnOS={noFnOS}
            isAnimeItem={isAnimeItem}
            bgmSubjectId={Number(bgm?.subject_id ?? 0) || 0}
            webrsOn={webrsOn}
            onlineMode={onlineMode}
            showingWebrs={showingWebrs}
            playing={playing}
            playingGuid={playingGuid}
            resumeAt={resumeAt}
            seasons={seasons}
            seasonIdx={seasonIdx}
            episodes={episodes}
            epsLoading={epsLoading}
            totalEps={totalEps}
            seasonLibraryTotal={seasonLibraryTotal}
            seriesFinished={seriesFinished}
            lastAir={lastAir}
            seasonEpInfo={seasonEpInfo}
            resumeTarget={resumeTarget}
            resumePct={resumePct}
            versionGuid={versionGuid}
            mediaVersions={mediaVersions}
            selectedMediaGuid={selectedMediaGuid}
            bgmEpByNum={bgmEpByNum}
            epWatchedManual={epWatchedManual}
            localWatched={localWatched}
            currentStillMap={currentStillMap}
            episodeThumbFallback={episodeThumbFallback}
            epListRef={epListRef}
            onUserTouchList={markUserTouchedList}
            onSeasonChange={handleSeasonChange}
            onSelectVersion={selectVersion}
            onStartPlay={() => void startPlay()}
            onPlayResume={playResume}
            onPlayEpisode={(guid) => void playEpisode(guid)}
            onToggleEpWatched={(ep, current) => void toggleEpWatched(ep, current)}
            onOpenMeta={setMetaTarget}
          />
        </div>
      )}

      <DetailModalsHost
        title={title}
        fallbackTitle={base.title}
        originalTitle={originalTitle}
        multiSeason={multiSeason}
        seasonNo={seasonNo}
        bgmCacheKey={bgmCacheKey}
        ratingSubjectId={ratingSubjectId}
        versionPicker={versionPicker}
        onCloseVersionPicker={() => setVersionPicker(null)}
        onPickVersion={(guid, mediaGuid) => {
          selectVersion(guid, mediaGuid);
          setVersionPicker(null);
          playWithVersion(guid, mediaGuid);
        }}
        zoom={zoom}
        onCloseZoom={() => setZoom("")}
        metaTarget={metaTarget}
        onSetMetaTarget={setMetaTarget}
        epVersionsTarget={epVersionsTarget}
        onCloseEpVersions={() => setEpVersionsTarget(null)}
        epUnscrapItem={epUnscrapItem}
        onCloseEpUnscrap={() => setEpUnscrapItem(null)}
        epRefreshItem={epRefreshItem}
        onCloseEpRefresh={() => setEpRefreshItem(null)}
        epDeleteTarget={epDeleteTarget}
        onCloseEpDelete={() => setEpDeleteTarget(null)}
        subPickerOpen={subPickerOpen}
        onCloseSubPicker={() => setSubPickerOpen(false)}
        bgmPickerOpen={bgmPickerOpen}
        onCloseBgmPicker={() => setBgmPickerOpen(false)}
        onApplyManualBgm={applyManualBgm}
        onRefreshAll={refreshAll}
      />
    </main>
  );
}
