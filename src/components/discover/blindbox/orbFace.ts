/* 卡包中心角色的表情驱动（对应参考站 .orb 的活表情逻辑）
   职责单一：只负责眼睛/嘴/瞳孔/哭脸/汗珠的时序与位移，
   不碰拆包状态机（那在 stage.ts）、不碰页面其它 UI（那在 main.ts）。

   参考站的做法（pre.allfather.top/v/project-tarot）：
     · 每 2.2~5.5 秒眨一次眼，25% 概率连眨两下
       blink = list => list.forEach(e => e.animate([{scale:'1 1'},{scale:'1 .08'},{scale:'1 1'}],
                                    {duration:170, iterations:times, easing:'cubic-bezier(.77,0,.175,1)'}))
     · 瞳孔朝鼠标方向位移，幅度按距离衰减
       k = min(1, dist/260) * packWidth * .014
       eye.x.to = dx/dl*k ; eye.y.to = dy/dl*k
     · 卡片倾角映射成色相：--sh = clamp(ry*1.2 + rx*0.8, -22, 22)
     · 被抓住（held）时：眼睛压扁、换哭脸、流汗、整体 90ms 抖动 —— 这部分在 CSS */
export type OrbFaceController = {
  destroy: () => void;
  /** 动态启停（页面隐藏/切页时彻底停表与停眨眼，零后台空转） */
  setActive: (active: boolean) => void;
};

/** 从引擎读倾角。引擎没暴露公开 getter，用任何可用的途径都行 —— 
    这里退一步：直接从 pack 元素的 transform 里读 rotateY/rotateX。
    比反射私有字段稳，也不侵入 stage.ts。 */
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
  opts: { reducedMotion: boolean; continuousPose?: boolean },
): OrbFaceController {
  const eyes = Array.from(orbEl.querySelectorAll<HTMLElement>(".bbox-orb-eye"));
  const pupils = Array.from(orbEl.querySelectorAll<HTMLElement>(".bbox-orb-pupil"));
  if (eyes.length === 0) return { destroy() {}, setActive() {} };

  let destroyed = false;
  let rafId = 0;
  let blinkTimer = 0;
  let externalActive = true;
  let inViewport = true;
  let docVisible = !document.hidden;
  let winFocused = typeof document.hasFocus === "function" ? document.hasFocus() : true;
  const continuousPose = !!opts.continuousPose;

  function canRun() {
    return !destroyed && !opts.reducedMotion && externalActive && inViewport && docVisible && winFocused;
  }

  /* ---------------------------------------------------------------- 眨眼 -- */
  function blink(times = 1) {
    if (!canRun()) return;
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
    if (!canRun()) return;
    blinkTimer = window.setTimeout(() => {
      blinkTimer = 0;
      if (!canRun()) return;
      // 被抓住（held）时不眨眼 —— 那时它是闭着眼在疼
      if (!packEl.classList.contains("held")) blink(Math.random() < 0.25 ? 2 : 1);
      scheduleBlink();
    }, 2200 + Math.random() * 3300);
  }

  /* -------------------------------------------------- 瞳孔跟随 + 倾角色相 -- */
  let px = window.innerWidth / 2;
  let py = window.innerHeight / 2;
  let inside = false;
  // 弹簧（与参考站同样用一阶阻尼）
  const eyePos = { x: 0, y: 0 };
  let lastTs = 0;
  let lastTfStr = "";
  let lastShStr = "";
  let cachedRect: DOMRect | null = null;
  let rectTime = 0;

  function readRect(now: number): DOMRect {
    if (!cachedRect || now - rectTime > 180) {
      cachedRect = packEl.getBoundingClientRect();
      rectTime = now;
    }
    return cachedRect;
  }

  function invalidateRect() {
    cachedRect = null;
    rectTime = 0;
  }

  function stopRaf() {
    if (rafId) {
      cancelAnimationFrame(rafId);
      rafId = 0;
    }
    lastTs = 0;
  }

  function wake() {
    if (!canRun()) return;
    if (!rafId) {
      lastTs = 0;
      rafId = requestAnimationFrame(step);
    }
  }

  function syncState() {
    if (canRun()) {
      if (!blinkTimer) scheduleBlink();
      if (continuousPose || inside || Math.hypot(eyePos.x, eyePos.y) > 0.05) {
        wake();
      }
    } else {
      stopRaf();
      clearBlink();
    }
  }

  function onMove(e: PointerEvent) {
    px = e.clientX;
    py = e.clientY;
    inside = true;
    wake();
  }
  function onLeave() {
    inside = false;
    wake();
  }
  function onVisibility() {
    docVisible = !document.hidden;
    invalidateRect();
    syncState();
  }
  function onFocus() {
    winFocused = true;
    invalidateRect();
    syncState();
  }
  function onBlur() {
    winFocused = false;
    syncState();
  }

  window.addEventListener("pointermove", onMove, { passive: true });
  window.addEventListener("pointerleave", onLeave, { passive: true });
  window.addEventListener("resize", invalidateRect, { passive: true });
  window.addEventListener("scroll", invalidateRect, { passive: true, capture: true });
  document.addEventListener("visibilitychange", onVisibility);
  window.addEventListener("focus", onFocus);
  window.addEventListener("blur", onBlur);

  const io =
    typeof IntersectionObserver !== "undefined"
      ? new IntersectionObserver(([entry]) => {
          inViewport = entry ? entry.isIntersecting : true;
          invalidateRect();
          syncState();
        })
      : null;
  io?.observe(packEl);

  function step(ts: number) {
    rafId = 0;
    if (!canRun()) return;
    const dt = Math.min(0.05, (ts - (lastTs || ts)) / 1000);
    lastTs = ts;

    // ---- 瞳孔目标：朝向鼠标，幅度按距离衰减 ----
    let tx = 0;
    let ty = 0;
    if (inside) {
      const packRect = readRect(ts);
      if (packRect.width > 0 && packRect.height > 0) {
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
    // 一阶阻尼跟随（柔一点，别硬贴）
    const rate = 1 - Math.exp(-dt * 12);
    eyePos.x += (tx - eyePos.x) * rate;
    eyePos.y += (ty - eyePos.y) * rate;
    const settled = Math.hypot(tx - eyePos.x, ty - eyePos.y) < 0.05;
    if (settled) {
      eyePos.x = tx;
      eyePos.y = ty;
    }

    const tfStr = `translate(${eyePos.x.toFixed(2)}px,${eyePos.y.toFixed(2)}px)`;
    if (tfStr !== lastTfStr) {
      lastTfStr = tfStr;
      for (const p of pupils) {
        p.style.transform = tfStr;
      }
    }

    // ---- 色相：倾角映射（对应源站 --sh） ----
    const { ry, rx } = readPose(packEl);
    const sh = Math.max(-22, Math.min(22, ry * 1.2 + rx * 0.8));
    const shStr = sh.toFixed(1);
    if (shStr !== lastShStr) {
      lastShStr = shStr;
      orbEl.style.setProperty("--bbox-sh", shStr);
    }

    // 未收敛或处于全屏 3D 连续摇晃舞台时继续调度下一帧；稳定静止后立即停表（0 CPU 空转）
    if (continuousPose || !settled) {
      rafId = requestAnimationFrame(step);
    }
  }

  syncState();

  return {
    destroy() {
      destroyed = true;
      stopRaf();
      clearBlink();
      io?.disconnect();
      window.removeEventListener("pointermove", onMove);
      window.removeEventListener("pointerleave", onLeave);
      window.removeEventListener("resize", invalidateRect);
      window.removeEventListener("scroll", invalidateRect, true);
      document.removeEventListener("visibilitychange", onVisibility);
      window.removeEventListener("focus", onFocus);
      window.removeEventListener("blur", onBlur);
    },
    setActive(active) {
      if (destroyed || externalActive === active) return;
      externalActive = active;
      invalidateRect();
      syncState();
    },
  };
}
