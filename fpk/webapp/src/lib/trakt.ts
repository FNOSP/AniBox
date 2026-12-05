/**
 * Trakt 桌面端前端服务层：类型定义与 Tauri invoke 封装。
 * 安全口径：Access/Refresh Token 与可选 Secret 仅在 Rust 侧加密落盘与使用，前端绝不接触。
 */
import { invoke } from "@/platform";
import type { TmdbDiscoverItem } from "../types";

export type TraktStatus = {
  configured: boolean;
  connected: boolean;
  username: string;
  userSlug: string;
  clientSource: "builtin" | "custom";
  customClientId: string;
  expiresAt: number;
};

export type TraktDeviceCode = {
  device_code: string;
  user_code: string;
  verification_url: string;
  expires_in: number;
  interval: number;
};

export type TraktPollResult = {
  status: "ok" | "pending" | "slow_down" | "expired" | "denied";
  session?: TraktStatus;
};

export type TraktDiscoverResp = {
  mode: string;
  mediaType: "tv" | "movie";
  page: number;
  total: number;
  totalPages: number;
  items: TmdbDiscoverItem[];
  changed?: boolean;
};

export type TraktUpNextItem = {
  traktId?: number;
  tmdbId: number;
  mediaType: "tv";
  title: string;
  poster: string;
  backdropPath?: string;
  year: string;
  season: number;
  episode: number;
  episodeTitle: string;
  completed: number;
  aired: number;
  lastWatchedAt: string;
};

export type TraktPlaybackItem = {
  id: number;
  traktId?: number;
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  poster: string;
  backdropPath?: string;
  progress: number;
  pausedAt: string;
  season: number;
  episode: number;
  episodeTitle: string;
};

export type TraktCalendarItem = {
  traktId?: number;
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  originalTitle?: string;
  rawTitle?: string;
  poster: string;
  backdropPath?: string;
  firstAired: string;
  season: number;
  episode: number;
  episodeTitle: string;
  fromLibrary?: boolean;
};

export type TraktWatchlistItem = {
  traktId?: number;
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  poster: string;
  backdropPath?: string;
  year: string;
  listedAt: string;
  nextAirDate?: string;
  lastAirDate?: string;
  releaseDate?: string;
  status?: string;
  inProduction?: boolean;
  fromLibrary?: boolean;
};

export type TraktWatchHistorySummary = {
  entries: number;
  totalMinutes: number;
  movies: number;
  episodes: number;
  activeDays: number;
  topTitles: {
    title: string;
    minutes: number;
    plays: number;
    type: string;
  }[];
};

export type TraktTrackingOverview = {
  upNext: TraktUpNextItem[];
  playback: TraktPlaybackItem[];
  calendar: TraktCalendarItem[];
  watchlist: TraktWatchlistItem[];
  fetchedAt: number;
};

export type TraktUserStats = {
  watchedMovies: number;
  watchedShows: number;
  totalPlays: number;
  ratingsCount: number;
  ratingDist: [number, number, number, number, number];
  watchedEpisodes?: number;
  totalMinutes?: number;
  commentsCount?: number;
};

export type TraktSyncHistoryResult = {
  addedMovies: number;
  addedEpisodes: number;
  notFound: number;
  skipped: number;
  submittedMovies?: number;
  submittedShows?: number;
  message?: string;
};

export type TraktSyncProgress = {
  stage: "scanning" | "uploading" | "done" | "error";
  message: string;
  scanned?: number;
  done?: number;
  total?: number;
  percent: number;
  addedMovies?: number;
  addedEpisodes?: number;
  notFound?: number;
  skipped?: number;
  submittedMovies?: number;
  submittedShows?: number;
};

export const fetchTraktStatus = () => invoke<TraktStatus>("trakt_status");

export const setTraktCredentials = (clientId: string, clientSecret?: string) =>
  invoke<TraktStatus>("trakt_set_credentials", { clientId, clientSecret: clientSecret || null });

export const clearTraktCredentials = () => invoke<TraktStatus>("trakt_clear_credentials");

export const startTraktDevice = () => invoke<TraktDeviceCode>("trakt_device_start");

export const pollTraktDevice = (deviceCode: string) =>
  invoke<TraktPollResult>("trakt_device_poll", { deviceCode });

export const disconnectTrakt = () => invoke<TraktStatus>("trakt_disconnect");

export const fetchTraktDiscover = (args: {
  mediaType: "tv" | "movie";
  mode: "trending" | "popular" | "anticipated";
  page?: number;
  force?: boolean;
}) => invoke<TraktDiscoverResp>("trakt_discover", { arg: args });

export const fetchTraktTracking = (force = false) =>
  invoke<TraktTrackingOverview>("trakt_tracking_overview", { force });

export const fetchTraktCalendarWeek = (startDate: string, days = 7, force = false) =>
  invoke<{ startDate: string; days: number; items: TraktCalendarItem[] }>("trakt_calendar_week", {
    startDate,
    days,
    force,
  });

export type TraktToggleWatchResult = {
  ok: boolean;
  following: boolean;
  traktSynced?: boolean;
  nextAirDate?: string;
  lastAirDate?: string;
  releaseDate?: string;
};

export const toggleTraktWatch = (mediaType: "tv" | "movie", tmdbId: number, follow: boolean) =>
  invoke<TraktToggleWatchResult>("trakt_toggle_watch", { mediaType, tmdbId, follow });

export const dismissTraktContinue = (playbackIds: number[], showTmdbId?: number) =>
  invoke<{ ok: boolean }>("trakt_dismiss_continue", {
    playbackIds,
    showTmdbId: showTmdbId || null,
  });

export const fetchTraktWatchHistory = (force = false) =>
  invoke<TraktWatchHistorySummary>("trakt_watch_history", { force });

export const fetchTraktUserStats = (force = false) =>
  invoke<TraktUserStats>("trakt_user_stats", { force });

export const syncTraktHistory = () => invoke<TraktSyncHistoryResult>("trakt_sync_history");

export const scrobbleTrakt = (args: {
  action: "start" | "pause" | "stop";
  mediaType: "tv" | "movie";
  tmdbId: number;
  progress: number;
  season?: number;
  episode?: number;
}) => invoke("trakt_scrobble", args);

export const scrobbleTraktByGuid = (
  itemGuid: string,
  action: "start" | "pause" | "stop",
  progress: number,
) => invoke("trakt_scrobble_guid", { itemGuid, action, progress });
