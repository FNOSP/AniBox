/* 讨论区用户资料浮层卡（参考 Discord / Telegram 用户快捷名片）：
   · 点击发言者头像或昵称，在点击位置附近弹出并自动避让视口边缘；
   · 展示头像、昵称/@后缀、认证徽章、云 ID（一键复制）、注册时间、加入天数及发帖/短评数；
   · 通过 Portal 渲染到 body 防止被消息容器裁切，内置 5 分钟内存缓存减少重复请求。 */
import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import {
  Calendar as IcoCalendar,
  Check as IcoCheck,
  Copy as IcoCopy,
  ShieldCheck as IcoShield,
  X as IcoX,
} from "@/components/icons";
import {
  communityTagOf,
  fetchUserProfile,
  type CommunityRole,
  type CommunityUserProfile,
} from "../../lib/community";
import { CommunityAvatar } from "./CommunityAvatar";

const CACHE_TTL_MS = 5 * 60_000;
const profileCache = new Map<string, { at: number; data: CommunityUserProfile }>();

export type UserCardSeed = {
  accountId: string;
  nick: string;
  nickSuffix?: string;
  badge?: CommunityRole;
  avatarKey?: string;
  mine?: boolean;
};

function bannerHue(seed: string): number {
  let h = 0;
  for (let i = 0; i < seed.length; i++) h = (h * 31 + seed.charCodeAt(i)) % 360;
  return h;
}

function fmtDate(ms?: number): string {
  if (!ms || ms <= 0) return "—";
  const d = new Date(ms);
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

function fmtDays(ms?: number): string {
  if (!ms || ms <= 0) return "";
  const days = Math.max(1, Math.floor((Date.now() - ms) / 86_400_000) + 1);
  return `已加入 ${days} 天`;
}

export function UserProfilePopover({
  seed,
  anchorRect,
  onClose,
}: {
  seed: UserCardSeed;
  anchorRect: DOMRect;
  onClose: () => void;
}) {
  const cardRef = useRef<HTMLDivElement | null>(null);
  const [pos, setPos] = useState<{ left: number; top: number; ready: boolean }>({
    left: anchorRect.right + 10,
    top: anchorRect.top,
    ready: false,
  });
  const [profile, setProfile] = useState<CommunityUserProfile | null>(() => {
    const hit = profileCache.get(seed.accountId);
    if (hit && Date.now() - hit.at < CACHE_TTL_MS) return hit.data;
    return null;
  });
  const [loading, setLoading] = useState(!profile);
  const [err, setErr] = useState("");
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    let alive = true;
    const hit = profileCache.get(seed.accountId);
    if (hit && Date.now() - hit.at < CACHE_TTL_MS) {
      setProfile(hit.data);
      setLoading(false);
      return;
    }
    setLoading(true);
    setErr("");
    void fetchUserProfile(seed.accountId)
      .then((data) => {
        if (!alive) return;
        profileCache.set(seed.accountId, { at: Date.now(), data });
        setProfile(data);
      })
      .catch((e) => {
        if (!alive) return;
        setErr(String(e));
      })
      .finally(() => {
        if (alive) setLoading(false);
      });
    return () => {
      alive = false;
    };
  }, [seed.accountId]);

  useLayoutEffect(() => {
    const el = cardRef.current;
    if (!el) return;
    const cw = el.offsetWidth || 288;
    const ch = el.offsetHeight || 240;
    const pad = 12;
    const vw = window.innerWidth;
    const vh = window.innerHeight;

    let left = anchorRect.right + 10;
    if (left + cw + pad > vw) {
      left = anchorRect.left - cw - 10;
    }
    if (left < pad) {
      left = Math.max(pad, Math.min(vw - cw - pad, anchorRect.left));
    }

    let top = anchorRect.top - 8;
    if (top + ch + pad > vh) {
      top = vh - ch - pad;
    }
    if (top < pad) top = pad;

    setPos({ left, top, ready: true });
  }, [anchorRect, profile, loading]);

  useEffect(() => {
    const onDown = (e: MouseEvent) => {
      if (cardRef.current && !cardRef.current.contains(e.target as Node)) {
        onClose();
      }
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    const onScroll = () => onClose();
    window.addEventListener("mousedown", onDown, true);
    window.addEventListener("keydown", onKey);
    window.addEventListener("scroll", onScroll, true);
    return () => {
      window.removeEventListener("mousedown", onDown, true);
      window.removeEventListener("keydown", onKey);
      window.removeEventListener("scroll", onScroll, true);
    };
  }, [onClose]);

  const nick = profile?.nick || seed.nick;
  const nickSuffix = profile?.nickSuffix ?? seed.nickSuffix ?? "";
  const badge = profile?.badge ?? seed.badge;
  const avatarKey = profile?.avatarKey ?? seed.avatarKey ?? "";
  const tag = communityTagOf({ nick, nickSuffix, badge });
  const hue = bannerHue(nick || "U");

  const copyId = async () => {
    try {
      await navigator.clipboard.writeText(seed.accountId);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      /* ignore */
    }
  };

  return createPortal(
    <div
      ref={cardRef}
      className={`cv2-upop${pos.ready ? " is-ready" : ""}`}
      style={{ left: `${pos.left}px`, top: `${pos.top}px` }}
      role="dialog"
      aria-label={`${tag} 的资料`}
      onClick={(e) => e.stopPropagation()}
    >
      <div
        className="cv2-upop-banner"
        style={{
          background: `linear-gradient(135deg, hsl(${hue} 44% 38% / 0.85), hsl(${(hue + 28) % 360} 50% 26% / 0.9))`,
        }}
      >
        <button type="button" className="cv2-upop-close" onClick={onClose} aria-label="关闭">
          <IcoX size={13} />
        </button>
      </div>

      <div className="cv2-upop-head">
        <CommunityAvatar
          nick={nick}
          badge={badge}
          avatarKey={avatarKey}
          className="cv2-upop-ava"
          style={{ background: `hsl(${hue} 48% 46%)` }}
        />
        <div className="cv2-upop-badges">
          {badge === "admin" && (
            <span className="cv2-admin-tag">
              <IcoShield size={11} strokeWidth={2} /> 认证
            </span>
          )}
          {seed.mine && <span className="cv2-post-flag me">我</span>}
          {profile?.status === "banned" && <span className="cv2-acct-st st-danger">已封禁</span>}
          {profile?.status === "deleted" && <span className="cv2-acct-st st-danger">已注销</span>}
        </div>
      </div>

      <div className="cv2-upop-body">
        <div className="cv2-upop-name">{tag}</div>

        <div className="cv2-upop-id">
          <span className="cv2-upop-id-k">云 ID</span>
          <code className="cv2-upop-id-v" title={seed.accountId}>
            {seed.accountId}
          </code>
          <button
            type="button"
            className="cv2-acct-copy"
            onClick={() => void copyId()}
            title="复制云 ID"
          >
            {copied ? <IcoCheck size={11} /> : <IcoCopy size={11} />}
            {copied ? "已复制" : "复制"}
          </button>
        </div>

        <div className="cv2-upop-meta">
          <IcoCalendar size={12} />
          <span>
            {loading
              ? "读取注册时间…"
              : profile
                ? `注册于 ${fmtDate(profile.createdAt)}`
                : "暂无注册信息"}
          </span>
          {profile?.createdAt ? <em className="cv2-acct-tag">{fmtDays(profile.createdAt)}</em> : null}
        </div>

        {err && <div className="cv2-upop-err">{err}</div>}

        <div className="cv2-upop-stats">
          <div className="cv2-upop-stat">
            <b>{profile ? profile.stats.posts : "—"}</b>
            <span>发帖</span>
          </div>
          <div className="cv2-upop-stat">
            <b>{profile ? profile.stats.comments : "—"}</b>
            <span>短评</span>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
