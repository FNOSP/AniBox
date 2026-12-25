// 桌面端「直播 IPTV」四态引导卡（未绑定 NAS / 已关闭接入 / 引擎初始化中 / 连接异常）
import {
  AlertTriangle as IcoWarn,
  KeyRound as IcoKey,
  Loader2 as IcoLoader,
  Radio as IcoRadio,
  RefreshCw as IcoRefresh,
  Settings as IcoSettings,
} from "@/components/icons";
import type { NasIptvStatus } from "./types";

export function IptvGuideCard({
  status,
  message,
  onOpenNasSettings,
  onRetry,
}: {
  status: Exclude<NasIptvStatus, "ready">;
  message: string;
  onOpenNasSettings: () => void;
  onRetry: () => void;
}) {
  const isUnpaired = status === "unpaired";
  const isDisabled = status === "disabled";
  const isInit = status === "initializing";

  const title = isUnpaired
    ? "绑定 NAS 增强服务后自动接入直播源"
    : isDisabled
      ? "已暂停自动接入 NAS 直播源"
      : isInit
        ? "NAS 直播源引擎正在初始化"
        : "暂时无法获取 NAS 直播频道";

  const desc = isUnpaired
    ? "在「设置 → NAS 服务」填入飞牛 NAS 地址与 ABK1 授权码并激活，即可自动同步全量直播频道与台标。"
    : isDisabled
      ? "重新打开「自动接入 NAS 直播源」开关后，频道列表会立即自动加载。"
      : isInit
        ? message || "首次启动正在抓取频道列表，页面将每 5 秒自动检测并加载。"
        : message || "请确认飞牛 NAS 上的 AniBox 服务与内置直播源引擎正在运行。";

  return (
    <div className="niptv-guide-wrap">
      <div className="niptv-guide">
        <div className={`niptv-guide-ico ${status}`}>
          {isUnpaired ? (
            <IcoRadio size={26} strokeWidth={1.8} />
          ) : isDisabled ? (
            <IcoSettings size={24} strokeWidth={1.8} />
          ) : isInit ? (
            <IcoLoader size={24} strokeWidth={2} className="niptv-spin" />
          ) : (
            <IcoWarn size={24} strokeWidth={1.8} />
          )}
        </div>
        <h3 className="niptv-guide-title">{title}</h3>
        <p className="niptv-guide-desc">{desc}</p>
        <div className="niptv-guide-acts">
          {(isUnpaired || isDisabled) && (
            <button type="button" className="niptv-btn primary" onClick={onOpenNasSettings}>
              <IcoKey size={14} strokeWidth={2} />
              <span>{isUnpaired ? "前往绑定 NAS 服务" : "打开 NAS 服务设置"}</span>
            </button>
          )}
          {!isUnpaired && !isDisabled && (
            <>
              <button type="button" className="niptv-btn primary" onClick={onRetry}>
                <IcoRefresh size={14} strokeWidth={2} />
                <span>立即刷新</span>
              </button>
              <button type="button" className="niptv-btn ghost" onClick={onOpenNasSettings}>
                <IcoSettings size={14} strokeWidth={2} />
                <span>检查 NAS 配置</span>
              </button>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
