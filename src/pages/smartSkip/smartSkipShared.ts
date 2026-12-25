import type { SmartSkipSegmentItem } from "../../lib/smartSkipApi";

export type SkipTab = "local" | "results" | "excluded" | "settings";

export type SegmentGroup = {
  key: string;
  seasonGuid: string;
  seriesTitle: string;
  seasonTitle: string;
  title: string;
  poster: string;
  items: SmartSkipSegmentItem[];
};

export type EditSegForm = {
  seasonGuid: string;
  introStart: string;
  introEnd: string;
  creditsStart: string;
  creditsEnd: string;
  applyToSeason: boolean;
};

export function taskStatusLabel(status: string): string {
  switch (status) {
    case "PENDING":
      return "排队中";
    case "RUNNING":
      return "分析中";
    case "COMPLETED":
      return "已完成";
    case "FAILED":
      return "失败";
    default:
      return status || "空闲";
  }
}
