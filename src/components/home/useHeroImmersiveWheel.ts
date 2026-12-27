/**
 * 原版放映厅首页「默认全屏沉浸 ⇄ 鼠标下滚缩右图 + 左信息 + 下方继续观看」滚轮交互 Hook。
 *
 * 状态流转：
 * 1. 首页打开默认处于全屏沉浸态（immersive = true，全屏海报 + 原版信息，隐藏底部继续观看）；
 * 2. 鼠标滚轮往下滚一下（或按方向键下 / Esc）→ 平滑退出全屏沉浸态（immersive = false）：
 *    大图以右上角为轴丝滑缩成小图停泊右侧、左侧呈现信息数据、下方「继续观看」升起，
 *    并在 360ms 保护窗内吸收同一次滚轮余量确保稳稳停住；继续下滚则正常浏览下方媒体库；
 * 3. 在顶部常规态鼠标滚轮往上滚一下（或按方向键上）→ 丝滑回到全屏沉浸海报态
 *    （从下方媒体库滚回顶时保留 240ms 防误触保护窗，避免回顶惯性意外切回全屏）。
 */

import { useEffect, useRef, useState, type RefObject } from "react";

const REACH_TOP_GUARD_MS = 240;
const EXIT_SETTLE_GUARD_MS = 360;
const TOGGLE_DEBOUNCE_MS = 300;

export function useHeroImmersiveWheel({
  enabled,
  active,
  scrollRef,
}: {
  enabled: boolean;
  active: boolean;
  scrollRef: RefObject<HTMLElement | null>;
}): boolean {
  const [immersive, setImmersive] = useState(enabled);
  const stateRef = useRef({
    initialized: enabled,
    immersive: enabled,
    lastScrollTop: 0,
    reachedTopAt: 0,
    exitedAt: 0,
    toggledAt: 0,
  });

  // 首次就绪（兼容异步拉回 continueList 的冷启动）自动进入默认全屏沉浸态；停用时复位
  useEffect(() => {
    const s = stateRef.current;
    if (!enabled) {
      s.immersive = false;
      setImmersive(false);
      return;
    }
    if (!s.initialized) {
      s.initialized = true;
      const atTop = (scrollRef.current?.scrollTop ?? 0) <= 1;
      if (atTop) {
        s.immersive = true;
        setImmersive(true);
      }
    }
  }, [enabled, scrollRef]);

  // 监听滚动：记录回顶瞬间防止惯性误触，且一旦向下滚动确保退出沉浸态
  useEffect(() => {
    if (!enabled) return;
    const box = scrollRef.current;
    if (!box) return;

    const onScroll = () => {
      const top = box.scrollTop;
      const s = stateRef.current;
      if (s.lastScrollTop > 4 && top <= 1) {
        s.reachedTopAt = performance.now();
      }
      s.lastScrollTop = top;
      if (top > 4 && s.immersive) {
        s.immersive = false;
        setImmersive(false);
      }
    };

    box.addEventListener("scroll", onScroll, { passive: true });
    return () => box.removeEventListener("scroll", onScroll);
  }, [enabled, scrollRef]);

  // 滚轮与键盘上下切换全屏沉浸态
  useEffect(() => {
    if (!enabled || !active) return;
    const box = scrollRef.current;
    if (!box) return;

    const onWheel = (e: WheelEvent) => {
      if (e.ctrlKey || e.metaKey) return;
      if (Math.abs(e.deltaX) > Math.abs(e.deltaY) * 1.15) return;
      if (Math.abs(e.deltaY) < 2) return;

      const s = stateRef.current;
      const now = performance.now();
      const atTop = box.scrollTop <= 1;

      if (s.immersive) {
        // 全屏沉浸态内拦截纵向滚轮：往下滚一下 → 缩右图 + 左信息 + 展现下方继续观看
        e.preventDefault();
        if (e.deltaY > 0 && now - s.toggledAt >= TOGGLE_DEBOUNCE_MS) {
          s.immersive = false;
          s.toggledAt = now;
          s.exitedAt = now;
          setImmersive(false);
        }
        return;
      }

      // 刚从全屏展开到「右小图 + 继续观看」的短保护窗内，吸收同波向下滚轮惯性，避免直接滚飞跳过继续观看
      if (atTop && e.deltaY > 0 && now - s.exitedAt < EXIT_SETTLE_GUARD_MS) {
        e.preventDefault();
        return;
      }

      // 顶部常规态鼠标往上滚 → 丝滑回到全屏沉浸模式
      if (atTop && e.deltaY < 0) {
        if (now - s.reachedTopAt < REACH_TOP_GUARD_MS) return;
        e.preventDefault();
        if (now - s.toggledAt >= TOGGLE_DEBOUNCE_MS) {
          s.immersive = true;
          s.toggledAt = now;
          setImmersive(true);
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
      const now = performance.now();
      if (s.immersive && (e.key === "Escape" || e.key === "ArrowDown")) {
        e.preventDefault();
        s.immersive = false;
        s.toggledAt = now;
        s.exitedAt = now;
        setImmersive(false);
      } else if (!s.immersive && e.key === "ArrowUp" && box.scrollTop <= 1) {
        e.preventDefault();
        s.immersive = true;
        s.toggledAt = now;
        setImmersive(true);
      }
    };

    box.addEventListener("wheel", onWheel, { passive: false });
    window.addEventListener("keydown", onKeyDown);
    return () => {
      box.removeEventListener("wheel", onWheel);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [enabled, active, scrollRef]);

  return immersive;
}
