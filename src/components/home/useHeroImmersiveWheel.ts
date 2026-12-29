/**
 * 原版放映厅首页「默认全屏沉浸 ⇄ 下滚缩右图 + 左信息 + 下方继续观看」物理弹簧交互引擎。
 *
 * 核心特性：
 * 1. 默认第 0 毫秒即为全屏沉浸态（dockProgress = 0, immersive = true），绝不先闪常规态；
 * 2. 所有过渡进度通过 CSS 变量 `--sphot-dock-p`（0 = 全屏沉浸，1 = 右上羽化小图 + 左侧信息 + 下方继续观看）
 *    直写 DOM，过渡全程零 React 重渲染、零 Layout 重排、零 Mask 重绘，满帧 120fps；
 * 3. 采用解析解临界阻尼物理弹簧（dampingRatio = 1, stiffness = 190），支持：
 *    - 普通鼠标滚轮：一格下滚顺滑弹性展开，一格上滚顺滑弹性回全屏，中途反向滚轮带瞬时速度无缝掉头；
 *    - 触控板双指滑：小步幅实时跟手拉动，停手 95ms 后按位置与速度预测丝滑吸合至 0 或 1；
 *    - 双重防误触保护：展开落稳后 340ms 防滚飞保护窗、从片库滚回顶部 240ms 防误冲全屏保护窗。
 */

import { useCallback, useEffect, useRef, useState, type RefObject } from "react";
import { prefersReducedMotion } from "../../lib/motion";

const SPRING_STIFFNESS = 180;
const SPRING_EPSILON = 0.0005;
const TRACKPAD_IDLE_SETTLE_MS = 90;
const REACH_TOP_GUARD_MS = 240;
const EXPAND_SETTLE_GUARD_MS = 320;

function smoothstepRange(edge0: number, edge1: number, x: number): number {
  const t = Math.max(0, Math.min(1, (x - edge0) / (edge1 - edge0)));
  return t * t * (3 - 2 * t);
}

function stepCriticalSpring(
  current: number,
  velocity: number,
  target: number,
  stiffness: number,
  dtSec: number,
): { value: number; velocity: number; settled: boolean } {
  const dt = Math.min(Math.max(dtSec, 0.001), 0.05);
  const omega = Math.sqrt(stiffness);
  const dx = current - target;
  const exp = Math.exp(-omega * dt);
  const nextDx = (dx + (velocity + omega * dx) * dt) * exp;
  const nextV = (velocity - omega * (velocity + omega * dx) * dt) * exp;
  const nextVal = target + nextDx;
  if (Math.abs(nextDx) < SPRING_EPSILON && Math.abs(nextV) < SPRING_EPSILON * 12) {
    return { value: target, velocity: 0, settled: true };
  }
  return { value: nextVal, velocity: nextV, settled: false };
}

export function useHeroImmersiveWheel({
  isSpotlight,
  canDock,
  active,
  scrollRef,
  stageRef,
}: {
  /** 当前是否为原版放映厅模式：为 true 时第 0 毫秒即默认全屏沉浸 */
  isSpotlight: boolean;
  /** 是否存在可展开的底部「继续观看」模块 */
  canDock: boolean;
  active: boolean;
  scrollRef: RefObject<HTMLElement | null>;
  stageRef: RefObject<HTMLDivElement | null>;
}): boolean {
  // 默认打开即全屏沉浸，绝不等待异步数据才切回全屏
  const [immersive, setImmersive] = useState(isSpotlight);

  const stateRef = useRef({
    progress: 0, // 0 = 全屏沉浸，1 = 右上小图 + 左侧信息 + 下方继续观看
    velocity: 0,
    target: 0,
    springActive: false,
    springLastTs: 0,
    rafId: 0,
    immersiveUi: isSpotlight,
    lastWheelAt: 0,
    wheelIdleTimer: 0,
    lastScrollTop: 0,
    reachedTopAt: 0,
    expandedLandAt: 0,
  });

  const applyProgress = useCallback(
    (rawP: number) => {
      const p = Math.max(0, Math.min(1, rawP));
      // 有限斜率平滑展开曲线 1 - (1 - p)^2.6：
      // · 起点/回全屏收尾 p→0 时导数有限（p=0.0005 时羽化宽仅 <1px），彻底消灭 p^0.45 奇点导致最后“咔哒”跳变；
      // · 过渡中途（如 p=0.10..0.30）羽化宽度仍保持缩进距离的 3~4 倍且物理边恒定 alpha=0，绝不露方正硬边；
      // · 停泊终态（p>=0.9995）切入 data-dock-state="docked" 使用零 calc() 纯静态遮罩，由 GPU 永久缓存。
      const fp = p <= 0.0004 ? 0 : p >= 0.9996 ? 1 : 1 - Math.pow(1 - p, 2.6);
      // 分阶段平滑编舞进度（全程纯 GPU 连续驱动，彻底消灭 p=0.5 一帧硬切跳变）：
      // · ovOp / ovShift：前 34% 率先柔和收拢隐去简介，腾出右侧中段舞台防文字撞车；
      // · morphX 比 morphY 提前 6% 起步，让 Logo 沿轻柔上拱弧线顺滑滑落并缩放停靠右列顶部；
      // · contOp：S 曲线平滑托起底部继续观看，收尾零折角。
      const ovOp = p <= 0.0004 ? 1 : p >= 0.34 ? 0 : 1 - smoothstepRange(0, 0.34, p);
      const ovShift = p <= 0.0004 ? 0 : p >= 0.38 ? 1 : smoothstepRange(0, 0.38, p);
      const morphX = p <= 0.0004 ? 0 : p >= 0.9996 ? 1 : smoothstepRange(0.04, 0.88, p);
      const morphY = p <= 0.0004 ? 0 : p >= 0.9996 ? 1 : smoothstepRange(0.1, 0.98, p);
      const contOp = p <= 0.0004 ? 0 : p >= 0.9996 ? 1 : smoothstepRange(0.08, 0.86, p);
      const nextState = p <= 0.0004 ? "full" : p >= 0.9996 ? "docked" : "moving";
      const stage = stageRef.current;
      if (stage) {
        stage.style.setProperty("--sphot-dock-p", p.toFixed(4));
        stage.style.setProperty("--sphot-feather-p", fp.toFixed(4));
        stage.style.setProperty("--sphot-ov-op", ovOp.toFixed(4));
        stage.style.setProperty("--sphot-ov-shift", ovShift.toFixed(4));
        stage.style.setProperty("--sphot-morph-x", morphX.toFixed(4));
        stage.style.setProperty("--sphot-morph-y", morphY.toFixed(4));
        stage.style.setProperty("--sphot-cont-op", contOp.toFixed(4));
        if (stage.dataset.dockState !== nextState) {
          stage.dataset.dockState = nextState;
        }
        const nextDocking = nextState === "full" ? "0" : "1";
        if (stage.dataset.docking !== nextDocking) {
          stage.dataset.docking = nextDocking;
        }
      }
      const nextImmersive = p < 0.5;
      if (stateRef.current.immersiveUi !== nextImmersive) {
        stateRef.current.immersiveUi = nextImmersive;
        setImmersive(nextImmersive);
      }
    },
    [stageRef],
  );

  const stopSpring = useCallback(() => {
    const s = stateRef.current;
    if (s.rafId) {
      window.cancelAnimationFrame(s.rafId);
      s.rafId = 0;
    }
    s.springActive = false;
  }, []);

  const animateTo = useCallback(
    (target: 0 | 1, velocityBoost = 0) => {
      const s = stateRef.current;
      stopSpring();
      s.target = target;

      if (prefersReducedMotion()) {
        s.progress = target;
        s.velocity = 0;
        if (target === 1) s.expandedLandAt = performance.now();
        applyProgress(target);
        return;
      }

      if (Math.abs(s.progress - target) < SPRING_EPSILON && Math.abs(s.velocity) < 0.02) {
        s.progress = target;
        s.velocity = 0;
        applyProgress(target);
        return;
      }

      s.springActive = true;
      // 保留当前瞬时速度并在换向时叠加自然推力，确保半途反滚无缝掉头
      s.velocity = s.velocity * 0.5 + velocityBoost;
      s.springLastTs = performance.now();

      const tick = (now: number) => {
        if (!s.springActive) return;
        const dt = (now - s.springLastTs) / 1000;
        s.springLastTs = now;
        const step = stepCriticalSpring(s.progress, s.velocity, s.target, SPRING_STIFFNESS, dt);
        s.progress = Math.max(0, Math.min(1, step.value));
        s.velocity = step.velocity;
        applyProgress(s.progress);

        if (step.settled) {
          s.springActive = false;
          s.rafId = 0;
          s.progress = s.target;
          s.velocity = 0;
          if (s.target === 1) {
            s.expandedLandAt = performance.now();
          }
          applyProgress(s.target);
          return;
        }
        s.rafId = window.requestAnimationFrame(tick);
      };

      s.rafId = window.requestAnimationFrame(tick);
    },
    [applyProgress, stopSpring],
  );

  // 初始挂载同步写入 --sphot-dock-p: 0，切换样式时安全重置
  useEffect(() => {
    stopSpring();
    const s = stateRef.current;
    if (!isSpotlight) {
      s.progress = 0;
      s.velocity = 0;
      s.target = 0;
      s.immersiveUi = false;
      setImmersive(false);
      return;
    }
    if (!canDock) {
      s.progress = 0;
      s.velocity = 0;
      s.target = 0;
      s.immersiveUi = true;
      setImmersive(true);
      applyProgress(0);
      return;
    }
    applyProgress(s.progress);
  }, [isSpotlight, canDock, applyProgress, stopSpring]);

  // 监听滚动容器：记录回顶时刻防误触；若列表已在下方（scrollTop > 4），保持展开态 p = 1
  useEffect(() => {
    if (!isSpotlight || !canDock) return;
    const box = scrollRef.current;
    if (!box) return;

    const onScroll = () => {
      const top = box.scrollTop;
      const s = stateRef.current;
      if (s.lastScrollTop > 4 && top <= 1) {
        s.reachedTopAt = performance.now();
      }
      s.lastScrollTop = top;
      if (top > 4 && s.progress < 1) {
        stopSpring();
        s.progress = 1;
        s.velocity = 0;
        s.target = 1;
        applyProgress(1);
      }
    };

    box.addEventListener("scroll", onScroll, { passive: true });
    return () => box.removeEventListener("scroll", onScroll);
  }, [isSpotlight, canDock, scrollRef, applyProgress, stopSpring]);

  // 鼠标滚轮、触控板与键盘控制
  useEffect(() => {
    if (!isSpotlight || !canDock || !active) return;
    const box = scrollRef.current;
    if (!box) return;

    const scheduleTrackpadSettle = () => {
      const s = stateRef.current;
      if (s.wheelIdleTimer) window.clearTimeout(s.wheelIdleTimer);
      s.wheelIdleTimer = window.setTimeout(() => {
        s.wheelIdleTimer = 0;
        const projected = s.progress + s.velocity * 0.14;
        const nextTarget: 0 | 1 = projected >= 0.42 ? 1 : 0;
        animateTo(nextTarget, 0);
      }, TRACKPAD_IDLE_SETTLE_MS);
    };

    const onWheel = (e: WheelEvent) => {
      if (e.ctrlKey || e.metaKey) return;
      if (Math.abs(e.deltaX) > Math.abs(e.deltaY) * 1.15) return;
      if (Math.abs(e.deltaY) < 0.8) return;

      const s = stateRef.current;
      const now = performance.now();
      const atTop = box.scrollTop <= 1;

      let dy = e.deltaY;
      if (e.deltaMode === 1) dy *= 34;
      else if (e.deltaMode === 2) dy *= (box.clientHeight || 800) * 0.8;

      const isDiscreteWheel = Math.abs(dy) >= 42;

      // 情况 1：尚处于全屏或过渡途中（p < 0.995）
      if (s.progress < 0.995 || (s.springActive && s.target === 0)) {
        // 只要仍在全屏/过渡区间，所有纵向滚轮都由状态机顺滑接管
        e.preventDefault();
        if (s.wheelIdleTimer) {
          window.clearTimeout(s.wheelIdleTimer);
          s.wheelIdleTimer = 0;
        }
        if (isDiscreteWheel) {
          // 鼠标刻度滚轮：一格丝滑弹簧直达目标（半途反滚可立即无缝掉头）
          if (dy > 0) {
            if (!s.springActive || s.target !== 1) animateTo(1, 0.9);
          } else {
            if (!s.springActive || s.target !== 0) animateTo(0, -0.9);
          }
        } else {
          // 触控板双指细腻跟手滑动
          stopSpring();
          const dt = Math.max(0.012, Math.min(0.1, (now - s.lastWheelAt) / 1000));
          s.lastWheelAt = now;
          const dp = dy / 300;
          s.velocity = dp / dt;
          s.progress = Math.max(0, Math.min(1, s.progress + dp));
          applyProgress(s.progress);
          if (s.progress >= 0.995 && dy > 0) {
            s.progress = 1;
            s.velocity = 0;
            s.target = 1;
            s.expandedLandAt = now;
            applyProgress(1);
          } else if (s.progress <= 0.005 && dy < 0) {
            s.progress = 0;
            s.velocity = 0;
            s.target = 0;
            applyProgress(0);
          } else {
            scheduleTrackpadSettle();
          }
        }
        return;
      }

      // 情况 2：已展开停在 p = 1，刚落定 340ms 内吞掉同波向下滚轮惯性尾巴，确保稳稳停在「继续观看」
      if (atTop && dy > 0 && now - s.expandedLandAt < EXPAND_SETTLE_GUARD_MS) {
        e.preventDefault();
        return;
      }

      // 情况 3：在顶部展开态（p = 1）向上滚 → 丝滑弹回全屏沉浸态
      if (atTop && dy < 0) {
        if (now - s.reachedTopAt < REACH_TOP_GUARD_MS) return;
        e.preventDefault();
        if (isDiscreteWheel) {
          animateTo(0, -0.9);
        } else {
          stopSpring();
          const dt = Math.max(0.012, Math.min(0.1, (now - s.lastWheelAt) / 1000));
          s.lastWheelAt = now;
          const dp = dy / 300;
          s.velocity = dp / dt;
          s.progress = Math.max(0, Math.min(1, s.progress + dp));
          applyProgress(s.progress);
          scheduleTrackpadSettle();
        }
      }
    };

    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      if (
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.isContentEditable)
      ) {
        return;
      }
      const s = stateRef.current;
      if (s.progress < 0.5 && (e.key === "ArrowDown" || e.key === "Escape")) {
        e.preventDefault();
        animateTo(1, 0.8);
      } else if (s.progress >= 0.5 && e.key === "ArrowUp" && box.scrollTop <= 1) {
        e.preventDefault();
        animateTo(0, -0.8);
      }
    };

    box.addEventListener("wheel", onWheel, { passive: false });
    window.addEventListener("keydown", onKeyDown);
    return () => {
      box.removeEventListener("wheel", onWheel);
      window.removeEventListener("keydown", onKeyDown);
      const s = stateRef.current;
      if (s.wheelIdleTimer) {
        window.clearTimeout(s.wheelIdleTimer);
        s.wheelIdleTimer = 0;
      }
    };
  }, [isSpotlight, canDock, active, scrollRef, animateTo, applyProgress, stopSpring]);

  useEffect(
    () => () => {
      stopSpring();
      const s = stateRef.current;
      if (s.wheelIdleTimer) window.clearTimeout(s.wheelIdleTimer);
    },
    [stopSpring],
  );

  return immersive;
}
