// player/episodeTypes.ts —— 播放器选集与多季类型定义及集号格式化纯工具。

export interface EpisodeItem {
  guid: string;
  title?: string;
  episode_number?: number;
  season_number?: number;
  duration?: number;
  poster?: string;
  watched?: number;
  ts?: number;
  overview?: string;
}

export interface SeasonOption {
  guid: string;
  title: string;
  seasonNumber?: number;
}

export function padEp(no: number | undefined): string {
  const n = Number(no) || 0;
  return n < 10 ? `0${n}` : String(n);
}
