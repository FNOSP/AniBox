/* 首屏启动挂载兜底守卫（纯静态经典脚本，不依赖 Vite ES 模块链路）。
 * 正常启动时 main.tsx 会立即调用 window.__ANIBOX_BOOT_OK__() 清除守卫，零渲染、零闪烁；
 * 仅当模块脚本加载报错或超时仍未挂载 React 根时，展示可交互恢复页并支持重新加载与窗口关闭。 */
(function () {
  var mounted = false;
  var lastError = "";
  var fallbackEl = null;
  var errTimer = 0;

  function cleanup() {
    window.clearTimeout(bootTimer);
    if (errTimer) {
      window.clearTimeout(errTimer);
      errTimer = 0;
    }
    window.removeEventListener("error", onBootError, true);
    window.removeEventListener("unhandledrejection", onBootRejection);
    if (fallbackEl && fallbackEl.parentNode) {
      fallbackEl.parentNode.removeChild(fallbackEl);
      fallbackEl = null;
    }
  }

  function closeWindowSafely() {
    try {
      var internals = window.__TAURI_INTERNALS__;
      if (internals && typeof internals.invoke === "function") {
        internals
          .invoke("plugin:window|close", { label: "main" })
          .catch(function () {
            window.close();
          });
        return;
      }
    } catch (_) {}
    try {
      window.close();
    } catch (_) {}
  }

  function showFallback() {
    if (mounted || fallbackEl) return;
    var dark = false;
    try {
      dark = localStorage.getItem("fntv-theme") === "dark";
    } catch (_) {}

    var wrap = document.createElement("div");
    wrap.id = "anibox-boot-fallback";
    wrap.setAttribute("role", "alert");
    wrap.style.cssText =
      "position:fixed;inset:0;z-index:9999;display:flex;flex-direction:column;" +
      "font-family:'Segoe UI Variable Text','Segoe UI','Microsoft YaHei UI',sans-serif;" +
      "border-radius:10px;overflow:hidden;" +
      "background:" +
      (dark ? "rgba(28,28,30,0.88)" : "rgba(245,245,247,0.88)") +
      ";color:" +
      (dark ? "rgba(245,245,247,0.96)" : "rgba(29,29,31,0.96)") +
      ";";

    var bar = document.createElement("div");
    bar.setAttribute("data-tauri-drag-region", "");
    bar.style.cssText =
      "height:40px;min-height:40px;display:flex;align-items:center;justify-content:space-between;padding-left:16px;user-select:none;";

    var brand = document.createElement("span");
    brand.textContent = "AniBox";
    brand.style.cssText =
      "font-size:13px;font-weight:600;pointer-events:none;color:" +
      (dark ? "rgba(235,235,245,0.52)" : "rgba(60,60,67,0.6)") +
      ";";

    var closeBtn = document.createElement("button");
    closeBtn.type = "button";
    closeBtn.textContent = "关闭";
    closeBtn.setAttribute("aria-label", "关闭窗口");
    closeBtn.style.cssText =
      "height:40px;padding:0 16px;border:none;background:transparent;cursor:pointer;" +
      "font-family:inherit;font-size:12px;color:" +
      (dark ? "rgba(235,235,245,0.7)" : "rgba(60,60,67,0.72)") +
      ";";
    closeBtn.onclick = closeWindowSafely;

    bar.appendChild(brand);
    bar.appendChild(closeBtn);

    var center = document.createElement("div");
    center.style.cssText =
      "flex:1;display:flex;align-items:center;justify-content:center;padding:24px;";

    var card = document.createElement("div");
    card.style.cssText =
      "width:min(440px,100%);padding:24px;border-radius:14px;display:flex;flex-direction:column;gap:14px;" +
      "background:" +
      (dark ? "rgba(44,44,46,0.84)" : "rgba(255,255,255,0.92)") +
      ";border:1px solid " +
      (dark ? "rgba(255,255,255,0.14)" : "rgba(0,0,0,0.1)") +
      ";box-shadow:0 8px 24px rgba(0,0,0," +
      (dark ? "0.36" : "0.08") +
      ");";

    var title = document.createElement("div");
    title.textContent = "页面启动未完成";
    title.style.cssText = "font-size:18px;font-weight:600;line-height:1.3;";

    var desc = document.createElement("div");
    desc.textContent = lastError || "前端资源加载超时，请重新加载窗口。";
    desc.style.cssText =
      "font-size:13px;line-height:1.5;word-break:break-word;color:" +
      (dark ? "rgba(235,235,245,0.7)" : "rgba(60,60,67,0.72)") +
      ";";

    var actions = document.createElement("div");
    actions.style.cssText = "display:flex;gap:8px;";

    var reloadBtn = document.createElement("button");
    reloadBtn.type = "button";
    reloadBtn.textContent = "重新加载";
    reloadBtn.style.cssText =
      "height:36px;padding:0 16px;border-radius:10px;border:none;cursor:pointer;" +
      "font-family:inherit;font-size:13px;font-weight:500;color:#ffffff;background:" +
      (dark ? "#0a6bd0" : "#0071e3") +
      ";";
    reloadBtn.onclick = function () {
      window.location.reload();
    };

    actions.appendChild(reloadBtn);
    card.appendChild(title);
    card.appendChild(desc);
    card.appendChild(actions);
    center.appendChild(card);
    wrap.appendChild(bar);
    wrap.appendChild(center);
    document.body.appendChild(wrap);
    fallbackEl = wrap;
  }

  function scheduleEarlyFallback() {
    if (mounted || errTimer) return;
    errTimer = window.setTimeout(showFallback, 1800);
  }

  function onBootError(ev) {
    if (mounted) return;
    if (ev && ev.message) {
      lastError = String(ev.message);
      scheduleEarlyFallback();
      return;
    }
    var target = ev && ev.target;
    if (target && target.tagName === "SCRIPT") {
      lastError = "脚本加载失败：" + (target.src || "主入口脚本");
      scheduleEarlyFallback();
    }
  }

  function onBootRejection(ev) {
    if (mounted) return;
    var reason = ev && ev.reason;
    if (reason) {
      lastError = reason.message ? String(reason.message) : String(reason);
      scheduleEarlyFallback();
    }
  }

  window.__ANIBOX_BOOT_OK__ = function () {
    mounted = true;
    cleanup();
  };

  window.addEventListener("error", onBootError, true);
  window.addEventListener("unhandledrejection", onBootRejection);
  var bootTimer = window.setTimeout(showFallback, 8000);
})();
