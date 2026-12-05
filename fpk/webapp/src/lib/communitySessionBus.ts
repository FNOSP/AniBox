/* 社区会话变更广播总线：
 * 用于在社区页、作品详情页讨论区与未读通知角标之间实时同步登录/登出/资料更新状态。 */
import type { CommunitySession } from "./community";

const EVENT_NAME = "anibox:community-session";

export function emitCommunitySession(session: CommunitySession | null): void {
  if (typeof window === "undefined") return;
  window.dispatchEvent(new CustomEvent<CommunitySession | null>(EVENT_NAME, { detail: session }));
}

export function onCommunitySessionChange(
  listener: (session: CommunitySession | null) => void,
): () => void {
  if (typeof window === "undefined") return () => {};
  const handler = (ev: Event) => {
    const custom = ev as CustomEvent<CommunitySession | null>;
    listener(custom.detail ?? null);
  };
  window.addEventListener(EVENT_NAME, handler);
  return () => window.removeEventListener(EVENT_NAME, handler);
}
