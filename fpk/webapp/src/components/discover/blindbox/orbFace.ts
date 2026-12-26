/* 卡包中心角色的表情驱动（对应参考站 .orb 的活表情逻辑）
   职责单一：只负责眼睛/嘴/瞳孔/哭脸/汗珠的时序与位移；
   优化：支持 active 启停、页面隐藏停表、缓存 packRect 消除 60Hz getBoundingClientRect 回流、静止后自动休眠。 */
export type OrbFaceController = {
  destroy: () => void;
  setActive?: (active: boolean) => void;
};

function readPose(packEl: HTMLElement): { ry: number; rx: number } {
  const tf = packEl.style.transform || "";
  const my = /rotateY\(([-\d.]+)deg\)/.exec(tf);
  const mx = /rotateX\(([-\d.]+)deg\)/.exec(tf);
  return {
    ry: my ? parseFloat(my[1]) : 0,
    rx: mx ? parseFloat(mx[1]) : 0,
  };
}

export function createOrbFace(
  orbEl: HTMLElement,
  packEl: HTMLElement,
  opts: { reducedMotion: boolean },
): OrbFaceController {
  const eyes = Array.from(orbEl.querySelectorAll<HTMLElement>(".bbox-orb-eye"));
  const pupils = Array.from(orbEl.querySelectorAll<HTMLElement>(".bbox-orb-pupil"));
  if (eyes.length === 0) return { destroy() {}, setActive() {} };

  let destroyed = false;
  let active = true;
  let visible = typeof document === "undefined" ? true : !document.hidden;
  let rafId = 0;
  let blinkTimer = 0;
  let pointerBound = false;

  // 缓存 packEl 几何盒，彻底消除每帧 60Hz getBoundingClientRect() 强制同步布局回流
  let cachedRect: { left: number; top: number; width: number; height: number } | null = null;
  let rectDirty = true;
  const markRectDirty = () => {
    rectDirty = true;
  };
  const getPackRect = () => {
    if (rectDirty || !cachedRect) {
      const r = packEl.getBoundingClientRect();
      cachedRect = { left: r.left, top: r.top, width: r.width, height: r.height };
      rectDirty = false;
    }
    return cachedRect;
  };

  const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(markRectDirty) : null;
  ro?.observe(packEl);

  /* ---------------------------------------------------------------- 眨眼 -- */
  function blink(times = 1) {
    if (destroyed || !active || !visible || opts.reducedMotion) return;
    for (const e of eyes) {
      e.animate(
        [{ scale: "1 1" }, { scale: "1 .08" }, { scale: "1 1" }],
        { duration: 170, iterations: times, easing: "cubic-bezier(.77,0,.175,1)" },
      );
    }
  }

  function clearBlink() {
    if (blinkTimer) {
      window.clearTimeout(blinkTimer);
      blinkTimer = 0;
    }
  }

  function scheduleBlink() {
    clearBlink();
    if (destroyed || !active || !visible || opts.reducedMotion) return;
    blinkTimer = window.setTimeout(() => {
      blinkTimer = 0;
      if (destroyed || !active || !visible) return;
      if (!packEl.classList.contains("held")) blink(Math.random() < 0.25 ? 2 : 1);
      scheduleBlink();
    }, 2200 + Math.random() * 3300);
  }

  /* -------------------------------------------------- 瞳孔跟随 + 倾角色相 -- */
  let px = window.innerWidth / 2;
  let py = window.innerHeight / 2;
  let inside = false;
  const eyePos = { x: 0, y: 0 };
  let lastSh = "";
  let lastTs = 0;
  let rectRefreshAt = 0;

  function ensureLoop() {
    if (destroyed || !active || !visible || opts.reducedMotion || rafId) return;
    lastTs = 0;
    rafId = requestAnimationFrame(step);
  }

  function stopLoop() {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
    lastTs = 0;
  }

  function onMove(e: PointerEvent) {
    px = e.clientX;
    py = e.clientY;
    inside = true;
    const now = performance.now();
    if (now - rectRefreshAt > 250) {
      rectRefreshAt = now;
      rectDirty = true;
    }
    ensureLoop();
  }
  function onLeave() {
    inside = false;
    ensureLoop();
  }

  function bindPointers() {
    if (pointerBound || destroyed) return;
    pointerBound = true;
    window.addEventListener("pointermove", onMove, { passive: true });
    window.addEventListener("pointerleave", onLeave, { passive: true });
    window.addEventListener("scroll", markRectDirty, { passive: true, capture: true });
    window.addEventListener("resize", markRectDirty, { passive: true });
  }

  function unbindPointers() {
    if (!pointerBound) return;
    pointerBound = false;
    window.removeEventListener("pointermove", onMove);
    window.removeEventListener("pointerleave", onLeave);
    window.removeEventListener("scroll", markRectDirty, true);
    window.removeEventListener("resize", markRectDirty);
  }

  function step(ts: number) {
    rafId = 0;
    if (destroyed || !active || !visible) return;
    const dt = Math.min(0.05, (ts - (lastTs || ts)) / 1000);
    lastTs = ts;

    let tx = 0;
    let ty = 0;
    if (inside) {
      const packRect = getPackRect();
      if (packRect.width > 1 && packRect.height > 1) {
        const cx = packRect.left + packRect.width / 2;
        const cy = packRect.top + packRect.height * 0.48;
        const dx = px - cx;
        const dy = py - cy;
        const dl = Math.hypot(dx, dy) || 1;
        const k = Math.min(1, dl / 260) * packRect.width * 0.014;
        tx = (dx / dl) * k;
        ty = (dy / dl) * k;
      }
    }
    const rate = 1 - Math.exp(-dt * 12);
    eyePos.x += (tx - eyePos.x) * rate;
    eyePos.y += (ty - eyePos.y) * rate;
    for (const p of pupils) {
      p.style.transform = `translate(${eyePos.x.toFixed(2)}px,${eyePos.y.toFixed(2)}px)`;
    }

    const { ry, rx } = readPose(packEl);
    const sh = Math.max(-22, Math.min(22, ry * 1.2 + rx * 0.8)).toFixed(1);
    if (sh !== lastSh) {
      lastSh = sh;
      orbEl.style.setProperty("--bbox-sh", sh);
    }

    // 收敛后自动休眠（不在拖拽态且瞳孔已停稳），指针移动时立刻唤醒
    const settled =
      Math.abs(tx - eyePos.x) < 0.03 &&
      Math.abs(ty - eyePos.y) < 0.03 &&
      Math.abs(ry) < 0.1 &&
      Math.abs(rx) < 0.1 &&
      !packEl.classList.contains("held");
    if (!settled) {
      rafId = requestAnimationFrame(step);
    }
  }

  function syncRunning() {
    if (destroyed) return;
    if (active && visible && !opts.reducedMotion) {
      bindPointers();
      scheduleBlink();
      ensureLoop();
    } else {
      unbindPointers();
      clearBlink();
      stopLoop();
    }
  }

  const onVisibility = () => {
    visible = !document.hidden;
    syncRunning();
  };
  document.addEventListener("visibilitychange", onVisibility);

  syncRunning();

  return {
    setActive(next: boolean) {
      if (active === next) return;
      active = next;
      rectDirty = true;
      syncRunning();
    },
    destroy() {
      destroyed = true;
      stopLoop();
      clearBlink();
      unbindPointers();
      ro?.disconnect();
      document.removeEventListener("visibilitychange", onVisibility);
    },
  };
}
