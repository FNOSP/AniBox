// player/components/MobileScreenLock.tsx —— 手机端右侧防误触锁屏按钮（参考飞牛官方 APP）。
//
// 交互约定：
//   · 未锁定时随 OSD 同步显隐；点击进入锁屏，隐藏顶栏、底栏与全部触控播控手势；
//   · 锁定后按钮常驻 3 秒后淡出，单击屏幕任意处再次唤出解锁键，避免躺看误触。

import { Lock, LockOpen } from "../../components/icons";

export interface MobileScreenLockProps {
  locked: boolean;
  visible: boolean;
  onToggleLock: () => void;
}

export function MobileScreenLock({ locked, visible, onToggleLock }: MobileScreenLockProps) {
  return (
    <button
      type="button"
      className={`mpv-mobile-lock-btn${locked ? " is-locked" : ""}${visible ? " visible" : ""}`}
      aria-label={locked ? "解除屏幕锁定" : "锁定屏幕防误触"}
      aria-pressed={locked}
      onClick={(e) => {
        e.stopPropagation();
        onToggleLock();
      }}
      onPointerDown={(e) => e.stopPropagation()}
    >
      {locked ? <Lock size={20} /> : <LockOpen size={20} />}
    </button>
  );
}
