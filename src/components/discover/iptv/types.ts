// 桌面端「直播 IPTV」数据模型与辅助函数（对齐 NAS /api/v1/iptv/channels 协议）

export type NasIptvChannel = {
  name: string;
  logo: string;
  url: string;
  urls: string[];
  ua?: string;
  referer?: string;
};

export type NasIptvGroup = {
  name: string;
  channels: NasIptvChannel[];
};

export type NasIptvStatus = "ready" | "unpaired" | "disabled" | "initializing" | "error";

export type NasIptvCatalogResponse = {
  status: NasIptvStatus;
  message: string;
  nasUrl: string;
  updated: number;
  stale: boolean;
  groups: NasIptvGroup[];
  totalChannels: number;
  multiLine: number;
};

export type IptvViewMode = "grid" | "list";

export type FlatIptvChannel = NasIptvChannel & {
  group: string;
  isRadio: boolean;
};

/** 判定是否为 FM 广播 / 音频电台频道 */
export function isRadioChannel(group: string, name: string): boolean {
  const hay = `${group} ${name}`.toUpperCase();
  return (
    hay.includes("FM") ||
    hay.includes("广播") ||
    hay.includes("电台") ||
    hay.includes("RADIO") ||
    hay.includes("音乐之声") ||
    hay.includes("中国之声")
  );
}

/** 格式化更新时间（HH:MM） */
export function formatUpdatedTime(ts: number): string {
  if (!ts) return "";
  const d = new Date(ts);
  if (Number.isNaN(d.getTime())) return "";
  return `${String(d.getHours()).padStart(2, "0")}:${String(d.getMinutes()).padStart(2, "0")}`;
}

/** 简化展示 NAS 主机名（去掉协议前缀便于状态栏紧凑呈现） */
export function formatNasHost(nasUrl: string): string {
  try {
    const u = new URL(nasUrl);
    return u.host || nasUrl;
  } catch {
    return nasUrl.replace(/^https?:\/\//i, "").replace(/\/+$/, "");
  }
}
