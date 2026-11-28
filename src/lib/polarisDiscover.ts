/**
 * Polaris 风格发现流配置引擎（对照 wwplayer-polaris-research.md 第二部分 §2.1）：
 * 用一张静态配置表驱动趋势、地区精选、流媒体平台与片厂榜单，全部走 Rust 镜像缓存 `tmdb_polaris_shelf`。
 */
import { invoke } from "@tauri-apps/api/core";
import type { TmdbDiscoverItem } from "../types";

export type PolarisShelfDef = {
  key: string;
  label: string;
  kind: "trending_day" | "trending_week" | "discover";
  mediaType: "tv" | "movie";
  sortBy?: string;
  voteCountGte?: number;
  dateGteDaysAgo?: number;
  withGenres?: string;
  withoutGenres?: string;
  withNetworks?: string;
  withCompanies?: string;
  withOriginalLanguage?: string;
  withOriginCountry?: string;
  animeFilter?: boolean;
};

/** 顶部横幅焦点趋势 */
export const POLARIS_MARQUEE_SHELF: PolarisShelfDef = {
  key: "marquee_tv_day",
  label: "今日焦点趋势",
  kind: "trending_day",
  mediaType: "tv",
};

/** 排行榜横向书架（大数字号码牌）分段 */
export const POLARIS_RANK_TABS: PolarisShelfDef[] = [
  { key: "rank_tv_day", label: "今日剧集", kind: "trending_day", mediaType: "tv" },
  { key: "rank_movie_day", label: "今日电影", kind: "trending_day", mediaType: "movie" },
  { key: "rank_anime_day", label: "今日动漫", kind: "trending_day", mediaType: "tv", animeFilter: true },
  { key: "rank_tv_week", label: "周榜剧集", kind: "trending_week", mediaType: "tv" },
];

/** 环境光卡片（地区与高分精选）分段 */
export const POLARIS_AMBIENT_TABS: PolarisShelfDef[] = [
  {
    key: "amb_us_hot",
    label: "热播美剧",
    kind: "discover",
    mediaType: "tv",
    sortBy: "popularity.desc",
    dateGteDaysAgo: 730,
    withOriginCountry: "US",
    withoutGenres: "16,10763,10764,10766,10767",
    voteCountGte: 20,
  },
  {
    key: "amb_us_top",
    label: "高分美剧",
    kind: "discover",
    mediaType: "tv",
    sortBy: "vote_average.desc",
    withOriginCountry: "US",
    withoutGenres: "16,10763,10764,10766,10767",
    voteCountGte: 300,
  },
  {
    key: "amb_kr_hot",
    label: "热播韩剧",
    kind: "discover",
    mediaType: "tv",
    sortBy: "popularity.desc",
    dateGteDaysAgo: 730,
    withOriginCountry: "KR",
    withoutGenres: "16,10763,10764,10766,10767",
    voteCountGte: 10,
  },
  {
    key: "amb_kr_top",
    label: "高分韩剧",
    kind: "discover",
    mediaType: "tv",
    sortBy: "vote_average.desc",
    withOriginCountry: "KR",
    withoutGenres: "16,10763,10764,10766,10767",
    voteCountGte: 100,
  },
  {
    key: "amb_cn_tv",
    label: "国产剧集",
    kind: "discover",
    mediaType: "tv",
    sortBy: "popularity.desc",
    dateGteDaysAgo: 730,
    withOriginCountry: "CN",
    withoutGenres: "16,10763,10764,10766,10767",
    voteCountGte: 5,
  },
  {
    key: "amb_cn_movie",
    label: "国产电影",
    kind: "discover",
    mediaType: "movie",
    sortBy: "popularity.desc",
    dateGteDaysAgo: 730,
    withOriginCountry: "CN",
    voteCountGte: 10,
  },
  {
    key: "amb_anime_hot",
    label: "热门动漫",
    kind: "discover",
    mediaType: "tv",
    sortBy: "popularity.desc",
    dateGteDaysAgo: 365,
    withGenres: "16",
    withOriginalLanguage: "ja",
    voteCountGte: 30,
  },
];

/** 平台与片厂精选 */
export const POLARIS_BRAND_TABS: PolarisShelfDef[] = [
  { key: "brand_netflix", label: "Netflix", kind: "discover", mediaType: "tv", withNetworks: "213", voteCountGte: 200 },
  { key: "brand_disney", label: "Disney+", kind: "discover", mediaType: "tv", withNetworks: "2739", voteCountGte: 100 },
  { key: "brand_hbo", label: "HBO", kind: "discover", mediaType: "tv", withNetworks: "49", voteCountGte: 150 },
  { key: "brand_apple", label: "Apple TV+", kind: "discover", mediaType: "tv", withNetworks: "2552", voteCountGte: 80 },
  { key: "brand_ghibli", label: "吉卜力", kind: "discover", mediaType: "movie", withCompanies: "10342", voteCountGte: 50 },
  { key: "brand_marvel", label: "漫威", kind: "discover", mediaType: "movie", withCompanies: "420", voteCountGte: 200 },
  { key: "brand_pixar", label: "皮克斯", kind: "discover", mediaType: "movie", withCompanies: "3", voteCountGte: 200 },
];

export type PolarisShelfResp = {
  items?: TmdbDiscoverItem[];
  changed?: boolean;
};

export const fetchPolarisShelf = (def: PolarisShelfDef, force = false) =>
  invoke<PolarisShelfResp>("tmdb_polaris_shelf", {
    arg: { ...def, page: 1, force },
  });
