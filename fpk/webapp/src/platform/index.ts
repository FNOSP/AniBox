// platform/index.ts —— [fpk-webapp] Tauri invoke 的网页端薄路由入口。
//
// 领域分层（高内聚低耦合，避免单文件堆砌）：
//   · http.ts           统一 fetch 传输薄壳
//   · settingsClient.ts 设置读写（含 5s 内存缓存与 inflight 并发合并）
//   · webappCmds.ts     飞牛媒体库命令族与登录/登出
//   · bridgeCmds.ts     Trakt/TMDB/Bangumi/Douban/B站/弹幕/跳过通道
//   · desktopCmds.ts    桌面下划线命令族、社区 v2、观影台账、裁剪白名单
//   · events.ts         进程内事件总线

import { handleSettingsCmd } from "./settingsClient";
import { handleWebappCmd } from "./webappCmds";
import { handleBridgeCmd } from "./bridgeCmds";
import { handleDesktopAndMiscCmd } from "./desktopCmds";

export async function invoke<T = unknown>(cmd: string, args?: any, ...rest: any[]): Promise<T> {
  const s = await handleSettingsCmd(cmd, args, rest);
  if (s.handled) return s.value as T;

  const w = await handleWebappCmd(cmd, args);
  if (w.handled) return w.value as T;

  const b = await handleBridgeCmd(cmd, args, rest, invoke);
  if (b.handled) return b.value as T;

  const d = await handleDesktopAndMiscCmd(cmd, args);
  if (d.handled) return d.value as T;

  throw new Error(`[webapp] 未实现的命令: ${cmd}`);
}

export { emitLocal, onLocal } from "./events";

/** 弹 <input type=file> 选一张图（PersonalDashboard 头像上传等网页端替代桌面 dialog）。 */
export function pickImageFile(): Promise<File | null> {
  return new Promise((resolve) => {
    const input = document.createElement("input");
    input.type = "file";
    input.accept = "image/jpeg,image/png,image/gif,image/webp,image/bmp";
    input.style.display = "none";
    input.onchange = () => {
      resolve(input.files && input.files.length > 0 ? input.files[0] : null);
      input.remove();
    };
    input.oncancel = () => {
      resolve(null);
      input.remove();
    };
    document.body.appendChild(input);
    input.click();
  });
}
