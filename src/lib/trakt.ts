/**
 * Trakt 桌面端前端服务层：类型定义与 Tauri invoke 封装。
 * 安全口径：Access/Refresh Token 与可选 Secret 仅在 Rust 侧加密落盘与使用，前端绝不接触。
 */
import { invoke } from "@tauri-apps/api/core";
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
  tmdbId: number;
  mediaType: "tv";
  title: string;
  poster: string;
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
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  poster: string;
  progress: number;
  pausedAt: string;
  season: number;
  episode: number;
  episodeTitle: string;
};

export type TraktCalendarItem = {
  tmdbId: number;
  mediaType: "tv";
  title: string;
  poster: string;
  firstAired: string;
  season: number;
  episode: number;
  episodeTitle: string;
};

export type TraktWatchlistItem = {
  tmdbId: number;
  mediaType: "tv" | "movie";
  title: string;
  poster: string;
  year: string;
  listedAt: string;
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
