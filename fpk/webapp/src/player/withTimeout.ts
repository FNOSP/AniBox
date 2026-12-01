// player/withTimeout.ts —— 给「无超时的 await」兜底。
//
// 背景（lc-2603）：PlaybackManager.start 的第一跳 fetchPlayInfo 走 invoke →
// apiPost → 裸 fetch，**全程没有任何超时**。Go 侧虽然给上游配了 20s 的
// http.Client.Timeout，但那只覆盖「请求已发出」的情况；DNS 解析卡住、
// 连接池排队、代理握手、以及浏览器层面的挂起都不会被它兜住。
// 表现：点播放后底栏一直不存在、徽标停在「加载中」，没有任何错误提示 ——
// 用户只能看到一片黑。
//
// 这里用 Promise.race 给每个起播步骤加一个显式上限，超时后抛可读错误，
// 让上层把「加载中」换成真实原因。

/** 起播单步默认上限。众多次测量里 play/info 与 qualities 都在 1s 内返回。 */
export const DEFAULT_STEP_TIMEOUT_MS = 15000;

export class TimeoutError extends Error {
  constructor(label: string, ms: number) {
    super(`${label} 超时（${Math.round(ms / 1000)}s 无响应）`);
    this.name = "TimeoutError";
  }
}

/**
 * 在不长于 ms 的时间内等待 p；超时则抛 TimeoutError。
 * 注意：这**不会**取消底层请求（fetch 没有 signal 传进去），
 * 只是让调用方不必永远挂着。底层请求最终会自行结束或被 Go 侧 20s 超时收掉。
 */
export function withTimeout<T>(p: Promise<T>, label: string, ms = DEFAULT_STEP_TIMEOUT_MS): Promise<T> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const guard = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new TimeoutError(label, ms)), ms);
  });
  return Promise.race([p, guard]).finally(() => {
    if (timer !== undefined) clearTimeout(timer);
  }) as Promise<T>;
}
